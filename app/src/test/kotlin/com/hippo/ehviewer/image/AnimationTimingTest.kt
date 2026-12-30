package com.hippo.ehviewer.image

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AnimationTimingTest {
    @Test
    fun heifSequenceUsesMediaTimeScale() {
        fun box(type: String, data: ByteArray) = ByteBuffer.allocate(8 + data.size).putInt(8 + data.size).put(type.toByteArray()).put(data).array()
        val header = box("mdhd", ByteBuffer.allocate(16).putInt(12, 24_000).array())
        val samples = box("stts", ByteBuffer.allocate(16).putInt(0).putInt(1).putInt(44).putInt(3000).array())
        val media = box("mdia", header + box("minf", box("stbl", samples)))
        val file = box("ftyp", "msf1".toByteArray()) + box("moov", box("trak", media))
        assertEquals("12/44 · 8 fps", animationTiming(ByteBuffer.wrap(file))?.progress(1375, false)?.label)
    }

    @Test
    fun gifSkipsPalettesAndCompressedSubBlocks() {
        val bytes = ByteBuffer.allocate(128)
        bytes.put("GIF89a".toByteArray()).putInt(0).put(0x80.toByte()).put(ByteArray(8))
        for (delay in listOf(10, 20)) {
            bytes.put(byteArrayOf(0x21, 0xf9.toByte(), 4, 0, delay.toByte(), 0, 0, 0))
            bytes.put(0x2c).put(ByteArray(9)).put(byteArrayOf(2, 3, 0x2c, 0x21, 0x3b, 0))
        }
        bytes.put(0x3b).flip()
        val timing = requireNotNull(animationTiming(bytes))
        assertEquals(0, bytes.position())
        assertEquals("1/2 · 10 fps", timing.progress(99, false).label)
        assertEquals("2/2 · 5 fps", timing.progress(100, false).label)
        assertEquals("1/2 · 10 fps", timing.progress(300, false).label)
        assertEquals("2/2 · 5 fps", timing.progress(300, true).label)
    }

    @Test
    fun webpUsesFrameDurationWithoutFlagBitsAndHandlesOddChunkPadding() {
        val bytes = ByteBuffer.allocate(80).order(ByteOrder.LITTLE_ENDIAN)
        bytes.put("RIFF".toByteArray()).putInt(62).put("WEBP".toByteArray())
        bytes.put("EXIF".toByteArray()).putInt(1).putShort(0)
        repeat(2) {
            bytes.put("ANMF".toByteArray()).putInt(16).put(ByteArray(12)).putInt(0x0100007d)
        }
        bytes.flip()
        assertEquals("2/2 · 8 fps", animationTiming(bytes)?.progress(125, false)?.label)
        for (limit in 0 until bytes.limit()) assertNull(animationTiming(bytes.duplicate().apply { limit(limit) }))
    }
}
