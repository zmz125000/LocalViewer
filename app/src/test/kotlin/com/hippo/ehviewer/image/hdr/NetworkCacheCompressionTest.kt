package com.hippo.ehviewer.image.hdr

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkCacheCompressionTest {

    @Test
    fun fromValueMapsKnownAndFallsBackToOriginal() {
        assertEquals(NetworkCacheCompression.Original, NetworkCacheCompression.fromValue(0))
        assertEquals(NetworkCacheCompression.Auto, NetworkCacheCompression.fromValue(1))
        assertEquals(NetworkCacheCompression.Webp, NetworkCacheCompression.fromValue(2))
        assertEquals(NetworkCacheCompression.Jpg, NetworkCacheCompression.fromValue(3))
        assertEquals(NetworkCacheCompression.Jxl, NetworkCacheCompression.fromValue(4))
        assertEquals(NetworkCacheCompression.Original, NetworkCacheCompression.fromValue(-1))
        assertEquals(NetworkCacheCompression.Original, NetworkCacheCompression.fromValue(99))
    }

    @Test
    fun onlyIneffectiveFormatsAreEligible() {
        for (ext in listOf("png", "PNG", "bmp", "jxr", "wdp", "hdp", "jp2", "j2k", "j2c", "jpc", "jpx")) {
            assertTrue("Expected $ext to be ineffective", NetworkCacheCompression.isIneffectiveExtension(ext))
            assertTrue("Expected page.$ext to be ineffective", NetworkCacheCompression.isIneffectiveName("dir/page.$ext"))
        }
        for (ext in listOf("jpg", "jpeg", "webp", "awebp", "heic", "heif", "avif", "jxl", "gif", "apng", "svg", "dng", "cr2", "nef", "arw")) {
            assertFalse("Expected $ext to be skipped", NetworkCacheCompression.isIneffectiveExtension(ext))
            assertFalse("Expected page.$ext to be skipped", NetworkCacheCompression.isIneffectiveName("page.$ext"))
        }
    }

    @Test
    fun optionalRecompressionRequiresMoreThan512KiBAndSkipsEfficientFormats() {
        val threshold = 512L * 1024
        assertFalse(NetworkCacheCompression.shouldCompress("JXL", threshold + 1, compressLossy = true, mode = NetworkCacheCompression.Auto))
        assertTrue(NetworkCacheCompression.shouldCompress("jpg", threshold + 1, compressLossy = true, mode = NetworkCacheCompression.Auto))
        for (ext in listOf("JPG", "jpeg", "jxl", "gif", "ico", "wbmp")) {
            assertFalse(NetworkCacheCompression.shouldCompress(ext, threshold, compressLossy = true, mode = NetworkCacheCompression.Webp))
            assertFalse(NetworkCacheCompression.shouldCompress(ext, threshold + 1, compressLossy = false, mode = NetworkCacheCompression.Auto))
            assertTrue(NetworkCacheCompression.shouldCompress(ext, threshold + 1, compressLossy = true, mode = NetworkCacheCompression.Webp))
            assertTrue(NetworkCacheCompression.hasCompressedSiblings(ext))
        }
        for (ext in listOf("webp", "awebp", "heic", "heif", "avif", "avifs", "apng", "ajxl", "svg", "dng")) {
            assertFalse(NetworkCacheCompression.shouldCompress(ext, threshold + 1, compressLossy = true, mode = NetworkCacheCompression.Webp))
        }
        assertTrue(NetworkCacheCompression.shouldCompress("png", threshold - 1, compressLossy = false, mode = NetworkCacheCompression.Auto))
    }

    @Test
    fun resolveTargetAutoPrefersJxlAndOnlyFallsBackForSdr() {
        assertNull(NetworkCacheCompression.resolveTarget(NetworkCacheCompression.Original, isHdr = false, jxlAvailable = true))
        assertNull(NetworkCacheCompression.resolveTarget(NetworkCacheCompression.Original, isHdr = true, jxlAvailable = true))

        assertEquals(
            NetworkCacheCompression.Companion.ResolvedFormat.Webp,
            NetworkCacheCompression.resolveTarget(NetworkCacheCompression.Auto, isHdr = false, jxlAvailable = false),
        )
        assertEquals(
            NetworkCacheCompression.Companion.ResolvedFormat.Jxl,
            NetworkCacheCompression.resolveTarget(NetworkCacheCompression.Auto, isHdr = false, isDeepColor = false, jxlAvailable = true),
        )
        assertEquals(
            NetworkCacheCompression.Companion.ResolvedFormat.Jxl,
            NetworkCacheCompression.resolveTarget(NetworkCacheCompression.Auto, isHdr = false, isDeepColor = true, jxlAvailable = true),
        )
        assertEquals(
            NetworkCacheCompression.Companion.ResolvedFormat.Jxl,
            NetworkCacheCompression.resolveTarget(NetworkCacheCompression.Auto, isHdr = true, isDeepColor = false, jxlAvailable = true),
        )
        assertNull(
            NetworkCacheCompression.resolveTarget(NetworkCacheCompression.Auto, isHdr = true, isDeepColor = false, jxlAvailable = false),
        )
        assertNull(
            NetworkCacheCompression.resolveTarget(NetworkCacheCompression.Auto, isHdr = false, isDeepColor = true, jxlAvailable = false),
        )

        assertEquals(
            NetworkCacheCompression.Companion.ResolvedFormat.Webp,
            NetworkCacheCompression.resolveTarget(NetworkCacheCompression.Webp, isHdr = true, jxlAvailable = true),
        )
        assertEquals(
            NetworkCacheCompression.Companion.ResolvedFormat.Jpg,
            NetworkCacheCompression.resolveTarget(NetworkCacheCompression.Jpg, isHdr = true, jxlAvailable = true),
        )
        assertEquals(
            NetworkCacheCompression.Companion.ResolvedFormat.Jxl,
            NetworkCacheCompression.resolveTarget(NetworkCacheCompression.Jxl, isHdr = false, jxlAvailable = true),
        )
        assertNull(
            NetworkCacheCompression.resolveTarget(NetworkCacheCompression.Jxl, isHdr = false, jxlAvailable = false),
        )
    }

    @Test
    fun detectsAnimatedPngByActlBeforeIdat() {
        val stillPng = buildMinimalPng(includeActl = false)
        val apng = buildMinimalPng(includeActl = true)
        assertFalse(NetworkCacheCompression.isAnimatedPng(stillPng))
        assertTrue(NetworkCacheCompression.isAnimatedPng(apng))
    }

    private fun buildMinimalPng(includeActl: Boolean): ByteBuffer {
        val chunks = mutableListOf<ByteArray>()
        // PNG signature
        chunks.add(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        // IHDR (13 bytes data)
        chunks.add(pngChunk("IHDR", ByteArray(13)))
        if (includeActl) {
            chunks.add(pngChunk("acTL", ByteArray(8)))
        }
        chunks.add(pngChunk("IDAT", ByteArray(4)))
        chunks.add(pngChunk("IEND", ByteArray(0)))
        val total = chunks.sumOf { it.size }
        val buf = ByteBuffer.allocate(total)
        chunks.forEach { buf.put(it) }
        buf.flip()
        return buf
    }

    private fun pngChunk(type: String, data: ByteArray): ByteArray {
        val buf = ByteBuffer.allocate(12 + data.size).order(ByteOrder.BIG_ENDIAN)
        buf.putInt(data.size)
        buf.put(type.toByteArray(Charsets.US_ASCII))
        buf.put(data)
        buf.putInt(0) // dummy CRC
        return buf.array()
    }
}
