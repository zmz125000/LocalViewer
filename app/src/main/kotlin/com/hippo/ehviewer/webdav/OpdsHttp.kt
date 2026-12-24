package com.hippo.ehviewer.webdav

import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import io.ktor.http.takeFrom
import io.ktor.util.AttributeKey
import java.io.IOException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

internal fun normalizeOpdsScheme(url: String): String = if (url.startsWith("opds://", ignoreCase = true)) "https://" + url.drop("opds://".length) else url

internal fun HttpUrl.resolveOpdsLink(href: String): HttpUrl? {
    val link = href.trim()
    if (link.isEmpty()) return null
    return resolve(normalizeOpdsScheme(link))?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
}

internal val opdsCredentialOrigin = AttributeKey<HttpUrl>("OpdsCredentialOrigin")
private val opdsRedirectStatuses = setOf(301, 302, 303, 307, 308)
private const val MAX_OPDS_REDIRECTS = 10

private fun HttpUrl.sameOrigin(other: HttpUrl): Boolean = scheme == other.scheme && host == other.host && port == other.port

// OPDS uses a client with automatic redirects disabled so each hop can be checked before sending.
internal val opdsRedirects = createClientPlugin("OpdsRedirects") {
    on(Send) { request ->
        val origin = request.attributes.getOrNull(opdsCredentialOrigin) ?: return@on proceed(request)
        var target = request.url.buildString().toHttpUrl()
        repeat(MAX_OPDS_REDIRECTS + 1) {
            if (!target.sameOrigin(origin)) request.headers.remove(HttpHeaders.Authorization)
            val call = proceed(request)
            val location = call.response.headers[HttpHeaders.Location]
            if (location == null || call.response.status.value !in opdsRedirectStatuses) return@on call
            call.response.bodyAsChannel().cancel(null)
            target = target.resolveOpdsLink(location) ?: throw IOException("Invalid OPDS redirect")
            request.url.takeFrom(Url(target.toString()))
        }
        throw IOException("Too many OPDS redirects")
    }
}
