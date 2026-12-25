package com.hippo.ehviewer.ui.player

import com.hippo.ehviewer.library.videothumb.isHigh10Avc
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyVideoExtractorTest {
    @Test
    fun cookExpandsRepeatedGroupTimestampsAndResetsOnSeek() {
        val extra = ByteArray(24).apply { this[12] = 8 } // 2048 samples across two channels
        val clock = requireNotNull(CookPacketClock.create(44100, 2, extra))
        repeat(80) { i ->
            assertEquals(100_000L + i * 1_024_000_000L / 44100, clock.timestamp(100_000))
        }
        assertEquals(1_958_000L, clock.timestamp(1_958_000))
        assertEquals(1_981_000L, clock.timestamp(1_981_000))
        clock.reset()
        assertEquals(1_981_000L, clock.timestamp(1_981_000))
        assertEquals(2_004_219L, clock.timestamp(1_981_000))
        assertEquals(null, CookPacketClock.create(44100, 2, ByteArray(13)))
        assertEquals(null, CookPacketClock.create(44100, 2, ByteArray(24)))
    }

    @Test
    fun dtsMasterAudioResyncsOnlyDuringSeekPreroll() {
        val sync = DtsHdSeekSync()
        val core = "7ffe800100000000".hexToByteArray()
        val extension = "6458202541a29547".hexToByteArray()
        assertTrue(sync.accept(0, core))
        sync.seek(2_000_000)
        assertFalse(sync.accept(500_000, extension))
        assertFalse(sync.accept(510_000, core))
        assertTrue(sync.accept(520_000, core + extension))
        assertTrue(sync.accept(530_000, core))
        sync.seek(3_000_000)
        assertFalse(sync.accept(2_990_000, core))
        assertTrue(sync.accept(3_000_000, core))
        sync.seek(4_000_000)
        repeat(127) { assertFalse(sync.accept(0, core)) }
        assertTrue(sync.accept(0, core))
    }

    @Test
    fun buildsHevcMediaCodecConfigFromTransportParameterSets() {
        val vps = "40010c01ffff022000000300900000030000030078998a0240"
        val sps = "420101022000000300900000030000030078a003c08010e4d96662aedb0a9a80808082000007d20000bb8010"
        val pps = "4401c1728e7671b240"
        val builder = androidx.media3.common.Format.Builder()
        assertFalse(builder.configureHevc("000001$vps".hexToByteArray()))
        assertTrue(builder.configureHevc("000001${vps}00000001${sps}000001${pps}0000012601".hexToByteArray()))
        val format = builder.build()
        assertEquals(1920, format.width)
        assertEquals(1080, format.height)
        assertEquals("00000001${vps}00000001${sps}00000001$pps", format.initializationData.single().toHexString())
    }

    @Test
    fun distinguishesFieldCapableAndProgressive1080Avc() {
        // x264 High@4.0 SPS, 25 fps, with three- and four-byte Annex B prefixes.
        assertTrue(allowsAvcFields(listOf("00000167640028ace401e0113f78088000000300800000190f8b1689".hexToByteArray())))
        assertFalse(allowsAvcFields(listOf("0000000167640028ace401e0089f97011000000300100000030320f1831120".hexToByteArray())))
        assertFalse(allowsAvcFields(listOf(byteArrayOf(0, 0, 1, 103))))
        assertFalse(allowsAvcFields(emptyList()))
    }

    @Test
    fun splitsAvchdParameterSetsBeforePicture() {
        val packet = byteArrayOf(0, 0, 1, 9, 16, 0, 0, 1, 103, 100, 0, 0, 0, 1, 104, 12, 0, 0, 1, 101, 42)
        val config = checkNotNull(avchdInitializationData(packet))
        assertTrue(config[0].contentEquals(byteArrayOf(0, 0, 0, 1, 103, 100)))
        assertTrue(config[1].contentEquals(byteArrayOf(0, 0, 0, 1, 104, 12)))
        assertEquals(null, avchdInitializationData(packet.copyOf(10)))
        assertEquals(null, avchdInitializationData(byteArrayOf()))
    }

    @Test
    fun recoversMp3FrameAfterMidChunkAviSeek() {
        val frame = ByteBuffer.allocate(418).putInt(0xfffb9264.toInt()).array()
        assertEquals(0, mp3FrameOffset(frame))
        assertEquals(250, mp3FrameOffset(ByteArray(250) + frame))
        assertEquals(-1, mp3FrameOffset(frame.copyOf(417)))
        assertEquals(-1, mp3FrameOffset(ByteArray(3)))
    }

    @Test
    fun recognizesCameraMovieHeadersAndBaselineSyncPictures() {
        assertTrue(hasMovieBox("....ftypisom".toByteArray()))
        assertTrue(hasMovieBox("....ftyp3gp4".toByteArray()))
        assertTrue(hasMovieBox("....free".toByteArray()))
        assertFalse(hasMovieBox("RIFF....AVI ".toByteArray()))
        assertTrue(isH263Intra(byteArrayOf(0, 0, -128, 2, 12)))
        assertFalse(isH263Intra(byteArrayOf(0, 0, -128, 2, 14)))
        assertFalse(isH263Intra(byteArrayOf(0, 0, -128, 2, 28)))
        assertFalse(isH263Intra(byteArrayOf(0, 0, -128, 2)))
    }

    @Test
    fun movProbeSkipsMediaAndAudioBeforeVideo() {
        fun box(tag: String, data: ByteArray): ByteArray = ByteBuffer.allocate(8 + data.size)
            .putInt(8 + data.size).put(tag.toByteArray()).put(data).array()
        fun track(tag: String): ByteArray {
            val description = ByteArray(7) + 1.toByte() + box(tag, ByteArray(8))
            return listOf("stsd", "stbl", "minf", "mdia", "trak").fold(description) { data, type -> box(type, data) }
        }
        fun matches(tag: String, audio: String = "sowt"): Boolean {
            val media = box("mdat", track("mjpb") + ByteArray(65536))
            val movie = media + box("moov", track(audio) + track(tag))
            return legacyMovVideo(movie.size.toLong()) { offset, count ->
                assertTrue(offset == 0L || offset >= media.size)
                movie.copyOfRange(offset.toInt(), offset.toInt() + count)
            }
        }
        assertTrue(matches("h263", "ulaw"))
        assertTrue(matches("H263", "alaw"))
        assertTrue(matches("s263"))
        assertFalse(matches("avc1", "ulaw"))
        assertTrue(matches("mjpb"))
        assertTrue(matches("FLV1"))
        assertTrue(matches("vc-1"))
        assertTrue(matches("WMV3"))
        assertFalse(matches("mp4v"))
        assertTrue(matches("dvcp"))
        assertTrue(matches("dvc "))
        assertFalse(matches("avc1"))
        assertFalse(matches("hvc1"))
        assertFalse(legacyMovVideo(32) { _, _ -> ByteArray(32).also { it[3] = 4 } })
    }

    @Test
    fun detectsAacMainWithoutRedirectingLowComplexity() {
        assertTrue(isAacMain(byteArrayOf(0x09, 0x90.toByte())))
        assertFalse(isAacMain(byteArrayOf(0x11, 0x90.toByte())))
        assertFalse(isAacMain(byteArrayOf(0x09)))
        assertFalse(isAacMain(null))
    }

    @Test
    fun routesMatroskaPrivateVideoWithoutPassingBitmapHeadersToDecoder() {
        fun vfw(tag: String) = matroskaSoftwareVideo("V_MS/VFW/FOURCC", ByteArray(16) + tag.toByteArray() + ByteArray(20) + byteArrayOf(5, 7))
        val flv = checkNotNull(vfw("FLV1"))
        assertEquals("flv", flv.first)
        assertTrue(byteArrayOf(5, 7).contentEquals(flv.second))
        assertEquals("wmv2", vfw("wmv2")?.first)
        assertEquals("msmpeg4", vfw("DIV3")?.first)
        assertEquals(null, vfw("ZZZZ"))
        assertEquals(null, matroskaSoftwareVideo("V_MS/VFW/FOURCC", ByteArray(39)))
        assertEquals(null, matroskaSoftwareVideo("V_MPEGH/ISO/HEVC", null))
        assertEquals("rv40", matroskaSoftwareVideo("V_REAL/RV40", ByteArray(34))?.first)
    }

    @Test
    fun routesLegacyCameraAvc() {
        assertTrue(legacyCameraAvc("avc1.42C00D", 236, 352, 0))
        assertFalse(legacyCameraAvc("avc1.42C00D", 240, 352, 0))
        assertTrue(legacyCameraAvc("avc1.64000D", 640, 480, 0))
        assertTrue(legacyCameraAvc("avc1.42C01E", 640, 480, 90))
        assertFalse(legacyCameraAvc("avc1.640029", 1920, 1080, 90))
    }

    @Test
    fun matchesContainerSignaturesWithoutClaimingWavMp4OrMatroska() {
        fun header(vararg bytes: Int) = hasLegacyVideoHeader(ByteArray(12) { bytes.getOrNull(it)?.toByte() ?: 0 })
        assertTrue(header(0x2e, 0x52, 0x4d, 0x46))
        assertTrue(header(0x30, 0x26, 0xb2, 0x75))
        assertTrue(header(0, 0, 1, 0xba))
        assertTrue(header(0x46, 0x4c, 0x56, 1))
        assertTrue(header(0x4f, 0x67, 0x67, 0x53))
        assertTrue(hasLegacyVideoHeader("RIFF....AVI ".toByteArray()))
        assertFalse(hasLegacyVideoHeader("RIFF....WAVE".toByteArray()))
        assertFalse(hasLegacyVideoHeader("....ftypisom".toByteArray()))
        assertFalse(header(0x1a, 0x45, 0xdf, 0xa3))
        assertFalse(hasLegacyVideoHeader(byteArrayOf()))
    }

    @Test
    fun recognizesHigh10FromCodecStringOrAnnexBSps() {
        assertTrue(isHigh10Avc("avc1.6E0029", emptyList()))
        assertTrue(isHigh10Avc("mp4a.40.2, avc3.6e0029", emptyList()))
        assertTrue(isHigh10Avc(null, listOf(byteArrayOf(0, 0, 1, 0x67, 110))))
        assertTrue(isHigh10Avc(null, listOf(byteArrayOf(0, 0, 0, 1, 0x67, 110))))
        assertFalse(isHigh10Avc("avc1.640029", listOf(byteArrayOf(0, 0, 1, 0x67, 100))))
        assertFalse(isHigh10Avc(null, listOf(byteArrayOf(), byteArrayOf(0, 0, 1, 0x67), byteArrayOf(0, 0, 1, 0x68, 110))))
    }
}
