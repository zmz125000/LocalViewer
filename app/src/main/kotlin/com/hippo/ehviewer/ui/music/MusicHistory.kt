package com.hippo.ehviewer.ui.music

import com.ehviewer.core.database.model.ProgressInfo
import com.ehviewer.core.database.model.WebDavSourceEntity
import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.model.GalleryInfo
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.backup.RESTORED_MUSIC_ALBUM
import com.hippo.ehviewer.library.HISTORY_FILE_CATEGORY_MUSIC
import com.hippo.ehviewer.library.HistoryHidePersist
import com.hippo.ehviewer.library.HistoryPage
import com.hippo.ehviewer.library.HistoryThumbKey
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.LocalHistoryTarget
import com.hippo.ehviewer.library.LocalLibrary
import com.hippo.ehviewer.library.NetworkFolderIndexCache
import com.hippo.ehviewer.library.NetworkFolderIndexCache.MusicFolderKey
import com.hippo.ehviewer.library.ServerLocation
import com.hippo.ehviewer.library.UsbVolumes
import com.hippo.ehviewer.library.connectedHistoryRows
import com.hippo.ehviewer.library.historyPages
import com.hippo.ehviewer.library.listBrowseChildrenRaw
import com.hippo.ehviewer.library.naturalCompare
import com.hippo.ehviewer.library.serverLabel
import com.hippo.ehviewer.smb.SmbGateway
import com.hippo.ehviewer.smb.SmbPasswordStore
import com.hippo.ehviewer.smb.SmbRepository
import com.hippo.ehviewer.ui.main.BrowseCover
import com.hippo.ehviewer.webdav.NAVIDROME_ALBUMS_BY_ID
import com.hippo.ehviewer.webdav.RemoteCatalog
import com.hippo.ehviewer.webdav.ServerMusicView
import com.hippo.ehviewer.webdav.WebDavGateway
import com.hippo.ehviewer.webdav.WebDavPasswordStore
import com.hippo.ehviewer.webdav.WebDavRepository
import com.hippo.ehviewer.webdav.isMediaServer
import com.hippo.ehviewer.webdav.isNavidrome
import com.hippo.ehviewer.webdav.navidromeLabel
import com.hippo.ehviewer.webdav.remoteCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.Path.Companion.toPath

// A playlist can contain external URLs. Its own location is always browsable.
internal fun MusicTrack.folderTarget(): LocalHistoryTarget = when (val location = (playlist ?: this).source) {
    is BrowseCover.Local -> LocalHistoryTarget.LocalFile(location.path.toString())
    is BrowseCover.Smb -> LocalHistoryTarget.SmbFile(location.sourceId, location.remoteRelativeFile)
    is BrowseCover.WebDav -> LocalHistoryTarget.WebDavFile(location.sourceId, location.remoteRelativeFile)
    else -> error("Unsupported music source")
}

private const val EMBEDDED_ART = "music:prefer-embedded-art"
private const val MULTI_FILE_CUE = "music:multi-file-cue"

// Generic file opens can save a playlist without the player's album category.
internal fun GalleryInfo.isMusicHistoryItem(): Boolean {
    if (category == HISTORY_FILE_CATEGORY_MUSIC) return true
    if (LocalHistory.kindLabelKey(this) != LocalHistory.KindLabel.File) return false
    val name = LocalHistory.fileNameOfHistory(this)
    return isMusic(name) || isPlaylist(name)
}

internal fun GalleryInfo.musicDiscBadge(): Boolean? {
    val name = LocalHistory.fileNameOfHistory(this)
    return when {
        name.endsWith(".cue", true) -> MULTI_FILE_CUE !in simpleTags.orEmpty()
        name.endsWith(".iso", true) -> true
        isPlaylist(name) -> false
        title.orEmpty().endsWith(" (cue)") -> true
        else -> null
    }
}

internal suspend fun MusicTrack.albumInfo(): BaseGalleryInfo {
    val tags = if (streamUrl == null) copy(entry = null, playlist = null).readTags(ProbePriority.Playback) else MusicTags()
    return albumInfo(tags)
}

