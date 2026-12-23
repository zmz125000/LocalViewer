package com.hippo.ehviewer.ui.player

import com.ehviewer.core.database.model.ProgressInfo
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
private data class TitleProgress(val position: Int, val audio: String?, val subtitle: String?)

private fun ProgressInfo.titles(): Map<String, TitleProgress> = discTitles?.let { Json.decodeFromString<Map<String, TitleProgress>>(it) }.orEmpty()

internal fun ProgressInfo.forTitle(key: String?): ProgressInfo? {
    if (key == null) return this
    val saved = titles()[key] ?: return null
    return ProgressInfo(gid, saved.position, saved.audio, saved.subtitle)
}

internal fun ProgressInfo.mergeTitle(key: String?, saved: ProgressInfo?): ProgressInfo {
    if (key == null) return ProgressInfo(gid, page, audioTrack, subtitleTrack, saved?.discTitles)
    val titles = saved?.titles().orEmpty() + (key to TitleProgress(page, audioTrack, subtitleTrack))
    return ProgressInfo(gid, saved?.page ?: 0, saved?.audioTrack, saved?.subtitleTrack, Json.encodeToString(titles))
}
