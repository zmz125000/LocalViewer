package com.hippo.ehviewer.webdav

import com.ehviewer.core.database.model.WebDavSourceEntity
import com.hippo.ehviewer.library.CatalogCaption
import com.hippo.ehviewer.library.CatalogMusic
import com.hippo.ehviewer.library.MediaLibrary
import com.hippo.ehviewer.library.PlexKind
import com.hippo.ehviewer.library.PlexMetadata
import com.hippo.ehviewer.library.ServerItemRelations
import com.hippo.ehviewer.library.ServerLocation
import com.hippo.ehviewer.library.mediaFilePath
import java.io.IOException
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import splitties.init.appCtx

internal enum class MediaServer(val marker: String) {
    Plex(PLEX_MARKER),
    Jellyfin("#jellyfin"),
    Emby("#emby"),
    Navidrome("#navidrome"),
}

internal val String.mediaServer get() = MediaServer.entries.firstOrNull { endsWith(it.marker) }
internal val WebDavSourceEntity.isMediaServer get() = baseUrl.mediaServer != null
internal val WebDavSourceEntity.isNavidrome get() = baseUrl.mediaServer == MediaServer.Navidrome
internal val WebDavSourceEntity.isVideoServer get() = isMediaServer && !isNavidrome
internal val WebDavSourceEntity.isFin get() = isVideoServer && !isPlex

private val safeId = Regex("[a-zA-Z0-9_-]{1,128}")
private val MEDIA_API_TRAFFIC_TAG = 0x57445631

private val apiClient by lazy {
    OkHttpClient.Builder()
        .socketFactory(WebDavSocketFactory(MEDIA_API_TRAFFIC_TAG))
        .addInterceptor(PlaybackHeaderTimeout(8_000, allRequests = true))
        .eventListener(CleartextCalls)
        .addNetworkInterceptor(localMediaHttpOnly)
        .followRedirects(false).retryOnConnectionFailure(false)
        .connectTimeout(4, TimeUnit.SECONDS).callTimeout(15, TimeUnit.SECONDS).build()
}

internal fun evictMediaApiConnections() = apiClient.connectionPool.evictAll()

private val quickMediaApi by lazy {
    apiClient.newBuilder().connectTimeout(2, TimeUnit.SECONDS).callTimeout(3, TimeUnit.SECONDS).build()
}

internal fun finBase(input: String, defaultHttpPort: Int? = null): HttpUrl {
    val address = input.trim()
    require(address.isNotBlank())
    val url = (if ("://" in address) address else "https://$address").toHttpUrl()
    require((url.isHttps || WebDavClient.isExplicitHttp(address)) && url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null)
    val authority = address.substringAfter("://").substringBefore('/')
    val hasPort = ':' in authority.substringAfterLast(']')
    return url.newBuilder().apply {
        if (!url.isHttps && defaultHttpPort != null && !hasPort) port(defaultHttpPort)
        encodedPath(url.encodedPath.trimEnd('/') + "/")
    }.build()
}

internal val WebDavSourceEntity.finRoot get() = finBase(baseUrl.substringBefore('#'))
internal val WebDavSourceEntity.finUser get() = pathPrefix.also { require(it.matches(safeId)) }

internal suspend fun finAuthorization(token: String? = null): String {
    val id = plexLink(appCtx).clientId
    val client = """MediaBrowser Client="LocalViewer", Device="Android", DeviceId="$id", Version="1.0""""
    if (token == null) return client
    require(token.isNotBlank() && token.none { it == '"' || it == '\\' })
    return """$client, Token="$token""""
}

internal suspend fun serverRequest(request: Request, readBody: Boolean = true, quick: Boolean = false, client: OkHttpClient? = null) = suspendCancellableCoroutine<String> { result ->
    val call = (client ?: if (quick) quickMediaApi else apiClient).newCall(request)
    result.invokeOnCancellation { call.cancel() }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) = result.resumeWithException(e)

        override fun onResponse(call: Call, response: Response) {
            val text = try {
                response.use {
                    if (!it.isSuccessful) throw MediaServerHttpError(it.code)
                    if (!readBody) return@use ""
                    if (it.body.source().request(8L * 1024 * 1024 + 1)) throw IOException("Media response too large")
                    it.body.string()
                }
            } catch (e: Exception) {
                result.resumeWithException(e)
                return
            }
            result.resume(text)
        }
    })
}

