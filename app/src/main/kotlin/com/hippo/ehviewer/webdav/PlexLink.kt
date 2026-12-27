package com.hippo.ehviewer.webdav

import android.content.Context
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.BuildConfig
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

internal val plexClientHeaders = mapOf(
    "X-Plex-Product" to "LocalViewer",
    "X-Plex-Platform" to "Android",
    "X-Plex-Version" to BuildConfig.VERSION_NAME,
)

internal class PlexUser(val id: Long, val name: String, val locked: Boolean)
internal class PlexAddress(val url: HttpUrl, val local: Boolean)
internal class PlexServer(val id: String, val name: String, val token: String, val addresses: List<PlexAddress>, val discovered: Boolean = false)
internal class PlexProfile(val userId: Long, val name: String, val token: String, val servers: List<PlexServer>)

private val clientIdLock = Any()

@Volatile
private var cachedClientId: String? = null

internal suspend fun plexLink(context: Context): PlexLink {
    val id = cachedClientId ?: withIOContext {
        synchronized(clientIdLock) {
            cachedClientId ?: run {
                val prefs = context.getSharedPreferences("plex_link", Context.MODE_PRIVATE)
                val saved = prefs.getString("client", null) ?: UUID.randomUUID().toString().also {
                    prefs.edit().putString("client", it).apply()
                }
                cachedClientId = saved
                saved
            }
        }
    }
    return PlexLink(id)
}

internal class PlexCode(val id: Long, val code: String, val seconds: Int)

internal class PlexLink(val clientId: String) {
    private suspend fun request(path: String, token: String? = null, form: FormBody? = null, xml: Boolean = false): String {
        val request = Request.Builder().url("https://plex.tv/$path")
            .apply { plexClientHeaders.forEach { (name, value) -> header(name, value) } }
            .header("X-Plex-Client-Identifier", clientId)
            .header("Accept", if (xml) "application/xml" else "application/json")
        if (token != null) request.header("X-Plex-Token", token)
        if (form != null) request.post(form)
        return serverRequest(request.build())
    }

    suspend fun start(inBrowser: Boolean = false): PlexCode {
        val form = FormBody.Builder().add("strong", inBrowser.toString()).build()
        val result = Json.parseToJsonElement(request("api/v2/pins", form = form)).jsonObject
        return PlexCode(result.getValue("id").jsonPrimitive.content.toLong(), result.getValue("code").jsonPrimitive.content, result["expiresIn"]?.jsonPrimitive?.content?.toIntOrNull() ?: 300)
    }

    fun signInUrl(code: PlexCode): HttpUrl {
        val auth = "https://app.plex.tv/auth".toHttpUrl()
        val parameters = auth.newBuilder()
            .addQueryParameter("clientID", clientId)
            .addQueryParameter("code", code.code)
            .addQueryParameter("context[device][product]", plexClientHeaders.getValue("X-Plex-Product"))
            .build()
        return auth.newBuilder().encodedFragment("?${parameters.encodedQuery}").build()
    }

    suspend fun poll(id: Long) = Json.parseToJsonElement(request("api/v2/pins/$id")).jsonObject["authToken"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }

    suspend fun users(token: String) = parseHomeUsers(request("api/home/users", token, xml = true))

    suspend fun profile(token: String, user: PlexUser, pin: String): PlexProfile {
        val form = FormBody.Builder()
        if (user.locked) form.add("pin", pin)
        val switched = catalogXml(request("api/home/users/${user.id}/switch", token, form.build(), xml = true))
        val access = switched.getAttribute("authenticationToken")
        require(access.isNotBlank())
        return PlexProfile(user.id, user.name, access, servers(access))
    }

    suspend fun servers(token: String, noticeServerId: String? = null, offlineServer: PlexServer? = null) = coroutineScope {
        val discovery = async {
            discoverPlex().also { hints ->
                noticeServerId?.let { id -> PlexConnectionNotices.gdm(id, hints.firstOrNull { it.id == id }) }
            }
        }
        val servers = try {
            parseServers(request("api/v2/resources?includeHttps=1&includeRelay=0", token)).also { received ->
                noticeServerId?.let { id ->
                    PlexConnectionNotices.serverUrls(id, received.firstOrNull { it.id == id }?.addresses?.size ?: 0)
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (offlineServer == null || error !is IOException || error is MediaServerHttpError && error.status < 500) {
                noticeServerId?.let { PlexConnectionNotices.serverUrlsFailed(it, error) }
                throw error
            }
            listOf(offlineServer)
        }
        val hints = discovery.await().associateBy { it.id }
        servers.map { server ->
            val hint = hints[server.id] ?: return@map server
            val local = server.localUrl(hint)?.let { listOf(PlexAddress(it, true)) }.orEmpty()
            PlexServer(server.id, server.name, server.token, (local + server.addresses).distinctBy { it.url }, discovered = true)
        }.sortedByDescending { it.discovered }
    }
}

internal fun parseHomeUsers(xml: String) = catalogXml(xml).children("User").map {
    PlexUser(it.getAttribute("id").toLong(), it.getAttribute("title").ifBlank { it.getAttribute("username") }, it.getAttribute("protected") in listOf("1", "true"))
}.toList()

internal fun parseServers(json: String) = Json.parseToJsonElement(json).jsonArray.mapNotNull { item ->
    val server = item.jsonObject
    if ("server" !in server["provides"]?.jsonPrimitive?.content.orEmpty().split(',')) return@mapNotNull null
    val id = server["clientIdentifier"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
    val token = server["accessToken"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
    val addresses = server["connections"]?.jsonArray.orEmpty().mapNotNull address@{ connection ->
        val fields = connection.jsonObject
        if (fields["relay"]?.jsonPrimitive?.content == "true") return@address null
        val url = fields["uri"]?.jsonPrimitive?.contentOrNull?.toHttpUrlOrNull() ?: return@address null
        if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null) return@address null
        if (!url.isHttps) return@address null
        PlexAddress(url, fields["local"]?.jsonPrimitive?.content == "true")
    }.distinctBy { it.url }
    if (addresses.isEmpty()) return@mapNotNull null
    PlexServer(id, server.getValue("name").jsonPrimitive.content, token, addresses)
}
