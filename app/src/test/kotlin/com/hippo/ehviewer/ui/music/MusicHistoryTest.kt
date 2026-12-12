package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.LocalHistoryTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class MusicHistoryTest {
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
