package com.hippo.ehviewer.ui.music

import android.media.AudioFormat
import androidx.media3.common.C
import com.hippo.ehviewer.ui.player.StereoMix
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbDirectProcessorTest {
    @Test
    fun stereoMixSupportsWideningBitDepth() {
        // 1ch mono 16-bit full-scale (+16384) -> 2ch stereo 24-bit and 32-bit.
        val input = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(16384).apply { flip() }
        val out24 = StereoMix(channels = 1, width = 2, outputWidth = 3).convert(input)
        assertEquals(6, out24.remaining())
        // 16384 << 8 = 0x400000 in 24-bit LE: 00 00 40
        for (ch in 0..1) {
            val v = (out24.get().toInt() and 0xFF) or
                ((out24.get().toInt() and 0xFF) shl 8) or
                (out24.get().toInt() shl 16)
            assertEquals(16384 shl 8, v)
        }
        val out32 = StereoMix(channels = 1, width = 2, outputWidth = 4).convert(input)
        assertEquals(8, out32.remaining())
        out32.order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(16384 shl 16, out32.int)
        assertEquals(16384 shl 16, out32.int)
    }

    @Test
    fun platformPcmEncodingsMapToMedia3AndByteWidths() {
        assertEquals(C.ENCODING_PCM_16BIT, platformToMedia3PcmEncoding(AudioFormat.ENCODING_PCM_16BIT))
        assertEquals(C.ENCODING_PCM_FLOAT, platformToMedia3PcmEncoding(AudioFormat.ENCODING_PCM_FLOAT))
        assertEquals(C.ENCODING_PCM_24BIT, platformToMedia3PcmEncoding(AudioFormat.ENCODING_PCM_24BIT_PACKED))
        assertEquals(C.ENCODING_PCM_32BIT, platformToMedia3PcmEncoding(AudioFormat.ENCODING_PCM_32BIT))
        assertEquals(C.ENCODING_INVALID, platformToMedia3PcmEncoding(AudioFormat.ENCODING_INVALID))

        assertEquals(2, pcmBytes(C.ENCODING_PCM_16BIT))
        assertEquals(3, pcmBytes(C.ENCODING_PCM_24BIT))
        assertEquals(3, pcmBytes(AudioFormat.ENCODING_PCM_24BIT_PACKED))
        assertEquals(4, pcmBytes(C.ENCODING_PCM_32BIT))
        assertEquals(4, pcmBytes(AudioFormat.ENCODING_PCM_32BIT))
        assertEquals(4, pcmBytes(C.ENCODING_PCM_FLOAT))

        // Verify 24-bit and 32-bit Android AudioFormat mixer profiles match directEncodings.
        assertTrue(platformToMedia3PcmEncoding(AudioFormat.ENCODING_PCM_24BIT_PACKED) in directEncodings(C.ENCODING_PCM_24BIT))
        assertTrue(platformToMedia3PcmEncoding(AudioFormat.ENCODING_PCM_32BIT) in directEncodings(C.ENCODING_PCM_24BIT))
        assertTrue(platformToMedia3PcmEncoding(AudioFormat.ENCODING_PCM_32BIT) in directEncodings(C.ENCODING_PCM_32BIT))
    }

    @Test
    fun paddingPreservesEverySigned16BitSample() {
        val input = ByteBuffer.allocate(65536 * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (sample in -32768..32767) input.putShort(sample.toShort())
        val floats = ByteBuffer.allocate(65536 * 4).order(ByteOrder.LITTLE_ENDIAN)
        input.rewind()
        expandPcm(input, floats, C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT)
        floats.flip()
        for (sample in -32768..32767) assertEquals(sample.toFloat(), floats.float * 32768f, 0f)
        for (bytes in 3..4) {
            input.rewind()
            val output = ByteBuffer.allocate(65536 * bytes).order(ByteOrder.LITTLE_ENDIAN)
            expandPcm(input, output, C.ENCODING_PCM_16BIT, if (bytes == 3) C.ENCODING_PCM_24BIT else C.ENCODING_PCM_32BIT)
            output.flip()
            for (sample in -32768..32767) {
                repeat(bytes - 2) { assertEquals(0, output.get().toInt()) }
                assertEquals(sample, output.short.toInt())
            }
        }
    }

    @Test
    fun preserveLowBitsOfHighResolutionPcm() {
        val samples = intArrayOf(-8388608, -8388607, -257, -1, 0, 1, 255, 256, 8388607)
        val input = ByteBuffer.allocate(samples.size * 3).order(ByteOrder.LITTLE_ENDIAN)
        for (sample in samples) input.put(sample.toByte()).putShort((sample shr 8).toShort())
        for (target in listOf(C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT)) {
            val output = ByteBuffer.allocate(samples.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            input.rewind()
            expandPcm(input, output, C.ENCODING_PCM_24BIT, target)
            output.flip()
            for (sample in samples) {
                if (target == C.ENCODING_PCM_FLOAT) {
                    assertEquals(sample.toFloat(), output.float * 8388608f, 0f)
                } else {
                    assertEquals(sample shl 8, output.int)
                }
            }
        }
        assertEquals(listOf(C.ENCODING_PCM_32BIT), directEncodings(C.ENCODING_PCM_32BIT))
        assertEquals(false, C.ENCODING_PCM_16BIT in directEncodings(C.ENCODING_PCM_24BIT))
    }

    @Test
    fun dopMarkersContinueAcrossBuffersAndUseTheHighByte() {
        for (width in 3..4) {
            val data = ByteBuffer.allocate(width * 4)
            var marker = 5
            repeat(2) {
                marker = packDop(ByteBuffer.wrap(byteArrayOf(1, 2, 3, 4)), data, width, marker)
            }
            assertEquals(5, marker)
            data.flip()
            for (channel in 0..3) {
                if (width == 4) assertEquals(0, data.get().toInt())
                assertEquals(channel % 2 * 2 + 1, data.get().toInt())
                assertEquals(channel % 2 * 2 + 2, data.get().toInt())
                assertEquals(if (channel < 2) 5 else 250, data.get().toInt() and 255)
            }
        }
    }
}
