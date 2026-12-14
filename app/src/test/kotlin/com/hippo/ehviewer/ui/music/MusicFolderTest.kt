package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.ui.main.BrowseCover
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MusicFolderTest {
    private fun track(name: String) = MusicTrack(name, BrowseCover.Smb(1, "album/$name"), 0, 0)
    private val song = track("single.flac")
    private val playlist = track("list.m3u")
    private val folder = MusicFolder(
        mapOf(1 to song, 2 to track("a.flac"), 3 to track("b.flac"), 4 to playlist),
        listOf(listOf(1), listOf(2, 3)),
        enabled = true,
        grouped = true,
        scanOnPlay = false,
    )

    @Test
    fun standaloneSongKeepsSingleAlbumQueueWhilePlaylistCanResolveSiblings() {
        assertEquals(listOf(song), folder.queueFor(song))
        assertEquals(folder.queue, folder.queueFor(playlist))
    }

    @Test
    fun playlistRowsResolveOnlyTheirActualFolderFile() {
        val row = song.copy(entry = PlaylistEntry(song.name), playlist = playlist)
        assertEquals(1, folder.fileFor(row))
        assertNull(folder.fileFor(row.copy(source = BrowseCover.Smb(1, "other/single.flac"))))
        assertNull(folder.fileFor(row.copy(source = playlist.source, streamUrl = "https://example.com/song")))
    }

    @Test
    fun singleFileRipUsesAlbumSectionAndKeepsCuePositions() {
        val cue = track("rip.cue")
        val entries = cueTracks(
            """
            TITLE "Record"
            FILE "single.wav" WAVE
              TRACK 01 AUDIO
                INDEX 01 00:00:00
              TRACK 02 AUDIO
                INDEX 01 03:00:00
            """.trimIndent(),
        )
        assertEquals(true, singleFileCue(entries))
        val album = cue.resolvePlaylist(listOf(song), entries)
        assertEquals("Record", album.title)
        assertEquals(listOf(song.source, song.source), album.tracks.map { it.source })
        assertEquals(180_000_000L, album.tracks.last().entry?.startUs)
        val files = MusicFolder(
            mapOf(1 to song, 2 to cue, 3 to track("mixed.cue"), 4 to track("list.m3u8")),
            listOf(listOf(1)),
            enabled = true,
            grouped = false,
            scanOnPlay = false,
            cueAlbums = mapOf(2 to album),
        )
        assertEquals(listOf(1, 2), files.musicFiles)
        assertEquals(listOf(3, 4), files.playlists)
        assertEquals(listOf(song), files.queue)
    }

    @Test
    fun mixedAndEmptyCuesRemainPlaylists() {
        val entries = cueTracks(
            """
            FILE "one.flac" WAVE
              TRACK 01 AUDIO
                INDEX 01 00:00:00
            FILE "two.flac" WAVE
              TRACK 02 AUDIO
                INDEX 01 00:00:00
            """.trimIndent(),
        )
        assertEquals(2, entries.size)
        assertEquals(false, singleFileCue(entries))
        assertEquals(false, singleFileCue(emptyList()))
    }
}
