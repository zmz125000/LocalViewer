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
        assertEquals(3, (book.entry() as BrowseEntryRemote.FolderGallery).pageCount)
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
        assertEquals(listOf("Series", "Issue.cbz", "Issue (2).cbz"), items.keys.toList())
        assertTrue(items.getValue("Series").entry() is BrowseEntryRemote.Directory)
        assertTrue(items.getValue("Issue.cbz").entry() is BrowseEntryRemote.ArchiveGallery)
    }

    @Test
    fun jsonNavigationAndGroups() {
        val items = parseOpds(
            url,
            """
            {"navigation":[{"title":"Authors","href":"authors"}],"groups":[{"publications":[
              {"metadata":{"title":"Book"},"links":[{"rel":"http://opds-spec.org/acquisition/open-access","type":"application/epub+zip","href":"/file"}]}
            ]}]}
            """.trimIndent().encodeToByteArray(),
        )
        assertEquals("https://books.test/opds/authors", items.getValue("Authors").url.toString())
        assertTrue(items.getValue("Book.epub").entry() is BrowseEntryRemote.RegularFile)
    }

    @Test
    fun coldReaderRebuildsPathThenReusesFeedForPages() = kotlinx.coroutines.runBlocking {
        val source = com.ehviewer.core.database.model.WebDavSourceEntity(displayName = "Books", baseUrl = "$url#opds", addedAt = 0)
        val requests = mutableListOf<String>()
        val catalog = OpdsCatalog { _, _, target ->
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
    fun rejectsUnsafeXmlAndLoginPages() {
        for (input in listOf("<!DOCTYPE feed><feed/>", "<html/>")) {
            assertTrue(runCatching { parseOpds(url, input.encodeToByteArray()) }.isFailure)
        }
    }
}