private fun MusicTrack.albumInfo(tags: MusicTags): BaseGalleryInfo {
    val target = folderTarget()
    val artwork = tags.art ?: when (val image = cover) {
        is BrowseCover.Local -> image.path.toString()
        is BrowseCover.Smb -> HistoryThumbKey.smb(image.sourceId, image.remoteRelativeFile)
        is BrowseCover.WebDav -> HistoryThumbKey.webdav(image.sourceId, image.remoteRelativeFile)
        else -> null
    }
    fun BaseGalleryInfo.withArtwork() = apply {
        thumbKey = artwork
        simpleTags = buildList {
            addAll(simpleTags.orEmpty())
            if (preferEmbedded) add(EMBEDDED_ART)
            if (playlist?.multiFileCue == true) add(MULTI_FILE_CUE)
        }.takeIf { it.isNotEmpty() }
    }
    if (playlist == null && !tags.cue.isNullOrEmpty()) {
        val format = when {
            tags.cue.any { it.dvdAudio.isNotEmpty() } -> "DVD-Audio"
            isDisc -> "SACD"
            else -> "cue"
        }
        return LocalHistory.musicAlbumInfo(target, tags.albumTitle(name, tags.cue.first()) + " ($format)", "embedded:$name")
            .withArtwork()
    }
    if (playlist != null) {
        val title = if (playlist.name.endsWith(".cue", true)) {
            tags.albumTitle(playlist.name.substringBeforeLast('.'), entry) + " (cue)"
        } else {
            playlist.name
        }
        return LocalHistory.musicAlbumInfo(target, title, "playlist:${playlist.name}")
            .withArtwork()
    }
    val parent = when (target) {
        is LocalHistoryTarget.LocalFile -> target.path
        is LocalHistoryTarget.SmbFile -> target.remotePath
        is LocalHistoryTarget.WebDavFile -> target.remotePath
        else -> ""
    }.substringBeforeLast('/', "").substringAfterLast('/')
    val title = tags.albumTitle(parent.serverLabel().ifBlank { name })
    return LocalHistory.musicAlbumInfo(target, title, "album:${tags.album.orEmpty()}\u0000${tags.albumArtist.orEmpty()}")
        .withArtwork()
}

internal val MusicTrack.progressKey get() = entry?.let { "index:${it.ordinal}" }
    ?: (source as? BrowseCover.WebDav)?.let { ServerLocation.parse(it.remoteRelativeFile)?.identity }
    ?: name

// Older non-CUE playlists stored only the stem. CUE titles carry album metadata.
internal fun musicHistoryTitle(name: String, stored: String?): String? = if (isPlaylist(name) && !name.endsWith(".cue", true) && !name.endsWith(".iso", true)) name else stored

internal fun <T : GalleryInfo> historyCandidates(rows: List<T>, queue: List<MusicTrack>, pending: Set<Long>): List<T> {
    val queued = queue.mapTo(mutableSetOf()) { it.folderTarget() }
    return rows.filter { it.gid in pending && LocalHistory.parse(it) !in queued }
}

internal object MusicHistory {
    private val lock = Mutex()

    const val PAGE_SIZE = 200

    suspend fun latestAlbum(): com.ehviewer.core.database.model.GalleryEntity? {
        val limits = MutableStateFlow(PAGE_SIZE)
        return albumPages(limits).first { page ->
            if (page.rows.isNotEmpty() || !page.hasMore) return@first true
            limits.value = page.limit + PAGE_SIZE
            false
        }.rows.firstOrNull()
    }

    fun albums() = albumPages(flowOf(Int.MAX_VALUE - 1)).map { it.rows }

    fun albumPages(limits: Flow<Int>) = combine(
        EhDB.historyChanges.flatMapLatest {
            historyPages(limits) { count, offset ->
                EhDB.musicHistory(count, offset).onEach { (album, _) ->
                    album.title = musicHistoryTitle(LocalHistory.fileNameOfHistory(album), album.title)
                }
            }
        }.distinctUntilChanged(),
        UsbVolumes.mounted.map { volumes -> volumes.map { it.uuid.lowercase() }.toSet() }.distinctUntilChanged(),
        Settings.historyHideFolders.valueFlow(),
        Settings.hiddenFileHistoryMode.valueFlow(),
        Settings.browseManualHiddenItems.valueFlow(),
    ) { page, mounted, stored, mode, manualHidden ->
        val filterHidden = mode != Settings.HIDDEN_FILE_HISTORY_SHOW
        val albums = page.rows.mapNotNull { (album, hidden) -> album.takeUnless { filterHidden && hidden } }
        val connected = connectedHistoryRows(albums, mounted, emptyMap(), emptyMap())
        val visible = HistoryHidePersist.withoutHiddenFolders(connected, stored, if (filterHidden) manualHidden else emptySet())
        HistoryPage(visible, page.limit, page.hasMore)
    }.flowOn(Dispatchers.Default)

    suspend fun remove(album: com.ehviewer.core.database.model.GalleryEntity) = lock.withLock {
        EhDB.deleteHistoryInfo(album)
    }

    suspend fun clear() = lock.withLock {
        EhDB.musicHistory(-1, 0).forEach { EhDB.deleteHistoryInfo(it.gallery) }
    }

    suspend fun load(gid: Long) = lock.withLock { EhDB.getVideoProgress(gid) }

