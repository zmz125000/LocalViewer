package com.hippo.ehviewer.webdav

import kotlinx.coroutines.runBlocking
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
            discovery = { id, _ -> PlexServer(id, "Secure", "key", addresses) to "client" },
        )
        val old = resolve(1)
        val current = resolve(2)
        PlexRoutes.invalidate(old)
        assertSame(current, resolve(2))
        PlexRoutes.invalidate(current)
        assertEquals("wan.example", resolve(2).url.host)
        assertEquals(0, probes.count { it == "bad.example" })
        assertEquals(2, probes.count { it == "lan.example" })
        PlexRoutes.invalidate(resolve(2), unauthorized = true)
    }

    @Test
    fun reusesVerifiedRouteAndRechecksCandidatesBeforeRediscovery() = runBlocking {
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
            discovery = { id, _ ->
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
        assertEquals(1, discoveries)
        PlexRoutes.invalidate(backup, unauthorized = true)
        val refreshed = resolve(2)
        assertEquals("token2", refreshed.token)
        PlexRoutes.invalidate(refreshed, unauthorized = true)
    }
}
