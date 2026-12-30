package com.hippo.ehviewer.webdav

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class PlexRoutesTest {
    @Test
    fun skipsCleartextAndIgnoresStaleFailures() = runBlocking {
        val addresses = listOf(
            PlexAddress("http://bad.example".toHttpUrl(), true),
            PlexAddress("https://lan.example".toHttpUrl(), true),
            PlexAddress("https://wan.example".toHttpUrl(), false),
        )
        val probes = mutableListOf<String>()
        suspend fun resolve(network: Long) = PlexRoutes.resolve(
            "secure",
            "token",
            network,
            reachable = { probes.add(it.url.host) },
            discovery = { id, _, _ -> PlexServer(id, "Secure", "key", addresses) to "client" },
        )
        val old = resolve(1)
        val current = resolve(2)
        assertEquals(true, current.local)
        PlexRoutes.invalidate(old)
        assertSame(current, resolve(2))
        PlexRoutes.invalidate(current)
        assertEquals("wan.example", resolve(2).url.host)
        assertEquals(false, resolve(2).local)
        assertEquals(0, probes.count { it == "bad.example" })
        assertEquals(2, probes.count { it == "lan.example" })
        PlexRoutes.invalidate(resolve(2), unauthorized = true)
    }

    @Test
    fun reusesVerifiedRouteUntilNetworkChangeOrFailure() = runBlocking {
        val local = PlexAddress("https://local.example".toHttpUrl(), true)
        val remote = PlexAddress("https://remote.example".toHttpUrl(), false)
        var discoveries = 0
        var probes = 0
        suspend fun resolve(network: Long) = PlexRoutes.resolve(
            "server",
            "profile",
            network,
            reachable = {
                probes++
                true
            },
            discovery = { id, _, _ ->
                discoveries++
                PlexServer(id, "Test", "token$discoveries", listOf(local, remote)) to "client"
            },
        )

        val first = resolve(1)
        assertEquals(local.url, first.url)
        val initialProbes = probes
        assertSame(first, resolve(1))
        assertEquals(initialProbes, probes)
        val moved = resolve(2)
        assertEquals(local.url, moved.url)
        assertEquals(initialProbes * 2, probes)
        PlexRoutes.invalidate(moved)
        val backup = resolve(2)
        assertEquals(remote.url, backup.url)
        assertEquals(3, discoveries)
        PlexRoutes.invalidate(backup, unauthorized = true)
        val refreshed = resolve(2)
        assertEquals("token4", refreshed.token)
        PlexRoutes.invalidate(refreshed, unauthorized = true)
    }

    @Test
    fun refreshesOnceWhileServingCurrentRouteAndWaitsAtExpiry() = runBlocking {
        var now = 0L
        var discoveries = 0
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        suspend fun resolve() = PlexRoutes.resolve(
            "renewal",
            "profile",
            1,
            reachable = { true },
            discovery = { id, _, _ ->
                discoveries++
                if (discoveries == 2) {
                    started.complete(Unit)
                    release.await()
                }
                val address = PlexAddress("https://host$discoveries.example".toHttpUrl(), true)
                PlexServer(id, "Test", "token", listOf(address)) to "client"
            },
            clock = { now },
        )
        val minute = 60_000_000_000L
        val first = resolve()
        now = 29 * minute
        assertSame(first, resolve())
        assertEquals(1, discoveries)
        now = 30 * minute
        assertSame(first, resolve())
        withTimeout(5000) { started.await() }
        now = (24 * 60 - 1) * minute
        assertSame(first, resolve())
        now = 24 * 60 * minute
        release.complete(Unit)
        assertEquals("host2.example", resolve().url.host)
        assertEquals(2, discoveries)
    }
}
