package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.ArchiveByteSource
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class DsfPcmSourceTest {
    private fun source(rate: Int, dop: Boolean = false, rates: List<Int> = emptyList(), native: Boolean = false, channels: Int = 2, supported: List<Int> = emptyList()): DsfPcmSource {
        val bytes = ByteArray(92 + 2 * channels * 4096 + 10)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("DSD ".toByteArray())
            putLong(20, bytes.size - 10L)
            putInt(52, channels)
            putInt(56, rate)
            putInt(60, 1)
            putLong(64, 65536)
            putInt(72, 4096)
            position(80)
            put("data".toByteArray())
        }
        bytes.fill(-1, 92, 92 + 4096)
        bytes.fill(-1, 92 + 3 * 4096, 92 + 4 * 4096)
        if (dop || native) {
            bytes[92] = 1
            bytes[93] = 2
            bytes[92 + 4096] = 4
            bytes[93 + 4096] = 8
        }
        return DsfPcmSource(
            object : ArchiveByteSource {
                override val size = bytes.size.toLong()
                override fun close() = Unit
                override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
                    val count = minOf(len, 97)
                    bytes.copyInto(buf, off, offset.toInt(), offset.toInt() + count)
                    return count
                }
            },
            dop,
            pcmRates = rates,
            nativeDsd = native,
            pcmChannels = supported,
        )
    }

    @Test
    fun pcmUsesLowBitsBeyond24BitResolution() {
        val file = source(45158400)
        val frame = ByteBuffer.wrap(file.dsdBytes(44 + (file.size - 44) / 2, 8)).order(ByteOrder.LITTLE_ENDIAN)
        val left = frame.int
        val right = frame.int
        // The filter ends with three zero taps, giving 2^31 - C(512, 4) / 16.
        assertEquals(1_970_616_328, left)
        assertEquals(-left, right)
    }

    @Test
    fun nativeWordsPreserveTimeAndChannelOrder() {
        for (rate in dsdRates) {
            val file = source(rate, native = true)
            val header = ByteBuffer.wrap(file.dsdBytes(0, 44)).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(rate / 32, header.getInt(24))
            assertEquals(32, header.getShort(34).toInt())
            assertArrayEquals(byteArrayOf(-128, 64, -1, -1, 32, 16, 0, 0), file.dsdBytes(44, 8))
        }
    }

    @Test
    fun surroundDownmixAndDirectRejection() {
        for (channels in 3..6) {
            val surround = source(2822400, channels = channels, supported = listOf(channels))
            val wav = ByteBuffer.wrap(surround.dsdBytes(0, 44)).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(channels, wav.getShort(22).toInt())
            assertEquals(32, wav.getShort(34).toInt())
            assertEquals(2048 * channels * 4, wav.getInt(40))
            val samples = ByteBuffer.wrap(surround.dsdBytes(44 + 10L * channels * 4, channels * 4)).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(Int.MAX_VALUE, samples.getInt(0))
            assertEquals(Int.MIN_VALUE, samples.getInt(4))
            val pcm = source(2822400, channels = channels)
            val frame = ByteBuffer.wrap(pcm.dsdBytes(124, 8)).order(ByteOrder.LITTLE_ENDIAN)
            check(frame.getInt(0) > frame.getInt(4))
            check(runCatching { source(2822400, dop = true, channels = channels) }.isFailure)
            check(runCatching { source(2822400, native = true, channels = channels) }.isFailure)
        }
    }

    @Test
    fun dopPayloadPreservesDsdBitsAndChannelOrderAcrossSeeks() {
        for (rate in dsdRates) {
            val file = source(rate, dop = true)
            val header = ByteArray(44)
            assertEquals(44, file.readAt(0, header, 0, 44))
            assertEquals(rate / 16, ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).getInt(24))
            val frame = ByteArray(4)
            assertEquals(4, file.readAt(44 + 8192L, frame, 0, 4))
            assertArrayEquals(byteArrayOf(0, 0, -1, -1), frame)
            assertEquals(4, file.readAt(44, frame, 0, 4))
            assertArrayEquals(byteArrayOf(64, -128, 16, 32), frame)
        }
    }

    @Test
    fun usbPcmRatesPreserveDurationAndRespectDacLimit() {
        for (rate in dsdRates) {
            for (limit in DsfPcmSource.DSD_PCM_RATES) {
                val file = source(rate, rates = DsfPcmSource.DSD_PCM_RATES.filter { it <= limit })
                val wav = ByteBuffer.wrap(file.dsdBytes(0, 44)).order(ByteOrder.LITTLE_ENDIAN)
                val expected = minOf(rate / 32, limit)
                assertEquals(expected, wav.getInt(24))
                assertEquals(65536 / (rate / expected) * 8, wav.getInt(40))
                assertEquals(Int.MIN_VALUE, ByteBuffer.wrap(file.dsdBytes(file.size - 8, 4)).order(ByteOrder.LITTLE_ENDIAN).int)
            }
        }
    }

    @Test
    fun stereoAndSeekAcrossDsfBlocks() {
        for (rate in dsdRates) {
            val file = source(rate)
            val pcm = ByteArray(file.size.toInt())
            var offset = 0
            while (offset < pcm.size) {
                val count = file.readAt(offset.toLong(), pcm, offset, pcm.size - offset)
                check(count > 0)
                offset += count
            }
            val wav = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(88200, wav.getInt(24))
            assertEquals(65536 / (rate / 88200) * 8, wav.getInt(40))
            assertEquals(Int.MAX_VALUE, wav.getInt(124))
            assertEquals(Int.MIN_VALUE, wav.getInt(128))
            assertEquals(Int.MIN_VALUE, wav.getInt(pcm.size - 8))
            val start = 44 + (pcm.size - 44) / 2
            val seek = ByteArray(32)
            source(rate).readAt(start.toLong(), seek, 0, seek.size)
            assertArrayEquals(pcm.copyOfRange(start, start + seek.size), seek)
            assertArrayEquals(ByteArray(10), file.id3())
        }
    }
}
