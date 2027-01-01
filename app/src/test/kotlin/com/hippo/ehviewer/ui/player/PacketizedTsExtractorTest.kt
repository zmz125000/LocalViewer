package com.hippo.ehviewer.ui.player

import androidx.media3.common.DataReader
import com.hippo.ehviewer.library.videothumb.BlockCache
import com.hippo.ehviewer.library.videothumb.RangeSource
import com.hippo.ehviewer.library.videothumb.TsIndex
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class PacketizedTsExtractorTest {
    @Test
    fun selectsAvchdWithAvcAc3AndPresentationGraphicsOnlyWhenClocked() {
        val head = ByteArray(192 * 5)
        repeat(5) { head[it * 192 + 4] = 0x47 }
        fun packet(index: Int, vararg bytes: Int) {
            bytes.forEachIndexed { i, value -> head[index * 192 + 5 + i] = value.toByte() }
        }
        packet(0, 0x40, 0, 0x10, 0, 0, 0xb0, 13, 0, 1, 0xc1, 0, 0, 0, 1, 0xe1, 0)
        packet(
            1, 0x41, 0, 0x10, 0, 2, 0xb0, 28, 0, 1, 0xc1, 0, 0, 0xf0, 0x11, 0xf0, 0,
            0x1b, 0xf0, 0x11, 0xf0, 0, 0x81, 0xf1, 0, 0xf0, 0, 0x90, 0xf2, 0, 0xf0, 0,
        )
        assertEquals(false, TsIndex.isClockedAvchd(head))
        packet(2, 0x50, 0x11, 0x30, 7, 0x10)
        assertEquals(true, TsIndex.isClockedAvchd(head))
        for (audio in 0x80..0x86) {
            head[192 + 4 + 5 + 17] = audio.toByte()
            assertEquals(true, TsIndex.isClockedAvchd(head))
        }
        val remux = unpack(head, 0, 192, 940)
        assertEquals(true, TsIndex.isClockedAvchd(remux))
        remux[188 + 5 + 17] = 0x80.toByte()
        assertEquals(false, TsIndex.isClockedAvchd(remux))
        remux[188 + 5 + 17] = 0x81.toByte()
        assertEquals(true, TsIndex.isClockedAvchd(remux))
        remux[188 + 5 + 17] = 0x82.toByte()
        assertEquals(true, TsIndex.isClockedAvchd(remux))
        remux[188 * 2 + 5] = 0
        assertEquals(false, TsIndex.isClockedAvchd(remux))
        head[192 + 4 + 5 + 12] = 0x24 // HEVC
        assertEquals(true, TsIndex.isClockedAvchd(head))
        head[192 + 4 + 5 + 12] = 0x10 // unsupported video
        assertEquals(false, TsIndex.isClockedAvchd(head))
    }

    @Test
    fun estimatesPhysicalPacketOffsetsForMissingTransportClock() {
        for (stride in listOf(188, 192, 204)) {
            val prefix = if (stride == 192) 4 else 0
            val length = stride * 20000000L
            val map = TsEstimatedSeekMap(length, 1368000000L, TsPackets(stride))
            assertEquals(0L, map.getSeekPoints(0).first.position)
            assertEquals(length / 2 + prefix, map.getSeekPoints(685500000L).first.position)
            assertEquals(0L, map.getSeekPoints(1000000L).first.position)
            assertEquals(map.durationUs, map.getSeekPoints(map.durationUs).first.timeUs)
        }
    }

    @Test
    fun normalizesFragmentedReadsAndSeeks() {
        val expected = ByteArray(188 * 41) { if (it % 188 == 0) 0x47 else (it % 61).toByte() }
        assertEquals(188, TsIndex.detectStride(expected))
        for (stride in listOf(192, 204)) {
            val raw = ByteArray(stride * 41)
            repeat(41) { expected.copyInto(raw, it * stride + if (stride == 192) 4 else 0, it * 188, (it + 1) * 188) }
            assertEquals(stride, TsIndex.detectStride(raw))
            val layout = TsPackets(stride)
            assertEquals(-1L, layout.logical(-1))
            assertEquals(expected.size.toLong(), layout.logical(raw.size.toLong()))
            for (start in listOf(0, 1, 187, 188, 189, 3321)) {
                val physical = layout.physical(start.toLong())
                assertEquals(start.toLong(), layout.logical(physical))
                assertArrayEquals(expected.copyOfRange(start, expected.size), unpack(raw, physical.toInt(), stride, start + 1))
            }
            val large = 3_700_000_000L
            assertEquals(large, layout.logical(layout.physical(large)))
        }
    }

    @Test
    fun dtsRemuxSample() {
        val path = System.getenv("LV_DTS_TS_SAMPLE") ?: return
        val head = File(path).inputStream().use { it.readNBytes(512 * 192) }
        assertEquals(188, TsIndex.detectStride(head))
        assertEquals(true, TsIndex.isClockedAvchd(head))
    }

    @Test
    fun avchdSample() {
        val file = System.getenv("LV_MTS_SAMPLE") ?: return
        val raw = File(file).readBytes()
        assertEquals(192, TsIndex.detectStride(raw))
        val normalized = unpack(raw, 0, 192, 9400)
        assertEquals(188, TsIndex.detectStride(normalized))
        assertEquals(raw.size / 192 * 188, normalized.size)
        for (i in normalized.indices) assertEquals(raw[i / 188 * 192 + 4 + i % 188], normalized[i])
    }

    @Test
    fun refinesVariableBitrateSeekWithVideoTimestamps() {
        val file = System.getenv("LV_MTS_SAMPLE") ?: return
        val raw = File(file).readBytes()
        val ranges = object : RangeSource {
            override val size = raw.size.toLong()

            override suspend fun read(offset: Long, len: Int) = raw.copyOfRange(offset.toInt(), offset.toInt() + len)
        }
        runBlocking {
            val index = TsIndex.open(BlockCache(ranges))
            val duration = checkNotNull(index.durationUs)
            assertEquals(0L, index.positionBefore(0))
            val middle = index.positionBefore(duration / 2)
            check(middle in 1 until ranges.size)
            assertEquals(0L, middle % 192)
            check(index.positionBefore(duration / 4) < middle)
        }
    }

    private fun unpack(raw: ByteArray, start: Int, stride: Int, chunk: Int): ByteArray {
        val input = raw.inputStream(start, raw.size - start)
        val reader = TsPackets(stride).reader(DataReader { b, off, len -> input.read(b, off, len) }, start.toLong())
        val buffer = ByteArray(chunk + 5)
        val output = java.io.ByteArrayOutputStream()
        while (true) {
            val n = reader.read(buffer, 5, chunk)
            if (n < 0) return output.toByteArray()
            output.write(buffer, 5, n)
        }
    }
}
