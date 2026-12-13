package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.ArchiveByteSource
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class PcmWaveSourceTest {
    private fun source(data: ByteArray) = PcmWaveSource(object : ArchiveByteSource {
        override val size = data.size.toLong()
        override fun close() = Unit
        override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
            val count = minOf(3, len)
            data.copyInto(buf, off, offset.toInt(), offset.toInt() + count)
            return count
        }
    })

    @Test
    fun aiffUnaligned24BitSeek() {
        val data = ByteBuffer.allocate(60).apply {
            put("FORM".toByteArray()).putInt(52).put("AIFFCOMM".toByteArray())
            putInt(18).putShort(1).putInt(2).putShort(24)
            putShort(0x400e).putLong(0xbb80000000000000uL.toLong())
            put("SSND".toByteArray()).putInt(14).putLong(0)
            put(byteArrayOf(1, 2, 3, 4, 5, 6))
        }.array()
        val file = source(data)
        val buffer = ByteArray(44)
        assertEquals(44, file.readAt(0, buffer, 0, 44))
        assertEquals(48000, ByteBuffer.wrap(buffer).order(ByteOrder.LITTLE_ENDIAN).getInt(24))
        assertEquals(4, file.readAt(45, buffer, 3, 4))
        assertArrayEquals(byteArrayOf(2, 1, 6, 5), buffer.copyOfRange(3, 7))
    }

    @Test
    fun auUnknownSizeAndSignedEightBit() {
        val data = ByteBuffer.allocate(28).apply {
            put(".snd".toByteArray()).putInt(24).putInt(-1).putInt(2).putInt(8000).putInt(1)
            put(byteArrayOf(-128, -1, 0, 127))
        }.array()
        val file = source(data)
        val bytes = ByteArray(4)
        assertEquals(4, file.readAt(44, bytes, 0, 4))
        assertArrayEquals(byteArrayOf(0, 127, -128, -1), bytes)
        assertEquals(0, file.readAt(48, bytes, 0, 4))
    }
}
