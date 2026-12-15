package com.hippo.ehviewer.ui.music

import com.ehviewer.core.database.model.ProgressInfo
import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.model.GalleryInfo
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.library.HistoryThumbKey
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.LocalHistoryTarget
import com.hippo.ehviewer.library.LocalLibrary
import com.hippo.ehviewer.library.NetworkFolderIndexCache
import com.hippo.ehviewer.library.NetworkFolderIndexCache.MusicFolderKey
import com.hippo.ehviewer.library.listBrowseChildrenRaw
import com.hippo.ehviewer.smb.SmbGateway
import com.hippo.ehviewer.smb.SmbPasswordStore
import com.hippo.ehviewer.smb.SmbRepository
import com.hippo.ehviewer.ui.main.BrowseCover
import com.hippo.ehviewer.webdav.WebDavGateway
import com.hippo.ehviewer.webdav.WebDavPasswordStore
import com.hippo.ehviewer.webdav.WebDavRepository
import kotlinx.coroutines.flow.first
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
    val target = folderTarget()
    val tags = if (streamUrl == null) copy(entry = null, playlist = null).readTags(ProbePriority.Playback) else MusicTags()
    val artwork = tags.art ?: when (val image = cover) {
        is BrowseCover.Local -> image.path.toString()
        is BrowseCover.Smb -> HistoryThumbKey.smb(image.sourceId, image.remoteRelativeFile)
        is BrowseCover.WebDav -> HistoryThumbKey.webdav(image.sourceId, image.remoteRelativeFile)
        else -> null
    }
    fun BaseGalleryInfo.withArtwork() = apply {
        thumbKey = artwork
        simpleTags = buildList {
            if (preferEmbedded) add(EMBEDDED_ART)
            if (playlist?.multiFileCue == true) add(MULTI_FILE_CUE)
        }.takeIf { it.isNotEmpty() }
    }
    if (playlist == null && !tags.cue.isNullOrEmpty()) {
        return LocalHistory.musicAlbumInfo(target, tags.albumTitle(name, tags.cue.first()) + if (isDisc) " (SACD)" else " (cue)", "embedded:$name")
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
    val title = tags.albumTitle(parent.ifBlank { name })
    return LocalHistory.musicAlbumInfo(target, title, "album:${tags.album.orEmpty()}\u0000${tags.albumArtist.orEmpty()}")
        .withArtwork()
}

internal val MusicTrack.progressKey get() = entry?.let { "index:${it.ordinal}" } ?: name

// Older non-CUE playlists stored only the stem. CUE titles carry album metadata.
internal fun musicHistoryTitle(name: String, stored: String?): String? = if (isPlaylist(name) && !name.endsWith(".cue", true) && !name.endsWith(".iso", true)) name else stored

internal fun <T : GalleryInfo> historyCandidates(rows: List<T>, queue: List<MusicTrack>, pending: Set<Long>): List<T> {
    val queued = queue.mapTo(mutableSetOf()) { it.folderTarget() }
    return rows.filter { it.gid in pending && LocalHistory.parse(it) !in queued }
}

internal object MusicHistory {
    private val lock = Mutex()

    fun albums() = com.hippo.ehviewer.ui.screen.visibleHistoryRows(forMusicPlayer = true).map { rows ->
        rows.filter { it.category == com.hippo.ehviewer.library.HISTORY_FILE_CATEGORY_MUSIC }
    }

    suspend fun remove(album: com.ehviewer.core.database.model.GalleryEntity) = lock.withLock {
        EhDB.deleteHistoryInfo(album)
    }

    suspend fun clear() = lock.withLock {
        EhDB.historyListFlow.first()
            .filter { it.category == com.hippo.ehviewer.library.HISTORY_FILE_CATEGORY_MUSIC }
            .forEach { EhDB.deleteHistoryInfo(it) }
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
        .associate { it.name to BrowseCover.Local(it.path) }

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
        return musicCover(origin.siblings())?.path?.toString()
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
                SmbGateway.listChildFileNames(
                    requireNotNull(SmbRepository.load(origin.sourceId)),
                    SmbPasswordStore.get(origin.sourceId),
                    dir,
                ).associateWith { origin.copy(remoteRelativeFile = SmbGateway.joinRelativePath(dir, it)) }
            }
            is BrowseCover.WebDav -> {
                val dir = origin.remoteRelativeFile.substringBeforeLast('/', "")
                WebDavGateway.listChildFileNames(
                    requireNotNull(WebDavRepository.load(origin.sourceId)),
                    WebDavPasswordStore.get(origin.sourceId),
                    dir,
                ).associateWith { origin.copy(remoteRelativeFile = WebDavGateway.joinRelative(dir, it)) }
            }
            else -> error("Unknown music location")
        }
        val cover = musicCover(files)
        val indexed = folderKey?.let { NetworkFolderIndexCache.musicFiles(it) }
        val audio = files.filterKeys { isMusic(it) && !isPlaylist(it) }.map { (title, location) ->
            val row = indexed?.get(title)
            MusicTrack(title, location, row?.size ?: 0, row?.lastModifiedMs ?: 0, cover, folderKey = folderKey.takeIf { row != null })
        }
        val mixed = cover != null && prefersEmbedded(info, audio)
        val songs = if (mixed) audio.map { it.copy(preferEmbedded = true) } else audio
        if (isPlaylist(name)) return file.copy(cover = cover, preferEmbedded = mixed).loadPlaylist(songs).tracks
        songs.firstOrNull { it.name == name && it.name.endsWith(".flac", true) }?.let { track ->
            track.embeddedAlbum(track.readTags(ProbePriority.Playback))?.let { return it.tracks }
        }
        // Prefer the recorded file. If it moved, locate another member of the album.
        val selected = songs.firstOrNull { it.name == name }?.takeIf { it.albumInfo().gid == info.gid }
            ?: songs.firstOrNull { it.albumInfo().gid == info.gid }
            ?: return emptyList()
        return adjacentAlbum(songs, selected)
    }
}
