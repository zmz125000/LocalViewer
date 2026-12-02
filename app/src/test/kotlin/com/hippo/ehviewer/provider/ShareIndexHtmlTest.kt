package com.hippo.ehviewer.provider

import com.hippo.ehviewer.ui.OpenFileExternally
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareIndexHtmlTest {
    @Test
    fun indexAlwaysOffersDownloadAndZip() {
        val html = ExternalHttpStreamServer.buildShareIndexHtml(
            heading = "Files",
            showParent = false,
            dirs = listOf("Album"),
            files = listOf("a.jpg", "b c.png"),
        )
        assertTrue(html.contains("id=\"dl-files\">Download</button>"))
        assertTrue(html.contains("href=\"?dl=zip\">Download as zip</a>"))
        assertTrue(html.contains("querySelectorAll(\"a.file-dl\")"))
        assertTrue(html.contains("href=\"Album/\">Album/</a>"))
        assertFalse(html.contains("Album/?dl="))
        assertTrue(html.contains("class=\"file-dl btn\" href=\"a.jpg?dl=1\" download=\"a.jpg\">Download</a>"))
        assertTrue(html.contains("class=\"file-dl btn\" href=\"b%20c.png?dl=1\" download=\"b c.png\">Download</a>"))
    }

    @Test
    fun folderOnlyPageStillShowsBothButtons() {
        val html = ExternalHttpStreamServer.buildShareIndexHtml(
            heading = "Album",
            showParent = true,
            dirs = listOf("Inner"),
            files = emptyList(),
        )
        assertTrue(html.contains("id=\"dl-files\">Download</button>"))
        assertTrue(html.contains("href=\"?dl=zip\">Download as zip</a>"))
        assertFalse(html.contains("class=\"file-dl"))
        assertTrue(html.contains("href=\"../\">..</a>"))
    }

    @Test
    fun galleryModeDetectionTriggersForLeafImagesOrExplicitGallery() {
        assertTrue(
            ExternalHttpStreamServer.shouldRenderGalleryHtml(
                dirs = emptyList(),
                files = listOf("01.jpg", "02.png"),
            ),
        )
        assertFalse(
            ExternalHttpStreamServer.shouldRenderGalleryHtml(
                dirs = listOf("Sub"),
                files = listOf("01.jpg"),
                forceGallery = false,
            ),
        )
        assertTrue(
            ExternalHttpStreamServer.shouldRenderGalleryHtml(
                dirs = listOf("Sub"),
                files = listOf("01.jpg"),
                forceGallery = true,
            ),
        )
        assertFalse(
            ExternalHttpStreamServer.shouldRenderGalleryHtml(
                dirs = emptyList(),
                files = listOf("movie.mp4", "book.pdf"),
                forceGallery = true,
            ),
        )
    }

    @Test
    fun galleryHtmlIncludesViewerPerFileDownloadAndZip() {
        val html = ExternalHttpStreamServer.buildShareIndexHtml(
            heading = "My Gallery",
            showParent = false,
            dirs = emptyList(),
            files = (1..8).map { "page $it.jpg" } + "notes.txt",
            galleryMode = true,
        )
        assertTrue(html.contains("id=\"gallery\" class=\"mode-grid\""))
        assertTrue(html.contains("id=\"mode-grid\""))
        assertTrue(html.contains("id=\"mode-scroll\""))
        assertTrue(html.contains("id=\"mode-files\""))
        assertTrue(html.contains("id=\"lb\""))
        assertTrue(html.contains("id=\"dl-files\">Download</button>"))
        assertTrue(html.contains("href=\"?dl=zip\">Download as zip</a>"))
        assertTrue(html.contains("class=\"file-dl btn\" href=\"page%201.jpg?dl=1\" download=\"page 1.jpg\">Download</a>"))
        assertTrue(html.contains("class=\"file-dl btn\" href=\"notes.txt?dl=1\" download=\"notes.txt\">Download</a>"))
        assertTrue(html.contains("fetchpriority=\"high\""))
        assertTrue(html.contains("loading=\"lazy\""))
        assertTrue(html.contains("--grid-size:200px"))
        assertTrue(html.contains("@media(max-width:600px){:root{--grid-size:100px"))
        assertTrue(html.contains("id=\"grid-size\""))
    }

    @Test
    fun directoryHtmlOffersPhotoVideoFilesContentFilters() {
        val html = ExternalHttpStreamServer.buildShareIndexHtml(
            heading = "Mixed",
            showParent = false,
            dirs = listOf("Sub"),
            files = listOf("01.jpg", "clip.mp4", "readme.pdf"),
            galleryMode = false,
        )
        assertTrue(html.contains("id=\"filter-all\""))
        assertTrue(html.contains("id=\"filter-photo\""))
        assertTrue(html.contains("id=\"filter-video\""))
        assertTrue(html.contains("id=\"filter-file\""))
        assertTrue(html.contains("data-kind=\"photo\""))
        assertTrue(html.contains("data-kind=\"video\""))
        assertTrue(html.contains("data-kind=\"file\""))
        assertTrue(html.contains("data-src=\"01.jpg\""))
    }

    @Test
    fun subdirInGalleryModeKeepsPhotoVideoFileFilters() {
        val html = ExternalHttpStreamServer.buildShareIndexHtml(
            heading = "Sub",
            showParent = true,
            dirs = emptyList(),
            files = listOf("01.jpg", "clip.mp4", "notes.txt"),
            galleryMode = true,
        )
        assertTrue(html.contains("id=\"filter-all\""))
        assertTrue(html.contains("id=\"filter-photo\""))
        assertTrue(html.contains("id=\"filter-video\""))
        assertTrue(html.contains("id=\"filter-file\""))
        assertTrue(html.contains("href=\"../\">..</a>"))
    }

    @Test
    fun galleryOnlyDirSourceCollectsDirectImagesOnly() {
        val backing = object : ExternalHttpStreamServer.HttpDirSource {
            override fun list(relativeDir: String): ExternalHttpStreamServer.HttpDirIndex = if (relativeDir.isEmpty()) {
                ExternalHttpStreamServer.HttpDirIndex(
                    files = listOf("10.jpg", "2.jpg", "clip.mp4", "notes.txt"),
                    dirs = listOf("Sub"),
                )
            } else {
                ExternalHttpStreamServer.HttpDirIndex(files = listOf("nested.jpg"))
            }

            override fun open(relativeFile: String): ExternalHttpStreamServer.FileEntry = ExternalHttpStreamServer.FileEntry(
                displayName = relativeFile,
                mimeType = "application/octet-stream",
                sizeBytes = 4L,
                open = { ExternalHttpStreamServer.BytesBody(ByteArray(4)) },
            )
        }
        val gallery = OpenFileExternally.galleryOnlyDirSource(backing)
        val root = gallery.list("")
        assertEquals(listOf("2.jpg", "10.jpg"), root.files)
        assertTrue(root.dirs.isEmpty())
        assertTrue(gallery.list("Sub").isEmpty)
        assertNotNull(gallery.open("2.jpg"))
        assertNull(gallery.open("clip.mp4"))
        assertNull(gallery.open("Sub/nested.jpg"))
    }
}
