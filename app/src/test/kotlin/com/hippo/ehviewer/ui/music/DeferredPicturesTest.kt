package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.ArchiveByteSource
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class DeferredPicturesTest {
    private class Source(val bytes: ByteArray) : ArchiveByteSource {
        var transferred = 0
        override val size = bytes.size.toLong()
        override fun close() = Unit
        override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
            val n = minOf(len, bytes.size - offset.toInt())
            bytes.copyInto(buf, off, offset.toInt(), offset.toInt() + n)
            transferred += n
            return n
        }
    }

    private fun little(n: Int) = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)

    @Test
    fun dsdTagsUseSmallRangesAroundEmbeddedId3Art() {
        val length = 256 * 1024
        val tag = ByteBuffer.allocate(length + 34)
            .put("ID3".encodeToByteArray()).put(3).put(0).put(0).put(byteArrayOf(0, 16, 0, 24))
            .put("APIC".encodeToByteArray()).putInt(length).putShort(0)
        tag.position(length + 20)
        tag.put("TALB".encodeToByteArray()).putInt(4).putShort(0).put(0).put("ABC".encodeToByteArray())
        val audioSize = 65536
        val dsf = little(92).put("DSD ".encodeToByteArray()).putLong(20, 92L + audioSize)
            .putInt(52, 2).putInt(56, 2822400).putInt(60, 1).putLong(64, audioSize * 4L).putInt(72, 4096)
        dsf.position(80)
        dsf.put("data".encodeToByteArray())
        fun chunk(name: String, data: ByteArray) = ByteBuffer.allocate(12).put(name.encodeToByteArray()).putLong(data.size.toLong()).array() + data
        val props = "SND ".encodeToByteArray() + chunk("FS  ", ByteBuffer.allocate(4).putInt(2822400).array()) +
            chunk("CHNL", byteArrayOf(0, 2)) + chunk("CMPR", "DSD ".encodeToByteArray())
        val dff = chunk(
            "FRM8",
            "DSD ".encodeToByteArray() + chunk("PROP", props) +
                chunk("DSD ", ByteArray(audioSize)) + chunk("ID3 ", tag.array()),
        )
        for (data in listOf(dff, dsf.array() + ByteArray(audioSize) + tag.array())) {
            val source = Source(data)
            source.musicTagSource().use { file ->
                val layout = if (data === dff) file.dffLayout() else null
                val id3 = requireNotNull(DsfPcmSource(file, layout = layout).deferredId3())
                assertEquals("ABC", id3.text.takeLast(3).toByteArray().decodeToString())
                assertTrue(source.transferred < 12288)
            }
        }
    }

    @Test
    fun commentsAfterMultiPageCover() {
        fun page(seq: Int, payload: ByteArray, continued: Boolean = false): ByteArray {
            val sizes = ByteArray(payload.size / 255) { -1 } + if (continued) byteArrayOf() else byteArrayOf((payload.size % 255).toByte())
            return little(27).put("OggS".encodeToByteArray()).put(0).put(if (seq == 4) 4 else 0)
                .putLong(48000).putInt(42).putInt(seq).putInt(0).put(sizes.size.toByte()).array() + sizes + payload
        }
        val head = page(0, "OpusHead".encodeToByteArray() + ByteArray(11))
        fun field(value: String) = little(4).putInt(value.length).array() + value.encodeToByteArray()
        val packet = "OpusTags".encodeToByteArray() + little(8).putInt(0).putInt(2).array() +
            field("COVERART=" + "AAAA".repeat(33000)) + field("ALBUM=After picture")
        val source = Source(
            head + page(1, packet.copyOf(65025), true) +
                page(2, packet.copyOfRange(65025, 130050), true) + page(3, packet.copyOfRange(130050, packet.size)) +
                page(4, ByteArray(60000)),
        )
        source.musicTagSource().use { file ->
            val (tags, picture) = requireNotNull(file.oggTags(true))
            assertEquals("After picture", tags.album)
            assertEquals(1000L, tags.durationMs)
            assertTrue(source.transferred < 80000)
            assertEquals(99000, picture()?.size)
        }
    }

    @Test
    fun asfMetadataLibraryInsideExtension() {
        fun obj(guid: String, bytes: ByteArray) = guid.hexToByteArray() + little(8).putLong(bytes.size + 24L).array() + bytes
        fun field(key: String, type: Short, data: ByteArray): ByteArray {
            val name = (key + "\u0000").toByteArray(Charsets.UTF_16LE)
            return little(12).putInt(0).putShort(name.size.toShort()).putShort(type).putInt(data.size).array() + name + data
        }
        val image = ByteArray(300000) { 42 }
        val pic = little(9).put(3).putInt(image.size).array() + image
        val title = field("Title", 0, "Song".toByteArray(Charsets.UTF_16LE))
        val lib = obj("941c23449894d149a1411d134e457054", byteArrayOf(2, 0) + field("WM/Picture", 1, pic) + title)
        val ext = obj("b503bf5f2ea9cf118ee300c00c205365", ByteArray(22) + lib)
        val source = Source(obj("3026b2758e66cf11a6d900aa0062ce6c", ByteArray(6) + ext))
        source.musicTagSource().use { file ->
            val view = requireNotNull(file.containerPicture("wma"))
            assertArrayEquals(byteArrayOf(1, 0) + title, view.dsdBytes(100, 2 + title.size))
            assertTrue(source.transferred < 10000)
            assertArrayEquals(image, view.picture())
        }
    }

    @Test
    fun matroskaSkipsFontsAndFindsCoverAfterCluster() {
        fun element(id: String, data: ByteArray) = id.hexToByteArray() + ByteBuffer.allocate(4).putInt(0x10000000 or data.size).array() + data
        fun attachment(type: String, bytes: ByteArray) = element("61a7", element("4660", type.encodeToByteArray()) + element("465c", bytes))
        val cover = ByteArray(150000) { 42 }
        val attachments = element("1941a469", attachment("font/ttf", ByteArray(500000)) + attachment("image/jpeg", cover))
        val cluster = element("1f43b675", ByteArray(100000))
        fun seek(pos: Int) = element("114d9b74", element("4dbb", element("53ab", "1941a469".hexToByteArray()) + element("53ac", ByteBuffer.allocate(4).putInt(pos).array())))
        val head = seek(seek(0).size + cluster.size)
        val source = Source(element("1a45dfa3", byteArrayOf()) + element("18538067", head + cluster + attachments))
        source.musicTagSource().use { file ->
            val view = requireNotNull(file.containerPicture("weba"))
            assertEquals(0xec, view.dsdBytes(file.size - attachments.size + 8, 1).u8(0))
            assertTrue(source.transferred < 10000)
            assertArrayEquals(cover, view.picture())
            assertTrue(source.transferred < 180000)
        }
    }

    @Test
    fun ffmpegReadsThroughFilteredMetadata() {
        val path = System.getenv("LV_PICTURE_FIXTURES")
        assumeTrue(path != null)
        System.load(File(path, "pictures.so").absolutePath)
        for (name in listOf("tagged.wma", "sample.mka")) {
            val source = Source(File(path, name).readBytes())
            source.musicTagSource().use { file ->
                val ext = name.substringAfterLast('.')
                val view = requireNotNull(file.containerPicture(ext))
                val (tags, picture) = requireNotNull(AudioTagProbe(view).read(ext))
                assertEquals(name, "Hello", tags.title)
                assertEquals(name, "Album", tags.album)
                assertTrue(name, requireNotNull(tags.durationMs) in 4800..5200)
                assertNull(picture)
                assertTrue("$name: ${source.transferred}", source.transferred < 180000)
                assertArrayEquals(File(path, "cover.jpg").readBytes(), view.picture())
            }
        }
    }
}
