package com.hippo.ehviewer.ui.player

import com.hippo.ehviewer.library.ArchiveByteSource
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SubtitleSourceTest {
    private val bytes = "[Events]\nDialogue: 0,0:00:02.00,0:00:04.00,Default,,0,0,0,,字幕".toByteArray()
    private var opens = 0
    private var closes = 0

    private fun remote(size: Long = bytes.size.toLong()): ArchiveByteSource {
        opens++
        return object : ArchiveByteSource {
            override val size = size
            override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
                val count = minOf(7, len, bytes.size - offset.toInt())
                bytes.copyInto(buf, off, offset.toInt(), offset.toInt() + count)
                return count
            }

            override fun close() {
                closes++
            }
        }
    }

    @Test
    fun reopenAfterForwardAndBackwardSeeksReusesCompleteFile() {
        val open = cachedSubtitleSource { remote() }
        assertEquals(0, opens)
        for (offset in listOf(0, bytes.size - 4, 9, bytes.size, 0)) {
            open().use { source ->
                val output = ByteArray(bytes.size + 2)
                val count = source.readAt(offset.toLong(), output, 2, bytes.size)
                assertArrayEquals(bytes.copyOfRange(offset, bytes.size), output.copyOfRange(2, 2 + count))
            }
        }
        assertEquals(1, opens)
        assertEquals(1, closes)
    }

    @Test
    fun incompleteReadCanRetry() {
        val open = cachedSubtitleSource { if (opens == 0) remote(bytes.size + 1L) else remote() }
        assertThrows(IOException::class.java) { open() }
        open().use { assertEquals(bytes.size.toLong(), it.size) }
        assertEquals(2, closes)
    }

    @Test
    fun oversizedSourceIsStreamedWithoutTruncation() {
        val open = cachedSubtitleSource { remote(8L shl 20) }
        repeat(2) { open().use { assertEquals(8L shl 20, it.size) } }
        assertEquals(opens, closes)
    }
}
