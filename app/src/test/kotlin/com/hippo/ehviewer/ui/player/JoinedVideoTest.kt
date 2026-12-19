package com.hippo.ehviewer.ui.player

import com.hippo.ehviewer.library.FileArchiveByteSource
import java.io.File
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class JoinedVideoTest {
    @Test
    fun cancellingChapterProbeInterruptsWaitAndRejectsFurtherReads() = runBlocking {
        val file = File.createTempFile("chapter", ".mkv")
        try {
            file.writeBytes(byteArrayOf(1))
            val started = CompletableDeferred<Unit>()
            var retry: Int? = null
            val job = launch(Dispatchers.IO) {
                InternalVideoSource.Local(file.path).discTrack().withChapterInput { source ->
                    started.complete(Unit)
                    try {
                        CountDownLatch(1).await(5, java.util.concurrent.TimeUnit.SECONDS)
                    } catch (_: InterruptedException) {
                        retry = source.readAt(0, ByteArray(1), 0, 1)
                    }
                }
            }
            withTimeout(3000) {
                started.await()
                job.cancelAndJoin()
            }
            assertEquals(-1, retry)
        } finally {
            file.delete()
        }
    }

    @Test
    fun adjacentChaptersStopAtFileBoundaries() {
        val markers = listOf(VideoChapter(0), VideoChapter(2000), VideoChapter(4000))
        assertEquals(null, markers.adjacentChapter(100, -1))
        assertEquals(markers.first(), markers.adjacentChapter(2000, -1))
        assertEquals(markers.last(), markers.adjacentChapter(3999, 1))
        assertEquals(null, markers.adjacentChapter(4000, 1))
    }

    @Test
    fun dvdClockResetsSplitTheDemuxerButPreserveTheTitleDuration() {
        val data = ByteBuffer.allocate(4096)
        data.put("DVDVIDEO-VTS".toByteArray()).putInt(204, 1)
        data.putShort(2048, 1).put(2056, 0x81.toByte()).putInt(2060, 16)
        data.put(2066, 2).putShort(2064 + 230, 310).put(2374, 1).put(2375, 3)
        data.put(2067, 3).putInt(2068, 0x013909c0).putShort(2064 + 232, 236)
        for (i in 0..2) {
            val pos = 2300 + 24 * i
            data.put(pos, if (i == 2) 0 else 2)
            data.putInt(pos + 4, if (i == 0) 0x000734c1 else 0x004547c0)
            data.putInt(pos + 8, i + 1).putInt(pos + 20, i + 1)
        }
        val title = dvdTitles("VTS_01", data.array()) { listOf(DiscPart(it, DiscExtent(0, 4096))) }.single()
        assertEquals(5949000L, title.durationMs)
        assertEquals(listOf(0L, 3201033L), title.chapters.map { it.startMs })
        assertEquals(listOf(VideoSpan(0, 2048, 454033), VideoSpan(2048, 4096, 5494967)), title.spans)
    }

    @Test
    fun orderedEditionResolvesSegmentUidAndPreservesRepeatedClips() {
        fun element(id: Int, bytes: ByteArray): ByteArray {
            val key = ByteBuffer.allocate(4).putInt(id).array().dropWhile { it == 0.toByte() }.toByteArray()
            return key + (128 + bytes.size).toByte() + bytes
        }
        fun number(value: Int) = ByteBuffer.allocate(4).putInt(value).array()
        fun seek(id: Int, offset: Int) = element(0x4dbb, element(0x53ab, number(id)) + element(0x53ac, number(offset)))
        val uid = ByteArray(16) { 1 }
        val atom = element(0xb6, element(0x91, number(200000000)) + element(0x92, number(900000000)) + element(0x6e67, uid))
        val edition = element(0x45b9, element(0x45dd, byteArrayOf(1)) + atom + atom)
        val display = element(0x80, element(0x85, "Opening".toByteArray()))
        val ordinary = element(0x45b9, element(0xb6, element(0x91, number(138000000)) + display))
        val head = element(0x114d9b74, seek(0x1549a966, 64) + seek(0x1043a770, 18000))
        val temp = File.createTempFile("ordered", ".mkv")
        try {
            val bytes = ByteBuffer.allocate(19000)
            bytes.put(element(0x1a45dfa3, byteArrayOf())).putInt(0x18538067).put(0xff.toByte())
            val base = bytes.position()
            bytes.put(head)
            bytes.position(base + 64)
            bytes.put(element(0x1549a966, element(0x73a4, uid)))
            bytes.position(base + 18000)
            bytes.put(element(0x1043a770, ordinary + edition))
            temp.writeBytes(bytes.array())
            val chapters = FileArchiveByteSource(temp).use {
                val index = ChapterIndex(it)
                val id = UUID(0x0101010101010101, 0x0101010101010101)
                assertEquals(id, index.uid())
                assertEquals(List(2) { Chapter(id, 200, 900) }, index.ordered())
                index.chapterData
            }
            assertEquals(listOf(VideoChapter(138, "Opening")), chapters.markers())
        } finally {
            temp.delete()
        }
    }
}
