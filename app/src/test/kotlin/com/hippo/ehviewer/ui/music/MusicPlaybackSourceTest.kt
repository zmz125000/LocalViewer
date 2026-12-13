package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.ArchiveByteSource
import com.hippo.ehviewer.library.ReadAheadArchiveByteSource
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MusicPlaybackSourceTest {
    private var opens = 0
    private var closes = 0
    private var reads = 0
    private var failed = false
    private val source = MusicPlaybackSource {
        opens++
        val file = object : ArchiveByteSource {
            override val size = 32L * 1024 * 1024
            override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
                reads++
                if (failed) return -1
                repeat(len) { buf[off + it] = (offset + it).toByte() }
                return len
            }
            override fun close() {
                closes++
            }
        }
        ReadAheadArchiveByteSource(file, sequentialWindow = 128 * 1024, preferSequential = true, pipeline = false)
    }

    private fun probe(offset: Long) {
        source.acquire().use {
            val data = ByteArray(16)
            assertEquals(data.size, it.readAt(offset, data, 0, data.size))
            assertEquals(offset.toByte(), data.first())
        }
    }

    @Test
    fun binarySeekProbesReuseHandleAndNearbyBytes() {
        probe(0)
        probe(43_446)
        probe(16_000_003)
        probe(8_000_005)
        probe(8_000_007)
        assertEquals(3, reads)
        assertEquals(1, opens)
        assertEquals(0, closes)
        source.close()
        assertEquals(1, closes)
        assertThrows(IOException::class.java) { source.acquire() }
    }

    @Test
    fun failedReadReopensOnRetry() {
        failed = true
        assertThrows(IOException::class.java) { probe(5) }
        assertEquals(1, closes)
        failed = false
        probe(5)
        assertEquals(2, opens)
        source.close()
        assertEquals(2, closes)
    }
}
