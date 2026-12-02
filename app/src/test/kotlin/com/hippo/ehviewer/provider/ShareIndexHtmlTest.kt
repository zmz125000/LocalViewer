package com.hippo.ehviewer.provider

import org.junit.Assert.assertFalse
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
    }
}
