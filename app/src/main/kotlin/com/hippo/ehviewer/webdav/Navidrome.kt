package com.hippo.ehviewer.webdav

import com.ehviewer.core.database.model.WebDavSourceEntity
import com.hippo.ehviewer.library.CatalogCaption
import com.hippo.ehviewer.library.CatalogMusic
import com.hippo.ehviewer.library.ServerItemRelations
import com.hippo.ehviewer.library.ServerLocation
import com.hippo.ehviewer.library.mediaFilePath
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl
import okhttp3.Request

private val random = SecureRandom()

// Subsonic 1.13 token authentication. Keep credentials out of cached catalog URLs.
internal fun navidromeAuth(user: String, password: String): Map<String, String> {
    require(user.isNotBlank() && password.isNotEmpty())
    val salt = ByteArray(16).also(random::nextBytes).toHexString()
    val token = MessageDigest.getInstance("MD5").digest((password + salt).toByteArray()).toHexString()
    return mapOf("u" to user, "s" to salt, "t" to token, "c" to "LocalViewer", "v" to "1.16.1", "f" to "json")
}

internal fun requireNavidromeEndpoint(root: HttpUrl, url: HttpUrl) {
    require(url.resolve("/") == root.resolve("/") && url.encodedPath.substringBeforeLast('/') == root.encodedPath + "rest")
}

private fun JsonObject.field(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
private fun JsonObject.rows(key: String) = (get(key) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

private suspend fun request(root: HttpUrl, url: HttpUrl, user: String, password: String): JsonObject {
    requireNavidromeEndpoint(root, url)
    val builder = url.newBuilder()
    navidromeAuth(user, password).forEach { (key, value) -> builder.addQueryParameter(key, value) }
    val body = serverRequest(Request.Builder().url(builder.build()).build())
    val response = Json.parseToJsonElement(body).jsonObject["subsonic-response"]?.jsonObject
    if (response == null || response.field("status") != "ok") throw IOException("Navidrome request failed")
    return response
}

internal suspend fun pingNavidrome(root: HttpUrl, user: String, password: String) {
    request(root, root.resolve("rest/ping.view")!!, user, password)
}

internal suspend fun fetchNavidrome(source: WebDavSourceEntity, password: String, url: HttpUrl): Map<String, CatalogItem> {
    val response = request(source.finRoot, url, source.username, password)
    return parseNavidrome(url, response)
}

internal fun parseNavidrome(url: HttpUrl, response: JsonObject): Map<String, CatalogItem> = buildMap {
    fun endpoint(method: String, id: String) = url.resolve("$method.view")!!.newBuilder().addQueryParameter("id", id)
    val method = url.pathSegments.last()
    val rows = when (method) {
        "getArtists.view" -> response.getValue("artists").jsonObject.rows("index").flatMap { it.rows("artist") }
        "getArtist.view" -> response.getValue("artist").jsonObject.rows("album")
        "getAlbum.view" -> response.getValue("album").jsonObject.rows("song")
        else -> error("Unknown Navidrome listing")
    }
    val album = response["album"] as? JsonObject
    val artist = response["artist"] as? JsonObject
    val parentId = url.queryParameter("id").orEmpty()
    for (row in rows) {
        val id = row.field("id")
        if (id.isBlank()) continue
        val title = row.field("title").ifBlank { row.field("name") }.replace(Regex("""[\\/\p{Cc}]"""), " ").trim().trim('.').take(180).ifBlank { "Untitled" }
        val art = row.field("coverArt").ifBlank { response["album"]?.jsonObject?.field("coverArt").orEmpty() }
            .takeIf { it.isNotBlank() }?.let { endpoint("getCoverArt", it).addQueryParameter("size", "600").build() }
        fun unique(label: String, suffix: String = ""): String {
            var name = label + suffix
            var n = 2
            while (containsKey(name)) name = "$label (${n++})$suffix"
            return name
        }
        if (method != "getAlbum.view") {
            val name = unique(title)
            val child = if (method == "getArtists.view") "getArtist" else "getAlbum"
            val relations = if (child == "getAlbum") {
                ServerItemRelations(
                    artistIds = listOfNotNull(row.field("artistId").ifBlank { parentId }.takeIf(String::isNotBlank)),
                    artistName = row.field("artist").ifBlank { artist?.field("name").orEmpty() },
                )
            } else {
                null
            }
            put(name, CatalogItem(name, endpoint(child, id).build(), true, poster = art, musicFolder = true, musicAlbum = child == "getAlbum", location = ServerLocation.create("n", id), relations = relations))
            continue
        }
        val tags = CatalogMusic(
            artist = row.field("artist"),
            album = row.field("album"),
            albumArtist = response.getValue("album").jsonObject.field("artist"),
            number = row.field("track").toIntOrNull(),
            disc = row.field("discNumber").toIntOrNull(),
            year = row.field("year"),
            durationMs = ((row.field("duration").toDoubleOrNull() ?: 0.0) * 1000).toLong(),
            path = row.field("path").mediaFilePath(),
        )
        val ext = musicExtension(row.field("suffix"), tags.path, "") ?: continue
        val name = unique(tags.trackLabel(title), ".$ext")
        val stream = endpoint("stream", id).addQueryParameter("format", "raw").build()
        val albumId = row.field("albumId").ifBlank { parentId }
        val relations = ServerItemRelations(
            albumId = albumId,
            albumName = tags.album.ifBlank { album?.field("name").orEmpty() },
            artistIds = listOf(row.field("artistId"), album?.field("artistId").orEmpty()).filter(String::isNotBlank).distinct(),
            artistName = tags.artist.ifBlank { tags.albumArtist },
        )
        put(
            name,
            CatalogItem(
                name,
                stream,
                false,
                size = row.field("size").toLongOrNull() ?: 0L,
                poster = art,
                location = ServerLocation.create("n", id, album = albumId),
                caption = CatalogCaption(title, tags.artist, poster = art != null, music = tags, relations = relations),
            ),
        )
    }
}
