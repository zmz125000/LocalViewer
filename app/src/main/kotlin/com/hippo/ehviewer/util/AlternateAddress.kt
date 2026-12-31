package com.hippo.ehviewer.util

import android.os.Looper
import com.hippo.ehviewer.easytier.EasyTierHooks
import com.hippo.ehviewer.webdav.finBase
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.channels.SocketChannel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal fun alternateHost(value: String): String? {
    val input = value.trim().removeSurrounding("[", "]")
    if (input.isEmpty()) return null
    return runCatching { HttpUrl.Builder().scheme("https").host(input).build().host }.getOrNull()
}

internal fun alternateWebDavBase(base: HttpUrl, alternate: String): HttpUrl? {
    val input = alternate.trim()
    if (input.isEmpty()) return null
    if ("://" in input) return runCatching { finBase(input) }.getOrNull()
    // Existing host-only entries inherit the primary scheme, port and DAV path.
    val host = alternateHost(input)
    if (host != null) return base.newBuilder().host(host).build()
    val parsed = "https://$input".toHttpUrlOrNull()
        ?.takeIf { it.username.isEmpty() && it.password.isEmpty() && it.encodedPath == "/" && it.query == null && it.fragment == null }
        ?: return null
    return base.newBuilder().host(parsed.host).port(parsed.port).build()
}

internal object AlternateAddress {
    private data class Endpoint(val host: String, val port: Int)
    private data class Selection(val endpoint: Endpoint, val lifetime: RouteLifetime)
    private val selections = LinkedHashMap<Pair<Endpoint, Endpoint>, Selection>(16, 0.75f, true)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var generation = 0L

    fun invalidate() = synchronized(selections) {
        generation++
        selections.clear()
    }

    fun failed(host: String) = synchronized(selections) {
        if (selections.values.removeAll { it.endpoint.host.equals(host, ignoreCase = true) }) generation++
    }

    fun smbHost(host: String, port: Int, alternate: String): String {
        val fallback = alternateHost(alternate) ?: return host
        return select(Endpoint(host, port), Endpoint(fallback, port)).host
    }

    fun webDavUrl(base: HttpUrl, alternate: String): HttpUrl {
        val fallback = alternateWebDavBase(base, alternate) ?: return base
        val primary = Endpoint(base.host, base.port)
        val selected = select(primary, Endpoint(fallback.host, fallback.port))
        return if (selected == primary) base else fallback
    }

    private fun select(primary: Endpoint, alternate: Endpoint): Endpoint {
        if (primary == alternate) return primary
        val key = primary to alternate
        val onMain = Looper.myLooper() == Looper.getMainLooper()
        suspend fun choose(version: Long, previous: Selection? = null): Endpoint {
            val selected = try {
                firstVerifiedRoute(listOf(primary, alternate)) { endpoint ->
                    runInterruptible(Dispatchers.IO) {
                        val target = InetSocketAddress(endpoint.host, endpoint.port)
                        if (EasyTierHooks.proxyEndpointFor(target.address) != null) {
                            EasyTierHooks.createSocket().use { it.connect(target, 1_000) }
                        } else {
                            SocketChannel.open().use { it.socket().connect(target, 1_000) }
                        }
                    }
                }
            } catch (_: IOException) {
                return primary
            }
            synchronized(selections) {
                if (generation != version) return primary
                if (previous != null && selections[key] !== previous) return selected
                selections[key] = Selection(selected, RouteLifetime())
                if (selections.size > 64) selections.remove(selections.keys.first())
            }
            return selected
        }

        val version = synchronized(selections) {
            val now = System.nanoTime()
            val current = selections[key]?.takeUnless { it.lifetime.expired(now) }
            if (current != null) {
                if (!onMain && current.lifetime.startRefresh(now)) {
                    val refreshVersion = generation
                    scope.launch { choose(refreshVersion, current) }
                }
                return current.endpoint
            }
            generation
        }
        if (onMain) return primary
        return runBlocking { choose(version) }
    }
}
