package com.hippo.ehviewer.webdav

import com.ehviewer.core.database.model.WebDavSourceEntity
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ProtocolException
import java.net.SocketException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.currentCoroutineContext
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

/** Keep the canonical source URL stable while the connection uses either explicitly configured address. */
internal object AlternateMediaRoute {
    private val routes = LinkedHashMap<String, Long>(16, 0.75f, true)
    private val verificationLocks = Array(16) { Mutex() }
    private var generation = 0L

    fun invalidate(source: WebDavSourceEntity? = null) = synchronized(routes) {
        generation++
        verified.clear()
        if (source == null) routes.clear() else routes.remove(WebDavGateway.sourceConfigKey(source))
        Unit
    }

    private val verified = LinkedHashMap<Pair<String, HttpUrl>, Long>()
    private val lifetime = TimeUnit.MINUTES.toNanos(5)

    fun failed(source: WebDavSourceEntity, root: HttpUrl, version: Long) = synchronized(routes) {
        if (version != generation || !source.hasAlternateMediaRoute) return@synchronized
        val key = WebDavGateway.sourceConfigKey(source)
        if (root == source.finRoot) routes[key] = System.nanoTime() else routes.remove(key)
        if (routes.size > 32) routes.remove(routes.keys.first())
    }

    suspend fun <T> execute(
        source: WebDavSourceEntity,
        retry: Boolean = true,
        playback: Boolean = false,
        approval: (WebDavSourceEntity) -> Boolean = MediaAccess::approved,
        automatic: () -> Boolean = MediaAccess::automatic,
        onAttempt: (HttpUrl, Long) -> Unit = { _, _ -> },
        block: suspend (HttpUrl) -> T,
    ): T {
        val primary = source.finRoot
        val alternate = source.alternateServerUrl.takeIf { source.hasAlternateMediaRoute && approval(source) }?.let { finBase(it) }
        require(primary != alternate)
        val key = WebDavGateway.sourceConfigKey(source)
        val (version, preferAlternate) = synchronized(routes) {
            generation to (routes[key]?.let { System.nanoTime() - it < lifetime } == true)
        }
        fun allowed(root: HttpUrl): Boolean {
            if (root == alternate && !approval(source)) return false
            if (root.isHttps) return true
            if (MediaAccess.manual(source, playback)) return true
            return !primary.isHttps && automatic()
        }
        val candidates = listOfNotNull(primary, alternate).let { if (preferAlternate) it.reversed() else it }
        var failure: Exception? = null
        for (root in candidates) {
            if (!allowed(root)) continue
            try {
                if (source.isFin && (alternate != null || source.mediaServerId.isNotBlank())) {
                    val identity = key to root
                    verificationLocks[key.hashCode() and 15].withLock {
                        val fresh = synchronized(routes) { verified[identity]?.let { System.nanoTime() - it < lifetime } == true }
                        if (!fresh) {
                            require(source.mediaServerId.isNotBlank() && finServerId(root) == source.mediaServerId) {
                                "Address belongs to a different media server"
                            }
                            synchronized(routes) {
                                if (generation == version) verified[identity] = System.nanoTime()
                                if (verified.size > 64) verified.remove(verified.keys.first())
                            }
                        }
                    }
                }
                if (!allowed(root) || synchronized(routes) { generation != version }) throw MediaPolicyError("Media route changed")
                onAttempt(root, version)
                return block(root).also {
                    synchronized(routes) {
                        if (generation == version) {
                            if (root == primary) {
                                routes.remove(key)
                            } else if (!preferAlternate || playback) {
                                routes[key] = System.nanoTime()
                            }
                            if (routes.size > 32) routes.remove(routes.keys.first())
                        }
                    }
                }
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                if (!alternateMediaFailure(error)) throw error
                failed(source, root, version)
                if (!retry) throw error
                failure = error
            }
        }
        throw failure ?: MediaPolicyError("Open this source manually or configure a trusted HTTPS address")
    }
}
