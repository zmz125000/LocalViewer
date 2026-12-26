package com.hippo.ehviewer.webdav

import com.hippo.ehviewer.library.ServerLocation
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlexAudioTranscodeTest {
    @Test
    fun selectsTheRequestedPartFromTheOriginalMedia() {
        val metadata = catalogXml(
            """
            <MediaContainer><Video ratingKey="1134198">
              <Media><Part id="10" key="/library/parts/10"/></Media>
              <Media><Part id="20" key="/library/parts/20"/><Part id="21" key="/library/parts/21"/></Media>
            </Video></MediaContainer>
            """.trimIndent(),
        )
        assertEquals(PlexTranscodePart(1, 1, 21), plexTranscodePart(metadata, ServerLocation("p", "1134198", partId = 21)))
        assertEquals(PlexTranscodePart(0, 0, 10), plexTranscodePart(metadata, ServerLocation("p", "1134198")))
    }

    @Test
    fun acceptsExplicitVideoCopyWithSupportedAudioCopyOrAacTranscode() {
        fun decision(video: String, audio: String, codec: String, protocol: String = "hls") = catalogXml(
            """
            <MediaContainer><Video ratingKey="1134198"><Media><Part id="21" protocol="$protocol">
              <Stream streamType="1" decision="$video" codec="hevc"/>
              <Stream streamType="2" decision="$audio" codec="$codec"/>
            </Part></Media></Video></MediaContainer>
            """.trimIndent(),
        )
        assertTrue(plexAcceptsStreamDecision(decision("copy", "transcode", "aac"), "1134198", 21))
        assertFalse(plexAcceptsStreamDecision(decision("transcode", "transcode", "aac"), "1134198", 21))
        assertTrue(plexAcceptsStreamDecision(decision("copy", "copy", "opus"), "1134198", 21, setOf("opus")))
        assertTrue(plexAcceptsStreamDecision(decision("copy", "copy", "flac"), "1134198", 21, setOf("flac")))
        assertFalse(plexAcceptsStreamDecision(decision("copy", "copy", "opus"), "1134198", 21, setOf("aac")))
        assertFalse(plexAcceptsStreamDecision(decision("copy", "transcode", "aac"), "1134198", 21, setOf("aac")))
        assertFalse(plexAcceptsStreamDecision(decision("transcode", "copy", "opus"), "1134198", 21, setOf("opus")))
        assertFalse(plexAcceptsStreamDecision(decision("copy", "copy", "opus"), "1134198", 21))
        assertFalse(plexAcceptsStreamDecision(decision("copy", "transcode", "aac", "dash"), "1134198", 21))
        assertFalse(plexAcceptsStreamDecision(decision("copy", "transcode", "aac"), "1134198", 20))
    }

    @Test
    fun confinesPlaylistAndSegmentRequestsToTheVerifiedHttpsRoute() {
        val origin = "https://home.plex.direct:32400/".toHttpUrl()
        val path = "/video/:/transcode/universal/session/abc/segment.ts"
        assertTrue(plexTranscodeRequestAllowed(origin, "https://home.plex.direct:32400$path".toHttpUrl()))
        assertFalse(plexTranscodeRequestAllowed(origin, "https://other.test:32400$path".toHttpUrl()))
        assertFalse(plexTranscodeRequestAllowed(origin, "http://home.plex.direct:32400$path".toHttpUrl()))
        assertFalse(plexTranscodeRequestAllowed(origin, "https://home.plex.direct:443$path".toHttpUrl()))
        assertFalse(plexTranscodeRequestAllowed(origin, "https://home.plex.direct:32400/library/parts/21".toHttpUrl()))
    }
}
