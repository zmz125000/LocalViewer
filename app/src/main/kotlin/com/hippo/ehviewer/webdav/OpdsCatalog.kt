package com.hippo.ehviewer.webdav

import com.ehviewer.core.database.model.WebDavSourceEntity
import com.hippo.ehviewer.library.BrowseEntryRemote
import com.hippo.ehviewer.library.CatalogCaption
import com.hippo.ehviewer.library.DirPresence
import com.hippo.ehviewer.library.MediaLibrary
import com.hippo.ehviewer.library.NetworkFolderIndexCache
import com.hippo.ehviewer.library.PlexKind
import com.hippo.ehviewer.library.PlexMetadata
import com.hippo.ehviewer.library.RemoteChild
import com.hippo.ehviewer.library.ServerItemRelations
import com.hippo.ehviewer.library.ServerLocation
import com.hippo.ehviewer.library.isDocumentFileName
import com.hippo.ehviewer.library.serverLabel
import com.hippo.ehviewer.library.serverLibraryIndexPath
import com.hippo.ehviewer.ui.music.cacheServerAlbum
import java.io.IOException
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.w3c.dom.Element

// A local URL fragment keeps the source type in existing backups. Never sent to the server.
internal const val OPDS_MARKER = "#opds"
internal val WebDavSourceEntity.isOpds get() = baseUrl.endsWith(OPDS_MARKER)
internal val WebDavSourceEntity.opdsBaseUrl get() = normalizeOpdsScheme(baseUrl.substringBefore('#'))
private const val PAGE = "LVOPDSPAGENUMBER"
private const val PSE = "http://vaemendis.net/opds-pse/stream"
internal const val OPDS_COVER = ".opds-cover.jpg"
private const val OPDS_IMAGE = "http://opds-spec.org/image"
private const val ACQUIRE = "http://opds-spec.org/acquisition"

internal data class CatalogItem(
    val name: String,
    val url: HttpUrl,
    val folder: Boolean,
    val count: Int = 0,
    val extension: String = "jpg",
    val caption: CatalogCaption? = null,
    val size: Long = 0L,
    val modified: Long = 0L,
    val poster: HttpUrl? = null,
    val plexPosterAbsent: Boolean = false,
    val plexKind: PlexKind? = null,
    val plexKey: String = "",
    val plexMetadata: PlexMetadata? = null,
    val plexRatingKey: Long? = null,
    val serverItemId: String? = null,
    val mediaSourceId: String? = null,
    val plexPartIndex: Int = 0,
    val fileName: String = name,
    val plexSubtitles: List<PlexSubtitle>? = null,
    val collectionTags: Map<String, String> = emptyMap(),
    val musicFolder: Boolean = false,
    val musicAlbum: Boolean = false,
    val albumCount: Int? = null,
    val albumGenre: String? = null,
    val trackCount: Int? = null,
    val boxSet: Boolean = false,
    val library: MediaLibrary? = null,
    val location: ServerLocation? = null,
    val relations: ServerItemRelations? = null,
) {
    val address: String = location?.segment(name) ?: fileName
    val plexPartKey: String? get() = serverItemId?.let { "$it-0" } ?: plexRatingKey?.let { "$it-${location?.partToken ?: plexPartIndex}" }

    fun pages() = List(count) { "${(it + 1).toString().padStart(6, '0')}.$extension" }
    fun page(name: String): String {
        val index = name.substringBefore('.').toIntOrNull() ?: throw IOException("Invalid page")
        require(index in 1..count)
        return url.toString().replace(PAGE, (index - 1).toString())
    }

    fun entry(): BrowseEntryRemote = when {
        folder && fileName.startsWith("@playlist-") -> BrowseEntryRemote.Directory(
            name,
            relativeName = address,
            hasVideo = false,
            hasGallery = false,
            presence = DirPresence.Navigable,
            coverFileName = poster?.let { POSTER },
            plexMetadata = plexMetadata,
        )
        count > 0 -> BrowseEntryRemote.FolderGallery(name, name, count, coverFileName = if (poster != null) OPDS_COVER else "000001.$extension", imageFileNames = emptyList(), caption = caption)
        library != null -> BrowseEntryRemote.Directory(
            name,
            relativeName = address,
            hasVideo = library != MediaLibrary.Music && library != MediaLibrary.Photo,
            hasGallery = library == MediaLibrary.Photo,
            presence = DirPresence.Navigable,
            library = library,
            addedAtMs = plexMetadata?.addedAtMs ?: 0L,
            plexKind = plexKind.takeUnless { library == MediaLibrary.Music || library == MediaLibrary.Photo },
        )
        musicFolder -> BrowseEntryRemote.Directory(
            name,
            relativeName = address,
            hasVideo = false,
            hasGallery = false,
            presence = DirPresence.Navigable,
            coverFileName = poster?.let { POSTER },
            lastModifiedMs = modified,
            addedAtMs = plexMetadata?.addedAtMs ?: 0L,
            caption = CatalogCaption(
                name, "", poster = poster != null, musicAlbum = musicAlbum, musicArtist = !musicAlbum,
                albumCount = albumCount, trackCount = trackCount, genres = plexMetadata?.genres.orEmpty(), relations = relations,
            ),
        )
        caption?.music != null -> BrowseEntryRemote.RegularFile(name, fileName = address, size = size, addedAtMs = plexMetadata?.addedAtMs ?: 0L, lastModifiedMs = modified, caption = caption)
        folder -> BrowseEntryRemote.Directory(name, relativeName = address, plexKind = plexKind, hasVideo = plexKind != null, hasGallery = plexKind == null, hasDocument = plexKind == null, presence = DirPresence.Navigable, coverFileName = poster?.let { if (plexKind == null && location == null) OPDS_COVER else POSTER }, lastModifiedMs = modified, plexMetadata = plexMetadata)
        caption?.movie == true -> BrowseEntryRemote.VideoFile(name, fileName = address, plexKind = plexKind, size = size, lastModifiedMs = modified, caption = caption, plexMetadata = plexMetadata)
        name.endsWith(".cbz") || name.endsWith(".cbr") || name.endsWith(".zip") || isDocumentFileName(name) -> BrowseEntryRemote.ArchiveGallery(name, name, caption = caption)
        else -> BrowseEntryRemote.RegularFile(name, fileName = address, size = size, addedAtMs = plexMetadata?.addedAtMs ?: 0L, caption = caption)
    }
}