internal suspend fun finServerId(root: HttpUrl): String {
    val request = Request.Builder().url(root.resolve("System/Info/Public")!!).build()
    val body = Json.parseToJsonElement(serverRequest(request, quick = true)).jsonObject
    return body.str("Id").also { require(it.matches(safeId)) }
}

internal suspend fun verifyFinUser(root: HttpUrl, id: String, token: String) {
    require(id.matches(safeId))
    val request = finRequest(root, root.resolve("Users/$id")!!, token)
    serverRequest(request, readBody = false, quick = true)
}

internal suspend fun finServerRequest(
    source: WebDavSourceEntity,
    url: HttpUrl,
    token: String,
    body: JsonObject? = null,
    readBody: Boolean = true,
): String = AlternateMediaRoute.execute(source, retry = body == null) { root ->
    val target = url.atMediaRoot(source.finRoot, root)
    serverRequest(finRequest(root, target, token, body), readBody)
}

internal suspend fun finRequest(root: HttpUrl, url: HttpUrl, token: String?, body: JsonObject? = null): Request {
    require(url.resolve("/") == root.resolve("/") && url.encodedPath.startsWith(root.encodedPath))
    return Request.Builder().url(url).header("Authorization", finAuthorization(token))
        .header("Accept", "application/json").apply {
            if (token != null) header("X-Emby-Token", token)
            if (body != null) post(body.toString().toRequestBody("application/json".toMediaType()))
        }.build()
}

private fun JsonObject.str(key: String) = get(key)?.jsonPrimitive?.contentOrNull.orEmpty()
private fun JsonObject.num(key: String) = str(key).toLongOrNull() ?: 0L

internal data class FinLogin(val userId: String, val token: String, val serverId: String)

internal suspend fun finLogin(root: HttpUrl, user: String, password: String): FinLogin {
    val request = finRequest(
        root,
        root.resolve("Users/AuthenticateByName")!!,
        null,
        buildJsonObject {
            put("Username", user)
            put("Pw", password)
        },
    )
    val result = Json.parseToJsonElement(serverRequest(request)).jsonObject
    val id = result.getValue("User").jsonObject.str("Id")
    val token = result.str("AccessToken")
    require(id.matches(safeId) && token.isNotBlank())
    val serverId = result.str("ServerId").ifEmpty { result.getValue("User").jsonObject.str("ServerId") }
    return FinLogin(id, token, serverId.takeIf { it.matches(safeId) }.orEmpty())
}

internal fun WebDavSourceEntity.finItems(parent: String, episodes: Boolean = false): HttpUrl {
    require(parent.matches(safeId))
    return finRoot.newBuilder().addPathSegments("Users/$finUser/Items")
        .addQueryParameter("ParentId", parent)
        .addQueryParameter("SortBy", if (episodes) "ParentIndexNumber,IndexNumber" else "SortName")
        .apply {
            if (episodes) {
                addQueryParameter("Recursive", "true")
                addQueryParameter("IncludeItemTypes", "Episode")
            }
        }.build()
}

internal suspend fun fetchFin(source: WebDavSourceEntity, token: String, url: HttpUrl): Map<String, CatalogItem> {
    val root = source.finRoot
    require(url.resolve("/") == root.resolve("/") && url.encodedPath.startsWith(root.encodedPath))
    val result = linkedMapOf<String, CatalogItem>()
    val latest = url.queryParameter("SortBy") == "DateCreated"
    val itemType = url.queryParameter("IncludeItemTypes")
    val membership = itemType in listOf("BoxSet", "Series")
    var start = 0
    do {
        val page = url.newBuilder()
            .apply {
                if (membership) {
                    addQueryParameter("EnableImages", "false")
                } else {
                    val fields = "MediaSources,DateCreated,MediaStreams,Path,Genres,Overview"
                    addQueryParameter("Fields", if (itemType == "MusicAlbum") "$fields,ChildCount" else fields)
                }
            }
            .addQueryParameter("EnableUserData", (!membership).toString()).addQueryParameter("StartIndex", start.toString())
            .addQueryParameter("Limit", if (latest) LATEST_VIDEO_LIMIT.toString() else "500").build()
        val json = Json.parseToJsonElement(finServerRequest(source, page, token)).jsonObject
        val items = json["Items"]?.jsonArray ?: JsonArray(listOf(json))
        for (item in items) result.appendFin(source, item.jsonObject, url.queryParameter("ParentId"))
        start += items.size
        if (latest || url.encodedPath.endsWith("/Items/Resume") && start >= SERVER_HISTORY_LIMIT || items.isEmpty() || start >= json.num("TotalRecordCount") || json["Items"] == null) break
        if (start >= 100_000) throw IOException("Media library too large")
    } while (true)
    return result
}

