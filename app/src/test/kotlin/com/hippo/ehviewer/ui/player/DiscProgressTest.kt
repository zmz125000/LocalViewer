package com.hippo.ehviewer.ui.player

import com.ehviewer.core.database.model.ProgressInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DiscProgressTest {
    @Test
    fun folderBundleUsesOneHistorySourceWithSeparateTitleProgress() {
        val root = InternalVideoSource.Smb(1, "Movies/VIDEO_TS")
        val first = DiscProgram("VTS_01_0.IFO", DiscTitle("first", 90000, emptyList(), listName = "VTS_01_0.IFO"))
        val second = DiscProgram("VTS_02_0.IFO", DiscTitle("second", 60000, emptyList(), listName = "VTS_02_0.IFO"))
        val programs = listOf(first, second)
        val disc = VideoDisc(root, programs, programs.associate { it.name to root.child(it.name) })
        val playlist = disc.playlist(first, folderBundle = true)
        val created = InternalVideoPlaylistRegistry.createDisc(root, playlist)
        try {
            assertEquals(listOf(root, root), created.session.items)
            assertEquals(root.child(first.name), playlist.member(0)?.file)
            assertEquals(root.child(second.name), playlist.member(1)?.file)
            assertEquals("VTS_01_0.IFO", playlist.progressKey(root, 0))
            assertEquals("VTS_02_0.IFO", playlist.progressKey(root, 1))
        } finally {
            InternalVideoPlaylistRegistry.remove(created.session.id)
        }
    }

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
        assertEquals("00001.M2TS", both.lastDiscTitle())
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
        assertNull(updated.lastDiscTitle())
        assertEquals(9000, updated.forTitle(dvd.progressKey(source, 1))?.page)
    }
}
