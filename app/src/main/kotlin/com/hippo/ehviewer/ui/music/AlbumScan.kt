package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.MusicStamp
import com.hippo.ehviewer.library.NetworkFolderIndexCache
import com.hippo.ehviewer.library.naturalCompare

internal suspend fun albumGroups(
    songs: List<MusicTrack>,
    progress: MusicScanProgress? = null,
    publish: ((List<List<Int>>) -> Unit)? = null,
    read: suspend (MusicTrack) -> MusicTags = { it.readTags(ProbePriority.Grouping) },
): List<List<Int>> {
    val key = songs.firstOrNull()?.folderKey?.takeIf { folder -> songs.all { it.folderKey == folder } }
    val files = songs.map { MusicStamp(it.name, it.size, it.modified) }
    if (key != null) {
        NetworkFolderIndexCache.musicGroups(key, files, allowReorder = progress == null)?.let {
            progress?.advance(songs.size)
            return it
        }
    }
    val partial = publish?.let { emit -> { tags: Map<Int, MusicTags> -> emit(groupMusicTags(tags)) } }
    val tags = scanMusicTags(songs.size, partial) { index ->
        read(songs[index]).also { progress?.advance() }
    }
    val groups = groupMusicTags(songs.indices.associateWith(tags::get))
    if (key != null) NetworkFolderIndexCache.musicGroups(key, files, groups)
    return groups
}

internal suspend fun folderAlbum(
    files: List<MusicTrack>,
    selected: MusicTrack,
    read: suspend (MusicTrack) -> MusicTags = { it.readTags(ProbePriority.Grouping) },
): List<MusicTrack> {
    val songs = files.sortedWith { a, b -> naturalCompare(a.name, b.name) }
    val start = songs.indexOf(selected)
    if (start < 0) return listOf(selected)
    return albumGroups(songs, read = read).first { start in it }.map(songs::get)
}
