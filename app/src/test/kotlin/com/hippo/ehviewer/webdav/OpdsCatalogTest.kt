package com.hippo.ehviewer.webdav

import com.hippo.ehviewer.library.BrowseEntryRemote
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpdsCatalogTest {
    private val url = "https://books.test/opds/root".toHttpUrl()

    @Test
    fun streamPreferredAndZeroBased() {
        val items = parseOpds(
            url,
            """
            <feed xmlns="http://www.w3.org/2005/Atom" xmlns:s="http://vaemendis.net/opds-pse/ns">
              <entry><title>A/B</title>
                <link rel="http://opds-spec.org/acquisition" type="application/zip" href="book.zip"/>
                <link rel="http://vaemendis.net/opds-pse/stream" type="image/jpeg" s:count="3" href="/image?page={pageNumber}&amp;width={maxWidth}"/>
              </entry>
              <link rel="next" href="?page=2"/>
            </feed>
            """.trimIndent().encodeToByteArray(),
        )
        val book = items.getValue("A B")
        val gallery = book.entry() as BrowseEntryRemote.FolderGallery
        assertEquals(3, gallery.pageCount)
        assertEquals("000001.jpg", gallery.coverFileName)
        assertEquals("https://books.test/image?page=0&width=8192", book.page(book.pages().first()))
        assertEquals("https://books.test/image?page=2&width=8192", book.page(book.pages().last()))
        assertTrue(runCatching { book.page("000004.jpg") }.isFailure)
        assertEquals("https://books.test/opds/root?page=2", items.getValue("Next →").url.toString())
    }

    @Test
    fun atomNavigationAndAcquisitions() {
        val items = parseOpds(
            url,
            """
            <feed xmlns="http://www.w3.org/2005/Atom">
              <entry><title>Series</title><link type="application/atom+xml;profile=opds-catalog" href="series"/></entry>
              <entry><title>Issue</title><link rel="http://opds-spec.org/acquisition" type="application/vnd.comicbook+zip" href="download/1"/></entry>
              <entry><title>Issue</title><link rel="http://opds-spec.org/acquisition" href="2.cbz"/></entry>
              <entry><title>External</title><link rel="http://opds-spec.org/acquisition" href="//other.test/file.pdf"/></entry>
            </feed>
            """.trimIndent().encodeToByteArray(),
        )
        assertEquals(listOf("Series", "Issue.cbz", "Issue (2).cbz", "External.pdf"), items.keys.toList())
        assertTrue(items.getValue("Series").entry() is BrowseEntryRemote.Directory)
        assertTrue(items.getValue("Issue.cbz").entry() is BrowseEntryRemote.ArchiveGallery)
        assertEquals("https://other.test/file.pdf", items.getValue("External.pdf").url.toString())
    }

    @Test
    fun jsonNavigationAndGroups() {
        val items = parseOpds(
            url,
            """
            {"navigation":[{"title":"Authors","href":"opds://library.test/authors"}],"groups":[{"publications":[
              {"metadata":{"title":"Book"},"links":[{"rel":"http://opds-spec.org/acquisition/open-access","type":"application/epub+zip","href":"/file"}],
               "images":[{"href":"/cover","type":"image/webp"}]}
            ]}]}
            """.trimIndent().encodeToByteArray(),
        )
        assertEquals("https://library.test/authors", items.getValue("Authors").url.toString())
        val book = items.getValue("Book.epub")
        assertTrue(book.entry() is BrowseEntryRemote.ArchiveGallery)
        assertEquals("https://books.test/cover", book.poster.toString())
    }

    @Test
    fun coldReaderRebuildsPathThenReusesFeedForPages() = kotlinx.coroutines.runBlocking {
        val source = com.ehviewer.core.database.model.WebDavSourceEntity(displayName = "Books", baseUrl = "opds://books.test/opds/root#opds", addedAt = 0)
        val requests = mutableListOf<String>()
        val catalog = RemoteCatalog { _, _, target ->
            requests += target.toString()
            val entry = if (target == url) {
                """<title>Series</title><link rel="subsection" href="/list"/>"""
            } else {
                """<title>Volume</title><link rel="http://vaemendis.net/opds-pse/stream" s:count="2" href="/pages/{pageNumber}"/>"""
            }
            parseOpds(target, """<feed xmlns:s="http://vaemendis.net/opds-pse/ns"><entry>$entry</entry></feed>""".encodeToByteArray())
        }
        val path = "Series/Volume"
        assertEquals(listOf("000001.jpg", "000002.jpg"), catalog.pages(source, "", path))
        assertEquals("https://books.test/pages/1", catalog.readUrl(source, "", "$path/000002.jpg"))
        assertEquals(listOf(url.toString(), "https://books.test/list"), requests)
        catalog.invalidate(source)
        assertEquals("https://books.test/pages/0", catalog.readUrl(source, "", "$path/000001.jpg"))
        assertEquals(4, requests.size)
    }

    @Test
    fun coverThumbnailPreferredWithoutChangingBookDownload() = kotlinx.coroutines.runBlocking {
        val source = com.ehviewer.core.database.model.WebDavSourceEntity(displayName = "Books", baseUrl = "$url#opds", addedAt = 0)
        val catalog = RemoteCatalog { _, _, target ->
            parseOpds(
                target,
                """
                <feed xmlns="http://www.w3.org/2005/Atom">
                  <entry><title>Book</title>
                    <link rel="http://opds-spec.org/acquisition" type="application/pdf" href="/book"/>
                    <link rel="http://opds-spec.org/image" href="/cover"/>
                    <link rel="http://opds-spec.org/image/thumbnail" href="//another.test/thumbnail"/>
                    <link rel="http://opds-spec.org/image/thumbnail" href="/thumbnail"/>
                  </entry>
                </feed>
                """.trimIndent().encodeToByteArray(),
            )
        }
        val entry = catalog.list(source, "", "", false).single().entry() as BrowseEntryRemote.ArchiveGallery
        assertEquals(true, entry.caption?.poster)
        assertEquals("https://another.test/thumbnail", catalog.readUrl(source, "", "Book.pdf/$OPDS_COVER"))
        assertEquals("https://books.test/book", catalog.readUrl(source, "", "Book.pdf"))
    }

    @Test
    fun rejectsUnsafeXmlAndLoginPages() {
        for (input in listOf("<!DOCTYPE feed><feed/>", "<html/>")) {
            assertTrue(runCatching { parseOpds(url, input.encodeToByteArray()) }.isFailure)
        }
    }
}
