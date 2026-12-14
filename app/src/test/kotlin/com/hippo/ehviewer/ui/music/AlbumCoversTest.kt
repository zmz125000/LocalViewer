package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.ArchiveByteSource
import com.hippo.ehviewer.ui.main.BrowseCover
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.io.path.createTempFile
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumCoversTest {
    private class Source(private val bytes: ByteArray, private val picture: IntRange) : ArchiveByteSource {
        var transferred = 0
        var readPicture = false
        override val size = bytes.size.toLong()
        override fun close() = Unit
        override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
            val n = minOf(len, bytes.size - offset.toInt())
            transferred += n
            if (offset <= picture.last && offset + n > picture.first) readPicture = true
            bytes.copyInto(buf, off, offset.toInt(), offset.toInt() + n)
            return n
        }
    }

    @Test
    fun concurrentTracksShareOnlyMatchingAlbumsInTheSameFolder() = runBlocking {
        val covers = AlbumCovers()
        val image = createTempFile().toFile()
        try {
            val track = MusicTrack("a.flac", BrowseCover.Smb(1, "first/a.flac"), 0, 0)
            val tags = MusicTags(album = "Record", albumArtist = "Band")
            var reads = 0
            suspend fun read(file: MusicTrack, metadata: MusicTags, reuse: Boolean = true) = covers.resolve(file, metadata, reuse) {
                reads++
                yield()
                image.path
            }
            val rows = (1..4).map { async { read(track.copy(source = BrowseCover.Smb(1, "first/$it.flac")), tags) } }.awaitAll()
            assertEquals(1, reads)
            assertEquals(3, rows.count { it.reusedArt })
            assertTrue(rows.all { it.art == image.path })
            assertNull(read(track.copy(cover = BrowseCover.Smb(1, "first/cover.jpg")), tags).art)
            assertEquals(1, reads)
            val original = read(track.copy(cover = BrowseCover.Smb(1, "first/cover.jpg")), tags, false)
            assertFalse(original.reusedArt)
            assertEquals(image.path, original.art)
            read(track, tags.copy(album = "Other"))
            read(track, tags.copy(albumArtist = "Other"))
            read(track.copy(source = BrowseCover.Smb(1, "other/a.flac")), tags)
            read(track.copy(source = BrowseCover.Smb(2, "first/a.flac")), tags)
            assertEquals(6, reads)
        } finally {
            image.delete()
        }
    }

    @Test
    fun flacReadsCommentsAfterPictureWithoutReadingThePicture() {
        val field = "ALBUM=Record".encodeToByteArray()
        val length = 300000
        val bytes = ByteBuffer.allocate(8 + length + 16 + field.size)
            .put("fLaC".encodeToByteArray()).putInt((6 shl 24) or length)
        bytes.position(8 + length)
        bytes.putInt((132 shl 24) or (12 + field.size)).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0).putInt(1).putInt(field.size).put(field)
        val source = Source(bytes.array(), 8 until 8 + length)
        val meta = source.flacMetadata()
        assertEquals("Record", meta.tags().album)
        assertFalse(source.readPicture)
        meta.picture?.invoke()
        assertTrue(source.readPicture)
    }

    @Test
    fun sixteenFlacsReadOnePictureWithEitherBlockOrder() = runBlocking {
        val field = "ALBUM=Record".encodeToByteArray()
        val comments = ByteBuffer.allocate(12 + field.size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0).putInt(1).putInt(field.size).put(field).array()
        val length = 1024 * 1024
        val picture = ByteArray(length)
        ByteBuffer.wrap(picture).putInt(28, length - 32)
        val image = createTempFile().toFile()
        val covers = AlbumCovers()
        var transferred = 0
        var extractions = 0
        try {
            repeat(16) { index ->
                val data = ByteBuffer.allocate(length + comments.size + 12).put("fLaC".encodeToByteArray())
                val first = index % 2 == 0
                if (!first) data.putInt((4 shl 24) or comments.size).put(comments)
                data.putInt(((if (first) 6 else 134) shl 24) or length).put(picture)
                if (first) data.putInt((132 shl 24) or comments.size).put(comments)
                val raw = Source(data.array(), IntRange.EMPTY)
                val track = MusicTrack("$index.flac", BrowseCover.Smb(1, "album/$index.flac"), raw.size, 0)
                raw.flacTagSource().use { file ->
                    val metadata = file.flacMetadata()
                    assertEquals("Record", metadata.tags().album)
                    assertTrue(raw.transferred <= 8192)
                    val tags = covers.resolve(track, metadata.tags(), true) {
                        assertEquals(length - 32, metadata.picture?.invoke()?.size)
                        extractions++
                        image.path
                    }
                    assertEquals(image.path, tags.art)
                }
                transferred += raw.transferred
            }
            assertEquals(1, extractions)
            assertTrue(transferred <= length + 16 * 8192)
        } finally {
            image.delete()
        }
    }

    @Test
    fun opusSkipsPictureContinuationPagesUntilArtworkIsNeeded() {
        fun page(index: Int, payload: ByteArray, flags: Int = 0): ByteArray {
            val lengths = ByteArray(payload.size / 255) { -1 } + if (payload.size == 255) byteArrayOf() else byteArrayOf((payload.size % 255).toByte())
            return ByteBuffer.allocate(27 + lengths.size + payload.size).order(ByteOrder.LITTLE_ENDIAN)
                .put("OggS".encodeToByteArray()).put(0).put(flags.toByte()).putLong(48000L)
                .putInt(42).putInt(index).putInt(0).put(lengths.size.toByte()).put(lengths).put(payload).array()
        }
        val head = page(0, "OpusHead".encodeToByteArray() + ByteArray(11))
        val art = ("COVERART=" + "AAAA".repeat(1024)).encodeToByteArray()
        val comments = ByteBuffer.allocate(36 + art.size).order(ByteOrder.LITTLE_ENDIAN)
            .put("OpusTags".encodeToByteArray()).putInt(0).putInt(2)
            .putInt(12).put("ALBUM=Record".encodeToByteArray()).putInt(art.size).put(art).array()
        val start = head + page(1, comments.copyOf(255))
        val end = page(2, comments.copyOfRange(255, comments.size), 1)
        val source = Source(start + end + page(3, ByteArray(60000)) + page(4, ByteArray(6000), 4), start.size until start.size + end.size)
        val (tags, picture) = requireNotNull(source.opusTags(true))
        assertEquals("Record", tags.album)
        assertEquals(1000L, tags.durationMs)
        assertFalse(source.readPicture)
        assertEquals(3072, picture()?.size)
        assertTrue(source.readPicture)
    }

    @Test
    fun id3PreservesTextAndAudioAfterSkippingApic() {
        val bytes = ByteBuffer.allocate(10 + 10 + 80 + 10 + 4 + 5)
            .put("ID3".encodeToByteArray()).put(3).put(0).put(0).putInt(104)
            .put("APIC".encodeToByteArray()).putInt(80).putShort(0)
        bytes.position(100)
        bytes.put("TALB".encodeToByteArray()).putInt(4).putShort(0).put(0).put("ABCaudio".encodeToByteArray())
        val source = Source(bytes.array(), 20..99)
        val meta = requireNotNull(source.deferredId3())
        assertEquals("ABC", meta.text.takeLast(3).toByteArray().decodeToString())
        assertEquals("audio", meta.audio().dsdBytes(24, 5).decodeToString())
        assertFalse(source.readPicture)
    }
}
