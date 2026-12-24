package com.hippo.ehviewer.ui.player

import com.ehviewer.core.database.dao.FileHistoryRow
import com.ehviewer.core.model.BaseGalleryInfo
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.LocalHistoryTarget
import com.hippo.ehviewer.library.UsbVolumes
import com.hippo.ehviewer.library.removableStorageVolumeId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

private const val VIDEO_HISTORY_PAGE_SIZE = 50
private const val VIDEO_HISTORY_LIMIT = 300

internal data class VideoHistoryEntry(
    val source: InternalVideoSource,
    val hidden: Boolean,
    val label: String = source.displayName,
)

internal class VideoHistoryRows(
    val videos: List<VideoHistoryEntry>,
    val next: (suspend () -> VideoHistoryRows)? = null,
)

private fun filePage(time: Long, gid: Long, includeHidden: Boolean) = EhDB.videoHistoryPage(time, gid, VIDEO_HISTORY_PAGE_SIZE, includeHidden)
    .distinctUntilChanged()
    .map { videoPage(it, includeHidden) }

internal fun videoHistoryRows() = filePage(Long.MAX_VALUE, Long.MAX_VALUE, includeHidden = false)
    .flowOn(Dispatchers.IO)

private fun videoPage(rows: List<FileHistoryRow>, includeHidden: Boolean): VideoHistoryRows {
    val videos = rows.mapNotNull { row ->
        val info = BaseGalleryInfo(gid = row.gid, token = row.token, uploader = row.uploader)
        val video = when (val target = LocalHistory.parse(info)) {
            is LocalHistoryTarget.LocalFile -> InternalVideoSource.Local(target.path)
            is LocalHistoryTarget.SmbFile -> InternalVideoSource.Smb(target.sourceId, target.remotePath)
            is LocalHistoryTarget.WebDavFile -> InternalVideoSource.WebDav(target.sourceId, target.remotePath)
            else -> return@mapNotNull null
        }
        val seasonTitle = row.title?.takeIf { it.isNotBlank() && PLEX_SEASON_TAG in row.simpleTags.orEmpty() }
        VideoHistoryEntry(video, row.hidden, seasonTitle ?: video.displayName)
    }
    if (rows.size < VIDEO_HISTORY_PAGE_SIZE) return VideoHistoryRows(videos)
    val last = rows.last()
    return VideoHistoryRows(videos) { filePage(last.time, last.gid, includeHidden).first() }
}

// Recheck live path marks and .nomedia when opening the menu, including after PiP.
internal suspend fun VideoHistoryRows.visibleTo(current: InternalVideoSource?, preview: suspend (List<VideoHistoryEntry>) -> Unit): List<VideoHistoryEntry> {
    val privacy = VideoPathPrivacy()
    val mode = Settings.media3SmartHistory.value
    val hiddenFolder = current?.takeIf {
        mode in 1..2 && (EhDB.isHistoryHidden(it.progressGid()) || privacy.hidden(it))
    }?.let { videoHistoryScope(it, mode) { folder -> privacy.hidden(folder, directory = true) } }
    val mounted = UsbVolumes.mounted.value.mapTo(hashSetOf()) { it.uuid.lowercase() }
    // Only a hidden current video with a matching Smart History scope needs marked rows.
    val rows = if (hiddenFolder == null) this else filePage(Long.MAX_VALUE, Long.MAX_VALUE, includeHidden = true).first()
    return rows.recentVideos(hiddenFolder, mounted, preview) { privacy.hidden(it) }
}

internal suspend fun VideoHistoryRows.recentVideos(
    hiddenFolder: VideoHistoryScope?,
    mounted: Set<String>,
    preview: suspend (List<VideoHistoryEntry>) -> Unit = {},
    hidden: suspend (InternalVideoSource) -> Boolean,
): List<VideoHistoryEntry> = buildList {
    var page: VideoHistoryRows = this@recentVideos
    while (true) {
        for (entry in page.videos) {
            val (video, marked) = entry
            currentCoroutineContext().ensureActive()
            if (video is InternalVideoSource.Local) {
                val volume = removableStorageVolumeId(video.path)
                if (volume != null && volume.lowercase() !in mounted) continue
            }
            if (hiddenFolder?.contains(video) != true && (marked || hidden(video))) continue
            add(entry)
            if (size == VIDEO_HISTORY_LIMIT) return@buildList
            if (size % VIDEO_HISTORY_PAGE_SIZE == 0) preview(toList())
        }
        page = page.next?.invoke() ?: break
    }
}

// Keep the backend and source ID in every comparison, including at the source root.
private fun InternalVideoSource.parent(): InternalVideoSource? {
    fun parentPath(raw: String): String? {
        val path = raw.replace('\\', '/').trimEnd('/')
        if (path.isEmpty()) return null
        return path.substringBeforeLast('/', "")
    }
    return when (this) {
        is InternalVideoSource.Local -> copy(path = parentPath(path) ?: return null)
        is InternalVideoSource.Smb -> copy(remotePath = parentPath(remotePath)?.trimStart('/') ?: return null)
        is InternalVideoSource.WebDav -> copy(remotePath = parentPath(remotePath)?.trimStart('/') ?: return null)
    }
}

internal class VideoHistoryScope(private val folder: InternalVideoSource, private val tree: Boolean) {
    fun contains(video: InternalVideoSource): Boolean {
        var next = video.parent()
        while (next != null) {
            if (next == folder) return true
            if (!tree) break
            next = next.parent()
        }
        return false
    }
}

internal suspend fun videoHistoryScope(
    current: InternalVideoSource,
    mode: Int,
    hidden: suspend (InternalVideoSource) -> Boolean,
): VideoHistoryScope? {
    if (mode !in 1..2) return null
    var folder = current.parent() ?: return null
    // A hidden file alone cannot grant access to a whole tree.
    if (mode == 1 || !hidden(folder)) return VideoHistoryScope(folder, false)
    while (true) {
        val parent = folder.parent() ?: break
        if (!hidden(parent)) break
        folder = parent
    }
    return VideoHistoryScope(folder, true)
}
