package com.hippo.ehviewer.util

import android.os.Looper
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal fun alternateHost(value: String): String? {
    val input = value.trim().removeSurrounding("[", "]")
    if (input.isEmpty()) return null
    return runCatching { HttpUrl.Builder().scheme("https").host(input).build().host }.getOrNull()
}

internal object AlternateAddress {
    private data class Endpoint(val host: String, val port: Int)
    private data class Selection(val endpoint: Endpoint, val expiresAt: Long)
    private val selections = LinkedHashMap<Pair<Endpoint, Endpoint>, Selection>(16, 0.75f, true)
    private var generation = 0L

    fun invalidate() = synchronized(selections) {
        generation++
        selections.clear()
    }

    fun smbHost(host: String, port: Int, alternate: String): String {
        val fallback = alternateHost(alternate) ?: return host
        return select(Endpoint(host, port), Endpoint(fallback, port)).host
    }

    fun webDavUrl(base: HttpUrl, alternate: String): HttpUrl {
        val input = alternate.trim()
        val hostOnly = alternateHost(input)
        val fallback = if (hostOnly != null) {
            Endpoint(hostOnly, base.port)
        } else {
            val parsed = "https://$input".toHttpUrlOrNull()
                ?.takeIf { it.username.isEmpty() && it.password.isEmpty() && it.encodedPath == "/" && it.query == null && it.fragment == null }
                ?: return base
            Endpoint(parsed.host, parsed.port)
        }
        val selected = select(Endpoint(base.host, base.port), fallback)
        return base.newBuilder().host(selected.host).port(selected.port).build()
    }

    private fun select(primary: Endpoint, alternate: Endpoint): Endpoint {
        if (primary == alternate) return primary
        val key = primary to alternate
        val version = synchronized(selections) {
            selections[key]?.takeIf { System.nanoTime() < it.expiresAt }?.let { return it.endpoint }
            generation
        }
        if (Looper.myLooper() == Looper.getMainLooper()) return primary

        val selected = when {
            reachable(key.first) -> key.first
            reachable(key.second) -> key.second
            else -> return primary
        }
        synchronized(selections) {
            if (generation != version) return primary
            selections[key] = Selection(selected, System.nanoTime() + TimeUnit.MINUTES.toNanos(1))
            if (selections.size > 64) selections.remove(selections.keys.first())
        }
        return selected
    }

    private fun reachable(endpoint: Endpoint): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(endpoint.host, endpoint.port), 1_000) }
        true
    } catch (_: IOException) {
        false
    }
}
