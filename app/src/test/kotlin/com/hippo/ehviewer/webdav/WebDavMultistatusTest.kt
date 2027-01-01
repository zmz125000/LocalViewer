package com.hippo.ehviewer.webdav

import com.ehviewer.core.database.model.WebDavSourceEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDavMultistatusTest {
    @Test
    fun chinesePrefixMatchesLowercasePercentEncodedHref() {
        val source = WebDavSourceEntity(
            id = 1L,
            displayName = "Synology",
            baseUrl = "https://nas.local:5006/",
            pathPrefix = "媒体/媒体1/图书",
            username = "user",
            addedAt = 0L,
        )
        val root = WebDavClient.rootUrl(source)
        val dir = WebDavClient.dirUrl(source, "")

        // Synology DSM (Apache mod_dav) returns lowercase percent-encoded hrefs (%e5%aa%92...)
        // whereas URLEncoder produces uppercase (%E5%AA%92...).
        val self = WebDavClient.resolveHref(dir, "/%e5%aa%92%e4%bd%93/%e5%aa%92%e4%bd%931/%e5%9b%be%e4%b9%a6/")
        assertTrue(WebDavClient.sameCollection(self, dir))
        assertEquals("", WebDavClient.relativeFromRoot(root, self))

        val childDir = WebDavClient.resolveHref(dir, "/%e5%aa%92%e4%bd%93/%e5%aa%92%e4%bd%931/%e5%9b%be%e4%b9%a6/%e5%b0%8f%e8%af%b4/")
        assertFalse(WebDavClient.sameCollection(childDir, dir))
        assertEquals("小说", WebDavClient.relativeFromRoot(root, childDir))

        val childFile = WebDavClient.resolveHref(dir, "/%e5%aa%92%e4%bd%93/%e5%aa%92%e4%bd%931/%e5%9b%be%e4%b9%a6/%e6%bc%ab%e7%94%bb.cbz")
        assertEquals("漫画.cbz", WebDavClient.relativeFromRoot(root, childFile))
    }

    @Test
    fun chinesePrefixMatchesRawUtf8HrefAndSubdirectory() {
        val source = WebDavSourceEntity(
            id = 2L,
            displayName = "Synology",
            baseUrl = "https://nas.local:5006/",
            pathPrefix = "媒体/媒体1/图书",
            username = "user",
            addedAt = 0L,
        )
        val root = WebDavClient.rootUrl(source)
        val dir = WebDavClient.dirUrl(source, "小说")

        val self = WebDavClient.resolveHref(dir, "/媒体/媒体1/图书/小说/")
        assertTrue(WebDavClient.sameCollection(self, dir))

        val child = WebDavClient.resolveHref(dir, "/媒体/媒体1/图书/小说/第一章.epub")
        assertFalse(WebDavClient.sameCollection(child, dir))
        assertEquals("小说/第一章.epub", WebDavClient.relativeFromRoot(root, child))
    }
}
