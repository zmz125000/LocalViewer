package com.hippo.ehviewer.webdav

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import splitties.init.appCtx

internal object PlexRoutes {
    internal class Route(val url: HttpUrl, val token: String, val clientId: String, val serverId: String, val local: Boolean = false)
    private const val MINUTE = 60_000_000_000L
    private val refreshScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private class Entry {
        val lock = Mutex()
        var route: Route? = null
        var network = 0L
        var refreshAt = 0L
        var expiresAt = 0L
        var failedUrl: HttpUrl? = null
    }
    private val routes = LinkedHashMap<Pair<String, String>, Entry>(16, 0.75f, true)

    private suspend fun discover(serverId: String, profileToken: String, previous: Route?): Pair<PlexServer, String> {
        val link = plexLink(appCtx)
        val offline = previous?.let { PlexServer(serverId, "", it.token, listOf(PlexAddress(it.url, it.local))) }
        val server = link.servers(profileToken, noticeServerId = serverId, offlineServer = offline).firstOrNull { it.id == serverId }
            ?: throw IOException("Plex server is unavailable for this profile")
        return server to link.clientId
    }

    suspend fun resolve(
        serverId: String,
        profileToken: String,
        network: Long,
        reachable: suspend (Route) -> Boolean,
        discovery: suspend (String, String, Route?) -> Pair<PlexServer, String> = ::discover,
        clock: () -> Long = System::nanoTime,
    ): Route {
        val key = serverId to profileToken
        val entry = synchronized(routes) {
            routes.getOrPut(key) { Entry() }.also {
                if (routes.size > 32) routes.remove(routes.keys.first())
            }
        }

        suspend fun renew(previous: Route?, failed: HttpUrl?): Route {
            val (server, clientId) = discovery(serverId, profileToken, previous)
            require(server.id == serverId)
            val addresses = server.addresses.filter { it.url.isHttps }.distinctBy { it.url }
            suspend fun probe(addressesToCheck: List<PlexAddress>): Route? {
                val candidates = addressesToCheck.map {
                    Route(it.url, server.token, clientId, serverId, it.local)
                }
                return raceAddresses(candidates, reachable)
            }
            val verified = probe(addresses.filter { it.url != failed })
                ?: probe(addresses.filter { it.url == failed })
                ?: throw IOException("No reachable Plex server address")
            synchronized(routes) {
                if (entry.route !== previous || entry.failedUrl != failed) throw IOException("Plex route changed during renewal")
                // Retain active Direct Play sessions across an unchanged renewal.
                val route = previous?.takeIf {
                    failed == null && entry.network == network && it.local == verified.local && it.url == verified.url && it.token == verified.token && it.clientId == clientId
                } ?: verified
                val now = clock()
                entry.network = network
                entry.route = route
                entry.failedUrl = null
                entry.refreshAt = now + 30 * MINUTE
                entry.expiresAt = now + 24 * 60 * MINUTE
                return route
            }
        }

        val now = clock()
        synchronized(routes) {
            val current = entry.route
            if (current != null && entry.network == network && now < entry.expiresAt) {
                if (now >= entry.refreshAt && entry.lock.tryLock()) {
                    entry.refreshAt = now + MINUTE
                    refreshScope.launch {
                        try {
                            renew(current, null)
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            // Keep serving the verified URL until expiry.
                        } finally {
                            entry.lock.unlock()
                        }
                    }
                }
                return current
            }
        }
        return entry.lock.withLock {
            val (previous, failed) = synchronized(routes) {
                if (entry.network == network && clock() < entry.expiresAt) entry.route?.let { return@withLock it }
                entry.route to entry.failedUrl
            }
            renew(previous, failed)
        }
    }

    fun cachedLocal(serverId: String, profileToken: String): Boolean? = synchronized(routes) {
        routes[serverId to profileToken]?.route?.local
    }

    fun invalidate(route: Route, unauthorized: Boolean = false) {
        synchronized(routes) {
            val entry = routes.values.firstOrNull { it.route === route } ?: return
            if (unauthorized) entry.route = null
            entry.expiresAt = Long.MIN_VALUE
            entry.failedUrl = if (unauthorized) null else route.url
        }
    }

    private suspend fun raceAddresses(candidates: List<Route>, reachable: suspend (Route) -> Boolean): Route? = coroutineScope {
        val results = Channel<Route?>(candidates.size)
        val probes = candidates.map { candidate ->
            launch {
                val success = try {
                    reachable(candidate)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    false
                }
                results.send(candidate.takeIf { success })
            }
        }
        try {
            repeat(candidates.size) { index ->
                val first = results.receive() ?: return@repeat
                if (first.local || candidates.none { it.local }) return@coroutineScope first
                // Prefer LAN when it finishes close behind the first working WAN URL.
                return@coroutineScope withTimeoutOrNull(200L) {
                    repeat(candidates.size - index - 1) {
                        val next = results.receive()
                        if (next?.local == true) return@withTimeoutOrNull next
                    }
                    null
                } ?: first
            }
            null
        } finally {
            probes.forEach { it.cancel() }
        }
    }
}
