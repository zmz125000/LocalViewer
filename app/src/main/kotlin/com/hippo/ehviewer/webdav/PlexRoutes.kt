package com.hippo.ehviewer.webdav

import android.os.SystemClock
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import splitties.init.appCtx

internal object PlexRoutes {
    internal class Route(val url: HttpUrl, val token: String, val clientId: String, val serverId: String)
    private class CachedRoute(val route: Route, val expiresAt: Long, val network: Long)
    private val routes = LinkedHashMap<Pair<String, String>, CachedRoute>(16, 0.75f, true)
    private val locks = Array(16) { Mutex() }

    suspend fun resolve(
        serverId: String,
        profileToken: String,
        network: Long,
        reachable: suspend (Route) -> Boolean,
    ): Route {
        val key = serverId to profileToken
        fun cached(): Route? = synchronized(routes) {
            routes[key]?.takeIf { it.network == network && it.expiresAt > SystemClock.elapsedRealtime() }?.route
        }
        cached()?.let { return it }
        return locks[key.hashCode() and 15].withLock {
            cached()?.let { return@withLock it }
            val link = plexLink(appCtx)
            val server = link.servers(profileToken).firstOrNull { it.id == serverId }
                ?: throw IOException("Plex server is unavailable for this profile")
            val route = server.addresses
                .groupBy { address -> (if (address.local) 0 else 2) + if (address.url.isHttps) 0 else 1 }
                .toSortedMap()
                .values
                .firstNotNullOfOrNull { addresses ->
                    firstReachable(addresses.map { Route(it.url, server.token, link.clientId, serverId) }, reachable)
                }
                ?: throw IOException("No reachable Plex server address")
            synchronized(routes) {
                routes[key] = CachedRoute(route, SystemClock.elapsedRealtime() + 10 * 60_000, network)
                if (routes.size > 32) routes.remove(routes.keys.first())
            }
            route
        }
    }

    fun invalidate(route: Route) {
        synchronized(routes) { routes.values.removeAll { it.route === route } }
    }

    private suspend fun firstReachable(routes: List<Route>, reachable: suspend (Route) -> Boolean): Route? = coroutineScope {
        val results = Channel<Route?>(routes.size)
        val probes = routes.map { route ->
            launch {
                val success = try {
                    reachable(route)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: IOException) {
                    false
                }
                results.send(route.takeIf { success })
            }
        }
        try {
            repeat(routes.size) { results.receive()?.let { return@coroutineScope it } }
            null
        } finally {
            probes.forEach { it.cancel() }
        }
    }
}
