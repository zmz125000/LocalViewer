package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.LocalHistoryTarget
import com.hippo.ehviewer.ui.main.BrowseCover
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class MusicHistoryTest {
    @Test
    fun playlistHistoryUsesFullFilenameEvenWithAlbumTags() = runBlocking {
        for (name in listOf("playlist.m3u8", "my list.m3u")) {
            val file = MusicTrack(name, BrowseCover.Smb(2, "Music/$name"), 0, 0)
            val song = file.copy(
                name = "01.flac",
                streamUrl = "https://example.org/01.flac",
                entry = PlaylistEntry("01.flac", album = "Album"),
                playlist = file,
            )
            val info = song.albumInfo()
            assertEquals(name, info.title)
            assertEquals(name, LocalHistory.fileNameOfHistory(info))
        }
    }

    @Test
    fun groupsTracksByAlbumWithinSourceAndFolder() {
        val first = LocalHistoryTarget.SmbFile(2, "Music/01.flac")
        fun album(file: LocalHistoryTarget, key: String = "album:Best") = LocalHistory.musicAlbumInfo(file, "Best", key)
        val record = album(first)
        assertEquals(first, LocalHistory.parse(record))
        assertEquals(record.gid, album(first.copy(remotePath = "Music/02.flac")).gid)
        assertNotEquals(record.gid, album(first.copy(remotePath = "Other/01.flac")).gid)
        assertNotEquals(record.gid, album(first.copy(sourceId = 3)).gid)
        assertNotEquals(record.gid, album(LocalHistoryTarget.WebDavFile(2, first.remotePath)).gid)
        assertNotEquals(record.gid, album(first, "playlist:Best.cue").gid)
        assertNotEquals(record.gid, album(first, "album:Other").gid)
    }
}