private data class Link(val href: String, val rel: String, val type: String, val count: Int = 0)

internal fun Element.children(tag: String) = sequence {
    var node = firstChild
    while (node != null) {
        if (node is Element && node.localName == tag) yield(node)
        node = node.nextSibling
    }
}

private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.content.orEmpty()
private fun JsonObject.rows(key: String) = (get(key) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

internal fun catalogXml(text: String): Element {
    require(!text.replace("\u0000", "").contains("<!DOCTYPE", true))
    val builder = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
    builder.setEntityResolver { _, _ -> throw IOException("External entity") }
    return builder.parse(org.xml.sax.InputSource(text.reader())).documentElement
}

internal fun parseOpds(base: HttpUrl, bytes: ByteArray): Map<String, CatalogItem> {
    val items = linkedMapOf<String, CatalogItem>()
    fun add(title: String, links: List<Link>, details: String = "", images: List<Link> = emptyList()) {
        val options = links.mapNotNull { link ->
            val streaming = link.rel == PSE && link.count in 1..100000 && "{pageNumber}" in link.href
            val href = link.href.replace("{pageNumber}", PAGE).replace("{maxWidth}", "8192")
            val url = base.resolveOpdsLink(href) ?: return@mapNotNull null
            val type = link.type.substringBefore(';').trim().lowercase()
            val ext = when (type) {
                "application/vnd.comicbook+zip", "application/x-cbz" -> "cbz"
                "application/vnd.comicbook-rar", "application/x-cbr" -> "cbr"
                "application/epub+zip" -> "epub"
                "application/pdf" -> "pdf"
                "application/zip" -> "zip"
                "text/plain" -> "txt"
                else -> url.pathSegments.last().substringAfterLast('.', "").lowercase()
            }
            val label = title.replace(Regex("""[\\/\p{Cc}]"""), " ").trim().trim('.').trim().take(180).ifEmpty { "OPDS" }
            when {
                streaming -> CatalogItem(label, url, true, link.count, type.substringAfter('/').takeIf { it in setOf("png", "webp", "avif") } ?: "jpg")
                (link.rel == ACQUIRE || link.rel == "$ACQUIRE/open-access") && ext in setOf("cbz", "cbr", "zip", "pdf", "epub", "txt") ->
                    CatalogItem(if (label.endsWith(".$ext", true)) label.dropLast(ext.length) + ext else "$label.$ext", url, false)
                link.rel == "next" || (link.rel in listOf("", "subsection", "alternate", "collection") && type in listOf("application/atom+xml", "application/opds+json", "")) -> CatalogItem(label, url, true)
                else -> null
            }
        }
        val item = options.firstOrNull { it.count > 0 } ?: options.firstOrNull { !it.folder } ?: options.firstOrNull() ?: return
        var name = item.name
        var i = 1
        while (name in items) {
            i++
            name = if (item.folder) "${item.name} ($i)" else "${item.name.substringBeforeLast('.')} ($i).${item.name.substringAfterLast('.')}"
        }
        val poster = links.asSequence()
            .filter { it.rel == "$OPDS_IMAGE/thumbnail" || it.rel == "http://opds-spec.org/thumbnail" }
            .firstNotNullOfOrNull { base.resolveOpdsLink(it.href) }
            ?: images.firstNotNullOfOrNull { base.resolveOpdsLink(it.href) }
            ?: links.asSequence().filter { it.rel == OPDS_IMAGE }.firstNotNullOfOrNull { base.resolveOpdsLink(it.href) }
        items[name] = item.copy(
            name = name,
            fileName = name,
            poster = poster,
            caption = if (details.isBlank() && poster == null) null else CatalogCaption(title.trim(), details, poster = poster != null),
        )
    }
    val text = bytes.decodeToString().removePrefix("\uFEFF").trimStart()
    if (text.startsWith("{")) {
        val root = Json.parseToJsonElement(text) as JsonObject
        fun JsonObject.link(default: String = "") = Link(text("href"), text("rel").ifEmpty { default }, text("type"))
        require(root.keys.any { it in listOf("navigation", "publications", "groups", "metadata") })
        for (group in listOf(root) + root.rows("groups")) {
            for (nav in group.rows("navigation")) add(nav.text("title"), listOf(nav.link("subsection")))
            for (book in group.rows("publications")) {
                val meta = book["metadata"] as? JsonObject ?: continue
                val authors = when (val author = meta["author"]) {
                    is JsonObject -> author.text("name")
                    is JsonArray -> author.joinToString(", ") { (it as? JsonObject)?.text("name") ?: (it as? JsonPrimitive)?.content.orEmpty() }
                    else -> meta.text("author")
                }
                val series = (meta["belongsTo"] as? JsonObject)?.get("series")
                val groupInfo = (series as? JsonObject) ?: (series as? JsonArray)?.firstOrNull() as? JsonObject
                val details = listOfNotNull(authors, groupInfo?.text("name"), groupInfo?.text("position")?.takeIf { it.isNotBlank() }?.let { "#$it" }).filter { it.isNotBlank() }.joinToString(" · ")
                add(meta.text("title"), book.rows("links").map { it.link() }, details, book.rows("images").map { it.link() })
            }
        }
        root.rows("links").filter { it.text("rel") == "next" }.forEach { add("Next →", listOf(it.link())) }
    } else {
        val root = catalogXml(text)
        require(root.localName == "feed" || root.localName == "entry")
        fun Element.link() = Link(getAttribute("href"), getAttribute("rel"), getAttribute("type"), getAttributeNS("http://vaemendis.net/opds-pse/ns", "count").toIntOrNull() ?: 0)
        val books = if (root.localName == "entry") sequenceOf(root) else root.children("entry")
        for (book in books) {
            val authors = book.children("author").mapNotNull { it.children("name").firstOrNull()?.textContent?.trim() }.joinToString(", ")
            val series = book.children("series").firstOrNull()?.textContent ?: book.children("Series").firstOrNull()?.textContent
            val number = book.children("number").firstOrNull()?.textContent ?: book.children("Number").firstOrNull()?.textContent
            val details = listOfNotNull(authors, series, number?.let { "#$it" }).filter { it.isNotBlank() }.joinToString(" · ")
            add(book.children("title").firstOrNull()?.textContent.orEmpty(), book.children("link").map { it.link() }.toList(), details)
        }
        root.children("link").filter { it.getAttribute("rel") == "next" }.forEach { add("Next →", listOf(it.link())) }
    }
    return items
}

internal fun musicFilterSegment(kind: String, key: String, title: String): String {
    val label = title.replace('/', ' ').replace('\\', ' ').filterNot(Char::isISOControl).trim()
    return "@$kind-${key.encodeToByteArray().toHexString()}~$label"
}

internal enum class ServerMusicView(val segment: String) {
    Albums("@albums"),
    Artists(""),
    Tracks("@tracks"),
    Genres("@genres"),
    Playlists("@playlists"),
    ;

    fun path(library: String) = listOf(library, segment).filter(String::isNotEmpty)

    companion object {
        fun forPath(parts: List<String>): ServerMusicView? = when (parts.size) {
            1 -> Artists
            2 -> entries.firstOrNull { it.segment == parts.last() }
            else -> null
        }
    }
}

internal fun WebDavSourceEntity.musicViews(): List<ServerMusicView> = if (isPlex || isNavidrome) ServerMusicView.entries else listOf(ServerMusicView.Albums, ServerMusicView.Artists, ServerMusicView.Tracks)

private fun Map<String, CatalogItem>.findLocation(segment: String): CatalogItem? {
    val ref = ServerLocation.parse(segment) ?: return get(segment) ?: if (segment.startsWith("@playlist-")) {
        values.firstOrNull { it.address.substringBefore('~') == segment.substringBefore('~') }
    } else {
        null
    }
    val byName = get(segment.substringAfterLast('/').serverLabel())
    if (byName?.location?.identity == ref.identity) return byName
    return values.firstOrNull { it.location?.identity == ref.identity }
}

private fun CatalogItem.musicView(source: WebDavSourceEntity, view: ServerMusicView): CatalogItem {
    val albums = view == ServerMusicView.Albums || view == ServerMusicView.Genres
    val endpoint = if (view == ServerMusicView.Playlists && source.isPlex) {
        plexCatalogOrigin.resolve("playlists?playlistType=audio")!!.newBuilder()
    } else if (source.isNavidrome) {
        source.navidromeMusicUrl(view, serverItemId).newBuilder()
    } else if (source.isPlex) {
        url.newBuilder().setQueryParameter("type", if (albums) "9" else "10")
    } else {
        source.finItems(requireNotNull(serverItemId)).newBuilder()
            .addQueryParameter("Recursive", "true")
            .addQueryParameter("IncludeItemTypes", if (albums) "MusicAlbum" else "Audio")
    }
    return copy(name = view.segment, fileName = view.segment, url = endpoint.build(), library = null, location = null)
}

internal val remoteCatalog = OpdsCatalog(onAlbum = ::cacheServerAlbum, onListing = ::syncListingProgress, persistRootFeeds = true, posterMarkers = PlexPosterMarkers) { source, password, url -> WebDavClient.fetchCatalog(source, password, url) }

internal val videoLibraries = setOf(MediaLibrary.Movie, MediaLibrary.TV, MediaLibrary.Video)
internal const val SERVER_HISTORY_LIMIT = 100
internal const val LATEST_VIDEO_LIMIT = 30

internal class OpdsCatalog(
    private val onAlbum: suspend (WebDavSourceEntity, String, List<CatalogItem>) -> Unit = { _, _, _ -> },
    private val onListing: suspend (WebDavSourceEntity, String, Collection<CatalogItem>) -> Unit = { _, _, _ -> },
    private val persistRootFeeds: Boolean = false,
    private val posterMarkers: PlexPosterMarkers? = null,
    private val fetch: suspend (WebDavSourceEntity, String, HttpUrl) -> Map<String, CatalogItem>,
) {
    private val collections = SeriesCollections(fetch)
    private val locks = Array(16) { Mutex() }
    private val cache = LinkedHashMap<Pair<String, String>, Map<String, CatalogItem>>(32, 0.75f, true)

    // Album thumbnails can churn through the ordinary 48-folder cache before
    // the user gets back to the root. Retain only the rendered feed rows here.
    private val rootRows = LinkedHashMap<Pair<String, String>, List<BrowseEntryRemote>>(16, 0.75f, true)

    fun cachedLibrary(source: WebDavSourceEntity, name: String): MediaLibrary? = synchronized(cache) {
        cache[WebDavGateway.sourceConfigKey(source) to ""]?.findLocation(name)?.library
    }

    fun invalidate(source: WebDavSourceEntity) {
        collections.invalidate(source)
        synchronized(cache) {
            cache.keys.removeAll { it.first.startsWith("${source.id}|") }
            rootRows.keys.removeAll { it.first.startsWith("${source.id}|") }
        }
    }

    private suspend fun feed(
        source: WebDavSourceEntity,
        password: String,
        dir: String,
        refresh: Boolean = false,
        allEpisodesUrl: HttpUrl? = null,
        latestUrl: HttpUrl? = null,
    ): Map<String, CatalogItem> {
        require(dir.count { it == '/' } < 100)
        val config = WebDavGateway.sourceConfigKey(source)
        val episodesKey = config to (dir + Char.MIN_VALUE)
        val key = if (allEpisodesUrl == null) config to dir else episodesKey
        if (!refresh) synchronized(cache) { cache[key] }?.let { return it }
        val metadataId = if (source.isVideoServer) metadataId(source, dir) else null
        var album = false
        val parts = dir.split('/')
        val genreView = parts.getOrNull(1) == ServerMusicView.Genres.segment && parts.size in 2..3
        var selectedGenre: String? = null
        val url = latestUrl ?: allEpisodesUrl ?: if (dir.isEmpty() && source.isNavidrome) {
            source.finRoot.resolve("rest/getMusicFolders.view")!!
        } else if (dir.isEmpty()) {
            val base = if (source.isVideoServer) plexCatalogOrigin else source.opdsBaseUrl.toHttpUrl()
            if (source.isFin) {
                source.finRoot.resolve("Users/${source.finUser}/Views")!!
            } else if (source.isVideoServer) {
                base.newBuilder().addPathSegments("library/sections").build()
            } else {
                base
            }
        } else if (metadataId != null) {
            if (source.isFin) {
                source.finRoot.resolve("Users/${source.finUser}/Items/$metadataId")!!
            } else {
                plexCatalogOrigin.newBuilder().addPathSegments("library/metadata/$metadataId").build()
            }
        } else {
            val parent = item(source, password, dir)
            require(parent.folder && parent.count == 0)
            album = parent.musicAlbum
            selectedGenre = parent.albumGenre
            parent.url
        }
        val scopedAlbums = if (source.isNavidrome && url.pathSegments.last() == "getArtist.view") {
            val library = dir.substringBefore('/').takeIf { ServerLocation.parse(it)?.service == "nl" }
            library?.let {
                feed(source, password, ServerMusicView.Albums.path(it).joinToString("/")).values.mapNotNullTo(hashSetOf()) { it.location?.id }
            }
        } else {
            null
        }
        val genreAlbums = if (genreView) {
            feed(source, password, ServerMusicView.Albums.path(parts.first()).joinToString("/"), refresh)
        } else {
            null
        }
        return locks[key.hashCode() and 15].withLock {
            if (!refresh) synchronized(cache) { cache[key] }?.let { return it }
            val fetched = when {
                genreAlbums == null -> fetch(source, password, url)
                selectedGenre != null -> genreAlbums.filterValues { selectedGenre in it.plexMetadata?.genres.orEmpty() }
                else -> genreAlbums.values.flatMap { it.plexMetadata?.genres.orEmpty() }.distinct().associate { genre ->
                    val segment = musicFilterSegment("genre", genre, genre)
                    segment to CatalogItem(genre, url, folder = true, fileName = segment, albumGenre = genre)
                }
            }
            val result = if (scopedAlbums == null) fetched else fetched.filterValues { it.location?.id in scopedAlbums }
            if (source.isMediaServer && metadataId == null && latestUrl == null && dir != PLEX_CONTINUE_WATCHING) {
                onListing(source, dir, result.values)
            }
            if (album) onAlbum(source, dir, result.values.toList())
            val rootVideoRows = if (source.isVideoServer && (dir == PLEX_CONTINUE_WATCHING || latestUrl != null)) {
                rootVideoRows(dir, result.values)
            } else {
                null
            }
            val rootKey = config to rootFeedCachePath(dir)
            if (persistRootFeeds && rootVideoRows != null && synchronized(cache) { rootRows[rootKey] != rootVideoRows }) {
                NetworkFolderIndexCache.saveServerListing(source.id, config, rootFeedCachePath(dir), rootVideoRows)
            }
            if (refresh && source.isFin && result.values.any { it.plexKind == PlexKind.Season }) {
                collections.invalidate(source)
            }
            synchronized(cache) {
                if (refresh) {
                    for (album in result.values) {
                        if (album.musicAlbum) {
                            cache.remove(config to WebDavGateway.joinRelative(dir, album.name))
                            cache.remove(config to WebDavGateway.joinRelative(dir, album.address))
                        }
                    }
                }
                cache[key] = result
                if (rootVideoRows != null) {
                    rootRows[rootKey] = rootVideoRows
                    if (rootRows.size > 64) rootRows.remove(rootRows.keys.first())
                }
                if (refresh && allEpisodesUrl == null) cache.remove(episodesKey)
                if (cache.size > 48) cache.remove(cache.keys.first())
            }
            result
        }
    }

    private fun metadataId(source: WebDavSourceEntity, dir: String): String? {
        if (!dir.startsWith("$PLEX_CONTINUE_WATCHING/")) return null
        val key = dir.substringAfter('/')
        val part = key.substringAfterLast('-', "")
        val validPart = if (source.isPlex && part.startsWith("id")) {
            (part.removePrefix("id").toLongOrNull() ?: 0) > 0
        } else {
            (part.toIntOrNull() ?: -1) >= 0
        }
        if (!validPart) return null
        val id = key.substringBeforeLast('-')
        return id.takeIf { if (source.isFin) it.matches(Regex("[a-zA-Z0-9_-]{1,128}")) else (it.toLongOrNull() ?: 0) > 0 }
    }

    internal suspend fun item(source: WebDavSourceEntity, password: String, path: String): CatalogItem {
        if (source.isVideoServer && path == PLEX_CONTINUE_WATCHING) {
            val url = if (source.isFin) source.finRoot.resolve("Users/${source.finUser}/Items/Resume?MediaTypes=Video")!! else plexContinueWatchingUrl
            return CatalogItem(path, url, folder = true, plexKind = PlexKind.Video)
        }
        val dir = path.substringBeforeLast('/', "")
        if (source.isVideoServer && metadataId(source, dir) != null) {
            // A history row must still open after its video leaves the hub.
            val key = dir.substringAfterLast('/')
            val cached = synchronized(cache) {
                cache[WebDavGateway.sourceConfigKey(source) to PLEX_CONTINUE_WATCHING]?.values?.firstOrNull { it.plexPartKey == key }
            }
            return cached ?: feed(source, password, dir).values.firstOrNull { it.plexPartKey == key }
                ?: throw IOException("Missing Plex video")
        }
        if (source.isMediaServer && dir.isNotEmpty() && '/' !in dir) {
            val view = source.musicViews().firstOrNull { it.segment == path.substringAfterLast('/') }
            if (view != null) {
                val library = item(source, password, dir)
                if (library.library == MediaLibrary.Music) return library.musicView(source, view)
            }
        }
        val name = path.substringAfterLast('/')
        val ref = if (source.isMediaServer) ServerLocation.parse(name) else null
        if (ref != null) {
            // A stale title must never select another item. On a cold open the original
            // library or parent may no longer exist, so resolve the item itself by ID.
            val matchesService = when (source.baseUrl.mediaServer) {
                MediaServer.Plex -> ref.service == "p" || ref.service == "pl"
                MediaServer.Jellyfin -> ref.service == "j"
                MediaServer.Emby -> ref.service == "e"
                MediaServer.Navidrome -> ref.service in setOf("n", "nl")
                else -> false
            }
            if (!matchesService) throw IOException("Media service changed")
            val config = WebDavGateway.sourceConfigKey(source)
            val cached = synchronized(cache) { cache[config to dir] }
            cached?.findLocation(name)?.let { return it }
            if (source.isNavidrome) {
                if (ref.service == "nl") {
                    return feed(source, password, "").findLocation(name) ?: throw IOException("Missing Navidrome library")
                }
                if (dir == NAVIDROME_ALBUMS_BY_ID || dir.endsWith("/${ServerMusicView.Albums.segment}") || dir.split("/").getOrNull(1) == ServerMusicView.Genres.segment) {
                    return CatalogItem(name.serverLabel(), source.navidromeAlbumUrl(ref.id), folder = true, musicAlbum = true, location = ref)
                }
                if (dir.endsWith("/${ServerMusicView.Tracks.segment}") || ref.album.isNotEmpty()) {
                    val url = source.finRoot.resolve("rest/getSong.view")!!.newBuilder().addQueryParameter("id", ref.id).build()
                    return fetch(source, password, url).findLocation(name) ?: throw IOException("Missing Navidrome track")
                }
                return feed(source, password, dir).findLocation(name) ?: throw IOException("Missing Navidrome item")
            }
            if (ref.service == "pl") {
                return feed(source, password, "").findLocation(name) ?: throw IOException("Missing media library")
            }
            if (dir.isEmpty() && source.isFin) feed(source, password, "").findLocation(name)?.let { return it }
            val direct = "$PLEX_CONTINUE_WATCHING/${ref.id}-${ref.partToken}"
            return feed(source, password, direct).findLocation(name) ?: throw IOException("Missing server item")
        }
        feed(source, password, dir).findLocation(name)?.let { return it }
        // Older Jellyfin and Emby histories can point directly from the library to an album.
        if (source.isFin && dir.isNotEmpty() && '/' !in dir && item(source, password, dir).library == MediaLibrary.Music) {
            val albums = ServerMusicView.Albums.path(dir).joinToString("/")
            feed(source, password, albums)[name]?.let { return it }
        }
        throw IOException("Missing catalog entry")
    }

    suspend fun plexSubtitles(source: WebDavSourceEntity, password: String, path: String): List<PlexSubtitle> {
        val file = item(source, password, path)
        file.plexSubtitles?.let { return it }
        val key = file.plexPartKey ?: return emptyList()
        return feed(source, password, "$PLEX_CONTINUE_WATCHING/$key").values
            .firstOrNull { it.plexPartKey == key }?.plexSubtitles.orEmpty()
    }

    suspend fun readUrl(source: WebDavSourceEntity, password: String, path: String): String {
        val dir = path.substringBeforeLast('/', "")
        if (dir.isNotEmpty()) {
            val name = path.substringAfterLast('/')
            if (source.isVideoServer && name.startsWith(PLEX_SUBTITLE_PREFIX)) {
                val selector = name.removePrefix(PLEX_SUBTITLE_PREFIX)
                val subtitles = plexSubtitles(source, password, dir)
                val subtitle = if (selector.startsWith("id")) {
                    val id = selector.removePrefix("id").toLongOrNull() ?: throw IOException("Invalid server subtitle")
                    subtitles.firstOrNull { it.streamId == id }
                } else {
                    val index = selector.toIntOrNull() ?: throw IOException("Invalid server subtitle")
                    subtitles.getOrNull(index)
                }
                return subtitle?.url?.toString() ?: throw IOException("Missing server subtitle")
            }
            if (source.isMediaServer && (name == POSTER || !source.isPlex && name == OPDS_COVER)) {
                if (source.isNavidrome && dir.substringBeforeLast('/') == NAVIDROME_ALBUMS_BY_ID) {
                    val album = requireNotNull(ServerLocation.parse(dir)).also { require(it.service == "n") }
                    return source.finRoot.resolve("rest/getCoverArt.view")!!.newBuilder()
                        .addQueryParameter("id", album.id).addQueryParameter("size", "600").build().toString()
                }
                if (source.isPlex && posterMarkers?.contains(source, dir) == true) {
                    val parent = dir.substringBeforeLast('/', "")
                    val cached = synchronized(cache) { cache[WebDavGateway.sourceConfigKey(source) to parent] }
                    val poster = cached?.findLocation(dir.substringAfterLast('/'))?.poster
                    return poster?.toString() ?: throw IOException("Plex item has no artwork")
                }
                val item = item(source, password, dir)
                if (source.isPlex && item.plexPosterAbsent) posterMarkers?.record(source, dir)
                return item.poster?.toString() ?: throw IOException("Missing server artwork")
            }
            if (!source.isMediaServer) {
                val parent = item(source, password, dir)
                if (name == OPDS_COVER) return requireNotNull(parent.poster).toString()
                if (parent.count > 0) return parent.page(name)
            }
        }
        val file = item(source, password, path)
        require(!file.folder)
        return file.url.toString()
    }

    suspend fun plexResumePosition(source: WebDavSourceEntity, password: String, path: String): Int {
        if (!source.isVideoServer || !path.startsWith("$PLEX_CONTINUE_WATCHING/")) return 0
        return item(source, password, path).plexMetadata?.viewOffsetMs?.coerceIn(0, Int.MAX_VALUE.toLong())?.toInt() ?: 0
    }

    suspend fun list(source: WebDavSourceEntity, password: String, dir: String, refresh: Boolean): List<CatalogItem> {
        if (source.isVideoServer) {
            val metadataId = metadataId(source, dir)
            val items = feed(source, password, dir, refresh).values
            return when {
                dir == PLEX_CONTINUE_WATCHING -> items.map {
                    val key = it.plexPartKey
                    if (key == null) it else it.copy(fileName = "$key/${it.name}")
                }
                metadataId != null -> items.filter { it.plexPartKey == dir.substringAfterLast('/') }
                else -> items.toList()
            }
        }
        if (dir.isNotEmpty()) {
            val parent = item(source, password, dir)
            if (parent.count > 0) return parent.pages().map { CatalogItem(it, parent.url, false) }
        }
        return feed(source, password, dir, refresh).values.toList()
    }

    private fun rootFeedDir(library: String?) = if (library == null) PLEX_CONTINUE_WATCHING else "$library/@latest"

    private fun rootVideoRows(dir: String, items: Collection<CatalogItem>): List<BrowseEntryRemote.VideoFile> {
        val rows = items.mapNotNull { item ->
            if (item.location == null) return@mapNotNull null
            val video = item.entry() as? BrowseEntryRemote.VideoFile ?: return@mapNotNull null
            video.copy(fileName = "$dir/${video.fileName}")
        }
        if (dir != PLEX_CONTINUE_WATCHING) return rows
        return rows.distinctBy { ServerLocation.parse(it.fileName)?.identity ?: it.fileName }.take(SERVER_HISTORY_LIMIT)
    }

    // Seed Compose with the last successful refresh for each visible library. A missing
    // feed and a successfully refreshed empty feed have different meanings.
    fun cachedRootEntries(source: WebDavSourceEntity, libraries: List<String?>): Map<String?, List<BrowseEntryRemote>> {
        val config = WebDavGateway.sourceConfigKey(source)
        return buildMap {
            for (library in libraries) {
                val dir = rootFeedDir(library)
                val rows = synchronized(cache) { rootRows[config to rootFeedCachePath(dir)] } ?: continue
                put(library, rows)
            }
        }
    }

    suspend fun loadCachedRootEntries(source: WebDavSourceEntity, libraries: List<String?>): Map<String?, List<BrowseEntryRemote>> {
        val config = WebDavGateway.sourceConfigKey(source)
        val memory = cachedRootEntries(source, libraries)
        return buildMap {
            putAll(memory)
            for (library in libraries) {
                if (library in memory) continue
                val dir = rootFeedDir(library)
                val key = rootFeedCachePath(dir)
                val rows = NetworkFolderIndexCache.loadWebDav(source.id, config, key)
                    ?: if (key != "@server-root-feed/$dir") NetworkFolderIndexCache.loadWebDav(source.id, config, "@server-root-feed/$dir") else null
                if (rows == null) continue
                val stored = synchronized(cache) {
                    val existing = rootRows[config to key]
                    if (existing != null) {
                        existing
                    } else {
                        rootRows[config to key] = rows
                        if (rootRows.size > 64) rootRows.remove(rootRows.keys.first())
                        rows
                    }
                }
                put(library, stored)
            }
        }
    }

    private fun rootFeedCachePath(dir: String) = "@server-root-feed/${serverLibraryIndexPath(dir)}"

    suspend fun rootAlbums(source: WebDavSourceEntity, password: String, feed: NavidromeAlbumFeed): List<BrowseEntryRemote.Directory> {
        require(source.isNavidrome)
        val config = WebDavGateway.sourceConfigKey(source)
        val path = rootFeedCachePath(rootFeedDir(feed.type))
        val key = config to path
        return locks[key.hashCode() and 15].withLock {
            val rows = fetch(source, password, source.navidromeAlbumFeedUrl(feed)).values.asSequence()
                .filter { it.location != null && it.musicAlbum }
                .distinctBy { it.location?.id }
                .map { it.entry() as BrowseEntryRemote.Directory }
                .toList()
            if (synchronized(cache) { rootRows[key] != rows }) {
                if (persistRootFeeds) NetworkFolderIndexCache.saveServerListing(source.id, config, path, rows)
                synchronized(cache) {
                    rootRows[key] = rows
                    if (rootRows.size > 64) rootRows.remove(rootRows.keys.first())
                }
            }
            rows
        }
    }

    suspend fun historyVideos(source: WebDavSourceEntity, password: String): List<BrowseEntryRemote.VideoFile> {
        require(source.isVideoServer)
        val url = item(source, password, PLEX_CONTINUE_WATCHING).url
        val request = if (source.isPlex) url.newBuilder().setQueryParameter("count", SERVER_HISTORY_LIMIT.toString()).build() else url
        val items = feed(source, password, PLEX_CONTINUE_WATCHING, refresh = true, latestUrl = request)
        val rows = rootVideoRows(PLEX_CONTINUE_WATCHING, items.values)
        if (rows.none { !it.plexMetadata?.libraryId.isNullOrBlank() }) return rows
        val libraries = feed(source, password, "").values.filter { it.library != null }.associateBy { it.location?.id }
        return rows.map { row ->
            val library = libraries[row.plexMetadata?.libraryId] ?: return@map row
            val file = row.fileName.substringAfterLast('/')
            val parents = videoParentSegments(row)
            row.copy(fileName = (listOf(library.address) + parents + file).joinToString("/"))
        }
    }

    suspend fun rootVideos(source: WebDavSourceEntity, password: String, library: String?): List<BrowseEntryRemote.VideoFile> {
        require(source.isVideoServer)
        val dir = rootFeedDir(library)
        val url = library?.let {
            val section = item(source, password, it)
            require(section.library in videoLibraries)
            if (source.isFin) {
                source.finItems(requireNotNull(section.serverItemId)).newBuilder()
                    .setQueryParameter("SortBy", "DateCreated")
                    .addQueryParameter("SortOrder", "Descending")
                    .addQueryParameter("Recursive", "true")
                    .addQueryParameter("IncludeItemTypes", "Movie,Episode,Video,MusicVideo")
                    .build()
            } else {
                section.url.newBuilder()
                    .addQueryParameter("sort", "addedAt:desc")
                    .apply { if (section.library == MediaLibrary.TV) addQueryParameter("type", "4") }
                    .build()
            }
        }
        val items = feed(source, password, dir, refresh = true, latestUrl = url)
        val key = WebDavGateway.sourceConfigKey(source) to rootFeedCachePath(dir)
        return synchronized(cache) { rootRows[key] }?.filterIsInstance<BrowseEntryRemote.VideoFile>() ?: rootVideoRows(dir, items.values)
    }

    suspend fun seriesCollections(source: WebDavSourceEntity, password: String, dir: String): List<SeriesCollection> {
        if (!source.isVideoServer || dir.isEmpty()) return emptyList()
        val parent = dir.substringBeforeLast('/', "")
        val siblings = feed(source, password, parent)
        val current = siblings.findLocation(dir.substringAfterLast('/')) ?: return emptyList()
        if (current.plexKind != PlexKind.Show || current.plexKey.isBlank()) return emptyList()
        val section = if (source.isPlex && parent.isNotEmpty()) item(source, password, parent).url.takeIf { it.encodedPath.endsWith("/all") } else null
        return collections.related(source, password, current, siblings.values, section, parent) { missing ->
            val found = mutableMapOf<String, SeriesLink>()
            for (library in feed(source, password, "").values) {
                if (library.library != MediaLibrary.TV || library.address == parent || library.name == parent) continue
                for (show in feed(source, password, library.name).values) {
                    if (show.plexKind == PlexKind.Show && show.plexKey in missing) {
                        found[show.plexKey] = SeriesLink(library.address, show.entry() as BrowseEntryRemote.Directory)
                    }
                }
                if (found.size == missing.size) break
            }
            found
        }
    }

    // Series and album rows only describe the group. Fetch the played children in
    // playback order without walking every season or album.
    internal suspend fun recentLibraryProgress(source: WebDavSourceEntity, password: String, dir: String) {
        val library = item(source, password, dir)
        val type = when (library.library) {
            MediaLibrary.TV -> "4"
            MediaLibrary.Music -> "10"
            else -> return
        }
        val url = library.url.newBuilder()
            .setQueryParameter("type", type)
            .setQueryParameter("sort", "lastViewedAt:desc")
            .build()
        val rows = fetch(source, password, url)
        val path = if (library.library == MediaLibrary.Music) "$dir/@tracks" else dir
        onListing(source, path, rows.values)
    }

    internal suspend fun recentLibrarySeries(source: WebDavSourceEntity, password: String, dir: String): List<BrowseEntryRemote> {
        val library = item(source, password, dir)
        require(library.library == MediaLibrary.TV)
        val query = if (source.isFin) {
            library.url.newBuilder().setQueryParameter("SortBy", "DateCreated").setQueryParameter("SortOrder", "Descending")
        } else {
            library.url.newBuilder().setQueryParameter("type", "2").setQueryParameter("sort", "addedAt:desc")
        }
        return fetch(source, password, query.build()).values.filter { it.plexKind == PlexKind.Show }.map { it.entry() }
    }

    suspend fun libraryEpisodes(
        source: WebDavSourceEntity,
        password: String,
        dir: String,
        refresh: Boolean,
        recentOnly: Boolean = false,
    ): List<BrowseEntryRemote.VideoFile> {
        val library = item(source, password, dir)
        require(library.library == MediaLibrary.TV)
        val url = if (source.isFin) {
            source.finItems(requireNotNull(library.serverItemId), episodes = true)
        } else {
            library.url.newBuilder().setQueryParameter("type", "4").build()
        }
        val items = if (recentOnly) {
            val query = url.newBuilder().apply {
                if (source.isFin) {
                    setQueryParameter("SortBy", "DateCreated")
                    setQueryParameter("SortOrder", "Descending")
                } else {
                    setQueryParameter("sort", "addedAt:desc")
                }
            }.build()
            fetch(source, password, query).also { onListing(source, dir, it.values) }
        } else {
            feed(source, password, dir, refresh = refresh, allEpisodesUrl = url)
        }
        return items.values.mapNotNull { item ->
            if (item.plexKind != PlexKind.Episode) return@mapNotNull null
            val entry = item.entry() as? BrowseEntryRemote.VideoFile ?: return@mapNotNull null
            entry.copy(fileName = (videoParentSegments(entry) + entry.fileName).joinToString("/"))
        }
    }

    internal suspend fun seasonPathForEpisode(source: WebDavSourceEntity, password: String, path: String): String? {
        val episode = item(source, password, path)
        if (episode.plexKind != PlexKind.Episode) return null
        val entry = episode.entry() as? BrowseEntryRemote.VideoFile ?: return null
        val parents = videoParentSegments(entry)
        val seasonId = entry.caption?.relations?.seasonId.orEmpty()
        val existingParent = path.substringBeforeLast('/', "")
        if (seasonId.isNotEmpty() && ServerLocation.parse(existingParent)?.id == seasonId) return existingParent
        val season = ServerLocation.create(episode.location?.service.orEmpty(), seasonId) ?: return null
        val namedSeason = season.segment(entry.caption?.relations?.seasonName.orEmpty().replace('/', ' ').replace('\\', ' ').filterNot(Char::isISOControl))
        val libraryId = entry.plexMetadata?.libraryId
        val root = if (source.isPlex && !libraryId.isNullOrEmpty()) {
            val ref = ServerLocation.create("pl", libraryId)
            ref?.let { library ->
                feed(source, password, "").values.firstOrNull { it.location?.identity == library.identity }?.address
            }
        } else {
            null
        }
        return (listOfNotNull(root) + parents.ifEmpty { listOf(namedSeason) }).joinToString("/")
    }

    internal fun videoParentSegments(entry: BrowseEntryRemote.VideoFile): List<String> {
        val service = ServerLocation.parse(entry.fileName)?.service ?: return emptyList()
        val relations = entry.caption?.relations ?: return emptyList()
        fun folder(id: String, title: String): String? = ServerLocation.create(service, id)?.segment(
            title.replace('/', ' ').replace('\\', ' ').filterNot(Char::isISOControl).trim(),
        )
        val show = folder(relations.showId, relations.showName) ?: return emptyList()
        return listOfNotNull(show, folder(relations.seasonId, relations.seasonName))
    }

    /** The series feed and its episode feed share the server's season IDs. */
    suspend fun seriesEpisodes(source: WebDavSourceEntity, password: String, dir: String): List<BrowseEntryRemote.VideoFile>? {
        if (!source.isVideoServer || dir.isEmpty()) return null
        val series = item(source, password, dir).takeIf { it.plexKind == PlexKind.Show } ?: return null
        val showId = series.plexKey
        if (!source.isFin && showId.toLongOrNull() == null) return null
        val seasons = feed(source, password, dir).values
            .filter { it.plexKind == PlexKind.Season && it.plexKey.isNotEmpty() }
            .associateBy { it.plexKey }
        val url = if (source.isFin) source.finItems(showId, episodes = true) else plexCatalogOrigin.newBuilder().addPathSegments("library/metadata/$showId/allLeaves").build()
        val episodes = feed(source, password, dir, allEpisodesUrl = url).values
            .filter { it.plexKind == PlexKind.Episode }
            .groupBy { it.plexKey }
        val config = WebDavGateway.sourceConfigKey(source)
        return buildList {
            for ((id, season) in seasons) {
                val items = episodes[id] ?: continue
                val seasonPath = WebDavGateway.joinRelative(dir, season.address)
                synchronized(cache) {
                    cache[config to seasonPath] = items.associateBy { it.name }
                    if (cache.size > 48) cache.remove(cache.keys.first())
                }
                for (episode in items) {
                    val entry = episode.entry() as BrowseEntryRemote.VideoFile
                    add(entry.copy(fileName = WebDavGateway.joinRelative(season.address, entry.fileName)))
                }
            }
        }
    }

    suspend fun pages(source: WebDavSourceEntity, password: String, dir: String) = item(source, password, dir).pages()

    suspend fun children(source: WebDavSourceEntity, password: String, dir: String) = list(source, password, dir, false).map {
        RemoteChild(it.address, it.folder, size = it.size, lastModifiedMs = it.modified, readOnly = true, mediaEntry = if (source.isMediaServer) it.entry() else null)
    }
}
