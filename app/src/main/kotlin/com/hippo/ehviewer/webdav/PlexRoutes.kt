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
    private data class Candidate(val route: Route, val priority: Int, val failures: Int = 0, val retryAt: Long = 0) {
        fun failed(now: Long): Candidate {
            val seconds = when (failures) {
                0 -> 15
                1 -> 60
                else -> 300
            }
            return copy(failures = failures + 1, retryAt = now + seconds * 1_000_000_000L)
        }
    }
    private val routes = LinkedHashMap<Pair<String, String>, CachedRoute>(16, 0.75f, true)
    private val locks = Array(16) { Mutex() }

    private suspend fun discover(serverId: String, profileToken: String): Pair<PlexServer, String> {
        val link = plexLink(appCtx)
        val server = link.servers(profileToken, noticeServerId = serverId).firstOrNull { it.id == serverId }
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
            val now = System.nanoTime()
            val history = previous?.takeIf { it.network == network }?.candidates.orEmpty().associateBy { it.route.url }
            fun ready(candidate: Candidate) = candidate.failures == 0 || now - candidate.retryAt >= 0
            if (previous != null) {
                val cachedCandidates = previous.candidates.map {
                    val old = it.route
                    val fresh = Route(old.url, old.token, old.clientId, old.serverId)
                    history[old.url]?.copy(route = fresh) ?: Candidate(fresh, it.priority)
                }
                val route = withTimeoutOrNull(1500L) { raceAddresses(cachedCandidates.filter(::ready), reachable) }
                if (route != null) {
                    synchronized(routes) {
                        if (routes[key] === previous) {
                            routes[key] = CachedRoute(route, network, cachedCandidates)
                            return@withLock route
                        }
                    }
                }
            }
            val (server, clientId) = discovery(serverId, profileToken)
            require(server.id == serverId)
            val candidates = server.addresses.filter { it.url.isHttps }.distinctBy { it.url }.map { address ->
                val route = Route(address.url, server.token, clientId, serverId)
                history[address.url]?.copy(route = route) ?: Candidate(route, if (address.local) 0 else 1)
            }
            val eligible = candidates.filter(::ready).ifEmpty { listOfNotNull(candidates.minByOrNull { it.retryAt }) }
            val route = raceAddresses(eligible, reachable)
                ?: throw IOException("No reachable Plex server address")
            synchronized(routes) {
                routes[key] = CachedRoute(route, network, candidates)
                if (routes.size > 32) routes.remove(routes.keys.first())
            }
            route
        }
    }

    fun succeeded(route: Route) {
        synchronized(routes) {
            val entry = routes.entries.firstOrNull { it.value.route === route } ?: return
            val cached = entry.value
            if (cached.candidates.none { it.route === route && it.failures > 0 }) return
            val candidates = cached.candidates.map { if (it.route === route) Candidate(route, it.priority) else it }
            entry.setValue(CachedRoute(route, cached.network, candidates))
        }
    }

    fun invalidate(route: Route, unauthorized: Boolean = false) {
        synchronized(routes) {
            val entry = routes.entries.firstOrNull { it.value.route === route } ?: return
            val cached = entry.value
            if (unauthorized) {
                routes.remove(entry.key)
            } else {
                val candidates = cached.candidates.map { if (it.route === route) it.failed(System.nanoTime()) else it }
                entry.setValue(CachedRoute(null, cached.network, candidates))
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
