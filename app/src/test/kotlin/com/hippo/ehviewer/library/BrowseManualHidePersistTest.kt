package com.hippo.ehviewer.library

import com.ehviewer.core.database.model.LOCAL_GALLERY_KIND_ARCHIVE
import com.ehviewer.core.database.model.LOCAL_GALLERY_KIND_FOLDER
import com.ehviewer.core.database.model.LOCAL_GALLERY_KIND_VIDEO_FILE
import com.ehviewer.core.database.model.LOCAL_GALLERY_KIND_VIDEO_FOLDER
import com.ehviewer.core.database.model.LocalGalleryEntity
import com.ehviewer.core.model.BaseGalleryInfo
import okio.Path.Companion.toPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowseManualHidePersistTest {
    @Test
    fun itemKeyDistinctForSyntheticCurrentFolderGallery() {
        val parent = BrowseFolderId.local(1L, "comics")
        val childFolderKey = BrowseManualHidePersist.itemKey(parent, "sub")
        val subFolder = BrowseFolderId.local(1L, "comics/sub")
        val syntheticKey = BrowseManualHidePersist.itemKey(subFolder, "")
        assertEquals(subFolder.key, childFolderKey)
        assertNotEquals(subFolder.key, syntheticKey)
    }

    @Test
    fun localManualHiddenUsesSeparateFlagAndSameFilterBehavior() {
        val folder = BrowseFolderId.local(7L, "manga")
        val hiddenDir = BrowseEntry.Directory(
            name = "secret",
            path = "/root/manga/secret".toPath(),
            relativeName = "secret",
            hasVideo = false,
            hasGallery = true,
            presence = DirPresence.Navigable,
        )
        val visibleFile = BrowseEntry.RegularFile(
            name = "readme.txt",
            path = "/root/manga/readme.txt".toPath(),
        )
        val stored = setOf(BrowseManualHidePersist.itemKey(folder, "secret"))
        val tagged = listOf(hiddenDir, visibleFile).withManualHidden(folder, stored)

        val taggedDir = tagged[0] as BrowseEntry.Directory
        assertFalse(taggedDir.hidden)
        assertTrue(taggedDir.manualHidden)
        assertTrue(taggedDir.isHidden)
        assertFalse(tagged[1].manualHidden)

        val whenOff = tagged.filterByContentMode(BrowseContentMode.Folder, showHiddenFiles = false)
        assertEquals(listOf("readme.txt"), whenOff.map { it.name })

        val whenOn = tagged.filterByContentMode(BrowseContentMode.Folder, showHiddenFiles = true)
        assertEquals(listOf("secret", "readme.txt"), whenOn.map { it.name })
    }

    @Test
    fun remoteManualHiddenHidesPromotedLeafUnderHiddenSubfolderOnlyFromParent() {
        val parent = BrowseFolderId.smb(3L, "share/root")
        val promoted = BrowseEntryRemote.FolderGallery(
            name = "@box-leaf",
            relativeName = "box/leaf",
            pageCount = 12,
            coverFileName = "001.jpg",
            imageFileNames = listOf("001.jpg"),
            virtual = true,
        )
        val stored = setOf(BrowseManualHidePersist.itemKey(parent, "box"))

        val taggedInParent = listOf(promoted).withManualHidden(parent, stored)
        assertTrue(taggedInParent.single().manualHidden)
        assertTrue(
            taggedInParent.filterRemoteByContentMode(
                BrowseContentMode.Media,
                showHiddenFiles = false,
            ).isEmpty(),
        )
        assertEquals(
            1,
            taggedInParent.filterRemoteByContentMode(
                BrowseContentMode.Media,
                showHiddenFiles = true,
            ).size,
        )

        val insideBox = BrowseFolderId.smb(3L, "share/root/box")
        val directLeaf = BrowseEntryRemote.FolderGallery(
            name = "leaf",
            relativeName = "leaf",
            pageCount = 12,
            coverFileName = "001.jpg",
            imageFileNames = listOf("001.jpg"),
        )
        val taggedInside = listOf(directLeaf).withManualHidden(insideBox, stored)
        assertFalse(taggedInside.single().manualHidden)
    }

    @Test
    fun webDavArchiveManualHiddenRespectsParentRelativeName() {
        val folder = BrowseFolderId.webDav(9L, "books")
        val archive = BrowseEntryRemote.ArchiveGallery(
            name = "vol1.cbz",
            fileName = "vol1.cbz",
            parentRelativeName = "series",
        )
        val key = BrowseManualHidePersist.itemKey(folder, "series/vol1.cbz")
        val tagged = listOf(archive).withManualHidden(folder, setOf(key))
        assertTrue(tagged.single().manualHidden)
        assertFalse(tagged.single().hidden)
    }

    @Test
    fun isPathHiddenCoversItemAndAncestorsForLibraryScan() {
        val secretDir = BrowseFolderId.local(5L, "comics/secret")
        val stored = setOf(secretDir.key)
        assertTrue(BrowseManualHidePersist.isPathHidden(secretDir, stored))
        assertTrue(BrowseManualHidePersist.isPathHidden(BrowseFolderId.local(5L, "comics/secret/ch1"), stored))
        assertTrue(BrowseManualHidePersist.isPathHidden(BrowseFolderId.local(5L, "comics/secret/ch1/001.jpg"), stored))
        assertFalse(BrowseManualHidePersist.isPathHidden(BrowseFolderId.local(5L, "comics/secret2/001.jpg"), stored))
        assertFalse(BrowseManualHidePersist.isPathHidden(BrowseFolderId.local(5L, "comics/public/001.jpg"), stored))
    }

    @Test
    fun isManualHiddenHistoryRowCoversFolderDescendantsAndSyntheticGalleryOnly() {
        val dirInfo = BaseGalleryInfo(gid = 1L, token = LOCAL_BROWSE_TOKEN, uploader = "1\u0000comics/sub")
        val galleryInfo = BaseGalleryInfo(gid = 2L, token = LOCAL_FOLDER_TOKEN, uploader = "1\u0000comics/sub")
        val childInfo = BaseGalleryInfo(gid = 3L, token = LOCAL_FILE_TOKEN, uploader = "/root/comics/sub/a.mp4")
        val subFolder = BrowseFolderId.local(1L, "comics/sub")
        val childFolder = BrowseFolderId.local(1L, "comics/sub/a.mp4")
        val siblingFolder = BrowseFolderId.local(1L, "comics/sub2")

        val dirSet = setOf(subFolder.key)
        assertTrue(isManualHiddenHistoryRow(dirInfo, subFolder, dirSet))
        assertTrue(isManualHiddenHistoryRow(galleryInfo, subFolder, dirSet))
        assertTrue(isManualHiddenHistoryRow(childInfo, childFolder, dirSet))
        assertFalse(isManualHiddenHistoryRow(dirInfo, siblingFolder, dirSet))

        // Hiding synthetic current-folder gallery ("/.") matches the gallery row only.
        val syntheticSet = setOf(BrowseManualHidePersist.itemKey(subFolder, ""))
        assertTrue(isManualHiddenHistoryRow(galleryInfo, subFolder, syntheticSet))
        assertFalse(isManualHiddenHistoryRow(dirInfo, subFolder, syntheticSet))
        assertFalse(isManualHiddenHistoryRow(childInfo, childFolder, syntheticSet))
    }

    @Test
    fun dotHiddenSegmentAndHiddenRegistryDetectAttributeHiddenPaths() {
        assertTrue(BrowseManualHidePersist.hasDotHiddenSegment(".secret/page.jpg"))
        assertTrue(BrowseManualHidePersist.hasDotHiddenSegment("comics/.hidden/vol1.cbz"))
        assertFalse(BrowseManualHidePersist.hasDotHiddenSegment("comics/vol1.cbz"))
        assertFalse(BrowseManualHidePersist.hasDotHiddenSegment("./comics/vol1.cbz"))

        val parent = BrowseFolderId.smb(4L, "share")
        BrowseHiddenRegistry.note(parent, "win_hidden_dir", hidden = true)
        assertTrue(BrowseHiddenRegistry.isPathHidden(BrowseFolderId.smb(4L, "share/win_hidden_dir")))
        assertTrue(BrowseHiddenRegistry.isPathHidden(BrowseFolderId.smb(4L, "share/win_hidden_dir/ch1/001.jpg")))
        assertFalse(BrowseHiddenRegistry.isPathHidden(BrowseFolderId.smb(4L, "share/public_dir/001.jpg")))
        BrowseHiddenRegistry.note(parent, "win_hidden_dir", hidden = false)
        assertFalse(BrowseHiddenRegistry.isPathHidden(BrowseFolderId.smb(4L, "share/win_hidden_dir")))
    }

    @Test
    fun localGalleryHideKeyAndVisibilityCoverFoldersArchivesAndVideos() {
        val folder = LocalGalleryEntity(
            id = 1L,
            rootId = 7L,
            relativePath = "manga/vol1",
            title = "vol1",
            kind = LOCAL_GALLERY_KIND_FOLDER,
            pageCount = 10,
            coverPath = null,
            contentPath = "/tmp/manga/vol1",
            mtime = 0L,
        )
        val rootFolder = folder.copy(id = 2L, relativePath = ".")
        val archive = folder.copy(id = 3L, relativePath = "manga/book.cbz", kind = LOCAL_GALLERY_KIND_ARCHIVE)
        val videoFile = folder.copy(id = 4L, relativePath = "clips/ep1.mp4", kind = LOCAL_GALLERY_KIND_VIDEO_FILE)
        val videoFolder = folder.copy(id = 5L, relativePath = "clips", kind = LOCAL_GALLERY_KIND_VIDEO_FOLDER)

        assertEquals(BrowseFolderId.local(7L, "manga/vol1").key, BrowseManualHidePersist.localGalleryHideKey(folder))
        assertEquals("${BrowseFolderId.local(7L, "").key}/.", BrowseManualHidePersist.localGalleryHideKey(rootFolder))
        assertEquals(BrowseFolderId.local(7L, "manga/book.cbz").key, BrowseManualHidePersist.localGalleryHideKey(archive))
        assertEquals(BrowseFolderId.local(7L, "clips/ep1.mp4").key, BrowseManualHidePersist.localGalleryHideKey(videoFile))
        assertEquals(BrowseFolderId.local(7L, "clips").key, BrowseManualHidePersist.localGalleryHideKey(videoFolder))

        val hidden = setOf(
            BrowseManualHidePersist.localGalleryHideKey(rootFolder),
            BrowseFolderId.local(7L, "manga").key,
            BrowseFolderId.local(7L, "clips/ep1.mp4").key,
        )
        assertTrue(BrowseManualHidePersist.isLocalGalleryHidden(rootFolder, hidden))
        assertTrue(BrowseManualHidePersist.isLocalGalleryHidden(folder, hidden))
        assertTrue(BrowseManualHidePersist.isLocalGalleryHidden(archive, hidden))
        assertTrue(BrowseManualHidePersist.isLocalGalleryHidden(videoFile, hidden))
        assertFalse(BrowseManualHidePersist.isLocalGalleryHidden(videoFolder, hidden))
    }
}
