package com.hippo.ehviewer.webdav

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

internal class PlexUser(val id: Long, val name: String, val locked: Boolean)
internal class PlexServer(val name: String, val url: String, val token: String)
internal class PlexCode(val id: Long, val code: String, val seconds: Int)

internal class PlexLink(private val clientId: String) {
    private companion object {
        val http by lazy { OkHttpClient.Builder().followRedirects(false).callTimeout(15, TimeUnit.SECONDS).build() }
    }

    private suspend fun request(path: String, token: String? = null, form: FormBody? = null, xml: Boolean = false) = withContext(Dispatchers.IO) {
        val request = Request.Builder().url("https://plex.tv/$path")
            .header("X-Plex-Product", "LocalViewer")
            .header("X-Plex-Platform", "Android")
            .header("X-Plex-Client-Identifier", clientId)
            .header("Accept", if (xml) "application/xml" else "application/json")
        if (token != null) request.header("X-Plex-Token", token)
        if (form != null) request.post(form)
        http.newCall(request.build()).execute().use {
            check(it.isSuccessful)
            it.body.string()
        }
    }

    suspend fun start(): PlexCode {
        val result = Json.parseToJsonElement(request("api/v2/pins", form = FormBody.Builder().add("strong", "false").build())).jsonObject
        return PlexCode(result.getValue("id").jsonPrimitive.content.toLong(), result.getValue("code").jsonPrimitive.content, result["expiresIn"]?.jsonPrimitive?.content?.toIntOrNull() ?: 300)
    }

    suspend fun poll(id: Long) = Json.parseToJsonElement(request("api/v2/pins/$id")).jsonObject["authToken"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }

    suspend fun users(token: String) = parseHomeUsers(request("api/home/users", token, xml = true))

    suspend fun servers(token: String, user: PlexUser, pin: String): List<PlexServer> {
        val form = FormBody.Builder()
        if (user.locked) form.add("pin", pin)
        val switched = catalogXml(request("api/home/users/${user.id}/switch", token, form.build(), xml = true))
        val access = switched.getAttribute("authenticationToken")
        require(access.isNotBlank())
        return parseServers(request("api/v2/resources?includeHttps=1&includeRelay=0", access))
    }
}

internal fun parseHomeUsers(xml: String) = catalogXml(xml).children("User").map {
    PlexUser(it.getAttribute("id").toLong(), it.getAttribute("title").ifBlank { it.getAttribute("username") }, it.getAttribute("protected") in listOf("1", "true"))
}.toList()

internal fun parseServers(json: String) = Json.parseToJsonElement(json).jsonArray.flatMap { item ->
    val server = item.jsonObject
    if ("server" !in server["provides"]?.jsonPrimitive?.content.orEmpty().split(',')) return@flatMap emptyList()
    val token = server["accessToken"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@flatMap emptyList()
    server.getValue("connections").jsonArray.mapNotNull { connection ->
        val url = connection.jsonObject["uri"]?.jsonPrimitive?.contentOrNull?.toHttpUrlOrNull() ?: return@mapNotNull null
        if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null) return@mapNotNull null
        PlexServer(server.getValue("name").jsonPrimitive.content, url.toString().trimEnd('/'), token)
    }.distinctBy { it.url }.sortedByDescending { it.url.startsWith("https:") }
}
