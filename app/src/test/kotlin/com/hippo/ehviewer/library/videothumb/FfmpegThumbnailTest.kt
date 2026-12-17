package com.hippo.ehviewer.library.videothumb

import com.hippo.ehviewer.library.ArchiveByteSource
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class FfmpegThumbnailTest {
    @Test
    fun cancellingNativeProbeClosesBlockedRange() {
        val library = System.getenv("LV_THUMB_LIBRARY")
        assumeTrue(library != null)
        System.load(requireNotNull(library))
        val started = CompletableDeferred<Unit>()
        val closed = CountDownLatch(1)
        val source = object : ArchiveByteSource {
            override val size = 32L shl 20
            override fun close() = closed.countDown()
            override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
                started.complete(Unit)
                closed.await(5, TimeUnit.SECONDS)
                return -1
            }
        }
        runBlocking {
            withTimeout(3000) {
                val task = launch {
                    ByteBudget(8L shl 20).withLease(6L shl 20) { lease ->
                        val cache = BlockCache(ArchiveRangeSource(source, lease, 4 shl 20))
                        FfmpegThumbnail(cache).use { it.fetch(lease) }
                    }
                }
                started.await()
                task.cancelAndJoin()
                assertEquals(0L, closed.count)
            }
        }
    }

    @Test
    fun rejectsFlatAndDarkFrames() {
        for (color in listOf(0, 0x888888, 0xffffff)) {
            assertEquals(0, frameScore(160, 120) { _, _ -> color })
        }
        assertTrue(frameScore(160, 120) { x, _ -> if (x < 10) 0xffffff else 0 } < MIN_VISIBLE_SAMPLES)
    }

    @Test
    fun sparseDivxStartsWithoutLoadingTheTailIndex() {
        val library = System.getenv("LV_THUMB_LIBRARY")
        val directory = System.getenv("LV_THUMB_SAMPLES")
        assumeTrue(library != null && directory != null)
        System.load(requireNotNull(library))
        RandomAccessFile(File(directory, "test.sparse.avi"), "r").use { file ->
            val source = object : RangeSource {
                override val size = file.length()
                override suspend fun read(offset: Long, len: Int): ByteArray {
                    check(offset + len <= 1024 * 1024)
                    file.seek(offset)
                    return ByteArray(len).also { file.readFully(it) }
                }
            }
            runBlocking {
                ByteBudget(8L shl 20).withLease(6L shl 20) { lease ->
                    FfmpegThumbnail(BlockCache(source, 65536)).use {
                        assertTrue(it.fetch(lease))
                        assertEquals(160, requireNotNull(it.decode(160))[0])
                    }
                }
            }
        }
    }

    @Test
    fun generatedSyncPictures() {
        val library = System.getenv("LV_THUMB_LIBRARY")
        val directory = System.getenv("LV_THUMB_SAMPLES")
        assumeTrue(library != null && directory != null)
        System.load(requireNotNull(library))
        runBlocking {
            for (ext in listOf("dv.mov", "ts", "mjpg.avi", "mov", "avi", "wmv", "rm", "flv", "vob", "mpg", "ogv", "mixed.mkv", "mkv", "mp4")) {
                val file = File(directory, "test.$ext")
                var bytes = 0L
                val source = object : ArchiveByteSource {
                    val input = RandomAccessFile(file, "r")
                    override val size = input.length()
                    override fun close() = input.close()
                    override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
                        input.seek(offset)
                        bytes += len
                        return input.read(buf, off, len)
                    }
                }
                source.use {
                    ByteBudget(8L shl 20).withLease(6L shl 20) { lease ->
                        val indexed = ext == "mov" || ext == "mkv" || ext == "mp4"
                        val cache = BlockCache(ArchiveRangeSource(source, lease, 4 shl 20), if (indexed || ext == "mixed.mkv") BlockCache.DEFAULT_BLOCK else 65536)
                        FfmpegThumbnail(cache).use { ffmpeg ->
                            val index = if (indexed) VideoContainers.open(cache) else null
                            val times = VideoContainers.candidateTimesUs(index?.durationUs, source.size)
                            var score = 0
                            for (attempt in times.indices.take(3)) {
                                val pixels = if (index != null) {
                                    val frame = requireNotNull(index.keyframeNear(times[attempt]))
                                    assertEquals(ext != "mov", isHigh10Avc(null, frame.track.csd))
                                    ffmpeg.decode(frame, 160)
                                } else {
                                    if (attempt == 0 && ext != "ts") assertTrue(runCatching { VideoContainers.open(cache) }.exceptionOrNull() is UnsupportedVideoException)
                                    assertTrue(ext, withTimeout(5000) { ffmpeg.fetch(lease) })
                                    ffmpeg.decode(160)
                                }
                                requireNotNull(pixels) { ext }
                                assertEquals(ext, 160, pixels[0])
                                assertEquals(ext, 120, pixels[1])
                                score = frameScore(160, 120) { x, y -> pixels[3 + y * pixels[2] + x] }
                                if (score >= MIN_VISIBLE_SAMPLES) {
                                    assertTrue(ext, pixels.toSet().size > 100)
                                    break
                                }
                            }
                            assertTrue(ext, score >= MIN_VISIBLE_SAMPLES)
                            println("$ext: $bytes of ${file.length()}")
                            assertTrue(ext, bytes < file.length())
                        }
                    }
                }
            }
        }
    }
}
