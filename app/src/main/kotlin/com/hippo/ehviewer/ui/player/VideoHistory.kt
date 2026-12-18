package com.hippo.ehviewer.ui.player

import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.LocalHistoryTarget
import com.hippo.ehviewer.library.RemovableHistory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

internal data class VideoHistoryRows(
    val videos: List<Pair<Long, InternalVideoSource>>,
    val hiddenIds: Set<Long>,
)

internal fun videoHistoryRows() = RemovableHistory.visibleRowsFlow().map { rows ->
    rows.mapNotNull { row ->
        if (!LocalHistory.isHistoryVideo(row)) return@mapNotNull null
        val video = when (val target = LocalHistory.parse(row)) {
            is LocalHistoryTarget.LocalFile -> InternalVideoSource.Local(target.path)
            is LocalHistoryTarget.SmbFile -> InternalVideoSource.Smb(target.sourceId, target.remotePath)
            is LocalHistoryTarget.WebDavFile -> InternalVideoSource.WebDav(target.sourceId, target.remotePath)
            else -> return@mapNotNull null
        }
        row.gid to video
    }
}.combine(EhDB.hiddenHistoryGidsFlow, ::VideoHistoryRows).flowOn(Dispatchers.IO)

// Recheck live path marks and .nomedia when opening the menu, including after PiP.
internal suspend fun VideoHistoryRows.visibleTo(current: InternalVideoSource?): List<InternalVideoSource> {
    val privacy = VideoPathPrivacy()
    val mode = Settings.media3SmartHistory.value
    val hiddenFolder = current?.takeIf {
        mode in 1..2 && (it.progressGid() in hiddenIds || privacy.hidden(it))
    }?.let { videoHistoryScope(it, mode) { folder -> privacy.hidden(folder, directory = true) } }
    return videos.mapNotNull { (gid, video) ->
        video.takeIf { hiddenFolder?.contains(it) == true || (gid !in hiddenIds && !privacy.hidden(it)) }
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