internal fun CatalogMusic.trackLabel(title: String): String = buildString {
    if (disc != null && disc > 0) append("$disc-")
    if (number != null && number > 0) append(number.toString().padStart(2, '0')).append(" ")
    append(title)
}

internal fun musicExtension(container: String, path: String, codec: String): String? = sequenceOf(path.substringAfterLast('.', ""), container.substringBefore(','), codec)
    .map { it.trim().lowercase() }
    .map {
        when (it) {
            "mp4", "alac", "mov" -> "m4a"
            "vorbis" -> "ogg"
            "matroska", "mkv" -> "mka"
            "webm" -> "weba"
            else -> it
        }
    }.firstOrNull { com.hippo.ehviewer.ui.music.isMusic("track.$it") && it.all(Char::isLetterOrDigit) }

internal fun MutableMap<String, CatalogItem>.appendFin(source: WebDavSourceEntity, item: JsonObject, parentId: String? = null) {
    val id = item.str("Id").takeIf { it.matches(safeId) } ?: return
    val type = item.str("Type")
    val location = ServerLocation.create(if (source.baseUrl.mediaServer == MediaServer.Emby) "e" else "j", id, album = item.str("AlbumId"))
    val library = if (type == "CollectionFolder" || type == "UserView") {
        when (item.str("CollectionType").lowercase()) {
            "movies" -> MediaLibrary.Movie
            "tvshows" -> MediaLibrary.TV
            "music" -> MediaLibrary.Music
            "photos", "homephotos", "homevideos" -> MediaLibrary.Photo
            "books" -> MediaLibrary.Book
            "livetv", "playlists", "audiobooks" -> return
            else -> MediaLibrary.Video
        }
    } else {
        null
    }
    val musicLibrary = library == MediaLibrary.Music
    val musicFolder = musicLibrary || type == "MusicAlbum" || type == "MusicArtist"
    val song = type == "Audio"
    val kind = when (type) {
        "Audio", "MusicAlbum", "MusicArtist", "Photo", "PhotoAlbum", "Folder", "Book" -> null
        "Series" -> PlexKind.Show
        "Season" -> PlexKind.Season
        "Episode" -> PlexKind.Episode
        "Movie" -> PlexKind.Movie
        "CollectionFolder", "UserView", "BoxSet", "Playlist" -> PlexKind.Collection
        else -> if (item.str("MediaType") == "Video") PlexKind.Video else return
    }
    val folder = musicFolder || type == "PhotoAlbum" || type == "Folder" || kind in listOf(PlexKind.Show, PlexKind.Season, PlexKind.Collection)
    val media = (item["MediaSources"] as? JsonArray)?.firstOrNull() as? JsonObject
    val streams = (media?.get("MediaStreams") as? JsonArray ?: item["MediaStreams"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    val video = streams.firstOrNull { it.str("Type") == "Video" }
    val audio = streams.firstOrNull { it.str("Type") == "Audio" }
    val root = source.finRoot
    val mediaId = media?.str("Id").orEmpty().ifBlank { id }
    val url = when {
        musicLibrary -> root.newBuilder().addPathSegments("Artists/AlbumArtists")
            .addQueryParameter("UserId", source.finUser).addQueryParameter("ParentId", id)
            .addQueryParameter("SortBy", "SortName").build()
        type == "MusicArtist" -> root.newBuilder().addPathSegments("Users/${source.finUser}/Items")
            .addQueryParameter("Recursive", "true")
            .addQueryParameter("IncludeItemTypes", "MusicAlbum")
            .addQueryParameter("ArtistIds", id)
            .apply { if (parentId != null) addQueryParameter("ParentId", parentId) }
            .addQueryParameter("SortBy", "SortName")
            .build()
        folder -> source.finItems(id)
        else -> root.newBuilder().addPathSegments(if (song) "Audio/$id/stream" else "Videos/$id/stream")
            .addQueryParameter("Static", "true").addQueryParameter("MediaSourceId", mediaId).build()
    }
    val primaryImageTag = (item["ImageTags"] as? JsonObject)?.str("Primary").orEmpty()
    val poster = primaryImageTag.takeIf { it.isNotBlank() }?.let { root.resolve("Items/$id/Images/Primary?maxWidth=600") }
    val episode = kind == PlexKind.Episode
    val title = (if (episode) "S${item.str("ParentIndexNumber").padStart(2, '0')}E${item.str("IndexNumber").padStart(2, '0')} " else "") +
        item.str("Name").replace(Regex("""[\\/\p{Cc}]"""), " ").trim().trim('.').take(180).ifBlank { id }
    fun date(key: String) = runCatching { Instant.parse(item.str(key)).toEpochMilli() }.getOrDefault(0L)
    if (type == "Photo") {
        val ext = item.str("Path").substringAfterLast('.', "").lowercase().takeIf {
            it.all(Char::isLetterOrDigit) && com.hippo.ehviewer.library.isImageFileName("image.$it")
        } ?: "jpg"
        val label = if (title.endsWith(".$ext", ignoreCase = true)) title.dropLast(ext.length + 1) else title
        val name = if ("$label.$ext" in this) "$label ($id).$ext" else "$label.$ext"
        val photoUrl = if (source.baseUrl.mediaServer == MediaServer.Emby || primaryImageTag.isBlank()) {
            root.resolve("Items/$id/File")!!
        } else {
            root.resolve("Items/$id/Images/Primary")!!
        }
        this[name] = CatalogItem(
            name,
            photoUrl,
            false,
            location = location,
            poster = poster,
            modified = date("PremiereDate").takeIf { it > 0L } ?: date("DateCreated"),
            plexMetadata = PlexMetadata(addedAtMs = date("DateCreated")),
            size = item.num("Size"),
        )
        return
    }
    if (type == "Book") {
        val pathName = item.str("Path").substringAfterLast('/').substringAfterLast('\\')
        val ext = pathName.substringAfterLast('.', "").lowercase().takeIf {
            it.matches(Regex("[a-z0-9]{1,10}"))
        }
        val label = if (ext != null && title.endsWith(".$ext", ignoreCase = true)) title.dropLast(ext.length + 1) else title
        val suffix = ext?.let { ".$it" }.orEmpty()
        val name = if ("$label$suffix" in this) "$label ($id)$suffix" else "$label$suffix"
        this[name] = CatalogItem(
            name,
            root.resolve("Items/$id/File")!!,
            false,
            location = location,
            poster = poster,
            modified = date("PremiereDate").takeIf { it > 0L } ?: date("DateCreated"),
            plexMetadata = PlexMetadata(addedAtMs = date("DateCreated")),
            size = item.num("Size"),
            caption = if (poster != null) CatalogCaption(title, "", poster = true) else null,
        )
        return
    }
    val artistItems = (item["AlbumArtists"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    val creditedArtists = (item["ArtistItems"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    val musicRelations = if (song || type == "MusicAlbum") {
        ServerItemRelations(
            albumId = item.str("AlbumId"),
            albumName = item.str("Album"),
            artistIds = (artistItems + creditedArtists).map { it.str("Id") }.filter(safeId::matches).distinct(),
            artistName = (artistItems + creditedArtists).firstOrNull()?.str("Name").orEmpty().ifBlank { item.str("AlbumArtist") },
        )
    } else {
        null
    }
    if (song) {
        val albumArtist = item.str("AlbumArtist")
        val tags = CatalogMusic(
            artist = (item["Artists"] as? JsonArray).orEmpty().joinToString { it.jsonPrimitive.content }.ifBlank { albumArtist },
            album = item.str("Album"),
            albumArtist = albumArtist,
            number = item.str("IndexNumber").toIntOrNull(),
            disc = item.str("ParentIndexNumber").toIntOrNull(),
            year = item.str("ProductionYear"),
            durationMs = item.num("RunTimeTicks") / 10000,
            path = media?.str("Path").orEmpty().ifBlank { item.str("Path") }.mediaFilePath(),
        )
        val container = media?.str("Container").orEmpty().ifBlank { item.str("Container") }
        val extension = musicExtension(container, tags.path, audio?.str("Codec").orEmpty()) ?: return
        val label = tags.trackLabel(title)
        val name = if ("$label.$extension" in this) "$label ($id).$extension" else "$label.$extension"
        val albumArt = item.str("AlbumId").takeIf { safeId.matches(it) }?.let { root.resolve("Items/$it/Images/Primary?maxWidth=600") }
        val art = if (primaryImageTag == item.str("AlbumPrimaryImageTag")) albumArt ?: poster else poster ?: albumArt
        this[name] = CatalogItem(
            name,
            url,
            false,
            location = location,
            serverItemId = id,
            mediaSourceId = mediaId,
            poster = art,
            plexMetadata = PlexMetadata(addedAtMs = date("DateCreated")),
            size = media?.num("Size") ?: item.num("Size"),
            caption = CatalogCaption(title, tags.artist, poster = art != null, music = tags, relations = musicRelations),
        )
        return
    }
    val subtitle = if (episode) item.str("SeriesName") else item.str("ProductionYear")
    val ext = if (folder) {
        ""
    } else {
        val rawContainer = (media ?: item).str("Container")
        val pathExt = (media?.str("Path").orEmpty().ifBlank { item.str("Path") })
            .substringAfterLast('.', "").lowercase()
            .takeIf { it.matches(Regex("[a-z0-9]{1,10}")) && com.hippo.ehviewer.library.isVideoFileName("video.$it") }
        val containerExt = rawContainer.substringBefore(',').lowercase()
            .takeIf { it.matches(Regex("[a-z0-9]{1,10}")) }
        "." + (if (',' in rawContainer) pathExt ?: containerExt else containerExt ?: pathExt).orEmpty().ifBlank { "mp4" }
    }
    val label = if (!folder && !episode && subtitle.toIntOrNull() != null) "$title ($subtitle)" else title
    var name = label + ext
    if (name in this || name == PLEX_CONTINUE_WATCHING || (type == "MusicArtist" && ServerMusicView.entries.any { it.segment == name })) name = "$label ($id)$ext"
    this[name] = CatalogItem(
        name, url, folder, poster = poster, location = location,
        musicFolder = musicFolder,
        musicAlbum = type == "MusicAlbum",
        trackCount = item.str("ChildCount").toIntOrNull().takeIf { type == "MusicAlbum" },
        relations = musicRelations,
        boxSet = item.str("Type") == "BoxSet", library = library, plexKind = kind, modified = date("PremiereDate").takeIf { it > 0L } ?: date("DateCreated"),
        caption = if (folder) {
            null
        } else {
            CatalogCaption(
                title,
                subtitle,
                movie = true,
                poster = poster != null,
                relations = if (episode) {
                    ServerItemRelations(
                        showId = item.str("SeriesId"),
                        showName = subtitle,
                        seasonId = item.str("SeasonId"),
                        seasonName = item.str("SeasonName"),
                    )
                } else {
                    null
                },
            )
        },
        plexKey = if (episode) item.str("SeasonId") else id, serverItemId = id, mediaSourceId = mediaId,
        size = media?.num("Size") ?: 0L,
        episodeNumber = if (episode) item.str("IndexNumber").toIntOrNull() else null,
        seasonNumber = if (episode) item.str("ParentIndexNumber").toIntOrNull() else null,
        plexMetadata = PlexMetadata(
            synopsis = item.str("Overview"),
            videoTitle = listOf(item.str("SeriesName"), item.str("Name")).filter(String::isNotBlank).joinToString(" - "),
            serverPath = media?.str("Path").orEmpty().mediaFilePath().ifBlank { item.str("Path").mediaFilePath() },
            genres = (item["Genres"] as? JsonArray).orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull }.filter(String::isNotBlank).distinct(),
            releaseDate = item.str("PremiereDate").substringBefore('T').ifBlank { item.str("ProductionYear") },
            addedAtMs = date("DateCreated"),
            durationMs = item.num("RunTimeTicks") / 10000,
            lastViewedAtMs = runCatching { Instant.parse((item["UserData"] as? JsonObject)?.str("LastPlayedDate")).toEpochMilli() }.getOrDefault(0L),
            viewOffsetMs = ((item["UserData"] as? JsonObject)?.num("PlaybackPositionTicks") ?: 0L) / 10000,
            resolution = video?.str("Height")?.takeIf { it.isNotEmpty() }?.plus("p").orEmpty(),
            videoCodec = video?.str("Codec").orEmpty().uppercase(),
            audioCodec = audio?.str("Codec").orEmpty().uppercase(),
        ),
        plexSubtitles = streams.mapNotNull { stream ->
            if (stream.str("Type") != "Subtitle" || stream.str("IsExternal") != "true") return@mapNotNull null
            val index = stream.str("Index").toIntOrNull() ?: return@mapNotNull null
            val format = stream.str("Codec").lowercase().takeIf { it in listOf("srt", "ass", "ssa", "vtt") } ?: return@mapNotNull null
            if (!safeId.matches(mediaId)) return@mapNotNull null
            PlexSubtitle(root.resolve("Videos/$id/$mediaId/Subtitles/$index/Stream.$format")!!, format, stream.str("Language"), stream.str("DisplayTitle"), index.toLong())
        },
    )
}
