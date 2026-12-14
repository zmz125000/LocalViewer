package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.ui.main.BrowseCover
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MusicShelfTest {
    @Test
    fun groupingUsesAlbumDiscTrackAndParentForUntaggedFiles() {
        val tags = linkedMapOf(
            "a" to MusicTags(album = "One", disc = 2, number = 1),
            "b" to MusicTags(album = " one ", number = 2),
            "c" to MusicTags(album = "One", number = 1),
            "d" to MusicTags(album = "Two"),
            "e" to MusicTags(),
            "f" to MusicTags(albumArtist = "Various"),
            "g" to MusicTags(),
        )
        val groups = groupMusicTags(tags, mapOf("e" to "X", "f" to "X", "g" to "Y"))
        assertEquals(listOf(listOf("c", "b", "a"), listOf("d"), listOf("e", "f"), listOf("g")), groups)
    }

    @Test
    fun savedQueueKeepsCueBoundariesAndExcludesStreams() {
        val source = BrowseCover.Smb(4, "Artist/Album/test.flac")
        val file = MusicTrack("test.flac", source, 0, 0, entry = PlaylistEntry("test.flac", startUs = 123L, endUs = 456L))
        val saved = MusicBookmark("key", "Mix", songs = listOf(requireNotNull(file.savedSong())))
        assertEquals(file, Json.decodeFromString<MusicBookmark>(Json.encodeToString(saved)).songs!!.single().track())
        assertNull(file.copy(streamUrl = "https://example.com").savedSong())
    }
}
