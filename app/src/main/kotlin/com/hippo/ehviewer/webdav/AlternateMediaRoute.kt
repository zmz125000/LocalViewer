package com.hippo.ehviewer.webdav

import com.ehviewer.core.database.model.WebDavSourceEntity
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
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
internal fun alternateMediaFailure(error: Throwable): Boolean = generateSequence(error) { it.cause }.any {
    it is SocketException || it is SocketTimeoutException || it is UnknownHostException ||
        it is MediaServerHttpError && it.status in setOf(502, 503, 504)
}

/** Keep the canonical source URL stable while the connection uses either explicitly configured address. */
internal object AlternateMediaRoute {
    private val routes = LinkedHashMap<String, Long>(16, 0.75f, true)
    private val verificationLocks = Array(16) { Mutex() }
    private var generation = 0L

    fun invalidate(source: WebDavSourceEntity? = null) = synchronized(routes) {
        generation++
        if (source == null) routes.clear() else routes.remove(WebDavGateway.sourceConfigKey(source))
        Unit
    }

    suspend fun <T> execute(
        source: WebDavSourceEntity,
        retry: Boolean = true,
        retryable: (Exception) -> Boolean = ::alternateMediaFailure,
        block: suspend (HttpUrl) -> T,
    ): T {
        val primary = source.finRoot
        if (!source.hasAlternateMediaRoute) return block(primary)
        val alternate = finBase(source.alternateServerUrl)
        require(primary != alternate)
        val key = WebDavGateway.sourceConfigKey(source)
        val (version, preferAlternate) = synchronized(routes) {
            generation to (routes[key]?.let { System.nanoTime() - it < TimeUnit.MINUTES.toNanos(5) } == true)
        }
        suspend fun run(root: HttpUrl): T = block(root).also {
            synchronized(routes) {
                if (generation == version) {
                    if (root == primary) {
                        routes.remove(key)
                    } else if (key !in routes || !preferAlternate) {
                        routes[key] = System.nanoTime()
                        if (routes.size > 32) routes.remove(routes.keys.first())
                    }
                }
            }
        }
        return try {
            run(if (preferAlternate) alternate else primary)
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            if (!retryable(error)) throw error
            if (preferAlternate) synchronized(routes) { if (generation == version) routes.remove(key) }
            if (!retry) throw error
            if (preferAlternate) {
                run(primary)
            } else {
                if (source.isFin) {
                    verificationLocks[key.hashCode() and 15].withLock {
                        val verified = synchronized(routes) { generation == version && routes[key]?.let { System.nanoTime() - it < TimeUnit.MINUTES.toNanos(5) } == true }
                        if (!verified) require(source.mediaServerId.isNotBlank() && finServerId(alternate) == source.mediaServerId) { "Alternate address belongs to a different media server" }
                    }
                }
                run(alternate)
            }
        }
    }
}
