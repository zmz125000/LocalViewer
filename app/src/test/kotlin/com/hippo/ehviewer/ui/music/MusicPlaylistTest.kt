package com.hippo.ehviewer.ui.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MusicPlaylistTest {
    @Test
    fun cueUsesIndexOneAndResetsAtFileBoundary() {
        val songs = parsePlaylist(
            "cue",
            """
            TITLE "Best of"
            PERFORMER "ZARD"
            FILE "Disc 1.flac" WAVE
              TRACK 01 AUDIO
                TITLE "あなたを感じていたい"
                INDEX 01 00:00:00
              TRACK 02 AUDIO
                PERFORMER "Guest"
                INDEX 00 03:00:00
                INDEX 01 03:01:15
            FILE "Disc 2.flac" WAVE
              TRACK 03 AUDIO
                INDEX 01 00:00:00
            """.trimIndent(),
        )
        assertEquals(3, songs.size)
        assertEquals("あなたを感じていたい", songs[0].title)
        assertEquals("Best of", songs[0].album)
        assertEquals(181200000L, songs[0].endUs)
        assertEquals(1, songs[0].trackNumber)
        assertEquals(181200L, songs[0].playingTimeMs(300000))
        assertEquals(118800L, songs[1].playingTimeMs(300000))
        assertNull(songs[1].playingTimeMs(null))
        assertEquals(songs[0].endUs, songs[1].startUs)
        assertEquals("Guest", songs[1].artist)
        assertNull(songs[1].endUs)
        assertEquals("Disc 2.flac", songs[2].path)
        assertEquals("ZARD", songs[2].artist)
    }

    @Test
    fun orderedPlaylistsPreserveRepeatedEntries() {
        val songs = parsePlaylist("m3u8", "#EXTM3U\r\n#EXTINF:4,First\r\na.mp3\r\na.mp3")
        assertEquals(listOf("a.mp3", "a.mp3"), songs.map { it.path })
        assertEquals("First", songs.first().title)
        assertEquals(4000L, songs.first().playingTimeMs(null))
        assertNull(songs.last().playingTimeMs(null))
        assertNull(songs.last().title)
        val pls = parsePlaylist("pls", "[playlist]\nFile2=b.mp3\nTitle1=A\nFile1=a.mp3")
        assertEquals(listOf("a.mp3", "b.mp3"), pls.map { it.path })
        assertEquals("A", pls.first().title)
    }

    @Test
    fun captionsAvoidRepeatingTrackNumbers() {
        assertEquals("2. Title", MusicTags(title = "Title", number = 2).caption("02.flac"))
        assertEquals("Title", MusicTags(title = "Title", number = 2).caption("02.flac", showTrackNumber = false))
        assertEquals("02 - Title.flac", MusicTags(number = 2).caption("02 - Title.flac"))
        assertEquals("Title", MusicTags(title = "Title").caption("02.flac"))
    }

    @Test
    fun unknownStreamDurationIsOmitted() {
        val entry = parsePlaylist("m3u", "#EXTINF:-1,Radio\nhttps://example.org/stream").single()
        assertNull(entry.playingTimeMs(null))
        assertEquals(12345L, parsePlaylist("pls", "[playlist]\nFile1=one.mp3\nLength1=12.345").single().durationMs)
    }
}
