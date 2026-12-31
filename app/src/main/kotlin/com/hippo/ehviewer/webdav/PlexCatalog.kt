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
import java.time.LocalDate
import java.time.ZoneId
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.w3c.dom.Element

internal const val PLEX_MARKER = "#plex"
internal val WebDavSourceEntity.isPlex get() = baseUrl.endsWith(PLEX_MARKER)
internal val WebDavSourceEntity.isCatalog get() = isOpds || isMediaServer
internal val plexCatalogOrigin = "https://plex.tv/".toHttpUrl()

internal fun linkedPlexUrl(serverId: String): String = plexCatalogOrigin.newBuilder().addPathSegment("devices").addPathSegment(serverId).build().toString() + PLEX_MARKER

internal fun String.linkedPlexId(): String? {
    if (!endsWith(PLEX_MARKER)) return null
    val url = removeSuffix(PLEX_MARKER).toHttpUrlOrNull() ?: return null
    val path = url.pathSegments
    return path.lastOrNull()?.takeIf {
        url.scheme == "https" && url.host == plexCatalogOrigin.host && url.port == 443 &&
            path.size == 2 && path.first() == "devices" && it.isNotBlank()
    }
}

internal const val PLEX_CONTINUE_WATCHING = "Continue Watching"
internal val plexContinueWatchingUrl = plexCatalogOrigin.newBuilder().addPathSegments("hubs/continueWatching").addQueryParameter("count", LATEST_VIDEO_LIMIT.toString()).build()

internal fun Element.plexMetadata(media: Element? = null, part: Element? = null): PlexMetadata {
    val resolution = media?.getAttribute("videoResolution").orEmpty()
    return PlexMetadata(
        lastViewedAtMs = getAttribute("lastViewedAt").toLongOrNull()?.takeIf { it in 1..Long.MAX_VALUE / 1000 }?.times(1000) ?: 0L,
        synopsis = if (part != null) getAttribute("summary") else "",
        videoTitle = if (part != null) listOf(getAttribute("grandparentTitle"), getAttribute("title")).filter(String::isNotBlank).joinToString(" - ") else "",
        serverPath = part?.getAttribute("file").orEmpty().mediaFilePath(),
        libraryId = getAttribute("librarySectionID"),
        genres = children("Genre").map { it.getAttribute("tag") }.filter(String::isNotBlank).distinct().toList(),
        releaseDate = getAttribute("originallyAvailableAt").ifBlank { getAttribute("year") },
        addedAtMs = getAttribute("addedAt").toLongOrNull()?.takeIf { it in 1..Long.MAX_VALUE / 1000 }?.times(1000) ?: 0L,
        durationMs = part?.getAttribute("duration")?.toLongOrNull()
            ?: getAttribute("duration").toLongOrNull() ?: media?.getAttribute("duration")?.toLongOrNull() ?: 0L,
        viewOffsetMs = getAttribute("viewOffset").toLongOrNull() ?: 0L,
        resolution = if (resolution.isNotEmpty() && resolution.all(Char::isDigit)) "${resolution}p" else resolution.uppercase(),
        videoCodec = media?.getAttribute("videoCodec").orEmpty().uppercase(),
        audioCodec = media?.getAttribute("audioCodec").orEmpty().uppercase(),
    )
}

internal data class PlexSubtitle(
    val url: HttpUrl,
    val extension: String,
    val language: String,
    val title: String,
    val streamId: Long? = null,
) {
    fun selector(index: Int): String = streamId?.let { "id$it" } ?: index.toString()
}

internal const val PLEX_SUBTITLE_PREFIX = ".plex-subtitle-"

internal const val POSTER = ".plex-poster.jpg"

internal fun parsePlex(base: HttpUrl, bytes: ByteArray): Map<String, CatalogItem> = linkedMapOf<String, CatalogItem>().apply {
    appendPlexPage(base, bytes, 0)
}

