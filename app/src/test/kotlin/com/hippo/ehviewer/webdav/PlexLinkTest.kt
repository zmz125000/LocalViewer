package com.hippo.ehviewer.webdav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlexLinkTest {
    @Test
    fun browserSignInPlacesEncodedParametersInTheFragment() {
        val url = PlexLink("client&name").signInUrl(PlexCode(123, "a+b#c", 60))
        assertNull(url.query)
        assertEquals(
            "https://app.plex.tv/auth#?clientID=client%26name&code=a%2Bb%23c&context%5Bdevice%5D%5Bproduct%5D=LocalViewer",
            url.toString(),
        )
    }
}
