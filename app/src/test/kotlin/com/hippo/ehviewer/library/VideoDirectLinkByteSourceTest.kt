package com.hippo.ehviewer.library

import com.hippo.ehviewer.library.videothumb.Ebml
import com.hippo.ehviewer.ui.player.beginNetworkRead
import com.hippo.ehviewer.webdav.MediaPolicyError
import com.hippo.ehviewer.webdav.MediaServerHttpError
import com.hippo.ehviewer.webdav.MediaServerReadError
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoDirectLinkByteSourceTest {
    @Test
    fun serverErrorReachesPlaybackThroughBothReadPaths() {
        val source = object : ArchiveByteSource {
            override val size = 1024L
            override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int = throw MediaServerHttpError(500)
            override fun close() = Unit
        }
        VideoDirectLinkByteSource(source, knownSize = source.size).use { video ->
            fun read() = video.readAt(0L, ByteArray(16), 0, 16)
            assertEquals(500, assertThrows(MediaServerHttpError::class.java) { read() }.status)
            video.beginNetworkRead(true, true, Long.MIN_VALUE, 0)
            assertEquals(500, assertThrows(MediaServerHttpError::class.java) { read() }.status)
        }
    }

    @Test
    fun mediaReadFailureRetainsItsCauseInBothReadPaths() {
        val failure = MediaPolicyError("Media route rejected")
        val source = object : ArchiveByteSource {
            override val size = 1024L
            override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int = throw MediaServerReadError(failure)
            override fun close() = Unit
        }
        VideoDirectLinkByteSource(source, knownSize = source.size).use { video ->
            fun read() = video.readAt(0L, ByteArray(16), 0, 16)
            assertSame(failure, assertThrows(MediaServerReadError::class.java) { read() }.cause)
            video.beginNetworkRead(true, true, Long.MIN_VALUE, 0)
            assertSame(failure, assertThrows(MediaServerReadError::class.java) { read() }.cause)
        }
    }

    @Test
    fun matroskaOpenBuffersAttachmentAndShortCueJumps() {
        val sample = listOf(File("../samples/Oshi.mkv"), File("samples/Oshi.mkv")).firstOrNull { it.isFile }
        val input = sample?.let { RandomAccessFile(it, "r") }
        val offsets = CopyOnWriteArrayList<Long>()
        val source = object : ArchiveByteSource {
            override val size = input?.length() ?: 1539356132L
            override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
                offsets.add(offset)
                if (input == null) return len
                input.seek(offset)
                return input.read(buf, off, len)
            }
            override fun close() {
                input?.close()
            }
        }
        VideoDirectLinkByteSource(source, knownSize = source.size).use { video ->
            var previous = Long.MIN_VALUE
            fun read(position: Long, count: Int): ByteArray {
                video.beginNetworkRead(true, source.size - position > VideoDirectLinkByteSource.VIDEO_BLOCK, previous, position)
                previous = position
                video.warm(position, VideoDirectLinkByteSource.VIDEO_BLOCK)
                val bytes = ByteArray(count)
                assertEquals(count, video.readAt(position, bytes, 0, count))
                return bytes
            }
            val header = read(0, 41655)
            if (input != null) {
                assertEquals(0x1941a469L, Ebml.id(header, 41647)?.value)
                assertEquals(27009858L, Ebml.size(header, 41651)?.value)
            }
            val chapters = read(27051513L, 512)
            val cues = read(1538450182L, 8)
            repeat(128) { assertEquals(1, video.readAt(1538450190L + it, ByteArray(1), 0, 1)) }
            val cluster = read(27051853L, 16)
            if (input != null) {
                assertEquals(0x1043a770L, Ebml.id(chapters, 0)?.value)
                assertEquals(0x1c53bb6bL, Ebml.id(cues, 0)?.value)
                assertEquals(0x1f43b675L, Ebml.id(cluster, 0)?.value)
            }
            assertEquals(listOf(0L, 27051513L, 1538450182L, 27051853L), offsets.toList())
        }
    }

    @Test
    fun seekDropsQueuedReadsBeforeDemand() {
        val lane = RecordingSource(size = 64L * 1024 * 1024)
        val video = VideoDirectLinkByteSource(
            demand = lane,
            prefetch = null,
            knownSize = lane.size,
            blockSize = 1024,
            maxBlocks = 8,
            prefetchAhead = 4,
        )
        val buf = ByteArray(16)
        assertTrue(video.readAt(0L, buf, 0, 16) > 0)
        val afterOpen = lane.reads.toList()
        val seekAt = 12L * 1024 * 1024
        assertTrue(video.readAt(seekAt, buf, 0, 16) > 0)
        assertTrue("seek must drop queued prefetch", lane.drops.get() >= 1)
        val seekReads = lane.reads.drop(afterOpen.size)
        assertTrue(
            "first demand after jump must be the seek block, not leftover runway: $seekReads",
            seekReads.firstOrNull() == seekAt || seekReads.any { it == seekAt },
        )
        video.close()
    }

    @Test
    fun sequentialSourceDoesNotPrefetchFarAheadInParallel() {
        val lane = RecordingSource(size = 32L * 1024, isRandomAccess = false)
        val video = VideoDirectLinkByteSource(
            demand = lane,
            prefetch = null,
            knownSize = lane.size,
            blockSize = 1024,
            maxBlocks = 8,
            prefetchAhead = 8,
            prefetchParallel = 4,
        )
        val buf = ByteArray(16)
        assertTrue(video.readAt(0L, buf, 0, 16) > 0)
        Thread.sleep(200)
        val starts = lane.reads.toSet()
        assertTrue("must read the demand block", 0L in starts)
        assertTrue(
            "deflate-style sources must not jump many blocks ahead: $starts",
            starts.all { it <= 2L * 1024 },
        )
        video.close()
    }

    @Test
    fun seekStartupReadsSequential256kAndKeepsShortHeaderProbe() {
        val lane = RecordingSource(size = 32L * 1024 * 1024)
        val video = VideoDirectLinkByteSource(
            demand = lane,
            prefetch = null,
            knownSize = lane.size,
            blockSize = 1024 * 1024,
            maxBlocks = 8,
            prefetchAhead = 8,
            prefetchParallel = 4,
        )
        video.noteSeek(System.currentTimeMillis() + 60_000)
        val buf = ByteArray(512 * 1024)
        val n = video.readAt(8L * 1024 * 1024, buf, 0, buf.size)
        assertEquals(VideoDirectLinkByteSource.SEEK_STARTUP_CHUNK, n)
        Thread.sleep(200)
        assertEquals("seek startup must not arm the 4-wide runway", 1, lane.reads.size)
        assertEquals(8L * 1024 * 1024, lane.reads[0])
        assertEquals(VideoDirectLinkByteSource.SEEK_STARTUP_CHUNK, lane.readLens[0])
        val header = ByteArray(32)
        assertEquals(32, video.readAt(0L, header, 0, header.size))
        assertEquals("header probe stays the requested length", 32, lane.readLens.last())
        assertEquals(0L, lane.reads.last())
        video.close()
    }

    @Test
    fun seekStartupChunkServesTinyFollowUpReads() {
        val lane = RecordingSource(size = 32L * 1024 * 1024)
        val video = VideoDirectLinkByteSource(
            demand = lane,
            prefetch = null,
            knownSize = lane.size,
            blockSize = 2 * 1024 * 1024,
            maxBlocks = 8,
            prefetchAhead = 0,
        )
        val at = 8L * 1024 * 1024 + 1000
        video.noteSeek(System.currentTimeMillis() + 60_000)
        video.warm(at, 16)
        assertEquals(1, lane.reads.size)
        assertEquals(at, lane.reads[0])
        assertEquals(VideoDirectLinkByteSource.SEEK_STARTUP_CHUNK, lane.readLens[0])
        val nal = ByteArray(4)
        assertEquals(4, video.readAt(at + 4, nal, 0, nal.size))
        assertEquals(4, video.readAt(at + 8, nal, 0, nal.size))
        assertEquals("NAL reads stay inside the 256 KiB chunk", 1, lane.reads.size)
        val header = ByteArray(32)
        assertEquals(32, video.readAt(0L, header, 0, header.size))
        assertEquals(32, lane.readLens.last())
        video.close()
    }

    @Test
    fun expiredSeekStartupUsesBlockReadsAgain() {
        val lane = RecordingSource(size = 8L * 1024 * 1024)
        val video = VideoDirectLinkByteSource(
            demand = lane,
            prefetch = null,
            knownSize = lane.size,
            blockSize = 1024,
            maxBlocks = 8,
            prefetchAhead = 4,
            prefetchParallel = 4,
        )
        video.noteSeek(System.currentTimeMillis() - 1)
        val buf = ByteArray(16 * 1024)
        assertEquals(buf.size, video.readAt(0L, buf, 0, buf.size))
        assertEquals("steady state is one 4×1 MiB read", 4 * 1024 * 1024, lane.readLens.first())
        video.close()
    }

    @Test
    fun headerJumpDoesNotEnterSmallReadWindow() {
        val lane = RecordingSource(size = 16L * 1024 * 1024)
        val video = VideoDirectLinkByteSource(
            demand = lane,
            prefetch = null,
            knownSize = lane.size,
            blockSize = 2 * 1024 * 1024,
            maxBlocks = 8,
            prefetchAhead = 0,
        )
        val play = ByteArray(16 * 1024)
        assertEquals(play.size, video.readAt(0L, play, 0, play.size))
        lane.reads.clear()
        lane.readLens.clear()
        val header = ByteArray(32)
        assertEquals(32, video.readAt(8L * 1024 * 1024, header, 0, header.size))
        assertEquals(4 * 1024 * 1024, lane.readLens.first())
        video.close()
    }

    @Test
    fun rollingRangeKeepsSeekReadsSmallAndCachesSteadyRunway() {
        val lane = RecordingSource(size = 32L * 1024 * 1024)
        val video = VideoDirectLinkByteSource(
            demand = lane,
            prefetchAhead = 0,
            pipelineBytes = 8 * 1024 * 1024,
        )
        try {
            video.noteSeek(System.currentTimeMillis() + 3000)
            val seek = ByteArray(VideoDirectLinkByteSource.SEEK_STARTUP_CHUNK)
            assertEquals(seek.size, video.readAt(0, seek, 0, seek.size))
            assertEquals(seek.size, lane.readLens.first())
            val nal = ByteArray(4)
            assertEquals(4, video.readAt(4, nal, 0, 4))
            assertEquals(1, lane.reads.size)
            video.noteSeek(System.currentTimeMillis() - 1)
            assertEquals(4, video.readAt(0, nal, 0, 4))
            assertEquals(8 * 1024 * 1024, lane.readLens.last())
            val reads = lane.reads.size
            assertEquals(4, video.readAt(6L * 1024 * 1024, nal, 0, 4))
            assertEquals(reads, lane.reads.size)
        } finally {
            video.close()
        }
    }

    private class RecordingSource(
        override val size: Long,
        override val isRandomAccess: Boolean = true,
    ) : ArchiveByteSource {
        val reads = CopyOnWriteArrayList<Long>()
        val readLens = CopyOnWriteArrayList<Int>()
        val drops = AtomicInteger(0)

        override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
            reads.add(offset)
            readLens.add(len)
            val n = minOf(len, (size - offset).toInt().coerceAtLeast(0))
            if (n <= 0) return 0
            buf.fill(1, off, off + n)
            return n
        }

        override fun dropQueuedReads() {
            drops.incrementAndGet()
        }

        override fun close() = Unit
    }
}
