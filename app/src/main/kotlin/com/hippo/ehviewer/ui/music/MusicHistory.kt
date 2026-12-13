package com.hippo.ehviewer.ui.music

import com.ehviewer.core.database.model.ProgressInfo
import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.model.GalleryInfo
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.library.BrowseEntry
import com.hippo.ehviewer.library.HistoryThumbKey
import com.hippo.ehviewer.library.LocalFolderListing
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.LocalHistoryTarget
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

// Store the playlist path, never an individual signed stream URL.
internal suspend fun MusicTrack.albumInfo(): BaseGalleryInfo {
    val origin = playlist ?: this
    val target = when (val location = origin.source) {
        is BrowseCover.Local -> LocalHistoryTarget.LocalFile(location.path.toString())
        is BrowseCover.Smb -> LocalHistoryTarget.SmbFile(location.sourceId, location.remoteRelativeFile)
        is BrowseCover.WebDav -> LocalHistoryTarget.WebDavFile(location.sourceId, location.remoteRelativeFile)
        else -> error("Unsupported music source")
    }
    val tags = if (streamUrl == null) copy(entry = null, playlist = null).readTags() else MusicTags()
    val artwork = tags.art ?: when (val image = cover) {
        is BrowseCover.Local -> image.path.toString()
        is BrowseCover.Smb -> HistoryThumbKey.smb(image.sourceId, image.remoteRelativeFile)
        is BrowseCover.WebDav -> HistoryThumbKey.webdav(image.sourceId, image.remoteRelativeFile)
        else -> null
    }
    if (playlist != null) {
        return LocalHistory.musicAlbumInfo(target, entry?.album ?: playlist.name.substringBeforeLast('.'), "playlist:${playlist.name}")
            .apply { thumbKey = artwork }
    }
    val parent = when (target) {
        is LocalHistoryTarget.LocalFile -> target.path
        is LocalHistoryTarget.SmbFile -> target.remotePath
        is LocalHistoryTarget.WebDavFile -> target.remotePath
        else -> ""
    }.substringBeforeLast('/', "").substringAfterLast('/')
    val title = tags.album ?: parent.ifBlank { name }
    return LocalHistory.musicAlbumInfo(target, title, "album:${tags.album.orEmpty()}\u0000${tags.albumArtist.orEmpty()}")
        .apply { thumbKey = artwork }
}

internal val MusicTrack.progressKey get() = entry?.let { "index:${it.ordinal}" } ?: name

internal object MusicHistory {
    private val lock = Mutex()

    fun albums() = com.hippo.ehviewer.ui.screen.visibleHistoryRows().map { rows ->
        rows.filter { it.category == com.hippo.ehviewer.library.HISTORY_FILE_CATEGORY_MUSIC }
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
        val parent = origin.path.parent ?: return null
        val files = LocalFolderListing.listDirectorySync(parent).filterIsInstance<BrowseEntry.RegularFile>()
        return musicCover(files.associateBy { it.name })?.path?.toString()
    }

    suspend fun reopen(info: GalleryInfo): List<MusicTrack> {
        val origin = source(info)
        val name = LocalHistory.fileNameOfHistory(info)
        val file = MusicTrack(name, origin, 0, 0)
        val files = when (origin) {
            is BrowseCover.Local -> LocalFolderListing.listDirectorySync(requireNotNull(origin.path.parent))
                .filterIsInstance<BrowseEntry.RegularFile>().associate { it.name to BrowseCover.Local(it.path) }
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
        val songs = files.filterKeys(::isMusic).map { (title, location) -> MusicTrack(title, location, 0, 0, cover) }
        if (isPlaylist(name)) return file.copy(cover = cover).loadPlaylist(songs).tracks
        val matches = songs.filter { it.albumInfo().gid == info.gid }
        val tags = matches.associateWith { it.readTags() }
        return matches.sortedWith(compareBy({ tags[it]?.disc ?: 1 }, { tags[it]?.number ?: Int.MAX_VALUE }))
    }
}
