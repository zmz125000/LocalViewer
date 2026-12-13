package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.ArchiveByteSource
import com.hippo.ehviewer.library.ReadAheadArchiveByteSource
import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

class OpusMetadataTest {
    @Test
    fun sampleReadsOnlyTwoNetworkRanges() {
        val file = listOf("samples", "../samples").map { File(it, "08. Wu Ye Liu Lang.opus") }.firstOrNull { it.isFile }
        assumeTrue(file != null)
        val reads = mutableListOf<Pair<Long, Int>>()
        val raw = object : ArchiveByteSource {
            val input = RandomAccessFile(requireNotNull(file), "r")
            override val size = input.length()
            override fun close() = input.close()
            override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
                reads.add(offset to len)
                input.seek(offset)
                return input.read(buf, off, len)
            }
        }
        val (tags, picture) = ReadAheadArchiveByteSource(raw, pipeline = false).use { requireNotNull(it.opusMetadata()) }
        assertEquals("Wu Ye Liu Lang", tags.title)
        assertEquals("BEYOND", tags.artist)
        assertEquals("Xian Dai Wu Tai", tags.album)
        assertEquals(8, tags.number)
        assertEquals(256560L, tags.durationMs)
        assertEquals(null, picture)
        assertEquals(listOf(0L to 65536, raw.size - 65307 to 65307), reads)
    }
}
