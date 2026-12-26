package com.hippo.ehviewer.webdav

import com.ehviewer.core.database.model.WebDavSourceEntity
import com.hippo.ehviewer.library.CatalogCaption
import com.hippo.ehviewer.library.CatalogMusic
import com.hippo.ehviewer.library.MediaLibrary
import com.hippo.ehviewer.library.PlexMetadata
import com.hippo.ehviewer.library.ServerItemRelations
import com.hippo.ehviewer.library.ServerLocation
import com.hippo.ehviewer.library.mediaFilePath
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.time.Instant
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
    require(url.queryParameterNames.none { it.lowercase() in setOf("u", "p", "s", "t", "apikey") })
    require(url.resolve("/") == root.resolve("/") && url.encodedPath.substringBeforeLast('/') == root.encodedPath + "rest")
}

internal fun navidromeLabel(name: String) = name.replace('/', ' ').replace('\\', ' ')
    .filterNot(Char::isISOControl).trim().trim('.').take(180).ifBlank { "Untitled" }

private fun JsonObject.field(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
private fun JsonObject.rows(key: String) = (get(key) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

private suspend fun request(root: HttpUrl, url: HttpUrl, user: String, password: String, quick: Boolean = false): JsonObject {
    requireNavidromeEndpoint(root, url)
    val builder = url.newBuilder()
    navidromeAuth(user, password).forEach { (key, value) -> builder.addQueryParameter(key, value) }
    val body = serverRequest(Request.Builder().url(builder.build()).build(), quick = quick)
    val response = Json.parseToJsonElement(body).jsonObject["subsonic-response"]?.jsonObject
    if (response == null || response.field("status") != "ok") throw IOException("Navidrome request failed")
    return response
}

internal suspend fun pingNavidrome(root: HttpUrl, user: String, password: String) {
    request(root, root.resolve("rest/ping.view")!!, user, password)
}

internal suspend fun verifyNavidromeAlternate(primary: HttpUrl, alternate: HttpUrl, user: String, password: String) {
    suspend fun firstAlbum(root: HttpUrl): String? {
        val url = root.resolve("rest/getAlbumList2.view?type=alphabeticalByName&size=1")!!
        val response = request(root, url, user, password, quick = true)
        val albums = response["albumList2"] as? JsonObject ?: throw IOException("Missing Navidrome album list")
        return albums.rows("album").firstOrNull()?.field("id")?.takeIf { it.isNotBlank() }
    }
    val album = firstAlbum(primary)
    if (album == null) {
        require(firstAlbum(alternate) == null) { "Alternate Navidrome library does not match" }
    } else {
        val url = alternate.resolve("rest/getAlbum.view")!!.newBuilder().addQueryParameter("id", album).build()
        val result = request(alternate, url, user, password, quick = true)
        require((result["album"] as? JsonObject)?.field("id") == album) { "Alternate Navidrome library does not match" }
    }
}

private suspend fun navidromeRequest(source: WebDavSourceEntity, url: HttpUrl, password: String, retry: Boolean = true) = AlternateMediaRoute.execute(source, retry) { root ->
    request(root, url.atMediaRoot(source.finRoot, root), source.username, password)
}

internal suspend fun pingNavidrome(source: WebDavSourceEntity, password: String) {
    navidromeRequest(source, source.finRoot.resolve("rest/ping.view")!!, password)
}

internal enum class NavidromeAlbumFeed(val type: String) {
    Recent("recent"),
    Newest("newest"),
}

internal fun WebDavSourceEntity.navidromeAlbumFeedUrl(feed: NavidromeAlbumFeed): HttpUrl = finRoot.resolve("rest/getAlbumList2.view?type=${feed.type}&size=$SERVER_HISTORY_LIMIT")!!

internal const val NAVIDROME_ALBUMS_BY_ID = "@navidrome-albums"

internal fun WebDavSourceEntity.navidromeMusicUrl(view: ServerMusicView, libraryId: String? = null): HttpUrl = finRoot.resolve(
    when (view) {
        ServerMusicView.Artists -> "rest/getArtists.view"
        ServerMusicView.Albums, ServerMusicView.Genres -> "rest/getAlbumList2.view?type=alphabeticalByName"
        ServerMusicView.Playlists -> "rest/getPlaylists.view"
        ServerMusicView.Tracks -> "rest/search3.view?query=&artistCount=0&albumCount=0"
    },
)!!.newBuilder().apply {
    if (libraryId != null) addQueryParameter("musicFolderId", libraryId)
}.build()

private data class NavidromePage(val container: String, val rows: String, val size: String, val offset: String)

private fun HttpUrl.navidromePage() = when (pathSegments.last()) {
    "getAlbumList2.view" -> NavidromePage("albumList2", "album", "size", "offset")
    "search3.view" -> NavidromePage("searchResult3", "song", "songCount", "songOffset")
    else -> null
}

internal suspend fun fetchNavidrome(source: WebDavSourceEntity, password: String, url: HttpUrl): Map<String, CatalogItem> {
    suspend fun fetch(target: HttpUrl) = navidromeRequest(source, target, password)
    val page = url.navidromePage()
    if (page == null || (url.pathSegments.last() == "getAlbumList2.view" && url.queryParameter("size") != null)) {
        return parseNavidrome(url, fetch(url))
    }
    val pageSize = 500
    val rows = linkedMapOf<String, JsonObject>()
    var offset = 0
    while (true) {
        val target = url.newBuilder().setQueryParameter(page.size, "$pageSize").setQueryParameter(page.offset, "$offset").build()
        val batch = (fetch(target)[page.container] as? JsonObject)?.rows(page.rows).orEmpty()
        val previousSize = rows.size
        for (row in batch) rows[row.field("id")] = row
        if (batch.size < pageSize || rows.size == previousSize) break
        offset += batch.size
    }
    return parseNavidrome(url, JsonObject(mapOf(page.container to JsonObject(mapOf(page.rows to JsonArray(rows.values.toList()))))))
}

internal fun parseNavidrome(url: HttpUrl, response: JsonObject): Map<String, CatalogItem> = buildMap {
    fun endpoint(method: String, id: String) = url.resolve("$method.view")!!.newBuilder().addQueryParameter("id", id)
    val method = url.pathSegments.last()
    if (method == "getMusicFolders.view") {
        val folders = (response["musicFolders"] as? JsonObject)?.rows("musicFolder").orEmpty()
        for (row in folders) {
            val ref = ServerLocation.create("nl", row.field("id")) ?: continue
            val label = navidromeLabel(row.field("name"))
            val child = url.resolve("getArtists.view")!!.newBuilder().addQueryParameter("musicFolderId", ref.id).build()
            put(ref.id, CatalogItem(label, child, folder = true, library = MediaLibrary.Music, serverItemId = ref.id, location = ref))
        }
        return@buildMap
    }
    if (method == "getPlaylists.view") {
        for (row in (response["playlists"] as? JsonObject)?.rows("playlist").orEmpty()) {
            val id = row.field("id").takeIf(String::isNotBlank) ?: continue
            val name = navidromeLabel(row.field("name"))
            val segment = musicFilterSegment("playlist", id, name)
            val poster = row.field("coverArt").takeIf(String::isNotBlank)
                ?.let { endpoint("getCoverArt", it).addQueryParameter("size", "600").build() }
            put(segment, CatalogItem(name, endpoint("getPlaylist", id).build(), folder = true, fileName = segment, poster = poster))
        }
        return@buildMap
    }
    val page = url.navidromePage()
    val rows = when (method) {
        "getArtists.view" -> response.getValue("artists").jsonObject.rows("index").flatMap { it.rows("artist") }
        "getArtist.view" -> response.getValue("artist").jsonObject.rows("album")
        "getAlbum.view" -> response.getValue("album").jsonObject.rows("song")
        "getPlaylist.view" -> response.getValue("playlist").jsonObject.rows("entry")
        "getSong.view" -> listOfNotNull(response["song"] as? JsonObject)
        else -> requireNotNull(page).let { (response[it.container] as? JsonObject)?.rows(it.rows).orEmpty() }
    }
    val album = response["album"] as? JsonObject
    val artist = response["artist"] as? JsonObject
    val parentId = url.queryParameter("id").orEmpty()
    val tracks = method in setOf("getAlbum.view", "search3.view", "getSong.view", "getPlaylist.view")
    for (row in rows) {
        val id = row.field("id")
        if (id.isBlank()) continue
        val title = navidromeLabel(row.field("title").ifBlank { row.field("name") })
        val art = row.field("coverArt").ifBlank { response["album"]?.jsonObject?.field("coverArt").orEmpty() }
            .takeIf { it.isNotBlank() }?.let { endpoint("getCoverArt", it).addQueryParameter("size", "600").build() }
        fun unique(label: String, suffix: String = ""): String {
            var name = label + suffix
            var n = 2
            while (containsKey(name)) name = "$label (${n++})$suffix"
            return name
        }
        if (!tracks) {
            val name = unique(title)
            val child = if (method == "getArtists.view") "getArtist" else "getAlbum"
            val relations = if (child == "getAlbum") {
                ServerItemRelations(
                    artistIds = (listOf(row.field("artistId").ifBlank { parentId }) + row.rows("artists").map { it.field("id") })
                        .filter(String::isNotBlank).distinct(),
                    artistName = row.field("artist").ifBlank { artist?.field("name").orEmpty() },
                )
            } else {
                null
            }
            put(
                name,
                CatalogItem(
                    name, endpoint(child, id).build(), true, poster = art, musicFolder = true, musicAlbum = child == "getAlbum",
                    location = ServerLocation.create("n", id), relations = relations,
                    albumCount = row.field("albumCount").toIntOrNull(),
                    trackCount = row.field("songCount").toIntOrNull(),
                    plexMetadata = PlexMetadata(
                        genres = (row.rows("genres").map { it.field("name") } + row.field("genre")).filter(String::isNotBlank).distinct(),
                    ),
                ),
            )
            continue
        }
        val tags = CatalogMusic(
            artist = row.field("artist"),
            album = row.field("album"),
            albumArtist = album?.field("artist").orEmpty().ifBlank { row.field("displayAlbumArtist") },
            number = row.field("track").toIntOrNull(),
            disc = row.field("discNumber").toIntOrNull(),
            year = row.field("year"),
            durationMs = ((row.field("duration").toDoubleOrNull() ?: 0.0) * 1000).toLong(),
            path = row.field("path").mediaFilePath(),
        )
        val ext = musicExtension(row.field("suffix"), tags.path, "") ?: continue
        val name = unique(tags.trackLabel(title), ".$ext")
        val stream = endpoint("stream", id).addQueryParameter("format", "raw").build()
        val albumId = row.field("albumId").ifBlank { parentId.takeIf { method == "getAlbum.view" }.orEmpty() }
        val relations = ServerItemRelations(
            albumId = albumId,
            albumName = tags.album.ifBlank { album?.field("name").orEmpty() },
            artistIds = (
                listOf(row.field("artistId"), album?.field("artistId").orEmpty()) +
                    (row.rows("artists") + row.rows("albumArtists")).map { it.field("id") }
                ).filter(String::isNotBlank).distinct(),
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
                plexMetadata = PlexMetadata(
                    lastViewedAtMs = row.playedAt() ?: 0L,
                    addedAtMs = runCatching { Instant.parse(row.field("created")).toEpochMilliseconds() }.getOrDefault(0L),
                    viewOffsetMs = row.field("bookmarkPosition").toLongOrNull() ?: 0L,
                ),
                caption = CatalogCaption(title, tags.artist, poster = art != null, music = tags, relations = relations),
            ),
        )
    }
}

internal fun WebDavSourceEntity.navidromeAlbumUrl(id: String): HttpUrl = finRoot.resolve("rest/getAlbum.view")!!.newBuilder().addQueryParameter("id", id).build()

internal suspend fun reportNavidromePlayback(source: WebDavSourceEntity, password: String, id: String, position: Long, state: String) {
    val url = source.finRoot.resolve("rest/reportPlayback.view")!!.newBuilder()
        .addQueryParameter("mediaId", id)
        .addQueryParameter("mediaType", "song")
        .addQueryParameter("positionMs", position.toString())
        .addQueryParameter("state", state)
        .build()
    navidromeRequest(source, url, password, retry = false)
}

internal data class NavidromeHistoryAlbum(val id: String, val title: String, val playedAt: Long, val track: CatalogItem)

private fun JsonObject.playedAt(): Long? = runCatching { Instant.parse(field("played")).toEpochMilliseconds() }.getOrNull()

internal fun parseNavidromeBookmarks(root: HttpUrl, response: JsonObject): List<NavidromeHistoryAlbum> {
    val bookmarks = (response["bookmarks"] as? JsonObject)?.rows("bookmark").orEmpty()
    val songUrl = root.resolve("rest/getSong.view")!!
    return bookmarks.mapNotNull { bookmark ->
        val entry = bookmark["entry"] as? JsonObject ?: return@mapNotNull null
        val position = bookmark.field("position").toLongOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
        val track = parseNavidrome(songUrl, JsonObject(mapOf("song" to entry))).values.singleOrNull() ?: return@mapNotNull null
        val album = track.location?.album?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
        val modified = runCatching { Instant.parse(bookmark.field("changed")).toEpochMilliseconds() }.getOrNull()
        val played = modified ?: entry.playedAt() ?: 0L
        val metadata = PlexMetadata(lastViewedAtMs = played, viewOffsetMs = position)
        NavidromeHistoryAlbum(album, navidromeLabel(entry.field("album")), played, track.copy(plexMetadata = metadata))
    }
}

internal suspend fun navidromeBookmarks(source: WebDavSourceEntity, password: String): List<NavidromeHistoryAlbum> {
    if (!musicSyncEnabled) return emptyList()
    val root = source.finRoot
    return try {
        parseNavidromeBookmarks(root, navidromeRequest(source, root.resolve("rest/getBookmarks.view")!!, password))
    } catch (_: IOException) {
        // Some Subsonic servers expose recent albums without bookmarks.
        emptyList()
    }
}

internal suspend fun navidromeRecentAlbums(source: WebDavSourceEntity, password: String): List<NavidromeHistoryAlbum> {
    val root = source.finRoot
    suspend fun fetch(url: HttpUrl) = navidromeRequest(source, url, password)
    val url = root.resolve("rest/getAlbumList2.view?type=recent&size=$SERVER_HISTORY_LIMIT")!!
    val recent = (fetch(url)["albumList2"] as? JsonObject)?.rows("album").orEmpty()
    return buildList {
        for (row in recent.take(SERVER_HISTORY_LIMIT)) {
            if (!musicSyncEnabled) break
            val id = ServerLocation.create("n", row.field("id"))?.id ?: continue
            val played = row.playedAt() ?: continue
            val albumUrl = source.navidromeAlbumUrl(id)
            val response = fetch(albumUrl)
            val tracks = parseNavidrome(albumUrl, response).values
            val track = tracks.maxByOrNull { it.plexMetadata?.lastViewedAtMs ?: 0L } ?: continue
            add(NavidromeHistoryAlbum(id, navidromeLabel(row.field("name")), played, track))
        }
    }
}
