package com.hippo.ehviewer.ui.player

import com.ehviewer.core.database.model.ProgressInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DiscProgressTest {
    @Test
    fun isoResumesByPlaylistEvenWhenFilteredOrderChanges() {
        val source = InternalVideoSource.Local("/disc.iso")
        val feature = DiscTitle("00001.m2ts", 7200000, emptyList(), listName = "00800.mpls")
        val stream = feature.copy(listName = feature.name)
        val first = DiscPlaylist(listOf(feature, stream)) { error("unexpected open") }
        val reopened = DiscPlaylist(listOf(stream, feature)) { error("unexpected open") }
        val gid = source.progressGid()
        val saved = ProgressInfo(gid, 630000, "audio", "sub").mergeTitle(first.progressKey(source, 0), null)
        assertEquals(gid, saved.gid)
        assertNull(saved.forTitle(first.progressKey(source, 1)))
        val both = ProgressInfo(gid, 25000).mergeTitle(first.progressKey(source, 1), saved)
        val resumed = requireNotNull(both.forTitle(reopened.progressKey(source, 1)))
        assertEquals(630000, resumed.page)
        assertEquals("audio", resumed.audioTrack)
        assertEquals("sub", resumed.subtitleTrack)
        assertEquals(25000, both.forTitle(reopened.progressKey(source, 0))?.page)
    }

    @Test
    fun dvdKeepsItsExistingFirstTitleProgress() {
        val source = InternalVideoSource.Local("/dvd.iso")
        val title = DiscTitle("VTS_01_1.VOB", 3600000, emptyList(), listName = "VTS_01_0.IFO")
        val dvd = DiscPlaylist(listOf(title, title.copy(listName = title.name))) { error("unexpected open") }
        val saved = ProgressInfo(1, 30000)
        val both = ProgressInfo(1, 9000).mergeTitle(dvd.progressKey(source, 1), saved)
        assertEquals(30000, both.forTitle(dvd.progressKey(source, 0))?.page)
        val updated = ProgressInfo(1, 40000).mergeTitle(dvd.progressKey(source, 0), both)
        assertEquals(9000, updated.forTitle(dvd.progressKey(source, 1))?.page)
    }
}
