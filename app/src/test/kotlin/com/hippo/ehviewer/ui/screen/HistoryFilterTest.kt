package com.hippo.ehviewer.ui.screen

import com.ehviewer.core.model.BaseGalleryInfo
import com.hippo.ehviewer.library.ExplorerWindows
import com.hippo.ehviewer.library.HISTORY_FILE_CATEGORY_MUSIC
import com.hippo.ehviewer.library.HISTORY_FILE_CATEGORY_VIDEO
import com.hippo.ehviewer.library.HistoryListingMode
import com.hippo.ehviewer.library.LOCAL_ARCHIVE_TOKEN
import com.hippo.ehviewer.library.LOCAL_BROWSE_TOKEN
import com.hippo.ehviewer.library.LOCAL_FILE_TOKEN
import com.hippo.ehviewer.library.LOCAL_FOLDER_TOKEN
import com.hippo.ehviewer.library.LOCAL_GALLERY_TOKEN
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.SMB_ARCHIVE_TOKEN
import com.hippo.ehviewer.library.SMB_BROWSE_TOKEN
import com.hippo.ehviewer.library.SMB_FILE_TOKEN
import com.hippo.ehviewer.library.SMB_FOLDER_TOKEN
import com.hippo.ehviewer.library.WEBDAV_ARCHIVE_TOKEN
import com.hippo.ehviewer.library.WEBDAV_BROWSE_TOKEN
import com.hippo.ehviewer.library.WEBDAV_FILE_TOKEN
import com.hippo.ehviewer.library.WEBDAV_FOLDER_TOKEN
import com.hippo.ehviewer.ui.main.BrowseOverflowKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryFilterTest {
    @Test
    fun catalogsAlsoKeepTheirRegularHistoryCategories() {
        val plex = item(WEBDAV_FILE_TOKEN, "Movie", "7\u0000film.mkv", HISTORY_FILE_CATEGORY_VIDEO)
        val opds = item(WEBDAV_FOLDER_TOKEN, "Book", "8\u0000book")
        val smb = item(SMB_FILE_TOKEN, "Other", "7\u0000film.mkv", HISTORY_FILE_CATEGORY_VIDEO)
        val rows = listOf(plex, opds, smb)
        val sources = mapOf(7L to HistorySection.Plex, 8L to HistorySection.Opds)
        fun filtered(section: HistorySection) = buildHistoryList(rows, HistoryListKey("", section, HistoryListingMode.Pdf, catalogs = sources)).shownFiles
        assertEquals(listOf(plex), filtered(HistorySection.Plex))
        assertEquals(listOf(opds), filtered(HistorySection.Opds))
        assertEquals(listOf(plex, smb), filtered(HistorySection.Video))
        assertEquals(rows, filtered(HistorySection.Media))
        val defaults = HistoryListKey("", HistorySection.Media, HistoryListingMode.Pdf, catalogs = sources)
        assertEquals(listOf(smb), buildHistoryList(rows, defaults.copy(defaultMask = HistorySection.Video.bit)).shownFiles)
        assertEquals(listOf(plex, opds), buildHistoryList(rows, defaults.copy(defaultMask = HistorySection.Plex.bit or HistorySection.Opds.bit)).shownFiles)
    }

    @Test
    fun taggedPlaybackUsesCategoryEvenWithAmbiguousNames() {
        for (token in listOf(LOCAL_FILE_TOKEN, SMB_FILE_TOKEN, WEBDAV_FILE_TOKEN)) {
            val video = item(token, "Clip", "123", HISTORY_FILE_CATEGORY_VIDEO)
            val album = item(token, "Album.mp4", "song.flac", HISTORY_FILE_CATEGORY_MUSIC)
            assertTrue(LocalHistory.isHistoryVideo(video))
            assertFalse(LocalHistory.isHistoryVideo(album))
            assertFalse(LocalHistory.isHistoryEbook(item(token, "Album.txt", "song.flac", HISTORY_FILE_CATEGORY_MUSIC)))
            assertEquals(HistorySection.Video, historyFileType(video, HistoryListingMode.Pdf))
            assertEquals(HistorySection.Music, historyFileType(album, HistoryListingMode.Pdf))
        }
    }

    @Test
    fun transportStreamHistoryUsesTheStoredFileName() {
        for (ext in listOf("ts", "mpegts", "m2ts", "mts")) {
            val clip = item(SMB_FILE_TOKEN, "Recording", "7\u0000recordings/clip.$ext")
            assertEquals(HistorySection.Video, historyFileType(clip, HistoryListingMode.Pdf))
        }
    }

    @Test
    fun genericPlaylistAndTrackRowsBelongToMusic() {
        val music = listOf(
            item(LOCAL_FILE_TOKEN, "Album", "/music/album.CUE"),
            item(SMB_FILE_TOKEN, "Mix", "7\u0000music/mix.m3u8"),
            item(WEBDAV_FILE_TOKEN, "Song", "7\u0000music/song.flac"),
        )
        val file = item(LOCAL_FILE_TOKEN, "notes.bin", "/notes.bin")
        assertEquals(music, filterHistoryFileItems(music + file, HistorySection.Music))
        assertEquals(listOf(file), filterHistoryFileItems(music + file, HistorySection.File))
    }

    @Test
    fun uploadResolvesHistoryFilesAndRemoteFolders() = runBlocking {
        for ((kind, tokens) in listOf(
            ExplorerWindows.Kind.Smb to listOf(SMB_BROWSE_TOKEN, SMB_FOLDER_TOKEN, SMB_ARCHIVE_TOKEN, SMB_FILE_TOKEN),
            ExplorerWindows.Kind.WebDav to listOf(WEBDAV_BROWSE_TOKEN, WEBDAV_FOLDER_TOKEN, WEBDAV_ARCHIVE_TOKEN, WEBDAV_FILE_TOKEN),
        )) {
            tokens.forEachIndexed { index, token ->
                val file = requireNotNull(historyUploadFile(item(token, "album", "7\u0000photos/album")))
                assertEquals(kind, file.source.kind)
                assertEquals(7L, file.source.sourceId)
                assertEquals("photos/album", file.source.path)
                assertEquals(index < 2, file.directory)
            }
        }
        for (token in listOf(LOCAL_ARCHIVE_TOKEN, LOCAL_FILE_TOKEN)) {
            val file = requireNotNull(historyUploadFile(item(token, "book.zip", "/books/book.zip")))
            assertEquals(ExplorerWindows.Kind.Local, file.source.kind)
            assertEquals("/books/book.zip", file.source.path)
            assertFalse(file.directory)
        }
    }

    @Test
    fun directoriesAreNeverDocuments() {
        val dir = item(LOCAL_BROWSE_TOKEN, "Notes", "/root/Notes")
        assertFalse(LocalHistory.isHistoryDocument(dir))
        assertTrue(LocalHistory.isBrowseDirectory(dir))
    }

    @Test
    fun txtGoesToDocumentsOnly() {
        val txt = item(LOCAL_FILE_TOKEN, "notes.txt", "/books/notes.txt")
        val media = filterHistoryFileItems(listOf(txt), HistorySection.Media)
        val docs = filterHistoryFileItems(listOf(txt), HistorySection.Documents)
        assertTrue(media.isEmpty())
        assertEquals(listOf(txt), docs)
    }

    @Test
    fun zipGalleryGoesToMediaOnly() {
        val zip = item(LOCAL_ARCHIVE_TOKEN, "pack.cbz", "/comics/pack.cbz")
        val media = filterHistoryFileItems(listOf(zip), HistorySection.Media)
        val docs = filterHistoryFileItems(listOf(zip), HistorySection.Documents)
        assertEquals(listOf(zip), media)
        assertTrue(docs.isEmpty())
    }

    @Test
    fun folderGalleryGoesToMediaOnly() {
        val folder = item(LOCAL_FOLDER_TOKEN, "Album", "1\u0000photos/Album")
        val media = filterHistoryFileItems(listOf(folder), HistorySection.Media)
        val docs = filterHistoryFileItems(listOf(folder), HistorySection.Documents)
        assertEquals(listOf(folder), media)
        assertTrue(docs.isEmpty())
    }

    @Test
    fun pdfAndMobiFollowListingMode() {
        val pdf = item(LOCAL_ARCHIVE_TOKEN, "guide.pdf", "/docs/guide.pdf")
        val mobi = item(LOCAL_FILE_TOKEN, "novel.mobi", "/books/novel.mobi")
        val items = listOf(pdf, mobi)
        // PDF mode (default): ebooks stay in Documents section only.
        assertTrue(filterHistoryFileItems(items, HistorySection.Media, listingMode = HistoryListingMode.Pdf).isEmpty())
        assertEquals(items, filterHistoryFileItems(items, HistorySection.Documents, listingMode = HistoryListingMode.Pdf))
        // Textbook mode: packaged ebooks sit in Media, not in the text-only Documents section.
        assertEquals(items, filterHistoryFileItems(items, HistorySection.Media, listingMode = HistoryListingMode.Textbook))
        assertTrue(filterHistoryFileItems(items, HistorySection.Documents, listingMode = HistoryListingMode.Textbook).isEmpty())
        // Omni mode: all files appear together.
        assertEquals(items, filterHistoryFileItems(items, HistorySection.Media, listingMode = HistoryListingMode.Omni))
        assertEquals(items, filterHistoryFileItems(items, HistorySection.Documents, listingMode = HistoryListingMode.Omni))
        assertTrue(LocalHistory.isHistoryPdfOrMobi(pdf))
        assertTrue(LocalHistory.isHistoryPdfOrMobi(mobi))
    }

    @Test
    fun epubFollowsListingMode() {
        val epub = item(LOCAL_ARCHIVE_TOKEN, "book.epub", "/books/book.epub")
        assertTrue(
            filterHistoryFileItems(listOf(epub), HistorySection.Media, listingMode = HistoryListingMode.Pdf).isEmpty(),
        )
        assertEquals(
            listOf(epub),
            filterHistoryFileItems(listOf(epub), HistorySection.Documents, listingMode = HistoryListingMode.Pdf),
        )
        assertEquals(
            listOf(epub),
            filterHistoryFileItems(listOf(epub), HistorySection.Media, listingMode = HistoryListingMode.Textbook),
        )
        assertTrue(
            filterHistoryFileItems(listOf(epub), HistorySection.Documents, listingMode = HistoryListingMode.Textbook).isEmpty(),
        )
        assertEquals(
            listOf(epub),
            filterHistoryFileItems(listOf(epub), HistorySection.Media, listingMode = HistoryListingMode.Omni),
        )
        assertFalse(LocalHistory.isHistoryPdfOrMobi(epub))
        assertTrue(LocalHistory.isHistoryGalleryEbook(epub))
    }

    @Test
    fun looseTextStaysDocumentsInPdfAndTextbookAndJoinsAllInOmni() {
        val txt = item(LOCAL_FILE_TOKEN, "notes.txt", "/books/notes.txt")
        assertTrue(filterHistoryFileItems(listOf(txt), HistorySection.Media, listingMode = HistoryListingMode.Pdf).isEmpty())
        assertEquals(listOf(txt), filterHistoryFileItems(listOf(txt), HistorySection.Documents, listingMode = HistoryListingMode.Pdf))
        assertTrue(filterHistoryFileItems(listOf(txt), HistorySection.Media, listingMode = HistoryListingMode.Textbook).isEmpty())
        assertEquals(listOf(txt), filterHistoryFileItems(listOf(txt), HistorySection.Documents, listingMode = HistoryListingMode.Textbook))
        assertEquals(listOf(txt), filterHistoryFileItems(listOf(txt), HistorySection.Media, listingMode = HistoryListingMode.Omni))
    }

    @Test
    fun ebookHistoryKindFromName() {
        val txt = item(LOCAL_FILE_TOKEN, "notes.txt", "/books/notes.txt")
        val epub = item(LOCAL_ARCHIVE_TOKEN, "book.epub", "/books/book.epub")
        val html = item(LOCAL_FILE_TOKEN, "index.html", "/site/index.html")
        val zip = item(LOCAL_ARCHIVE_TOKEN, "pack.cbz", "/comics/pack.cbz")
        val pdf = item(LOCAL_ARCHIVE_TOKEN, "guide.pdf", "/docs/guide.pdf")
        val video = item(LOCAL_FILE_TOKEN, "clip.mp4", "/videos/clip.mp4")
        val dir = item(LOCAL_BROWSE_TOKEN, "Notes", "/root/Notes")
        assertTrue(LocalHistory.isHistoryEbook(txt))
        assertTrue(LocalHistory.isHistoryEbook(epub))
        assertTrue(LocalHistory.isHistoryEbook(html))
        assertFalse(LocalHistory.isHistoryEbook(zip))
        assertFalse(LocalHistory.isHistoryEbook(pdf))
        assertFalse(LocalHistory.isHistoryEbook(video))
        assertFalse(LocalHistory.isHistoryEbook(dir))
    }

    @Test
    fun videoGoesToMediaOnly() {
        val video = item(LOCAL_FILE_TOKEN, "clip.mp4", "/videos/clip.mp4")
        assertEquals(listOf(video), filterHistoryFileItems(listOf(video), HistorySection.Media))
        assertTrue(filterHistoryFileItems(listOf(video), HistorySection.Documents).isEmpty())
    }

    @Test
    fun documentDetectedFromPathWhenTitleHasNoExtension() {
        val pdf = item(LOCAL_FILE_TOKEN, "Guide", "/docs/guide.PDF")
        assertTrue(LocalHistory.isHistoryDocument(pdf))
        assertTrue(LocalHistory.isHistoryPdfOrMobi(pdf))
        assertTrue(filterHistoryFileItems(listOf(pdf), HistorySection.Media, listingMode = HistoryListingMode.Pdf).isEmpty())
        assertEquals(listOf(pdf), filterHistoryFileItems(listOf(pdf), HistorySection.Documents, listingMode = HistoryListingMode.Pdf))
        assertEquals(listOf(pdf), filterHistoryFileItems(listOf(pdf), HistorySection.Media, listingMode = HistoryListingMode.Textbook))
        assertTrue(filterHistoryFileItems(listOf(pdf), HistorySection.Documents, listingMode = HistoryListingMode.Textbook).isEmpty())
    }

    @Test
    fun mixedListKeepsDirectoriesOutOfFileFilter() {
        val dir = item(LOCAL_BROWSE_TOKEN, "Root", "1\u0000")
        val pdf = item(LOCAL_FILE_TOKEN, "a.pdf", "/a.pdf")
        val txt = item(LOCAL_FILE_TOKEN, "b.txt", "/b.txt")
        val zip = item(LOCAL_ARCHIVE_TOKEN, "c.cbz", "/c.cbz")
        val files = listOf(pdf, txt, zip)
        assertEquals(listOf(zip), filterHistoryFileItems(files, HistorySection.Media, listingMode = HistoryListingMode.Pdf))
        assertEquals(listOf(pdf, txt), filterHistoryFileItems(files, HistorySection.Documents, listingMode = HistoryListingMode.Pdf))
        assertEquals(listOf(pdf, zip), filterHistoryFileItems(files, HistorySection.Media, listingMode = HistoryListingMode.Textbook))
        assertEquals(listOf(txt), filterHistoryFileItems(files, HistorySection.Documents, listingMode = HistoryListingMode.Textbook))
        assertEquals(files, filterHistoryFileItems(files, HistorySection.Media, listingMode = HistoryListingMode.Omni))
        assertFalse(LocalHistory.matchesHistorySection(dir, documents = true))
        assertTrue(LocalHistory.matchesHistorySection(dir, documents = false))
    }

    @Test
    fun overflowKindMatchesFolderView() {
        val dir = item(LOCAL_BROWSE_TOKEN, "Album", "1\u0000photos")
        val folder = item(LOCAL_FOLDER_TOKEN, "Album", "1\u0000photos/Album")
        val zip = item(LOCAL_ARCHIVE_TOKEN, "pack.cbz", "/comics/pack.cbz")
        val pdf = item(LOCAL_ARCHIVE_TOKEN, "guide.pdf", "/docs/guide.pdf")
        val txt = item(LOCAL_FILE_TOKEN, "notes.txt", "/books/notes.txt")
        val html = item(LOCAL_FILE_TOKEN, "index.html", "/site/index.html")
        val video = item(LOCAL_FILE_TOKEN, "clip.mp4", "/videos/clip.mp4")
        assertEquals(BrowseOverflowKind.Common, historyOverflowKind(dir))
        assertEquals(BrowseOverflowKind.Gallery, historyOverflowKind(folder))
        assertEquals(BrowseOverflowKind.Gallery, historyOverflowKind(zip))
        assertEquals(BrowseOverflowKind.Pdf, historyOverflowKind(pdf))
        assertEquals(BrowseOverflowKind.Pdf, historyOverflowKind(txt))
        assertEquals(BrowseOverflowKind.Webpage, historyOverflowKind(html))
        assertEquals(BrowseOverflowKind.Video, historyOverflowKind(video))
        assertTrue(historyOverflowHasPhotoGrid(folder))
        assertFalse(historyOverflowHasPhotoGrid(zip))
        assertTrue(historyOverflowHasImageReader(pdf))
        assertFalse(historyOverflowHasImageReader(item(LOCAL_FILE_TOKEN, "guide.pdf", "/docs/guide.pdf")))
        assertTrue(historyOverflowHasFavorite(dir))
        assertFalse(historyOverflowHasFavorite(txt))
        assertTrue(historyGalleryConvertible(folder))
        assertTrue(historyGalleryConvertible(item(SMB_FOLDER_TOKEN, "Album", "7\u0000photos/Album")))
        assertTrue(historyGalleryConvertible(item(WEBDAV_FOLDER_TOKEN, "Album", "7\u0000photos/Album")))
        assertTrue(historyGalleryConvertible(item(LOCAL_GALLERY_TOKEN, "Album", "")))
        assertFalse(historyGalleryConvertible(item(LOCAL_FOLDER_TOKEN, "Album", "1\u0000photos/album.zip")))
        assertFalse(historyGalleryConvertible(item(LOCAL_FOLDER_TOKEN, "Album", "1\u0000photos/album.zip|Album")))
        assertFalse(historyGalleryConvertible(item(SMB_FOLDER_TOKEN, "Album", "7\u0000photos/album.cbz/inner")))
        assertFalse(historyGalleryConvertible(zip))
        assertFalse(historyGalleryConvertible(dir))
        assertFalse(historyGalleryConvertible(item(LOCAL_GALLERY_TOKEN, "pack.cbz", "/comics/pack.cbz", category = 1)))
    }

    @Test
    fun searchIgnoresMediaDocumentsFilter() {
        val txt = item(LOCAL_FILE_TOKEN, "notes.txt", "/books/notes.txt")
        val zip = item(LOCAL_ARCHIVE_TOKEN, "pack.cbz", "/comics/pack.cbz")
        val files = listOf(txt, zip)
        assertEquals(listOf(zip), filterHistoryFileItems(files, HistorySection.Media))
        assertEquals(listOf(txt), filterHistoryFileItems(files, HistorySection.Documents))
        assertEquals(files, filterHistoryFileItems(files, HistorySection.Media, allTypes = true))
        assertEquals(files, filterHistoryFileItems(files, HistorySection.Documents, allTypes = true))
    }

    @Test
    fun headerSurvivesSectionChangesIndependentlyOfFileScroll() {
        HistoryListMemory.resetForTest()
        val header = HistoryHeaderPosition(-64, 0, true, 12, 34, 180, HistorySection.Music)
        HistoryListMemory.saveHeader(1, HistoryListingMode.Omni, header)
        HistoryListMemory.saveScroll(1, HistorySection.Music, HistoryScrollPosition(9, 12, 1000))
        HistoryListMemory.saveScroll(1, HistorySection.Video, null)
        assertEquals(header, HistoryListMemory.header(1, HistoryListingMode.Omni))
        assertEquals(HistoryHeaderPosition(), HistoryListMemory.header(0, HistoryListingMode.Omni))
        HistoryListMemory.resetForTest()
    }

    @Test
    fun historyTabPreparesAllFiltersTogether() {
        HistoryListMemory.resetForTest()
        val dir = item(LOCAL_BROWSE_TOKEN, "Notes", "/root/Notes")
        val zip = item(LOCAL_ARCHIVE_TOKEN, "pack.cbz", "/comics/pack.cbz")
        val txt = item(LOCAL_FILE_TOKEN, "notes.txt", "/books/notes.txt")
        val rows = listOf(dir, zip, txt)
        val key = HistoryListKey("", HistorySection.Media, listingMode = HistoryListingMode.Textbook)
        HistoryListMemory.store(rows)
        val first = HistoryListMemory.prepare(rows, key)
        assertEquals(listOf(dir), first.directories)
        assertEquals(listOf(zip), first.shownFiles)
        assertSame(first, HistoryListMemory.peek(rows, key))
        assertSame(first, HistoryListMemory.prepare(rows, key))
        val newer = listOf(dir, zip, txt, item(LOCAL_ARCHIVE_TOKEN, "more.cbz", "/comics/more.cbz"))
        assertSame(first, HistoryListMemory.display(newer, key))
        assertNull(HistoryListMemory.peek(newer, key))
        for (section in HistorySection.entries) {
            val cached = requireNotNull(HistoryListMemory.peek(rows, key.copy(section = section)))
            assertSame(first.directories, cached.directories)
            assertSame(first.files, cached.files)
            assertEquals(filterHistoryFileItems(first.files, section, listingMode = key.listingMode), cached.shownFiles)
        }
        assertNull(HistoryListMemory.peek(rows, key.copy(keyword = "notes")))
        assertNull(HistoryListMemory.peek(rows, key.copy(defaultMask = HistorySection.allMask)))
        assertNull(HistoryListMemory.peek(rows, key.copy(listingMode = HistoryListingMode.Pdf)))
        assertNull(HistoryListMemory.display(emptyList(), key))
    }

    @Test
    fun historyButtonsFilterFilesAndKeepFolderPins() {
        val folder = item(LOCAL_BROWSE_TOKEN, "Folder", "/Folder")
        val files = mapOf(
            HistorySection.Gallery to item(LOCAL_ARCHIVE_TOKEN, "pack.cbz", "/pack.cbz"),
            HistorySection.Video to item(LOCAL_FILE_TOKEN, "clip.mp4", "/clip.mp4"),
            HistorySection.Music to item(LOCAL_FILE_TOKEN, "Album", "/song.flac", HISTORY_FILE_CATEGORY_MUSIC),
            HistorySection.File to item(LOCAL_FILE_TOKEN, "app.apk", "/app.apk"),
            HistorySection.Documents to item(LOCAL_FILE_TOKEN, "book.pdf", "/book.pdf"),
        )
        val rows = listOf(folder) + files.values
        for ((section, file) in files) {
            val result = buildHistoryList(rows, HistoryListKey("", section, HistoryListingMode.Pdf))
            assertEquals(listOf(folder), result.directories)
            assertEquals(listOf(file), result.shownFiles)
        }
        assertEquals(files.values.toList(), filterHistoryFileItems(files.values.toList(), HistorySection.All))
        val key = HistoryListKey("", HistorySection.Media, HistoryListingMode.Pdf)
        val defaults = listOf(HistorySection.Gallery, HistorySection.Video, HistorySection.Music, HistorySection.File)
        assertEquals(defaults.map(files::getValue), buildHistoryList(rows, key).shownFiles)
        val withoutMusic = key.copy(defaultMask = key.defaultMask xor HistorySection.Music.bit)
        assertEquals((defaults - HistorySection.Music).map(files::getValue), buildHistoryList(rows, withoutMusic).shownFiles)
        val custom = key.copy(defaultMask = HistorySection.Music.bit or HistorySection.Documents.bit)
        assertEquals(listOf(files.getValue(HistorySection.Music), files.getValue(HistorySection.Documents)), buildHistoryList(rows, custom).shownFiles)
        assertEquals(files.values.toList(), buildHistoryList(rows, key.copy(defaultMask = HistorySection.allMask)).shownFiles)
        assertEquals(HistorySection.All, HistorySection.entries.last())
    }

    private fun item(token: String, title: String, uploader: String, category: Int = 0) = BaseGalleryInfo(
        gid = title.hashCode().toLong(),
        token = token,
        title = title,
        uploader = uploader,
        category = category,
    )
}
