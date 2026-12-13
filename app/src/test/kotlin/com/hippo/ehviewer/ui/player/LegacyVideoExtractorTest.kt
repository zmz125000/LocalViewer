package com.hippo.ehviewer.ui.player

import com.hippo.ehviewer.library.videothumb.isHigh10Avc
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyVideoExtractorTest {
    @Test
    fun routesLegacyCameraAvc() {
        assertTrue(legacyCameraAvc("avc1.64000D", 640, 480, 0))
        assertTrue(legacyCameraAvc("avc1.42C01E", 640, 480, 90))
        assertFalse(legacyCameraAvc("avc1.640029", 1920, 1080, 90))
    }

    @Test
    fun matchesContainerSignaturesWithoutClaimingWavMp4OrMatroska() {
        fun header(vararg bytes: Int) = hasLegacyVideoHeader(ByteArray(12) { bytes.getOrNull(it)?.toByte() ?: 0 })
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
