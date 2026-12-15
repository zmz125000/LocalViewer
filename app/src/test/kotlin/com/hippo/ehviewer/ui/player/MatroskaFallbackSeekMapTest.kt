package com.hippo.ehviewer.ui.player

import org.junit.Assert.assertEquals
import org.junit.Test

class MatroskaFallbackSeekMapTest {
    @Test
    fun recoversUnreferencedCuesWithSegmentOffsetAndScale() {
        val tail = java.util.HexFormat.of().parseHex("001c53bb6b8dbb8bb3810ab786f78101f1813200")
        val map = MatroskaFallbackSeekMap(100000)
        map.readTail(tail, 1000, 100, 2000000, 1)
        assertEquals(0L, map.getSeekPoints(19999).first.position)
        assertEquals(150L, map.getSeekPoints(20000).first.position)
    }

    @Test
    fun fallsBackToPrecedingKnownKeyframe() {
        val map = MatroskaFallbackSeekMap(100000)
        map.readTail(byteArrayOf(0x1c, 0x53, 0xbb.toByte(), 0x6b, -1, 0), 1000, 100, 1000000, 1)
        map.record(10000, 150)
        map.record(30000, 350)
        assertEquals(150L, map.getSeekPoints(20000).first.position)
        assertEquals(350L, map.getSeekPoints(90000).first.position)
    }
}
