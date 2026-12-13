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
}
