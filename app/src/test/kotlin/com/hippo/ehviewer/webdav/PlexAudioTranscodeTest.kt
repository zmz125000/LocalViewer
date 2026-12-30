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
        val converted = decision("transcode", "transcode", "aac")
        assertTrue(plexAcceptsStreamDecision(converted, "1134198", 21, convert = true))
        (converted.getElementsByTagName("Stream").item(0) as org.w3c.dom.Element).setAttribute("codec", "h264")
        assertTrue(plexAcceptsStreamDecision(converted, "1134198", 21, convert = true))
        (converted.getElementsByTagName("Stream").item(0) as org.w3c.dom.Element).setAttribute("codec", "vp9")
        assertFalse(plexAcceptsStreamDecision(converted, "1134198", 21, convert = true))
        assertFalse(plexAcceptsStreamDecision(decision("copy", "transcode", "aac"), "1134198", 21, convert = true))
        assertFalse(plexAcceptsStreamDecision(decision("transcode", "transcode", "aac"), "1134198", 20, convert = true))
        assertTrue(plexAcceptsStreamDecision(decision("copy", "copy", "opus"), "1134198", 21, setOf("opus")))
        assertTrue(plexAcceptsStreamDecision(decision("copy", "copy", "flac"), "1134198", 21, setOf("flac")))
        assertFalse(plexAcceptsStreamDecision(decision("copy", "copy", "opus"), "1134198", 21, setOf("aac")))
        assertFalse(plexAcceptsStreamDecision(decision("copy", "transcode", "aac"), "1134198", 21, setOf("aac")))
        assertFalse(plexAcceptsStreamDecision(decision("transcode", "copy", "opus"), "1134198", 21, setOf("opus")))
        assertFalse(plexAcceptsStreamDecision(decision("copy", "copy", "opus"), "1134198", 21))
        assertFalse(plexAcceptsStreamDecision(decision("copy", "transcode", "aac", "dash"), "1134198", 21))
        assertFalse(plexAcceptsStreamDecision(decision("copy", "transcode", "aac"), "1134198", 20))
        val burned = catalogXml(
            """
            <MediaContainer><Video ratingKey="1134198"><Media><Part id="21" protocol="hls">
              <Stream streamType="1" decision="transcode" codec="hevc"/>
              <Stream streamType="2" decision="transcode" codec="aac"/>
              <Stream streamType="3" decision="burn" codec="srt"/>
            </Part></Media></Video></MediaContainer>
            """.trimIndent(),
        )
        assertFalse(plexAcceptsStreamDecision(burned, "1134198", 21, convert = true))
        val sidecar = catalogXml(
            """
            <MediaContainer><Video ratingKey="1134198"><Media><Part id="21" protocol="hls">
              <Stream streamType="1" decision="transcode" codec="hevc"/>
              <Stream streamType="2" decision="transcode" codec="aac"/>
              <Stream streamType="3" decision="copy" codec="srt"/>
            </Part></Media></Video></MediaContainer>
            """.trimIndent(),
        )
        assertTrue(plexAcceptsStreamDecision(sidecar, "1134198", 21, convert = true))
    }

    @Test
    fun parsesOriginalAudioAndNonBitmapSubtitleTracksFromPart() {
        val part = catalogXml(
            """
            <Part id="21">
              <Stream id="1" streamType="1" codec="hevc"/>
              <Stream id="10" streamType="2" codec="truehd" displayTitle="English (TrueHD 7.1)" selected="1"/>
              <Stream id="11" streamType="2" codec="flac" extendedDisplayTitle="Japanese (FLAC 2.0)"/>
              <Stream id="20" streamType="3" codec="srt" displayTitle="English (SRT)" selected="1"/>
              <Stream id="21" streamType="3" codec="ass" key="/library/streams/21" displayTitle="Chinese (ASS External)"/>
              <Stream id="22" streamType="3" codec="pgs" displayTitle="English (PGS)"/>
            </Part>
            """.trimIndent(),
        )
        val (audio, subtitles) = plexStreamTracks(part)
        assertEquals(listOf(10L, 11L), audio.map { it.id })
        assertEquals(listOf("English (TrueHD 7.1)", "Japanese (FLAC 2.0)"), audio.map { it.label })
        assertEquals(listOf(true, false), audio.map { it.selected })
        assertEquals(listOf(20L, 21L), subtitles.map { it.id })
        assertEquals(listOf(false, true), subtitles.map { it.external })
    }

    @Test
    fun qualityPrefersHevcAndSignalsHdrOnlyForHdrVideo() {
        fun profile(transfer: String) = plexVideoProfile(catalogXml("""<Part><Stream streamType="1" colorTrc="$transfer" bitDepth="10"/></Part>"""))
        val sdr = profile("bt709")
        assertTrue(sdr.contains("videoCodec=hevc,h264&"))
        assertFalse(sdr.contains("video.colorTrc"))
        for (transfer in listOf("smpte2084", "arib-std-b67")) {
            val hdr = profile(transfer)
            assertTrue(hdr.contains("videoCodec=hevc,h264&"))
            assertTrue(hdr.contains("video.bitDepth&list=10"))
            assertTrue(hdr.contains(transfer))
        }
        assertEquals(PlexQuality.entries.size, PlexQuality.entries.distinctBy { it.kbps }.size)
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
