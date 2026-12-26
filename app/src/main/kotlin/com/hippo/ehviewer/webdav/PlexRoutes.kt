package com.hippo.ehviewer.webdav

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import splitties.init.appCtx

internal object PlexRoutes {
    internal class Route(val url: HttpUrl, val token: String, val clientId: String, val serverId: String)
    private class CachedRoute(val route: Route?, val network: Long, val candidates: List<Candidate>)
    private class Candidate(val route: Route, val priority: Int)
    private val routes = LinkedHashMap<Pair<String, String>, CachedRoute>(16, 0.75f, true)
    private val locks = Array(16) { Mutex() }

    private suspend fun discover(serverId: String, profileToken: String): Pair<PlexServer, String> {
        val link = plexLink(appCtx)
        val server = link.servers(profileToken).firstOrNull { it.id == serverId }
            ?: throw IOException("Plex server is unavailable for this profile")
        return server to link.clientId
    }

    suspend fun resolve(
        serverId: String,
        profileToken: String,
        network: Long,
        reachable: suspend (Route) -> Boolean,
        discovery: suspend (String, String) -> Pair<PlexServer, String> = ::discover,
    ): Route {
        val key = serverId to profileToken
        fun cached(): Route? = synchronized(routes) {
            routes[key]?.takeIf { it.network == network }?.route
        }
        cached()?.let { return it }
        return locks[key.hashCode() and 15].withLock {
            cached()?.let { return@withLock it }
            // After a network change, verify identity again before sending credentials.
            // Transport failures leave the other HTTPS addresses available for failover.
            val previous = synchronized(routes) { routes[key] }
            if (previous != null) {
                val route = withTimeoutOrNull(1500L) { raceAddresses(previous.candidates, reachable) }
                if (route != null) {
                    synchronized(routes) {
                        if (routes[key] === previous) {
                            routes[key] = CachedRoute(route, network, previous.candidates)
                            return@withLock route
                        }
                    }
                }
            }
            val (server, clientId) = discovery(serverId, profileToken)
            val candidates = server.addresses.map { address ->
                Candidate(
                    Route(address.url, server.token, clientId, serverId),
                    priority = if (address.local) 0 else 1,
                )
            }
            val route = raceAddresses(candidates, reachable)
                ?: throw IOException("No reachable Plex server address")
            synchronized(routes) {
                routes[key] = CachedRoute(route, network, candidates)
                if (routes.size > 32) routes.remove(routes.keys.first())
            }
            route
        }
    }

    fun invalidate(route: Route, unauthorized: Boolean = false) {
        synchronized(routes) {
            val entry = routes.entries.firstOrNull { it.value.route === route } ?: return
            val cached = entry.value
            val remaining = cached.candidates.filterNot { it.route === route }
            if (unauthorized || remaining.isEmpty()) {
                routes.remove(entry.key)
            } else {
                entry.setValue(CachedRoute(null, cached.network, remaining))
            }
        }
    }

    private suspend fun raceAddresses(candidates: List<Candidate>, reachable: suspend (Route) -> Boolean): Route? = coroutineScope {
        val results = Channel<Pair<Candidate, Boolean>>(candidates.size)
        val pending = candidates.groupingBy { it.priority }.eachCount().toMutableMap()
        val probes = candidates.map { candidate ->
            launch {
                val success = try {
                    reachable(candidate.route)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: IOException) {
                    false
                }
                results.send(candidate to success)
            }
        }
        suspend fun nextResult(): Candidate? {
            val (candidate, success) = results.receive()
            val count = pending.getValue(candidate.priority)
            if (count == 1) pending.remove(candidate.priority) else pending[candidate.priority] = count - 1
            return candidate.takeIf { success }
        }
        try {
            var first: Candidate? = null
            while (pending.isNotEmpty() && first == null) first = nextResult()
            var best = first ?: return@coroutineScope null
            // Let a working LAN address win a close race without waiting out a dead route.
            withTimeoutOrNull(200L) {
                while (pending.keys.any { it < best.priority }) {
                    val candidate = nextResult()
                    if (candidate != null && candidate.priority < best.priority) best = candidate
                }
            }
            best.route
        } finally {
            probes.forEach { it.cancel() }
        }
    }
}