    suspend fun record(info: BaseGalleryInfo) = lock.withLock { EhDB.tryPutHistoryInfo(info) }

    suspend fun save(info: BaseGalleryInfo, key: String, position: Long) {
        lock.withLock {
            if (LocalHistory.isHistoryWriteAllowed(info)) {
                EhDB.putVideoProgress(ProgressInfo(info.gid, position.coerceIn(0, Int.MAX_VALUE.toLong()).toInt(), key))
            }
        }
    }

    private fun source(info: GalleryInfo): BrowseCover = when (val target = LocalHistory.parse(info)) {
        is LocalHistoryTarget.LocalFile -> BrowseCover.Local(target.path.toPath())
        is LocalHistoryTarget.SmbFile -> BrowseCover.Smb(target.sourceId, target.remotePath)
        is LocalHistoryTarget.WebDavFile -> BrowseCover.WebDav(target.sourceId, target.remotePath)
        else -> error("Unknown music source")
    }

    // Album IDs include the parent path. Keep SAF siblings on the original tree
    // and list real files without folder-view promotion or content filters.
    private fun BrowseCover.Local.siblings() = requireNotNull(path.parent)
        .listBrowseChildrenRaw(overlayMediaStore = false)
        .filterNot { it.isDirectory }
        .associate { it.name to MusicTrack(it.name, BrowseCover.Local(it.path), it.size, it.lastModifiedMs) }

    // History can recover missing local art without listing or downloading a remote album.
    suspend fun recoverCover(info: GalleryInfo): String? {
        val origin = source(info)
        val name = LocalHistory.fileNameOfHistory(info)
        if (!isPlaylist(name)) {
            cachedMusicArt(origin)?.let { return it }
            if (origin !is BrowseCover.Local) return null
            MusicTrack(name, origin, 0, 0).readTags().art?.let { return it }
        }
        if (origin !is BrowseCover.Local) return null
        return (musicCover(origin.siblings())?.source as? BrowseCover.Local)?.path?.toString()
    }

    internal suspend fun prefersEmbedded(info: GalleryInfo, songs: List<MusicTrack>): Boolean {
        if (songs.size < 2) return false
        // Older rows lack the cover preference. Use only indexed tags, never open
        // sibling files just to decide which artwork to display.
        val tags = mutableMapOf<String, MusicTags>()
        for (song in songs) {
            val key = song.folderKey ?: continue
            val row = NetworkFolderIndexCache.musicTags(key, song.name) ?: continue
            if (row.size != song.size || row.modified != song.modified) continue
            tags[song.name] = row.tags
        }
        if (tags.size < songs.size && EMBEDDED_ART in info.simpleTags.orEmpty()) return true
        return groupMusicTags(tags).size > 1
    }

    suspend fun reopen(info: GalleryInfo): List<MusicTrack> {
        val origin = source(info)
        val name = LocalHistory.fileNameOfHistory(info)
        val folderKey = when (origin) {
            is BrowseCover.Local -> LocalLibrary.resolveArchiveBrowseParent(origin.path.toString())?.let {
                MusicFolderKey("local", it.rootId, it.parentRelativePath)
            }
            is BrowseCover.Smb -> MusicFolderKey("smb", origin.sourceId, origin.remoteRelativeFile.substringBeforeLast('/', ""))
            is BrowseCover.WebDav -> MusicFolderKey("webdav", origin.sourceId, origin.remoteRelativeFile.substringBeforeLast('/', ""))
            else -> null
        }
        val file = MusicTrack(name, origin, 0, 0)
        if (file.isDisc) return file.embeddedAlbum(file.readTags(ProbePriority.Playback))?.tracks.orEmpty()
        val files = when (origin) {
            is BrowseCover.Local -> origin.siblings()
            is BrowseCover.Smb -> {
                val dir = origin.remoteRelativeFile.substringBeforeLast('/', "")
                SmbGateway.listChildFiles(
                    requireNotNull(SmbRepository.load(origin.sourceId)),
                    SmbPasswordStore.get(origin.sourceId),
                    dir,
                ).associate {
                    val location = origin.copy(remoteRelativeFile = SmbGateway.joinRelativePath(dir, it.name))
                    it.name to MusicTrack(it.name, location, it.size, it.lastModifiedMs)
                }
            }
            is BrowseCover.WebDav -> {
                val dir = origin.remoteRelativeFile.substringBeforeLast('/', "")
                val server = com.hippo.ehviewer.webdav.MediaAccess.grant(requireNotNull(WebDavRepository.load(origin.sourceId)))
                val password = WebDavPasswordStore.get(origin.sourceId)
                if (server.isMediaServer) return reopenServerAlbum(info, server, password, dir, remoteCatalog)
                WebDavGateway.listChildFiles(server, password, dir).associate {
                    val location = origin.copy(remoteRelativeFile = WebDavGateway.joinRelative(dir, it.name))
                    it.name to MusicTrack(it.name, location, it.size, it.lastModifiedMs)
                }
            }
            else -> error("Unknown music location")
        }
        val cover = musicCover(files)?.source
        val audio = files.values.filter { isMusic(it.name) && !isPlaylist(it.name) }
            .map { it.copy(cover = cover, folderKey = folderKey) }
        if (isPlaylist(name)) {
            val mixed = cover != null && prefersEmbedded(info, audio)
            val songs = if (mixed) audio.map { it.copy(preferEmbedded = true) } else audio
            return file.copy(cover = cover, preferEmbedded = mixed).loadPlaylist(songs).tracks
        }
        return reopenAlbum(info, audio)
    }

