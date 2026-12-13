package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.naturalCompare

/** Only inspect the contiguous album around the selected file. Probe the next
 * song first, then order the result by disc/track when tags are available. */
internal suspend fun adjacentAlbum(
    files: List<MusicTrack>,
    selected: MusicTrack,
    tags: suspend (MusicTrack) -> MusicTags = { it.readTags() },
): List<MusicTrack> {
    val songs = files.sortedWith { a, b -> naturalCompare(a.name, b.name) }
    val start = songs.indexOf(selected)
    if (start < 0) return listOf(selected)
    val anchor = tags(selected)
    if (!anchor.cue.isNullOrEmpty()) return listOf(selected)
    val album = mutableMapOf(selected to anchor)
    suspend fun scan(indices: IntProgression) {
        for (i in indices) {
            val song = songs[i]
            val tag = tags(song)
            if (!tag.cue.isNullOrEmpty() || tag.album != anchor.album || tag.albumArtist != anchor.albumArtist) break
            album[song] = tag
        }
    }
    scan(start + 1 until songs.size)
    scan(start - 1 downTo 0)
    return songs
        .filter { it in album }
        .sortedWith(compareBy({ album[it]?.disc ?: 1 }, { album[it]?.number ?: Int.MAX_VALUE }))
}