private fun Element.continueVideos(): Sequence<Element> {
    val hubs = children("Hub").toList()
    val hub = hubs.firstOrNull { it.getAttribute("hubIdentifier") == "home.continue" }
        ?: hubs.firstOrNull {
            it.getAttribute("hubIdentifier").startsWith("home.continue", ignoreCase = true) ||
                it.getAttribute("context") == "hub.home.continue" ||
                it.getAttribute("key").substringBefore('?').let { key ->
                    key.endsWith("/continueWatching", ignoreCase = true) || key.equals("/hubs/continueWatching/items", ignoreCase = true)
                }
        }
        ?: hubs.singleOrNull()?.takeIf { it.getAttribute("hubIdentifier").isBlank() }
    return (hub ?: this).children("Video")
}

private fun Element.videoId(): Long? {
    val key = getAttribute("ratingKey").ifBlank {
        getAttribute("key").substringBefore('?').removePrefix("/library/metadata/").substringBefore('/')
    }
    return key.toLongOrNull()?.takeIf { it > 0 }
}

private fun Element.playableMedia() = children("Media").firstOrNull { media ->
    media.children("Part").any { it.getAttribute("key").isNotBlank() }
}

// Some hubs contain only metadata references. Resolve those in one request and
// keep the hub's playback order and offsets, even if metadata arrives out of order.
internal suspend fun plexContinuePage(
    base: HttpUrl,
    bytes: ByteArray,
    catalogPath: String = plexContinueWatchingUrl.encodedPath,
    metadata: suspend (HttpUrl) -> ByteArray,
): Map<String, CatalogItem> {
    val root = catalogXml(bytes.decodeToString())
    require(root.localName == "MediaContainer")
    val missing = root.continueVideos().filter {
        it.playableMedia() == null ||
            (it.plexMetadata().viewOffsetMs > 0 && it.plexMetadata().lastViewedAtMs <= 0)
    }
        .mapNotNull { it.videoId() }.distinct().take(SERVER_HISTORY_LIMIT).toList()
    val details = if (missing.isEmpty()) {
        emptyMap()
    } else {
        val url = plexCatalogOrigin.newBuilder().addPathSegments("library/metadata/${missing.joinToString(",")}").build()
        try {
            val container = catalogXml(metadata(url).decodeToString())
            require(container.localName == "MediaContainer")
            container.children("Video").associateBy { it.videoId() }
        } catch (error: IOException) {
            // A removed item can fail the batch. Keep playable inline rows, or
            // propagate the failure so the last successful feed stays cached.
            if (root.continueVideos().none { it.playableMedia() != null }) throw error
            emptyMap()
        }
    }
    return linkedMapOf<String, CatalogItem>().apply {
        appendPlexXml(base, root, 0, catalogPath, details)
    }
}

internal suspend fun fetchPlexContinueWatching(
    url: HttpUrl,
    fetchPage: suspend (HttpUrl) -> Pair<HttpUrl, ByteArray>,
): Map<String, CatalogItem> {
    val limit = url.queryParameter("count")?.toIntOrNull()?.coerceIn(1, SERVER_HISTORY_LIMIT) ?: LATEST_VIDEO_LIMIT
    val onDeck = plexCatalogOrigin.newBuilder().addPathSegments("library/onDeck").build()
    val candidates = try {
        val (base, bytes) = fetchPage(onDeck)
        plexContinuePage(base, bytes, onDeck.encodedPath) { fetchPage(it).second }
            .filterValues { it.location != null && (it.plexMetadata?.viewOffsetMs ?: 0L) > 0L }
    } catch (_: IOException) {
        emptyMap()
    }
    if (candidates.isNotEmpty()) return candidates.entries.take(limit).associate { (name, item) -> name to item }

    val (base, bytes) = fetchPage(url)
    return plexContinuePage(base, bytes) { fetchPage(it).second }
}

