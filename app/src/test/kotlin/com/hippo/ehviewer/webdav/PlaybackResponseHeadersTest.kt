package com.hippo.ehviewer.webdav

import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsText
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackResponseHeadersTest {
    @Test
    fun slowHeadersTimeOutButSlowBodyCanStillBeRead() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val sendBody = CountDownLatch(1)
        val sendHeaders = CountDownLatch(1)
        server.createContext("/body") { exchange ->
            val body = if (exchange.requestHeaders.containsKey(PLAYBACK_DEADLINE_HEADER)) 'x' else 'a'
            exchange.sendResponseHeaders(200, 2)
            try {
                exchange.responseBody.write(body.code)
                exchange.responseBody.flush()
                if (sendBody.await(5, TimeUnit.SECONDS)) exchange.responseBody.write('b'.code)
            } finally {
                exchange.close()
            }
        }
        server.createContext("/headers") { exchange ->
            sendHeaders.await(5, TimeUnit.SECONDS)
            exchange.close()
        }
        server.start()
        val deadline = 750L
        val origin = "http://127.0.0.1:${server.address.port}"
        try {
            HttpClient(OkHttp) {
                engine { config { addInterceptor(PlaybackHeaderTimeout(deadline)) } }
            }.use { client ->
                client.prepareGet("$origin/body") { header(PLAYBACK_DEADLINE_HEADER, "1") }.execute { response ->
                    delay(deadline + 100)
                    sendBody.countDown()
                    assertEquals("ab", response.bodyAsText())
                }
                val error = runCatching {
                    client.prepareGet("$origin/headers") { header(PLAYBACK_DEADLINE_HEADER, "1") }.execute { }
                }.exceptionOrNull()
                assertTrue("Expected header timeout, got $error", error is SocketTimeoutException)
            }
        } finally {
            sendBody.countDown()
            sendHeaders.countDown()
            server.stop(0)
        }
    }
}