    internal suspend fun reopenServerAlbum(
        info: GalleryInfo,
        server: WebDavSourceEntity,
        password: String,
        dir: String,
        catalog: RemoteCatalog,
    ): List<MusicTrack> {
        val saved = ServerLocation.parse(info.uploader.orEmpty().substringAfterLast('\u0000'))
        if (server.isNavidrome && saved != null && saved.album.isNotEmpty()) {
            val album = saved.copy(id = saved.album, album = "").segment(navidromeLabel(info.title.orEmpty()))
            val library = dir.substringBefore('/').takeIf { ServerLocation.parse(it)?.service == "nl" }
            val albums = library?.let { ServerMusicView.Albums.path(it).joinToString("/") } ?: NAVIDROME_ALBUMS_BY_ID
            val path = "$albums/$album"
            return serverAlbumTracks(server.id, path, null, catalog.list(server, password, path, false))
        }
        if (saved != null && saved.album.isNotEmpty() && ServerLocation.parse(dir)?.id != saved.album) {
            val album = saved.copy(id = saved.album, album = "").segment(info.title.orEmpty().replace('/', ' '))
            val path = WebDavGateway.joinRelative(dir.substringBeforeLast('/', ""), album)
            val items = catalog.list(server, password, path, false)
            return serverAlbumTracks(server.id, path, null, items)
        }
        val parent = if (dir.isEmpty()) null else catalog.item(server, password, dir)
        val cover = parent?.poster?.let { BrowseCover.WebDav(server.id, parent.musicArtworkPath ?: HistoryThumbKey.plexPosterPath(dir)) }
        val tracks = serverAlbumTracks(server.id, dir, cover, catalog.list(server, password, dir, false))
        // A server album already defines the queue, even when artists or file tags vary by track.
        if (parent?.musicAlbum == true) return tracks
        return reopenAlbum(info, tracks) { requireNotNull(it.indexedTags) }
    }

    // A history row points at the last played file. Other albums can be interleaved
    // in filename order, so use the same grouping and track order as folder view.
    internal suspend fun reopenAlbum(
        info: GalleryInfo,
        audio: List<MusicTrack>,
        read: suspend (MusicTrack) -> MusicTags = { it.readTags(ProbePriority.Grouping) },
    ): List<MusicTrack> {
        val name = LocalHistory.fileNameOfHistory(info)
        val songs = audio.sortedWith { a, b -> naturalCompare(a.name, b.name) }
        val savedTrack = (LocalHistory.parse(info) as? LocalHistoryTarget.WebDavFile)?.let { ServerLocation.parse(it.remotePath) }
        val recorded = if (savedTrack == null) {
            songs.indexOfFirst { it.name == name }
        } else {
            songs.indexOfFirst { it.progressKey == savedTrack.identity }
        }
        val anchor = songs.getOrNull(recorded)?.let { track ->
            val tags = read(track)
            track.embeddedAlbum(tags)?.let {
                return if (EMBEDDED_ART in info.simpleTags.orEmpty()) it.preferEmbeddedArt().tracks else it.tracks
            }
            tags
        }
        val groups = albumGroups(songs) { song ->
            if (song === songs.getOrNull(recorded) && anchor != null) anchor else read(song)
        }
        // The saved file identifies the group. Only search other groups if it moved.
        val selected = if (anchor != null && (songs[recorded].albumInfo(anchor).gid == info.gid || RESTORED_MUSIC_ALBUM in info.simpleTags.orEmpty())) {
            recorded
        } else {
            songs.indices.firstOrNull { i ->
                i != recorded && songs[i].albumInfo(read(songs[i])).gid == info.gid
            } ?: return emptyList()
        }
        return groups.first { selected in it }.map { index ->
            val track = songs[index]
            if (groups.size > 1 && track.cover != null) track.copy(preferEmbedded = true) else track
        }
    }
}