internal suspend fun fillPlexHistoryLibraryIds(
    rows: Map<String, CatalogItem>,
    metadata: suspend (HttpUrl) -> ByteArray,
): Map<String, CatalogItem> {
    val missing = rows.values.filter { it.plexMetadata?.libraryId.isNullOrEmpty() }
        .mapNotNull { it.plexRatingKey }.distinct().take(SERVER_HISTORY_LIMIT)
    if (missing.isEmpty()) return rows
    val request = plexCatalogOrigin.newBuilder().addPathSegments("library/metadata/${missing.joinToString(",")}").build()
    val root = try {
        catalogXml(metadata(request).decodeToString())
    } catch (_: IOException) {
        return rows
    }
    val section = root.getAttribute("librarySectionID")
    val libraries = root.children("Video").associate { it.videoId() to it.getAttribute("librarySectionID").ifBlank { section } }
    return rows.mapValues { (_, row) ->
        val library = libraries[row.plexRatingKey]?.takeIf(String::isNotBlank)
        val info = row.plexMetadata
        if (library != null && info != null && info.libraryId.isBlank()) row.copy(plexMetadata = info.copy(libraryId = library)) else row
    }
}

// Keep one namespace across pages so equal titles do not replace earlier movies.
internal fun MutableMap<String, CatalogItem>.appendPlexPage(
    base: HttpUrl,
    bytes: ByteArray,
    start: Int,
    catalogPath: String? = null,
    progressOnly: Boolean = false,
): Int? {
    val root = catalogXml(bytes.decodeToString())
    // Newest playback first. Avoid walking the unplayed tail of a large library.
    if (progressOnly) {
        val rows = root.children("Video") + root.children("Track")
        val hasProgress = rows.any {
            (it.getAttribute("lastViewedAt").toLongOrNull() ?: 0L) > 0L || (it.getAttribute("viewOffset").toLongOrNull() ?: 0L) > 0L
        }
        if (!hasProgress) return null
    }
    return appendPlexXml(base, root, start, catalogPath)
}

