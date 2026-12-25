package com.hippo.ehviewer.ui.player

import com.hippo.ehviewer.library.ArchiveByteSource
import java.io.ByteArrayInputStream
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

    @Test
    fun serverSubtitleReadsPastFourMinutesAndReopensWithoutRangeRequests() {
        val late = "Dialogue: 0,1:23:00.00,1:23:04.00,Default,,0,0,0,,Late cue".toByteArray()
        val body = bytes + "\n; padding\n".repeat(5000).toByteArray() + late
        val open = ServerSubtitleSource(
            load = {
                opens++
                readSubtitleBody(
                    object : ByteArrayInputStream(body) {
                        override fun available() = 0
                        override fun read(buf: ByteArray, off: Int, len: Int) = super.read(buf, off, minOf(37, len))
                    },
                )
            },
            fallback = { error("Unexpected range request") },
        )
        assertEquals(0, opens)
        for (offset in listOf(0, body.size - late.size, 0)) {
            open().use { source ->
                assertEquals(body.size.toLong(), source.size)
                val output = ByteArray(body.size - offset)
                assertEquals(output.size, source.readAt(offset.toLong(), output, 0, output.size))
                assertArrayEquals(body.copyOfRange(offset, body.size), output)
            }
        }
        assertEquals(1, opens)
    }

    @Test
    fun serverSubtitleRetriesFailuresAndNeverPublishesOversizedPrefix() {
        val open = ServerSubtitleSource(
            load = {
                if (opens++ == 0) readSubtitleBody(ByteArray(0).inputStream()) else readSubtitleBody(ByteArray((4 shl 20) + 1).inputStream())
            },
            fallback = { remote(8L shl 20) },
        )
        assertThrows(IOException::class.java) { open() }
        open().use { assertEquals(8L shl 20, it.size) }
        assertEquals(1, closes)
    }
}
