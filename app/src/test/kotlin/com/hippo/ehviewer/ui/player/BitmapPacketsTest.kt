package com.hippo.ehviewer.ui.player

import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class BitmapPacketsTest {
    @Test
    fun pgsCombinesSegmentsAndEmitsClearAtNewTimestamp() {
        val samples = mutableListOf<Pair<Long, ByteArray>>()
        val reader = BitmapPackets(true) { time, data -> samples += time to data }
        val display = byteArrayOf(0x16, 0, 1, 0, 0x15, 0, 2, 1, 2, -128, 0, 0)
        display.forEachIndexed { i, byte -> reader.append(10L + i, byteArrayOf(byte)) }
        val clear = byteArrayOf(0x16, 0, 0, -128, 0, 0)
        reader.append(500, clear)
        assertEquals(listOf(10L, 500L), samples.map { it.first })
        assertArrayEquals(display, samples.first().second)
        assertArrayEquals(clear, samples.last().second)
    }

    @Test
    fun dvdUnitsSpanPacketsAndSeekDropsPartialData() {
        val samples = mutableListOf<Pair<Long, ByteArray>>()
        val reader = BitmapPackets(false) { time, data -> samples += time to data }
        reader.append(0, byteArrayOf(0, 10, 3))
        reader.reset()
        reader.append(20, byteArrayOf(0, 5, 2))
        reader.append(25, byteArrayOf(3, 4, 0, 4, 0, 2))
        assertEquals(listOf(20L, 25L), samples.map { it.first })
        assertArrayEquals(byteArrayOf(0, 5, 2, 3, 4), samples.first().second)
    }

    @Test
    fun widePalUsesWidescreenStreamAndProgramPalette() {
        val b = ByteBuffer.allocate(2048)
        b.put(0x200, 0x1c).putShort(0x254, 1).putShort(0x258, 0x656e)
        b.putInt(1024 + 28, 0x81030000.toInt())
        b.putInt(1024 + 164, 0x00108080).putInt(1024 + 168, 0x00eb8080)
        val tracks = requireNotNull(dvdSubtitles(b, 1024))
        assertEquals(mapOf(3 to "en"), tracks.languages)
        assertEquals("size: 720x576\npalette: 000000, ffffff", tracks.idx.substringBefore(", ffffff") + ", ffffff")
    }
}
