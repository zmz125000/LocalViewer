package com.hippo.ehviewer.webdav

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlexDirectPlayTest {
    @Test
    fun advertisesOnlyCodecsAvailableInThePlayer() {
        val supports = setOf("video/hevc", "audio/opus", "audio/eac3")::contains
        val profile = requireNotNull(plexDirectPlayProfile("mkv", supports))
        assertTrue(profile.contains("container=mkv,matroska"))
        assertTrue(profile.contains("videoCodec=hevc&audioCodec=opus,eac3&"))
        assertTrue(profile.contains("subtitleCodec=ass,ssa"))
        assertNull(plexDirectPlayProfile("mkv") { it == "video/hevc" })
        assertNull(plexDirectPlayProfile("not-a-container", supports))
        assertTrue(plexCanDirectPlayCodecs("HEVC", "Opus", supports))
        assertFalse(plexCanDirectPlayCodecs("hevc", "truehd", supports))
    }

    @Test
    fun requiresDirectPlayApprovalForTheRequestedPart() {
        fun decision(code: Int, part: String = "") = catalogXml(
            """<MediaContainer directPlayDecisionCode="$code">$part</MediaContainer>""",
        )
        val part = """<Video ratingKey="1134198"><Media><Part id="27" decision="directplay"/></Media></Video>"""
        assertTrue(plexApprovesDirectPlay(decision(1000), "1134198", 27))
        assertTrue(plexApprovesDirectPlay(decision(1000, part), "1134198", 27))
        assertTrue(plexApprovesDirectPlay(catalogXml("<MediaContainer>$part</MediaContainer>"), "1134198", 27))
        assertFalse(plexApprovesDirectPlay(catalogXml("<MediaContainer/>"), "1134198", 27))
        assertFalse(plexApprovesDirectPlay(decision(3000, part), "1134198", 27))
        assertFalse(plexApprovesDirectPlay(decision(1000, part), "1134198", 28))
        assertFalse(plexApprovesDirectPlay(decision(1000, part.replace("directplay", "transcode")), "1134198", 27))
    }
}
