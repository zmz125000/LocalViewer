package com.hippo.ehviewer.webdav

import com.ehviewer.core.database.model.WebDavSourceEntity
import com.sun.net.httpserver.HttpServer
import io.ktor.http.URLBuilder
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
        suspend fun read() = AlternateMediaRoute.execute(source, approval = { true }, probe = { _, url -> if (url.host == failing) throw SocketTimeoutException() }) {
            visited += it.host
            if (it.host == failing) throw SocketTimeoutException()
            it.host
        }
        try {
            assertEquals("alternate.example", read())
            assertEquals("alternate.example", read())
            failing = "alternate.example"
            assertEquals("primary.example", read())
            assertEquals(listOf("alternate.example", "alternate.example", "alternate.example", "primary.example"), visited)
        } finally {
            AlternateMediaRoute.invalidate(source)
        }
    }

    @Test
    fun aWorkingAlternateDoesNotWaitForThePrimaryProbe() = runBlocking {
        val source = WebDavSourceEntity(
            displayName = "Navidrome",
            baseUrl = "https://slow.example/#navidrome",
            alternateServerUrl = "https://fast.example/",
            addedAt = 0L,
        )
        try {
            val selected = withTimeout(5000) {
                AlternateMediaRoute.execute(source, approval = { true }, probe = { _, root ->
                    if (root.host == "slow.example") awaitCancellation()
                }) { it.host }
            }
            assertEquals("fast.example", selected)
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
    fun replacingMediaUrlPreservesOneCopyOfEachQueryParameter() {
        val primary = "https://primary.example/media/".toHttpUrl()
        val alternate = "https://alternate.example/proxy/".toHttpUrl()
        val request = primary.resolve("Videos/123/stream?Static=true&MediaSourceId=a%2Fb")!!
        val builder = URLBuilder(request.toString())

        val target = request.atMediaRoot(primary, alternate)
        builder.replaceMediaUrl(target)
        assertEquals(target.toString(), builder.buildString())

        builder.replaceMediaUrl(request)
        assertEquals(request.toString(), builder.buildString())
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
