package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.ui.main.BrowseCover
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class AlbumScanTest {
    private fun song(i: Int) = MusicTrack("$i.flac", BrowseCover.Smb(1, "$i.flac"), 0, 0)

    @Test
    fun stopsAtBothBoundariesAndReadsNextFirst() = runBlocking {
        val reads = mutableListOf<MusicTrack>()
        val result = adjacentAlbum((12 downTo 6).map(::song), song(9)) {
            reads.add(it)
            when (it) {
                song(7) -> MusicTags(album = "Other")
                song(11) -> MusicTags(album = "Same", albumArtist = "Other")
                else -> MusicTags(album = "Same")
            }
        }
        assertEquals(listOf(9, 10, 11, 8, 7).map(::song), reads)
        assertEquals(listOf(8, 9, 10).map(::song), result)
    }

    @Test
    fun ordersByDiscAndTrackAndKeepsEmbeddedCueSeparate() = runBlocking {
        val result = adjacentAlbum((1..4).map(::song), song(1)) {
            when (it) {
                song(1) -> MusicTags(disc = 2, number = 1)
                song(2) -> MusicTags(number = 2)
                song(3) -> MusicTags(number = 1)
                else -> MusicTags(cue = listOf(PlaylistEntry("4.flac")))
            }
        }
        assertEquals(listOf(3, 2, 1).map(::song), result)
    }
}