private fun MutableMap<String, CatalogItem>.appendPlexXml(
    base: HttpUrl,
    root: Element,
    start: Int,
    catalogPath: String?,
    details: Map<Long?, Element> = emptyMap(),
): Int? {
    require(root.localName == "MediaContainer")
    val items = this
    fun releaseDate(value: String): Long = if (value.isBlank()) {
        0L
    } else {
        runCatching { LocalDate.parse(value).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() }.getOrDefault(0L)
    }
    val sections = base.encodedPath.trimEnd('/').endsWith("/library/sections")
    val prefix = catalogPath?.let { base.encodedPath.removeSuffix(it) }
    fun resolve(key: String): HttpUrl? {
        if (key.isBlank()) return null
        val url = base.resolve(key)?.takeIf {
            it.scheme == base.scheme && it.host == base.host && it.port == base.port && it.username.isEmpty() && it.password.isEmpty()
        } ?: return null
        if (prefix == null) return url
        val path = url.encodedPath.removePrefix("$prefix/")
        return plexCatalogOrigin.newBuilder()
            .encodedPath("/${path.removePrefix("/")}")
            .encodedQuery(url.encodedQuery)
            .build()
    }
    fun unique(title: String, extension: String = ""): String {
        val label = title.replace(Regex("""[\\/\p{Cc}]"""), " ").trim().trim('.').take(180).ifBlank { "Plex" }
        var suffix = 1
        var name = label + extension
        while (name in items || (sections && name == PLEX_CONTINUE_WATCHING)) name = "$label (${++suffix})$extension"
        return name
    }
    for (playlist in root.children("Playlist")) {
        if (playlist.getAttribute("playlistType") != "audio") continue
        val url = resolve(playlist.getAttribute("key")) ?: continue
        val name = unique(playlist.getAttribute("title"))
        val id = playlist.getAttribute("ratingKey").ifBlank { url.encodedPath }
        val segment = musicFilterSegment("playlist", id, name)
        items[segment] = CatalogItem(
            name,
            url,
            folder = true,
            fileName = segment,
            poster = resolve(playlist.getAttribute("composite")) ?: resolve(playlist.getAttribute("thumb")),
        )
    }
    for (dir in root.children("Directory")) {
        val key = dir.getAttribute("key")
        val library = if (sections) {
            if (key.toLongOrNull() == null) continue
            when (dir.getAttribute("type")) {
                "movie" -> if (dir.getAttribute("agent").contains("personalmedia") || dir.getAttribute("scanner") == "Plex Video Files") MediaLibrary.Video else MediaLibrary.Movie
                "show" -> MediaLibrary.TV
                "artist" -> MediaLibrary.Music
                "video", "clip" -> MediaLibrary.Video
                "photo" -> MediaLibrary.Photo
                else -> continue
            }
        } else {
            null
        }
        val url = resolve(if (sections) "${base.encodedPath.trimEnd('/')}/$key/all" else key) ?: continue
        val title = dir.getAttribute("title")
        val reserved = !sections && dir.getAttribute("type") == "artist" && ServerMusicView.entries.any { it.segment == title.trim() }
        val name = unique(if (reserved) "$title (artist)" else title)
        val kind = when (dir.getAttribute("type")) {
            "movie" -> PlexKind.Movie
            "show" -> PlexKind.Show
            "season" -> PlexKind.Season
            "collection" -> PlexKind.Collection
            "photo", "photoalbum" -> null
            else -> PlexKind.Video
        }
        items[name] = CatalogItem(
            name,
            url,
            true,
            location = if (sections) ServerLocation.create("pl", key) else ServerLocation.create("p", dir.getAttribute("ratingKey").ifBlank { key.substringAfter("/metadata/", "").substringBefore('/') }),
            library = library,
            musicAlbum = dir.getAttribute("type") == "album",
            albumCount = dir.getAttribute("type").takeIf { it == "artist" }?.let {
                dir.getAttribute("childCount").toIntOrNull()
            },
            trackCount = dir.getAttribute("leafCount").toIntOrNull(),
            relations = if (dir.getAttribute("type") == "album") {
                ServerItemRelations(
                    artistIds = listOfNotNull(dir.getAttribute("parentRatingKey").takeIf(String::isNotBlank)),
                    artistName = dir.getAttribute("parentTitle"),
                )
            } else {
                null
            },
            musicFolder = dir.getAttribute("type") in listOf("artist", "album"),
            plexKind = kind,
            poster = resolve(dir.getAttribute("thumb")),
            modified = releaseDate(dir.getAttribute("originallyAvailableAt")).takeIf { it > 0L }
                ?: dir.getAttribute("updatedAt").toLongOrNull()?.takeIf { it > 0 }?.times(1000L)
                ?: 0L,
            plexMetadata = dir.plexMetadata(),
            plexPosterAbsent = !sections && dir.getAttribute("thumb").isBlank(),
            collectionTags = dir.children("Collection").mapNotNull { tag ->
                val name = tag.getAttribute("tag").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                name to tag.getAttribute("id").ifBlank { tag.getAttribute("filter").substringAfter("collection=", "") }
            }.toMap(),
            plexKey = dir.getAttribute("ratingKey").ifBlank { key.substringAfter("/metadata/", "").substringBefore('/') },
        )
    }
    for (photo in root.children("Photo")) {
        val media = photo.children("Media").firstOrNull() ?: continue
        val part = media.children("Part").firstOrNull() ?: continue
        val rawUrl = resolve(part.getAttribute("key")) ?: continue
        val url = rawUrl.newBuilder().setQueryParameter("download", "1").build()
        val ext = rawUrl.encodedPath.substringAfterLast('.', "")
            .ifBlank { part.getAttribute("file").substringAfterLast('.', "") }
            .ifBlank { media.getAttribute("container") }
            .lowercase()
        if (!ext.all(Char::isLetterOrDigit) || !com.hippo.ehviewer.library.isImageFileName("image.$ext")) continue
        val title = photo.getAttribute("title")
        val baseTitle = if (title.endsWith(".$ext", ignoreCase = true)) title.dropLast(ext.length + 1) else title
        val name = unique(baseTitle, ".$ext")
        items[name] = CatalogItem(
            name,
            url,
            false,
            plexMetadata = photo.plexMetadata(),
            location = ServerLocation.create("p", photo.getAttribute("ratingKey")),
            size = part.getAttribute("size").toLongOrNull() ?: 0,
            modified = photo.getAttribute("updatedAt").toLongOrNull()?.takeIf { it > 0 }?.times(1000L)
                ?: photo.getAttribute("addedAt").toLongOrNull()?.takeIf { it > 0 }?.times(1000L)
                ?: 0L,
            poster = resolve(photo.getAttribute("thumb")),
            plexPosterAbsent = photo.getAttribute("thumb").isBlank(),
        )
    }
    for (track in root.children("Track")) {
        val media = track.children("Media").firstOrNull() ?: continue
        val part = media.children("Part").firstOrNull() ?: continue
        val url = resolve(part.getAttribute("key")) ?: continue
        val albumArtist = track.getAttribute("grandparentTitle")
        val tags = CatalogMusic(
            artist = track.getAttribute("originalTitle").ifBlank { albumArtist },
            album = track.getAttribute("parentTitle"),
            albumArtist = albumArtist,
            number = track.getAttribute("index").toIntOrNull(),
            disc = track.getAttribute("parentIndex").toIntOrNull(),
            year = track.getAttribute("year").ifBlank { track.getAttribute("parentYear") },
            durationMs = track.getAttribute("duration").toLongOrNull() ?: 0L,
            path = part.getAttribute("file").mediaFilePath(),
        )
        val title = track.getAttribute("title")
        val container = part.getAttribute("container").ifBlank { media.getAttribute("container") }
        val extension = musicExtension(container, tags.path.ifBlank { url.encodedPath }, media.getAttribute("audioCodec")) ?: continue
        val name = unique(tags.trackLabel(title), ".$extension")
        val art = resolve(track.getAttribute("thumb")) ?: resolve(track.getAttribute("parentThumb"))
        items[name] = CatalogItem(
            name,
            url,
            false,
            location = ServerLocation.create("p", track.getAttribute("ratingKey"), album = track.getAttribute("parentRatingKey")),
            plexMetadata = track.plexMetadata(),
            plexRatingKey = track.getAttribute("ratingKey").toLongOrNull(),
            poster = art,
            plexPosterAbsent = track.getAttribute("thumb").isBlank() && track.getAttribute("parentThumb").isBlank(),
            size = part.getAttribute("size").toLongOrNull() ?: 0L,
            caption = CatalogCaption(
                title,
                tags.artist,
                poster = art != null,
                music = tags,
                relations = ServerItemRelations(
                    albumId = track.getAttribute("parentRatingKey"),
                    albumName = tags.album,
                    artistIds = listOfNotNull(track.getAttribute("grandparentRatingKey").takeIf(String::isNotBlank)),
                    artistName = tags.albumArtist,
                ),
            ),
        )
    }
    val endpoint = (catalogPath ?: base.encodedPath).trimEnd('/')
    val continuing = endpoint.endsWith(plexContinueWatchingUrl.encodedPath) || endpoint.endsWith("/library/onDeck")
    val videos = if (continuing) root.continueVideos() else root.children("Video")
    for (row in videos) {
        val id = if (continuing) row.videoId() else row.getAttribute("ratingKey").toLongOrNull()?.takeIf { it > 0 }
        val video = id?.let { details[it] }?.takeIf { it.playableMedia() != null } ?: row
        val media = video.playableMedia() ?: continue
        val title = video.getAttribute("title")
        val series = video.getAttribute("grandparentTitle")
        val episode = video.getAttribute("type") == "episode"
        val year = video.getAttribute("year")
        val code = if (episode) "S${video.getAttribute("parentIndex").padStart(2,'0')}E${video.getAttribute("index").padStart(2,'0')} " else ""
        val parts = media.children("Part").toList()
        for ((index, part) in parts.withIndex()) {
            val url = resolve(part.getAttribute("key")) ?: continue
            val extension = part.getAttribute("container").ifBlank { media.getAttribute("container") }
                .ifBlank { url.pathSegments.last().substringAfterLast('.', "mp4") }.lowercase().takeIf { it.matches(Regex("[a-z0-9]{1,10}")) } ?: "mp4"
            val label = code + title + if (parts.size > 1) " (${index + 1})" else ""
            val name = unique(
                when {
                    episode && series.isNotBlank() -> "$series - $label"
                    year.isNotBlank() -> "$label ($year)"
                    else -> label
                },
                ".$extension",
            )
            val streams = part.children("Stream").toList()
            val subtitles = streams.mapNotNull { stream ->
                if (stream.getAttribute("streamType") != "3") return@mapNotNull null
                val key = resolve(stream.getAttribute("key")) ?: return@mapNotNull null
                val extension = stream.getAttribute("codec").lowercase().let {
                    when (it) {
                        "subrip" -> "srt"
                        "webvtt" -> "vtt"
                        else -> it
                    }
                }
                if (extension !in setOf("srt", "ass", "ssa", "vtt", "ttml")) return@mapNotNull null
                PlexSubtitle(
                    key,
                    extension,
                    stream.getAttribute("languageTag").ifBlank { stream.getAttribute("languageCode") },
                    stream.getAttribute("title").ifBlank { stream.getAttribute("displayTitle") },
                    stream.getAttribute("id").toLongOrNull()?.takeIf { it > 0 }
                        ?: key.pathSegments.takeIf { it.size == 3 && it[0] == "library" && it[1] == "streams" }
                            ?.last()?.substringBefore('.')?.toLongOrNull()?.takeIf { it > 0 },
                )
            }
            items[name] = CatalogItem(
                name,
                url,
                false,
                plexKind = when (video.getAttribute("type")) {
                    "movie" -> PlexKind.Movie
                    "episode" -> PlexKind.Episode
                    else -> PlexKind.Video
                },
                caption = CatalogCaption(
                    label,
                    if (episode) series else year,
                    movie = true,
                    poster = resolve(video.getAttribute("thumb")) != null,
                    relations = if (episode) {
                        ServerItemRelations(
                            showId = video.getAttribute("grandparentRatingKey"),
                            showName = series,
                            seasonId = video.getAttribute("parentRatingKey"),
                            seasonName = video.getAttribute("parentTitle"),
                        )
                    } else {
                        null
                    },
                ),
                size = part.getAttribute("size").toLongOrNull() ?: 0L,
                modified = releaseDate(video.getAttribute("originallyAvailableAt")),
                plexKey = video.getAttribute("parentRatingKey"),
                episodeNumber = if (episode) video.getAttribute("index").toIntOrNull() else null,
                seasonNumber = if (episode) video.getAttribute("parentIndex").toIntOrNull() else null,
                plexMetadata = video.plexMetadata(media, part).let { info ->
                    info.copy(
                        viewOffsetMs = row.getAttribute("viewOffset").toLongOrNull() ?: info.viewOffsetMs,
                        lastViewedAtMs = row.plexMetadata().lastViewedAtMs.takeIf { it > 0 } ?: info.lastViewedAtMs,
                        libraryId = info.libraryId.ifBlank { row.getAttribute("librarySectionID") }
                            .ifBlank { root.getAttribute("librarySectionID") },
                    )
                },
                plexRatingKey = id,
                location = ServerLocation.create(
                    "p",
                    id?.toString(),
                    index,
                    partId = part.getAttribute("id").toLongOrNull()?.takeIf { it > 0 }
                        ?: url.pathSegments.takeIf { it.size >= 3 && it[0] == "library" && it[1] == "parts" }
                            ?.get(2)?.toLongOrNull()?.takeIf { it > 0 },
                ),
                plexPartIndex = index,
                plexSubtitles = subtitles.takeIf { streams.isNotEmpty() },
                poster = resolve(video.getAttribute("thumb")),
                plexPosterAbsent = video.getAttribute("thumb").isBlank(),
            )
        }
    }
    if (continuing) return null
    val total = root.getAttribute("totalSize").toIntOrNull() ?: return null
    val offset = root.getAttribute("offset").toIntOrNull() ?: 0
    val size = root.getAttribute("size").toIntOrNull() ?: return null
    require(offset == start && size >= 0 && total >= 0)
    return (offset + size).takeIf { it > start && it < total }
}
