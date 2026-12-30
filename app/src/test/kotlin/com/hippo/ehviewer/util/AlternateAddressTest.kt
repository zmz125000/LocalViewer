package com.hippo.ehviewer.util

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AlternateAddressTest {
    private val base = "https://primary.example:8443/dav/".toHttpUrl()

    @Test
    fun fullWebDavAddressUsesItsOwnSchemePortAndPath() {
        assertEquals("http://backup.example:8080/files/", alternateWebDavBase(base, "http://backup.example:8080/files").toString())
        assertEquals("https://backup.example/", alternateWebDavBase(base, "https://backup.example/").toString())
        assertNull(alternateWebDavBase(base, "https://user:password@backup.example/"))
        assertNull(alternateWebDavBase(base, "ftp://backup.example/"))
    }

    @Test
    fun previousAddressesKeepPrimaryPath() {
        assertEquals("https://backup.example:8443/dav/", alternateWebDavBase(base, "backup.example").toString())
        assertEquals("https://backup.example:9090/dav/", alternateWebDavBase(base, "backup.example:9090").toString())
        assertNull(alternateWebDavBase(base, " "))
    }

    @Test
    fun smbAddressesAreHostsOnly() {
        assertEquals("nas", alternateHost(" NAS "))
        assertEquals("::1", alternateHost("[::1]"))
        assertNull(alternateHost("smb://nas/share"))
        assertNull(alternateHost("nas:445"))
        assertNull(alternateHost("nas/share"))
    }
}
