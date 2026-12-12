package com.hippo.ehviewer.library

import okio.Path.Companion.toPath
import org.junit.Assert.assertEquals
import org.junit.Test

class BrowseAutoModeTest {
    private val auto = BrowseContentMode.Auto

    @Test
    fun remoteListingKeepsRealFoldersAndGroupsImagesAndBooks() {
        val listing = classifyRemoteListingWithPeeks(
            "Root",
            listOf(RemoteChild("Album", true), RemoteChild("Empty", true)) +
                listOf("a.jpg", "clip.mp4", "book.pdf", "pack.cbz", "data.bin", ".hidden.jpg").map { RemoteChild(it, false) },
            mapOf("Album" to listOf(RemoteChild("page.png", false)), "Empty" to emptyList()),
            emptyMap(),
        )
        val sections = listing.filterRemoteByContentMode(auto, showHiddenFiles = false).toRemoteBrowseSections(auto)
        assertEquals(listOf("Album", "Empty"), sections.directories.map { it.name })
        assertEquals(setOf("Album", "Root", "pack.cbz"), sections.galleries.map { it.name }.toSet())
        assertEquals(listOf("clip.mp4"), sections.videos.map { it.name })
        assertEquals(listOf("book.pdf"), sections.documents.map { it.name })
        assertEquals(listOf("data.bin"), sections.files.map { it.name })
    }

    @Test
    fun promotedVideoRestoresBadgeOnRealFolderWithoutDuplicatingVideo() {
        val listing = classifyRemoteListingWithPeeks(
            "Root",
            listOf(RemoteChild("Movie", true)),
            mapOf("Movie" to listOf(RemoteChild("clip.mp4", false))),
            emptyMap(),
        )
        val sections = listing.filterRemoteByContentMode(auto).toRemoteBrowseSections(auto)
        val movie = sections.directories.single() as BrowseEntryRemote.Directory
        assertEquals(true, movie.hasVideo)
        assertEquals(false, movie.hasGallery)
        assertEquals(0, sections.videos.size)
    }

    @Test
    fun mixedFolderKeepsBothBadgeTagsWithPromotedVideo() {
        val listing = classifyRemoteListingWithPeeks(
            "Root",
            listOf(RemoteChild("Mixed", true)),
            mapOf("Mixed" to listOf(RemoteChild("page.png", false), RemoteChild("clip.mp4", false))),
        )
        val directories = listing.filterRemoteByContentMode(auto).filterIsInstance<BrowseEntryRemote.Directory>()
        val mixed = directories.single()
        assertEquals(true, mixed.hasGallery)
        assertEquals(true, mixed.hasVideo)
    }

    @Test
    fun localFilesOnlyDisappearWhenIncludedInVisibleGallery() {
        val root = "/root".toPath()
        val listing = listOf(
            BrowseEntry.FolderGallery("Root", root, pageCount = 1, coverPath = null, imageFileNames = listOf("page.jpg")),
            BrowseEntry.RegularFile("page.jpg", root / "page.jpg"),
            BrowseEntry.RegularFile("extra.png", root / "extra.png"),
            BrowseEntry.ArchiveGallery("book.epub", root / "book.epub"),
            BrowseEntry.VideoFile("clip.mp4", root / "clip.mp4"),
            BrowseEntry.VideoFile("@child", root / "child/clip.mp4", virtual = true),
        )
        val sections = listing.filterByContentMode(auto).toBrowseSections(auto)
        assertEquals(listOf("Root"), sections.galleries.map { it.name })
        assertEquals(listOf("book.epub"), sections.documents.map { it.name })
        assertEquals(listOf("clip.mp4"), sections.videos.map { it.name })
        assertEquals(listOf("extra.png"), sections.files.map { it.name })

        val smallHidden = listing.filterByContentModeWithFolderFallback(auto, showHidden = false, showSmallGalleries = false)
        assertEquals(listOf("page.jpg", "extra.png"), smallHidden.entries.toBrowseSections(auto).files.map { it.name })
    }
}
