package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.ArchiveByteSource
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class DsfPcmSourceTest {
    private fun source(rate: Int, dop: Boolean = false, rates: List<Int> = emptyList()): DsfPcmSource {
        val bytes = ByteArray(92 + 4 * 4096 + 10)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("DSD ".toByteArray())
            putLong(20, bytes.size - 10L)
            putInt(52, 2)
            putInt(56, rate)
            putInt(60, 1)
            putLong(64, 65536)
            putInt(72, 4096)
            position(80)
            put("data".toByteArray())
        }
        bytes.fill(-1, 92, 92 + 4096)
        bytes.fill(-1, 92 + 3 * 4096, 92 + 4 * 4096)
        if (dop) {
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
        )
    }

    @Test
    fun dopPayloadPreservesDsdBitsAndChannelOrderAcrossSeeks() {
        for (rate in listOf(2822400, 5644800, 11289600)) {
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
        for (rate in listOf(2822400, 5644800, 11289600)) {
            for (limit in DsfPcmSource.DSD_PCM_RATES) {
                val file = source(rate, rates = DsfPcmSource.DSD_PCM_RATES.filter { it <= limit })
                val wav = ByteBuffer.wrap(file.dsdBytes(0, 44)).order(ByteOrder.LITTLE_ENDIAN)
                val expected = minOf(rate / 32, limit)
                assertEquals(expected, wav.getInt(24))
                assertEquals(65536 / (rate / expected) * 4, wav.getInt(40))
                assertEquals(-32767, ByteBuffer.wrap(file.dsdBytes(file.size - 4, 4)).order(ByteOrder.LITTLE_ENDIAN).short.toInt())
            }
        }
    }

    @Test
    fun stereoAndSeekAcrossDsfBlocks() {
        for (rate in listOf(2822400, 5644800, 11289600)) {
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
            assertEquals(65536 / (rate / 88200) * 4, wav.getInt(40))
            assertEquals(32767, wav.getShort(128).toInt())
            assertEquals(-32767, wav.getShort(130).toInt())
            assertEquals(-32767, wav.getShort(pcm.size - 4).toInt())
            val start = 44 + (pcm.size - 44) / 2
            val seek = ByteArray(32)
            source(rate).readAt(start.toLong(), seek, 0, seek.size)
            assertArrayEquals(pcm.copyOfRange(start, start + seek.size), seek)
            assertArrayEquals(ByteArray(10), file.id3())
        }
    }
}
