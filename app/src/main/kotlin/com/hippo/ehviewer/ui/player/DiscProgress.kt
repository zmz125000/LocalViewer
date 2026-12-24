package com.hippo.ehviewer.ui.player

import com.ehviewer.core.database.model.ProgressInfo
import com.ehviewer.core.model.BaseGalleryInfo
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.library.LOCAL_FILE_TOKEN
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.SMB_FILE_TOKEN
import com.hippo.ehviewer.library.WEBDAV_FILE_TOKEN
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

// PROGRESS belongs to the source file's gallery row. A disc title has no gallery of its own.
internal fun DiscPlaylist.progressKey(source: InternalVideoSource, index: Int): String? {
    val title = titles[index]
    if (folderBundle) return title.listName.uppercase()
    if (source.displayName.endsWith(".iso", true)) {
        // Existing DVD progress for the first IFO lives in the file-level fields.
        if (index == 0 && title.listName.contains(".ifo", true)) return null
        // The filtered Blu-ray list can change when a short title is opened explicitly.
        return title.listName.uppercase()
    }
    val ordinal = streamSources?.take(index)?.count { it == source } ?: index
    return if (ordinal == 0) null else "title:$ordinal"
}

@Serializable
private data class TitleProgress(val position: Int, val audio: String?, val subtitle: String?, val current: Boolean = false)

private fun ProgressInfo.titles(): Map<String, TitleProgress> = discTitles?.let { Json.decodeFromString<Map<String, TitleProgress>>(it) }.orEmpty()

internal fun ProgressInfo.forTitle(key: String?): ProgressInfo? {
    if (key == null) return this
    val saved = titles()[key] ?: return null
    return ProgressInfo(gid, saved.position, saved.audio, saved.subtitle)
}

internal fun ProgressInfo.mergeTitle(key: String?, saved: ProgressInfo?): ProgressInfo {
    val previous = saved?.titles().orEmpty().mapValues { (_, title) -> if (title.current) title.copy(current = false) else title }
    if (key == null) return ProgressInfo(gid, page, audioTrack, subtitleTrack, previous.takeIf { it.isNotEmpty() }?.let { Json.encodeToString(it) })
    val titles = previous + (key to TitleProgress(page, audioTrack, subtitleTrack, current = true))
    return ProgressInfo(gid, saved?.page ?: 0, saved?.audioTrack, saved?.subtitleTrack, Json.encodeToString(titles))
}

internal fun ProgressInfo.lastDiscTitle(): String? = titles().entries.firstOrNull { it.value.current }?.key

internal suspend fun VideoDisc.lastPlayedProgram(): DiscProgram {
    if (!root.displayName.endsWith(".iso", true)) {
        val files = programs.groupBy { source(it).progressGid() }
        val last = EhDB.lastOpened(files.keys.toList() + root.progressGid())
        if (last != null && last != root.progressGid()) {
            val titles = files.getValue(last)
            val ordinal = EhDB.getVideoProgress(last)?.lastDiscTitle()?.removePrefix("title:")?.toIntOrNull() ?: 0
            return titles.getOrNull(ordinal) ?: titles.first()
        }
    }
    val key = EhDB.getVideoProgress(root.progressGid())?.lastDiscTitle()
    return programs.firstOrNull { it.title.listName.equals(key, true) } ?: feature
}

// A folder bundle has one history row. Its individual files share progress with direct opens.
internal data class DiscMember(val file: InternalVideoSource, val key: String?) {
    suspend fun load(bundleGid: Long): ProgressInfo? {
        val saved = EhDB.getVideoProgress(file.progressGid())?.forTitle(key) ?: return null
        return ProgressInfo(bundleGid, saved.page, saved.audioTrack, saved.subtitleTrack)
    }

    suspend fun save(progress: ProgressInfo) {
        val id = file.progressGid()
        val (token, path) = when (file) {
            is InternalVideoSource.Local -> LOCAL_FILE_TOKEN to file.path
            is InternalVideoSource.Smb -> SMB_FILE_TOKEN to "${file.sourceId}\u0000${file.remotePath.trim('/')}"
            is InternalVideoSource.WebDav -> WEBDAV_FILE_TOKEN to "${file.sourceId}\u0000${file.remotePath.trim('/')}"
        }
        LocalHistory.ensureGalleryForProgress(BaseGalleryInfo(gid = id, token = token, uploader = path, title = file.displayName))
        val saved = ProgressInfo(id, progress.page, progress.audioTrack, progress.subtitleTrack)
        EhDB.putVideoProgress(saved.mergeTitle(key, EhDB.getVideoProgress(id)))
    }
}

internal fun DiscPlaylist.member(index: Int): DiscMember? {
    if (!folderBundle) return null
    val file = streamSources?.getOrNull(index) ?: return null
    val ordinal = streamSources.take(index).count { it == file }
    return DiscMember(file, if (ordinal == 0) null else "title:$ordinal")
}
