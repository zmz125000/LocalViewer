package com.hippo.ehviewer.webdav

import com.ehviewer.core.database.model.WebDavSourceEntity
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ProtocolException
import java.net.SocketException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl

internal val WebDavSourceEntity.hasAlternateMediaRoute
    get() = (isFin || isNavidrome) && alternateServerUrl.isNotBlank()

internal fun HttpUrl.atMediaRoot(from: HttpUrl, to: HttpUrl): HttpUrl {
    require(resolve("/") == from.resolve("/") && encodedPath.startsWith(from.encodedPath))
    require(username.isEmpty() && password.isEmpty() && fragment == null)
    return to.newBuilder()
        .encodedPath(to.encodedPath + encodedPath.removePrefix(from.encodedPath))
        .encodedQuery(encodedQuery)
        .build()
}

internal class MediaServerHttpError(val status: Int) : IOException("Media server HTTP $status")
internal fun alternateMediaFailure(error: Throwable): Boolean {
    val causes = generateSequence(error) { it.cause }.toList()
    if (causes.any { it is javax.net.ssl.SSLException || it is MediaPolicyError || it is kotlinx.coroutines.CancellationException }) return false
    return causes.any {
        it is SocketException || it is InterruptedIOException || it is UnknownHostException || it is EOFException ||
            it is ProtocolException && it.message?.startsWith("unexpected end of stream", ignoreCase = true) == true ||
            it is io.ktor.client.plugins.HttpRequestTimeoutException ||
            it is MediaServerHttpError && it.status in setOf(502, 503, 504)
    }
}

/** Select a connection without changing the canonical URL used by catalog callers. */
internal object AlternateMediaRoute {
    private class Route(val root: HttpUrl, val selectedAt: Long, val version: Long) {
        var refreshAt = selectedAt + refreshAge
    }
    private val routes = LinkedHashMap<String, Route>(16, 0.75f, true)
    private val locks = Array(16) { Mutex() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val refreshAge = TimeUnit.MINUTES.toNanos(25)
    private val expiryAge = TimeUnit.MINUTES.toNanos(30)
    private var generation = 0L
    private var nextVersion = 0L

    fun invalidate(source: WebDavSourceEntity? = null) = synchronized(routes) {
        generation++
        if (source == null) routes.clear() else routes.remove(WebDavGateway.sourceConfigKey(source))
        Unit
    }

    fun failed(source: WebDavSourceEntity, root: HttpUrl, version: Long) = synchronized(routes) {
        val key = WebDavGateway.sourceConfigKey(source)
        if (routes[key]?.let { it.version == version && it.root == root } == true) routes.remove(key)
        Unit
    }

    private suspend fun verify(source: WebDavSourceEntity, root: HttpUrl) {
        if (source.isFin) {
            require(source.mediaServerId.isNotBlank() && finServerId(root) == source.mediaServerId) {
                "Address belongs to a different media server"
            }
        } else {
            val url = root.resolve("rest/ping.view?f=json")!!
            val reply = serverRequest(okhttp3.Request.Builder().url(url).build(), quick = true)
            if (!reply.contains("\"subsonic-response\"")) throw IOException("Address did not answer the Subsonic ping")
        }
    }

    suspend fun <T> execute(
        source: WebDavSourceEntity,
        retry: Boolean = true,
        playback: Boolean = false,
        approval: (WebDavSourceEntity) -> Boolean = MediaAccess::approved,
        automatic: () -> Boolean = MediaAccess::automatic,
        onAttempt: (HttpUrl, Long) -> Unit = { _, _ -> },
        probe: suspend (WebDavSourceEntity, HttpUrl) -> Unit = ::verify,
        block: suspend (HttpUrl) -> T,
    ): T {
        val primary = source.finRoot
        val alternate = source.alternateServerUrl.takeIf { source.hasAlternateMediaRoute && approval(source) }?.let { finBase(it) }
        val configured = listOfNotNull(primary, alternate).distinct()
        val key = WebDavGateway.sourceConfigKey(source)
        val version = synchronized(routes) { generation }
        fun allowed(root: HttpUrl): Boolean {
            if (root !in configured) return false
            if (root == alternate && !approval(source)) return false
            return root.isHttps || MediaAccess.manual(source, playback) || configured.none { it.isHttps } && !primary.isHttps && automatic()
        }

        suspend fun select(excluded: HttpUrl?, refreshing: Route? = null): Route {
            val candidates = configured.filter { it != excluded && allowed(it) }
            if (candidates.isEmpty()) throw MediaPolicyError("Open this source manually or configure a trusted HTTPS address")
            val root = if (configured.size == 1 && source.mediaServerId.isBlank()) {
                candidates.single()
            } else {
                firstVerified(source, candidates, probe)
            }
            return synchronized(routes) {
                if (generation != version || !allowed(root)) throw MediaPolicyError("Media route changed")
                if (refreshing != null && routes[key] !== refreshing) throw MediaPolicyError("Media route changed")
                Route(root, System.nanoTime(), refreshing?.takeIf { it.root == root }?.version ?: ++nextVersion).also {
                    routes[key] = it
                    if (routes.size > 32) routes.remove(routes.keys.first())
                }
            }
        }

        val lock = locks[key.hashCode() and 15]
        fun cached() = synchronized(routes) {
            routes[key]?.takeIf { allowed(it.root) && System.nanoTime() - it.selectedAt < expiryAge }
        }
        val route = cached()?.also { current ->
            val refresh = synchronized(routes) {
                if (System.nanoTime() < current.refreshAt || !lock.tryLock()) false else {
                    current.refreshAt = System.nanoTime() + TimeUnit.MINUTES.toNanos(1)
                    true
                }
            }
            if (refresh) {
                scope.launch {
                    try {
                        select(null, current)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        // Continue using the current verified route until it expires.
                    } finally {
                        lock.unlock()
                    }
                }
            }
        } ?: lock.withLock { cached() ?: select(null) }

        suspend fun attempt(selected: Route): T {
            if (!allowed(selected.root) || synchronized(routes) { generation != version }) throw MediaPolicyError("Media route changed")
            onAttempt(selected.root, selected.version)
            return try {
                block(selected.root)
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                if (alternateMediaFailure(error)) failed(source, selected.root, selected.version)
                throw error
            }
        }

        return try {
            attempt(route)
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            if (!retry || !alternateMediaFailure(error) || configured.none { it != route.root && allowed(it) }) throw error
            attempt(lock.withLock { cached()?.takeIf { it.root != route.root } ?: select(route.root) })
        }
    }

    private suspend fun firstVerified(
        source: WebDavSourceEntity,
        candidates: List<HttpUrl>,
        probe: suspend (WebDavSourceEntity, HttpUrl) -> Unit,
    ): HttpUrl = coroutineScope {
        val results = Channel<Result<HttpUrl>>(candidates.size)
        val jobs = candidates.map { root ->
            launch {
                val result = try {
                    probe(source, root)
                    Result.success(root)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Result.failure(error)
                }
                results.send(result)
            }
        }
        try {
            var failure: Throwable = IOException("No reachable media server address")
            repeat(candidates.size) {
                val result = results.receive()
                result.getOrNull()?.let { return@coroutineScope it }
                failure = result.exceptionOrNull() ?: failure
            }
            throw failure
        } finally {
            jobs.forEach { it.cancel() }
        }
    }
}
