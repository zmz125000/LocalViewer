package com.hippo.ehviewer.webdav

import com.ehviewer.core.database.model.WebDavSourceEntity
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlternateMediaRouteTest {
    @Test
    fun retriesTheConfiguredAlternateThenReusesItUntilItFails() = runBlocking {
        val source = WebDavSourceEntity(
            displayName = "Navidrome",
            baseUrl = "https://primary.example/music/#navidrome",
            alternateServerUrl = "https://alternate.example/audio/",
            addedAt = 0L,
        )
        val visited = mutableListOf<String>()
        var failing = "primary.example"
        suspend fun read() = AlternateMediaRoute.execute(source, approval = { true }) {
            visited += it.host
            if (it.host == failing) throw SocketTimeoutException()
            it.host
        }
        try {
            assertEquals("alternate.example", read())
            assertEquals("alternate.example", read())
            failing = "alternate.example"
            assertEquals("primary.example", read())
            assertEquals(listOf("primary.example", "alternate.example", "alternate.example", "alternate.example", "primary.example"), visited)
        } finally {
            AlternateMediaRoute.invalidate(source)
        }
    }

    @Test
    fun aDifferentJellyfinServerNeverReceivesTheAuthenticatedRequest() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/jellyfin/System/Info/Public") { exchange ->
            val bytes = """{"Id":"expected-server"}""".encodeToByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.createContext("/alternate/System/Info/Public") { exchange ->
            val bytes = """{"Id":"another-server"}""".encodeToByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        val source = WebDavSourceEntity(
            displayName = "Jellyfin",
            baseUrl = "http://127.0.0.1:${server.address.port}/jellyfin/#jellyfin",
            alternateServerUrl = "http://127.0.0.1:${server.address.port}/alternate/",
            mediaServerId = "expected-server",
            addedAt = 0L,
        )
        val visited = mutableListOf<String>()
        try {
            val failure = runCatching {
                AlternateMediaRoute.execute<Unit>(source, approval = { true }, automatic = { true }) {
                    visited += it.host
                    throw SocketTimeoutException()
                }
            }.exceptionOrNull()
            assertTrue(failure is IllegalArgumentException)
            assertEquals(listOf("127.0.0.1"), visited)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun rebasesTheEncodedPathAndQueryUnderTheAlternatePrefix() {
        val primary = "https://primary.example/media/".toHttpUrl()
        val alternate = "https://alternate.example/proxy/".toHttpUrl()
        val media = primary.resolve("rest/stream.view?id=a%2Fb")!!
        assertEquals("https://alternate.example/proxy/rest/stream.view?id=a%2Fb", media.atMediaRoot(primary, alternate).toString())
        assertTrue(runCatching { "https://primary.example/other".toHttpUrl().atMediaRoot(primary, alternate) }.isFailure)
    }
}
