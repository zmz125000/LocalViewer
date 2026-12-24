package com.hippo.ehviewer.webdav

import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import java.net.InetSocketAddress
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Test

class OpdsHttpTest {
    @Test
    fun credentialsStayOnOriginalOriginAcrossRedirects() = runBlocking {
        val source = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val external = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val sourceUrl = "http://127.0.0.1:${source.address.port}"
        val externalUrl = "http://127.0.0.1:${external.address.port}"
        fun HttpServer.echoRequest(path: String) {
            createContext(path) { exchange ->
                val auth = exchange.requestHeaders.getFirst(HttpHeaders.Authorization) ?: "anonymous"
                val body = "$auth ${exchange.requestURI}".encodeToByteArray()
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
        }
        fun HttpServer.redirect(path: String, location: String) {
            createContext(path) { exchange ->
                exchange.responseHeaders.set(HttpHeaders.Location, location)
                exchange.sendResponseHeaders(302, -1)
                exchange.close()
            }
        }
        source.echoRequest("/book")
        source.redirect("/same-origin", "/book")
        source.redirect("/external", "$externalUrl/book")
        source.redirect("/round-trip", "$externalUrl/return")
        external.echoRequest("/book")
        external.redirect("/return", "$sourceUrl/book")
        source.start()
        external.start()
        try {
            suspend fun checkRequests(client: HttpClient) = client.use {
                suspend fun fetch(url: String) = client.get(url) {
                    attributes.put(opdsCredentialOrigin, sourceUrl.toHttpUrl())
                    header(HttpHeaders.Authorization, "Basic test")
                }.bodyAsText()

                assertEquals("Basic test /book", fetch("$sourceUrl/same-origin"))
                assertEquals("anonymous /book", fetch("$externalUrl/book"))
                assertEquals("anonymous /book", fetch("$sourceUrl/external?private=value"))
                assertEquals("anonymous /book", fetch("$sourceUrl/round-trip"))
            }
            checkRequests(
                HttpClient(CIO) {
                    followRedirects = false
                    install(opdsRedirects)
                },
            )
            checkRequests(
                HttpClient(OkHttp) {
                    followRedirects = false
                    engine { config { followRedirects(false) } }
                    install(opdsRedirects)
                },
            )
        } finally {
            external.stop(0)
            source.stop(0)
        }
    }
}
