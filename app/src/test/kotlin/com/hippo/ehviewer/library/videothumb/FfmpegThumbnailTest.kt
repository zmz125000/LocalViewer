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
    fun generatedSyncPictures() {
        val library = System.getenv("LV_THUMB_LIBRARY")
        val directory = System.getenv("LV_THUMB_SAMPLES")
        assumeTrue(library != null && directory != null)
        System.load(requireNotNull(library))
        runBlocking {
            for (ext in listOf("avi", "wmv", "flv", "vob", "mpg", "ogv", "mixed.mkv", "mkv", "mp4")) {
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
                        val indexed = ext == "mkv" || ext == "mp4"
                        val cache = BlockCache(ArchiveRangeSource(source, lease, 4 shl 20), if (indexed || ext == "mixed.mkv") BlockCache.DEFAULT_BLOCK else 65536)
                        FfmpegThumbnail(cache).use { ffmpeg ->
                            val pixels = if (indexed) {
                                val frame = requireNotNull(VideoContainers.open(cache).keyframeNear(2_000_000))
                                assertTrue(isHigh10Avc(null, frame.track.csd))
                                ffmpeg.decode(frame, 160)
                            } else {
                                assertTrue(runCatching { VideoContainers.open(cache) }.exceptionOrNull() is UnsupportedVideoException)
                                assertTrue(ext, withTimeout(5000) { ffmpeg.fetch(lease) })
                                ffmpeg.decode(160)
                            }
                            requireNotNull(pixels) { ext }
                            assertEquals(ext, 160, pixels[0])
                            assertEquals(ext, 120, pixels[1])
                            assertTrue(ext, pixels.toSet().size > 100)
                            println("$ext: $bytes of ${file.length()}")
                            assertTrue(ext, bytes < file.length())
                        }
                    }
                }
            }
        }
    }
}
