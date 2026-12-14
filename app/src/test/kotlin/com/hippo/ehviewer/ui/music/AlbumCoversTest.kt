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
    @Test
    fun mixedFoldersPreferEmbeddedArtAndKeepFolderFallback() = runBlocking {
        val covers = AlbumCovers()
        val folder = BrowseCover.Smb(1, "mixed/cover.jpg")
        val tracks = (1..4).associateWith {
            val dir = if (it == 4) "single" else "mixed"
            MusicTrack("$it.flac", BrowseCover.Smb(1, "$dir/$it.flac"), 0, 0, BrowseCover.Smb(1, "$dir/cover.jpg"))
        }
        val resolved = tracks.withAlbumCovers(listOf(listOf(1, 2), listOf(3), listOf(4)))
        val tags = MusicTags(album = "First")
        val image = createTempFile().toFile()
        try {
            assertEquals(image.path, covers.resolve(resolved.getValue(1), tags, true) { image.path }.art)
            assertEquals(image.path, covers.resolve(resolved.getValue(2), tags, true) { error("Repeated read") }.art)
            assertNull(covers.resolve(resolved.getValue(3), MusicTags(album = "Other"), true) { null }.art)
            assertEquals(folder, resolved.getValue(3).cover)
            assertNull(covers.resolve(resolved.getValue(4), tags, true) { error("Single album") }.art)
        } finally {
            image.delete()
        }
    }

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
                raw.musicTagSource().use { file ->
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
        val (tags, picture) = requireNotNull(source.oggTags(true))
        assertEquals("Record", tags.album)
        assertEquals(1000L, tags.durationMs)
        assertFalse(source.readPicture)
        assertEquals(3072, picture()?.size)
        assertTrue(source.readPicture)
    }

    private fun apeTag(image: ByteArray, header: Boolean, id3: Boolean): ByteArray {
        fun item(key: String, data: ByteArray, flags: Int = 0) = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(data.size).putInt(flags).array() + key.encodeToByteArray() + 0.toByte() + data
        val fields = item("Title", "Track".encodeToByteArray()) +
            item("Cover Art (Front)", "front.jpg\u0000".encodeToByteArray() + image, 2) +
            item("Album", "Record".encodeToByteArray())
        fun block(flags: Int) = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
            .put("APETAGEX".encodeToByteArray()).putInt(2000).putInt(fields.size + 32).putInt(3).putInt(flags).array()
        val prefix = if (header) block(0xa0000000.toInt()) else byteArrayOf()
        val suffix = if (id3) "TAG".encodeToByteArray() + ByteArray(125) else byteArrayOf()
        return prefix + fields + block(if (header) Int.MIN_VALUE else 0) + suffix
    }

    @Test
    fun losslessProbesSkipBinaryFieldsAndKeepTextOnBothSides() {
        val audio = ByteArray(8192) { 7 }
        val image = ByteArray(1024 * 1024) { 42 }
        for (extension in listOf("wv", "tak", "ape")) {
            val bytes = audio + apeTag(image, extension != "tak", extension == "ape")
            val source = Source(bytes, 16384..1000000)
            source.musicTagSource().use { file ->
                val compact = requireNotNull(file.containerPicture(extension))
                val result = compact.dsdBytes(0, compact.size.toInt())
                assertTrue(result.decodeToString().contains("Track"))
                assertTrue(result.decodeToString().contains("Record"))
                assertEquals(2, ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN).getInt(result.size - 16))
                val playback = file.losslessAudio()
                assertEquals(audio.size.toLong(), playback.size)
                assertTrue(audio.contentEquals(playback.dsdBytes(0, audio.size)))
                assertFalse(source.readPicture)
                assertTrue(source.transferred < 32768)
                assertTrue(image.contentEquals(compact.picture()))
                assertTrue(source.readPicture)
            }
        }
        val malformed = audio + apeTag(image, false, false)
        ByteBuffer.wrap(malformed).order(ByteOrder.LITTLE_ENDIAN).putInt(audio.size, Int.MAX_VALUE)
        assertNull(Source(malformed, IntRange.EMPTY).containerPicture("ape"))
    }

    @Test
    fun wavPackCompactTagThroughFfmpeg() {
        val library = System.getenv("LV_TAG_LIBRARY")
        val path = "samples/usbdac/native/wavpack/corpus/i16-pure.wv"
        val file = listOf(java.io.File(path), java.io.File("../$path")).firstOrNull { it.isFile }
        org.junit.Assume.assumeTrue(library != null && file != null)
        System.load(requireNotNull(library))
        val audio = requireNotNull(file).readBytes()
        val data = audio + apeTag(ByteArray(1024 * 1024), true, false)
        val source = Source(data, audio.size + 8192 until data.size - 8192)
        source.musicTagSource().use { raw ->
            val compact = requireNotNull(raw.containerPicture("wv"))
            val (tags, picture) = requireNotNull(AudioTagProbe(compact).read("wv"))
            assertEquals("Track", tags.title)
            assertEquals("Record", tags.album)
            assertEquals(AudioTagProbe(raw.losslessAudio()).read("wv")?.first?.durationMs, tags.durationMs)
            assertNull(picture)
            assertFalse(source.readPicture)
        }
    }

    @Test
    fun mp4SkipsArtworkAndPreservesFollowingAtoms() {
        fun atom(type: String, body: ByteArray) = ByteBuffer.allocate(body.size + 8)
            .putInt(body.size + 8).put(type.encodeToByteArray()).put(body).array()
        val picture = ByteArray(100000) { 42 }
        val cover = atom("covr", atom("data", ByteArray(8) + picture))
        val list = atom("ilst", cover + atom("test", "album".encodeToByteArray()))
        val bytes = atom("moov", atom("udta", atom("meta", ByteArray(4) + list)))
        val raw = Source(bytes, 60 until 60 + picture.size)
        val view = requireNotNull(raw.containerPicture("m4a"))
        val result = view.dsdBytes(0, bytes.size)
        assertEquals("free", result.ascii(40, 4))
        assertEquals("album", result.ascii(result.size - 5, 5))
        assertFalse(raw.readPicture)
        assertTrue(picture.contentEquals(view.picture()))
        assertTrue(raw.readPicture)
    }

    @Test
    fun vorbisSkipsFinalImageAndReadsDurationAtNativeRate() {
        fun page(index: Int, bytes: ByteArray, flags: Int = 0): ByteArray {
            val lengths = ByteArray(bytes.size / 255) { -1 } + (bytes.size % 255).toByte()
            return ByteBuffer.allocate(27 + lengths.size + bytes.size).order(ByteOrder.LITTLE_ENDIAN)
                .put("OggS".encodeToByteArray()).put(0).put(flags.toByte()).putLong(44100L)
                .putInt(1).putInt(index).putInt(0).put(lengths.size.toByte()).put(lengths).put(bytes).array()
        }
        val head = page(0, ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN).put("\u0001vorbis".encodeToByteArray()).putInt(12, 44100).array())
        val art = ("COVERART=" + "AAAA".repeat(4096)).encodeToByteArray()
        val comments = ByteBuffer.allocate(36 + art.size).order(ByteOrder.LITTLE_ENDIAN)
            .put("\u0003vorbis".encodeToByteArray()).putInt(0).putInt(2)
            .putInt(12).put("ALBUM=Record".encodeToByteArray()).putInt(art.size).put(art).put(1).array()
        val start = head + page(1, comments)
        val source = Source(start + page(2, ByteArray(60000)) + page(3, ByteArray(6000), 4), 5000 until start.size)
        val (tags, picture) = requireNotNull(source.oggTags(true))
        assertEquals("Record", tags.album)
        assertEquals(44100, tags.rate)
        assertEquals(1000L, tags.durationMs)
        assertFalse(source.readPicture)
        assertEquals(12288, picture()?.size)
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
        val wave = ByteBuffer.allocate(20 + bytes.capacity()).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".encodeToByteArray()).putInt(12 + bytes.capacity()).put("WAVEid3 ".encodeToByteArray())
            .putInt(bytes.capacity()).put(bytes.array()).array()
        val raw = Source(wave, 40..119)
        val compact = requireNotNull(raw.containerPicture("wav"))
        assertEquals("ABC", compact.dsdBytes(20, bytes.capacity()).ascii(21, 3))
        assertFalse(raw.readPicture)
        assertEquals("audio", meta.audio().dsdBytes(24, 5).decodeToString())
        assertFalse(source.readPicture)
    }
}
