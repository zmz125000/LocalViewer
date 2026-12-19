package com.hippo.ehviewer.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectoryListingVideoTagTest {
    @Test
    fun singleIsoPromotesAsVideoAndRemainsAMusicCandidate() {
        val entries = classifyRemoteListingWithPeeks(
            "Movies",
            listOf(RemoteChild("Film", true), RemoteChild("Second.ISO", false)),
            mapOf("Film" to listOf(RemoteChild("First.iso", false))),
        )
        val video = entries.filterRemoteByContentMode(BrowseContentMode.Video, false)
        assertTrue(video.none { it is BrowseEntryRemote.Directory })
        assertEquals(setOf("Second.ISO", "Film/First.iso"), video.filterIsInstance<BrowseEntryRemote.VideoFile>().map { it.fileName }.toSet())
        val folder = entries.filterRemoteByContentMode(BrowseContentMode.Folder, false)
        assertEquals("Film", folder.filterIsInstance<BrowseEntryRemote.Directory>().single().name)
        assertEquals("Second.ISO", folder.filterIsInstance<BrowseEntryRemote.VideoFile>().single().fileName)
        val music = entries.filterRemoteByContentMode(BrowseContentMode.Music, false)
        assertEquals(setOf("Second.ISO", "Film/First.iso"), music.filterIsInstance<BrowseEntryRemote.RegularFile>().map { it.fileName }.toSet())
    }

    @Test
    fun explicitFilterCanStayEmptyWhileInitialModeFallsBack() {
        val entries = listOf(BrowseEntryRemote.RegularFile("readme.txt"))
        val initial = entries.filterRemoteByContentModeWithFolderFallback(BrowseContentMode.Video, false)
        assertEquals(BrowseContentMode.Folder, initial.effectiveMode)
        val chosen = entries.filterRemoteByContentModeWithFolderFallback(BrowseContentMode.Video, false, allowFolderFallback = false)
        assertEquals(BrowseContentMode.Video, chosen.effectiveMode)
        assertTrue(chosen.entries.isEmpty())
    }

    @Test
    fun deepFolder_isVideoNavigableLikeGallery() {
        // Library/Shows/Season1/Episode1/… — grand peek only sees another directory.
        val entries = classifyRemoteListingWithPeeks(
            currentDirName = "Library",
            entries = listOf(RemoteChild(name = "Shows", isDirectory = true)),
            childPeeks = mapOf(
                "Shows" to listOf(RemoteChild(name = "Season1", isDirectory = true)),
            ),
            grandPeeks = mapOf(
                "Shows/Season1" to listOf(RemoteChild(name = "Episode1", isDirectory = true)),
            ),
        )
        val shows = entries.filterIsInstance<BrowseEntryRemote.Directory>().single { it.name == "Shows" }
        assertEquals(DirPresence.Navigable, shows.presence)
        assertTrue(shows.hasGallery)
        assertTrue(shows.hasVideo)
        assertTrue(shows.presence.visibleIn(BrowseContentMode.Galleries, shows.hasGallery, shows.hasVideo))
        assertTrue(shows.presence.visibleIn(BrowseContentMode.Video, shows.hasGallery, shows.hasVideo))
    }

    @Test
    fun largeSubtreeWithoutGrandPeek_isVideoNavigable() {
        val seasons = (1..SMB_PROMOTE_MAX_LEAVES + 1).map { i ->
            RemoteChild(name = "Season$i", isDirectory = true)
        }
        val entries = classifyRemoteListingWithPeeks(
            currentDirName = "Library",
            entries = listOf(RemoteChild(name = "Shows", isDirectory = true)),
            childPeeks = mapOf("Shows" to seasons),
        )
        val shows = entries.filterIsInstance<BrowseEntryRemote.Directory>().single { it.name == "Shows" }
        assertEquals(DirPresence.Navigable, shows.presence)
        assertTrue(shows.hasGallery)
        assertTrue(shows.hasVideo)
    }

    @Test
    fun archiveOnlyFolder_isGalleryNavigableNotVideo() {
        val entries = classifyRemoteListingWithPeeks(
            currentDirName = "Library",
            entries = listOf(RemoteChild(name = "Packs", isDirectory = true)),
            childPeeks = mapOf(
                "Packs" to listOf(RemoteChild(name = "vol1.zip", isDirectory = false)),
            ),
        )
        val packs = entries.filterIsInstance<BrowseEntryRemote.Directory>().single { it.name == "Packs" }
        assertEquals(DirPresence.Navigable, packs.presence)
        assertTrue(packs.hasGallery)
        assertFalse(packs.hasVideo)
        assertFalse(packs.hasDocument)
        assertTrue(packs.presence.visibleIn(BrowseContentMode.Galleries, packs.hasGallery, packs.hasVideo))
        assertFalse(packs.presence.visibleIn(BrowseContentMode.Video, packs.hasGallery, packs.hasVideo))
        assertFalse(packs.presence.visibleIn(BrowseContentMode.Document, packs.hasGallery, packs.hasVideo, packs.hasDocument))
    }

    @Test
    fun imagePlusArchiveFolder_staysNavigableNotLeaf() {
        val entries = classifyRemoteListingWithPeeks(
            currentDirName = "Library",
            entries = listOf(RemoteChild(name = "Comics", isDirectory = true)),
            childPeeks = mapOf(
                "Comics" to listOf(
                    RemoteChild(name = "01.jpg", isDirectory = false),
                    RemoteChild(name = "vol1.cbz", isDirectory = false),
                ),
            ),
        )
        val comics = entries.filterIsInstance<BrowseEntryRemote.Directory>().single { it.name == "Comics" }
        assertEquals(DirPresence.Navigable, comics.presence)
        val folderView = entries.filterRemoteByContentMode(BrowseContentMode.Folder)
        assertTrue(folderView.any { it is BrowseEntryRemote.Directory && it.name == "Comics" })
    }

    @Test
    fun imageOnlyPeek_isLeafHiddenInFolderMode() {
        val entries = classifyRemoteListingWithPeeks(
            currentDirName = "Library",
            entries = listOf(RemoteChild(name = "Comics", isDirectory = true)),
            childPeeks = mapOf(
                "Comics" to listOf(RemoteChild(name = "01.jpg", isDirectory = false)),
            ),
        )
        val comics = entries.filterIsInstance<BrowseEntryRemote.Directory>().single { it.name == "Comics" }
        assertEquals(DirPresence.LeafImages, comics.presence)
        val galleries = entries.filterRemoteByContentMode(BrowseContentMode.Galleries)
        assertTrue(galleries.none { it is BrowseEntryRemote.Directory && it.name == "Comics" })
        assertTrue(galleries.any { it is BrowseEntryRemote.FolderGallery && it.relativeName == "Comics" })
    }
}
