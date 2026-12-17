package com.hippo.ehviewer.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaTypesTest {
    @Test
    fun textOverrideIncludesPlaylistSourcesWithoutChangingTheirDefaultHandler() {
        for (name in listOf("mix.M3U8", "album.cue", "log.LOG", "a.xspf", "sub.srt", "a.json", "a.kt", "README")) {
            assertTrue(name, canOpenAsText(name))
            assertFalse(name, isEbookFileName(name))
        }
        for (name in listOf("album.iso", "track.flac", "clip.ts", "art.jpg", "book.pdf", "album.cue.bin")) {
            assertFalse(name, canOpenAsText(name))
        }
    }

    @Test
    fun knownNonVideoNonPdfTypesAreSpecific() {
        assertEquals("audio/mpeg", mimeTypeForFileName("track.mp3"))
        assertEquals("audio/flac", mimeTypeForFileName("album.FLAC"))
        assertEquals(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            mimeTypeForFileName("notes.docx"),
        )
        assertEquals("application/vnd.android.package-archive", mimeTypeForFileName("app.apk"))
        assertEquals("text/plain", mimeTypeForFileName("readme.txt"))
        assertEquals("application/zip", mimeTypeForFileName("pack.zip"))
        assertEquals("image/jpeg", mimeTypeForFileName("shot.jpg"))
        assertEquals("image/heif", mimeTypeForFileName("clip.hif"))
    }

    @Test
    fun videoAndPdfStayOnTheirTypes() {
        assertEquals("video/mp4", mimeTypeForFileName("clip.mp4"))
        assertEquals("application/pdf", mimeTypeForFileName("doc.pdf"))
        assertTrue(mimeTypeForFileName("clip.mp4").startsWith("video/"))
    }

    @Test
    fun browseDocumentsCoverOfficeTextAndEbooks() {
        assertTrue(isBrowseDocumentFileName("guide.pdf"))
        assertTrue(isBrowseDocumentFileName("book.EPUB"))
        assertTrue(isBrowseDocumentFileName("notes.docx"))
        assertTrue(isBrowseDocumentFileName("sheet.xlsx"))
        assertTrue(isBrowseDocumentFileName("deck.pptx"))
        assertTrue(isBrowseDocumentFileName("paper.odt"))
        assertTrue(isBrowseDocumentFileName("readme.txt"))
        assertTrue(isBrowseDocumentFileName("index.html"))
        assertTrue(isBrowseDocumentFileName("novel.mobi"))
        assertTrue(isMobiFileName("novel.mobi"))
        assertTrue(isMobiFileName("novel.MOBI"))
        assertFalse(isMobiFileName("novel.azw"))
        assertFalse(isMobiFileName("guide.pdf"))
        assertTrue(isMobiContainerFileName("novel.mobi"))
        assertTrue(isMobiContainerFileName("novel.AZW"))
        assertTrue(isMobiContainerFileName("comic.azw3"))
        assertFalse(isMobiContainerFileName("guide.pdf"))
        assertFalse(isMobiContainerFileName(".hidden.mobi"))
        assertFalse(isBrowseDocumentFileName("pack.zip"))
        assertFalse(isBrowseDocumentFileName("pack.cbz"))
        assertTrue(isNonDocumentArchiveFileName("pack.cbz"))
        assertTrue(isNonDocumentArchiveFileName("vol.zip"))
        assertFalse(isNonDocumentArchiveFileName("guide.pdf"))
        assertFalse(isNonDocumentArchiveFileName("book.epub"))
        assertFalse(isNonDocumentArchiveFileName("notes.txt"))
        assertFalse(isBrowseDocumentFileName("clip.mp4"))
        assertFalse(isBrowseDocumentFileName("shot.jpg"))
        assertFalse(isBrowseDocumentFileName(".secret.txt"))
        assertTrue(isDocumentFileName("guide.pdf"))
        assertFalse(isDocumentFileName("notes.docx"))
    }

    @Test
    fun ebookReaderTypesAreEpubTextHtmlFb2() {
        assertTrue(isEbookFileName("novel.epub"))
        assertTrue(isEbookFileName("notes.TXT"))
        assertTrue(isEbookFileName("page.html"))
        assertTrue(isEbookFileName("book.fb2"))
        assertTrue(isEbookFileName("readme.md"))
        assertTrue(isPdfOrEbookFileName("guide.pdf"))
        assertTrue(isPdfOrEbookFileName("novel.epub"))
        assertFalse(isEbookFileName("guide.pdf"))
        assertFalse(isEbookFileName("pack.zip"))
        assertFalse(isEbookFileName("shot.jpg"))
        assertFalse(isEbookFileName(".hidden.txt"))
    }

    @Test
    fun packagedEbooksArePhotoGalleriesLooseTextIsNot() {
        assertTrue(isPhotoGalleryEbookFileName("novel.mobi"))
        assertTrue(isPhotoGalleryEbookFileName("comic.AZW3"))
        assertTrue(isPhotoGalleryEbookFileName("book.azw"))
        assertTrue(isPhotoGalleryEbookFileName("story.fb2"))
        assertTrue(isBrowsePhotoGalleryFileName("guide.pdf"))
        assertTrue(isBrowsePhotoGalleryFileName("book.epub"))
        assertTrue(isBrowsePhotoGalleryFileName("novel.mobi"))
        assertFalse(isPhotoGalleryEbookFileName("guide.pdf"))
        assertFalse(isPhotoGalleryEbookFileName("notes.txt"))
        assertFalse(isPhotoGalleryEbookFileName("readme.md"))
        assertFalse(isPhotoGalleryEbookFileName("readme.markdown"))
        assertFalse(isPhotoGalleryEbookFileName("page.html"))
        assertFalse(isPhotoGalleryEbookFileName("memo.docx"))
        assertFalse(isPhotoGalleryEbookFileName(".hidden.mobi"))
        assertFalse(isBrowsePhotoGalleryFileName("notes.txt"))
    }

    @Test
    fun zipAsDirExtensionsAreZipAndCbzOnly() {
        assertTrue(isZipArchiveFileName("album.zip"))
        assertTrue(isZipArchiveFileName("album.CBZ"))
        assertFalse(isZipArchiveFileName("album.rar"))
        assertFalse(isZipArchiveFileName("album.cbr"))
        assertFalse(isZipArchiveFileName("album.7z"))
        assertFalse(isZipArchiveFileName("album.tar"))
        assertFalse(isZipArchiveFileName("album.cbt"))
        assertFalse(isZipArchiveFileName("album.pdf"))
        assertFalse(isZipArchiveFileName("album.epub"))
    }

    @Test
    fun openCacheConfirmIsOver100MiB() {
        assertFalse(needsOpenCacheConfirm(null))
        assertFalse(needsOpenCacheConfirm(OPEN_CACHE_WARN_BYTES))
        assertFalse(needsOpenCacheConfirm(OPEN_CACHE_WARN_BYTES - 1))
        assertTrue(needsOpenCacheConfirm(OPEN_CACHE_WARN_BYTES + 1))
        assertEquals(100L * 1024L * 1024L, OPEN_CACHE_WARN_BYTES)
    }

    @Test
    fun platformVideoThumbsUseABlacklist() {
        assertTrue(isPlatformVideoThumbFileName("clip.mp4"))
        assertTrue(isPlatformVideoThumbFileName("film.MKV"))
        assertTrue(isPlatformVideoThumbFileName("show.webm"))
        assertTrue(isPlatformVideoThumbFileName("clip.m4v"))
        assertTrue(isPlatformVideoThumbFileName("phone.3gp"))
        assertTrue(isPlatformVideoThumbFileName("movie.mov"))
        assertTrue(isPlatformVideoThumbFileName("stream.ts"))
        assertTrue(isPlatformVideoThumbFileName("disc.m2ts"))
        assertTrue(isPlatformVideoThumbFileName("cam.mts"))
        assertTrue(isPlatformVideoThumbFileName("dir/clip.mp4"))
        assertFalse(isPlatformVideoThumbFileName("old.avi"))
        assertFalse(isPlatformVideoThumbFileName("old.AVI"))
        assertFalse(isPlatformVideoThumbFileName("tape.wmv"))
        assertFalse(isPlatformVideoThumbFileName("tape.asf"))
        assertFalse(isPlatformVideoThumbFileName("flash.flv"))
        assertFalse(isPlatformVideoThumbFileName("movie.rmvb"))
        assertFalse(isPlatformVideoThumbFileName("movie.rm"))
        assertFalse(isPlatformVideoThumbFileName("disc.mpg"))
        assertFalse(isPlatformVideoThumbFileName("disc.mpeg"))
        assertFalse(isPlatformVideoThumbFileName("dvd.vob"))
        assertFalse(isPlatformVideoThumbFileName("clip.ogv"))
        assertFalse(isPlatformVideoThumbFileName("[Group] Title [Hi10P][1080p].mkv"))
        assertFalse(isPlatformVideoThumbFileName("show.hi10p.mp4"))
        assertFalse(isPlatformVideoThumbFileName("SHOW.HI10P.MKV"))
        assertTrue(isPlatformVideoThumbFileName("high.mp4"))
        assertFalse(isPlatformVideoThumbFileName(".hidden.mp4"))
        assertTrue(isVideoFileName("old.avi"))
        assertTrue(isVideoFileName("tape.wmv"))
        assertTrue(isVideoFileName("movie.RMVB"))
        assertTrue(isVideoFileName("movie.rm"))
    }

    @Test
    fun zipMemberCoverExtractIsImageAndVideoOnly() {
        assertTrue(isZipMemberCoverExtractAllowed("Album/a.jpg"))
        assertTrue(isZipMemberCoverExtractAllowed("clip.MP4"))
        assertFalse(isZipMemberCoverExtractAllowed("notes.pdf"))
        assertFalse(isZipMemberCoverExtractAllowed("nested.zip"))
        assertFalse(isZipMemberCoverExtractAllowed("readme.txt"))
        assertFalse(isZipMemberCoverExtractAllowed("doc.epub"))
        assertFalse(isZipMemberCoverExtractAllowed("noext"))
    }

    @Test
    fun unknownUsesGenericViewMime() {
        assertEquals(GENERIC_FILE_MIME, mimeTypeForFileName("noext"))
        assertEquals(GENERIC_FILE_MIME, mimeTypeForFileName("weird.unknownfmt"))
        assertFalse(mimeTypeForFileName("weird.unknownfmt") == "application/octet-stream")
    }
}
