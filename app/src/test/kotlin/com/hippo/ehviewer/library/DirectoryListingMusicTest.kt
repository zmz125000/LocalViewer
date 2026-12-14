package com.hippo.ehviewer.library

import java.nio.file.Files
import okio.Path.Companion.toPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectoryListingMusicTest {
    private fun listing(nested: Boolean = false) = classifyRemoteListingWithPeeks(
        currentDirName = "Artist",
        entries = listOf(RemoteChild("Album", true), RemoteChild("track.flac", false)),
        childPeeks = mapOf(
            "Album" to buildList {
                add(RemoteChild("10.flac", false))
                add(RemoteChild("2.flac", false))
                add(RemoteChild(".hidden.mp3", false))
                add(RemoteChild("cover.jpg", false))
                if (nested) add(RemoteChild("Disc", true))
            },
        ),
        grandPeeks = mapOf("Album/Disc" to listOf(RemoteChild("3.opus", false))),
    )

    @Test
    fun promotesOnlyVisibleAudioAndPreservesOrigin() {
        val rows = listing().filterRemoteByContentMode(BrowseContentMode.Music, showHiddenFiles = false)
        assertTrue(rows.all { it is BrowseEntryRemote.RegularFile })
        val songs = rows.filterIsInstance<BrowseEntryRemote.RegularFile>()
        assertEquals(setOf("Album/2.flac", "Album/10.flac", "track.flac"), songs.map { it.fileName }.toSet())
        assertEquals(listOf("2.flac", "10.flac"), songs.filter { it.promotedMusic?.cover == "cover.jpg" }.map { it.name })
        val index = listing().filterIsInstance<BrowseEntryRemote.Directory>().single().music!!
        val temp = Files.createTempDirectory("album-index").toFile()
        try {
            val disk = FolderIndexDisk(temp)
            assertTrue(disk.writeListing("Artist", listing()))
            val restored = disk.readListing("Artist")!!.filterIsInstance<BrowseEntryRemote.Directory>().single()
            assertEquals(index, restored.music)
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test
    fun localPromotionKeepsTheOriginalFilePath() {
        val index = listing().filterIsInstance<BrowseEntryRemote.Directory>().single().music
        val album = BrowseEntry.Directory("Album", "/Artist/Album".toPath(), hasVideo = false, hasGallery = false, presence = DirPresence.Empty, music = index)
        val tracks = listOf(album).filterByContentMode(BrowseContentMode.Music, showHiddenFiles = false).filterIsInstance<BrowseEntry.RegularFile>()
        assertEquals("Album/2.flac", tracks.first().relativeName)
        assertEquals("/Artist/Album/2.flac", tracks.first().path.toString())
    }

    @Test
    fun navigableBranchesAndDisabledPromotionKeepDirectory() {
        val rows = listing(true).filterRemoteByContentMode(BrowseContentMode.Music)
        assertEquals("Album", rows.filterIsInstance<BrowseEntryRemote.Directory>().single().name)
        val flat = listing().filterRemoteByContentMode(BrowseContentMode.Music, showVirtualGalleries = false)
        assertEquals(setOf("Album", "track.flac"), flat.map { it.name }.toSet())
        assertTrue(listing().filterRemoteByContentMode(BrowseContentMode.Media).none { it is BrowseEntryRemote.RegularFile })
    }
}
