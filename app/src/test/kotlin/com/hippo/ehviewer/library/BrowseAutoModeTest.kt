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
        assertEquals(listOf("Empty"), sections.directories.map { it.name })
        assertEquals(setOf("Album", "Root", "pack.cbz"), sections.galleries.map { it.name }.toSet())
        assertEquals(listOf("clip.mp4"), sections.videos.map { it.name })
        assertEquals(listOf("book.pdf"), sections.documents.map { it.name })
        assertEquals(listOf("data.bin"), sections.files.map { it.name })
    }

    @Test
    fun promotedVideoReplacesItsFolderWhenItIsTheOnlyFile() {
        val listing = classifyRemoteListingWithPeeks(
            "Root",
            listOf(RemoteChild("Movie", true)),
            mapOf("Movie" to listOf(RemoteChild("clip.mp4", false))),
            emptyMap(),
        )
        val sections = listing.filterRemoteByContentMode(auto).toRemoteBrowseSections(auto)
        assertEquals(emptyList<BrowseEntryRemote>(), sections.directories)
        assertEquals("Movie/clip.mp4", (sections.videos.single() as BrowseEntryRemote.VideoFile).fileName)
        val virtualOff = listing.filterRemoteByContentMode(auto, showVirtualGalleries = false).toRemoteBrowseSections(auto)
        assertEquals(listOf("Movie"), virtualOff.directories.map { it.name })
        assertEquals(emptyList<BrowseEntryRemote>(), virtualOff.videos)
    }

    @Test
    fun mixedFolderKeepsBothBadgeTagsWithPromotedVideo() {
        val listing = classifyRemoteListingWithPeeks(
            "Root",
            listOf(RemoteChild("Mixed", true)),
            mapOf(
                "Mixed" to listOf(RemoteChild("page.png", false), RemoteChild("clip.mp4", false), RemoteChild("notes.txt", false)),
            ),
        )
        val directories = listing.filterRemoteByContentMode(auto).toRemoteBrowseSections(auto).directories.filterIsInstance<BrowseEntryRemote.Directory>()
        val mixed = directories.single()
        assertEquals(true, mixed.hasGallery)
        assertEquals(true, mixed.hasVideo)
    }

    @Test
    fun nestedPromotionKeepsParentWhenAnyGalleryIsFilteredOut() {
        val listing = classifyRemoteListingWithPeeks(
            "Root",
            listOf(RemoteChild("Parent", true)),
            mapOf("Parent" to listOf(RemoteChild("Album", true), RemoteChild("Movie", true))),
            mapOf(
                "Parent/Album" to listOf(RemoteChild("page.png", false)),
                "Parent/Movie" to listOf(RemoteChild("clip.mp4", false)),
            ),
        )
        val filtered = listing.filterRemoteByContentMode(auto)
        val expanded = filtered.toRemoteBrowseSections(auto)
        assertEquals(emptyList<BrowseEntryRemote>(), expanded.directories)
        assertEquals(1, expanded.galleries.size)
        assertEquals(1, expanded.videos.size)

        val smallHidden = filtered.filterRemoteSmallGalleries(showSmall = false).toRemoteBrowseSections(auto)
        assertEquals(listOf("Parent"), smallHidden.directories.map { it.name })
        assertEquals(emptyList<BrowseEntryRemote>(), smallHidden.videos)
    }

    @Test
    fun localAutoUsesPromotedRoutesWhenTheScannerConfirmsCoverage() {
        val folder = "/root/Album".toPath()
        val listing = listOf(
            BrowseEntry.Directory(
                "Album",
                folder,
                hasVideo = false,
                hasGallery = true,
                presence = DirPresence.LeafImages,
                autoPromotionCount = 1,
            ),
            BrowseEntry.FolderGallery("Album", folder, relativeName = "Album", pageCount = 1, coverPath = null),
        )
        assertEquals(emptyList<BrowseEntry>(), listing.filterByContentMode(auto).toBrowseSections(auto).directories)
        assertEquals(listOf("Album"), listing.filterByContentMode(BrowseContentMode.Folder).toBrowseSections(BrowseContentMode.Folder).directories.map { it.name })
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

    @Test
    fun osMetadataJunkFilesDoNotKeepPromotedGalleryDirVisible() {
        val listing = classifyRemoteListingWithPeeks(
            "Root",
            listOf(RemoteChild("Album", true), RemoteChild("HiddenAlbum", true), RemoteChild("WithNotes", true)),
            mapOf(
                "Album" to listOf(
                    RemoteChild("001.jpg", false),
                    RemoteChild("002.jpg", false),
                    RemoteChild("Thumbs.db", false),
                    RemoteChild("desktop.ini", false),
                    RemoteChild(".DS_Store", false),
                    RemoteChild("._001.jpg", false),
                    RemoteChild(".directory", false),
                    RemoteChild("Picasa.ini", false),
                    RemoteChild("__MACOSX", true),
                ),
                "HiddenAlbum" to listOf(
                    RemoteChild("001.jpg", false),
                    RemoteChild(".nomedia", false),
                ),
                "WithNotes" to listOf(
                    RemoteChild("001.jpg", false),
                    RemoteChild("notes.txt", false),
                ),
            ),
            emptyMap(),
        )
        val sections = listing.filterRemoteByContentMode(auto, showHiddenFiles = false).toRemoteBrowseSections(auto)
        assertEquals(listOf("WithNotes"), sections.directories.map { it.name })
        assertEquals(setOf("Album", "WithNotes"), sections.galleries.map { it.name }.toSet())

        val withHidden = listing.filterRemoteByContentMode(auto, showHiddenFiles = true).toRemoteBrowseSections(auto)
        assertEquals(listOf("WithNotes"), withHidden.directories.map { it.name })
        assertEquals(setOf("Album", "HiddenAlbum", "WithNotes"), withHidden.galleries.map { it.name }.toSet())
    }

    @Test
    fun dvdOnlyFoldersAreTaggedRegardlessOfName() {
        val listing = classifyRemoteListingWithPeeks(
            "Root",
            listOf(
                RemoteChild("Concert", true),
                RemoteChild("Mixed", true),
                RemoteChild("NoVob", true),
            ),
            mapOf(
                "Concert" to listOf(
                    RemoteChild("VIDEO_TS.IFO", false),
                    RemoteChild("VIDEO_TS.BUP", false),
                    RemoteChild("VTS_01_0.IFO", false),
                    RemoteChild("VTS_01_1.VOB", false),
                    RemoteChild("VTS_01_2.VOB", false),
                    RemoteChild("cover.jpg", false),
                    RemoteChild("notes.txt", false),
                    RemoteChild("Thumbs.db", false),
                ),
                "Mixed" to listOf(
                    RemoteChild("VTS_01_1.VOB", false),
                    RemoteChild("bonus.mkv", false),
                ),
                "NoVob" to listOf(
                    RemoteChild("VIDEO_TS.IFO", false),
                    RemoteChild("VIDEO_TS.BUP", false),
                ),
            ),
            emptyMap(),
        )
        val byName = listing.filterIsInstance<BrowseEntryRemote.Directory>().associateBy { it.name }
        assertEquals(true, byName.getValue("Concert").isDvdFolder)
        assertEquals(false, byName.getValue("Mixed").isDvdFolder)
        assertEquals(false, byName.getValue("NoVob").isDvdFolder)
    }
}
