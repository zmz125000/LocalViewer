package com.hippo.ehviewer.ui.player

import com.hippo.ehviewer.library.FileArchiveByteSource
import java.io.File
import java.nio.ByteBuffer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class DiscPlaylistTest {
    @Test
    fun folderScanKeepsSeparatePlaylistsAndIgnoresBrokenEntries() = runBlocking {
        val parent = kotlin.io.path.createTempDirectory().toFile()
        try {
            val root = parent.resolve("BDMV")
            val lists = root.resolve("PLAYLIST").apply { mkdirs() }
            root.resolve("STREAM").apply { mkdirs() }.resolve("00001.m2ts").writeBytes(ByteArray(192))
            lists.resolve("broken.mpls").writeText("bad")
            for ((number, times) in listOf(3, 1).withIndex()) {
                val data = ByteBuffer.allocate(200)
                data.put("MPLS0200".toByteArray()).putInt(40).putShort(46, times.toShort())
                repeat(times) {
                    val i = 50 + 34 * it
                    data.position(i)
                    data.putShort(32).put("00001M2TS".toByteArray()).putInt(i + 18, 45000 * (number + 1))
                }
                lists.resolve("0000$number.mpls").writeBytes(data.array())
            }
            val disc = requireNotNull(InternalVideoSource.Local(root.path).scanDisc {})
            assertEquals(listOf("00001.mpls · 0:00:02", "00000.mpls · 0:00:03"), disc.programs.map { it.label })
            assertEquals("00001.mpls", disc.source(disc.feature).displayName)
            assertEquals(3, disc.playlist(disc.programs.last()).titles.size)
        } finally {
            parent.deleteRecursively()
        }
    }

    @Test
    fun repeatedClipsKeepPlaylistOrderAndDuration() {
        val data = ByteBuffer.allocate(200)
        data.put("MPLS0200".toByteArray()).putInt(40)
        data.putShort(46, 3)
        for ((i, id) in listOf("00009", "00002", "00009").withIndex()) {
            data.position(50 + 34 * i)
            data.putShort(32).put("${id}M2TS".toByteArray())
            data.position(data.position() + 3)
            data.putInt(27000000).putInt(27000000 + 45000 * (i + 1))
        }
        val titles = bluRayTitles(data.array()) { listOf(DiscPart(it, DiscExtent(0, 400))) }
        assertEquals(listOf("00009.m2ts", "00002.m2ts", "00009.m2ts"), titles.map { it.name })
        assertEquals("00002.m2ts · 0:00:02", titles[1].label)
    }

    @Test
    fun dvdCellSpansTwoVobs() {
        val data = ByteBuffer.allocate(4096)
        data.put("DVDVIDEO-VTS".toByteArray()).putInt(204, 1)
        data.putShort(2048, 1).put(2056, 0x81.toByte()).putInt(2060, 16)
        data.put(2067, 1).put(2070, 0x16).putShort(2064 + 232, 236)
        data.putInt(2308, 1).putInt(2320, 2)
        val title = dvdTitles("VTS_02", data.array()) { listOf(DiscPart(it, DiscExtent(0, 4096))) }.single()
        assertEquals(16000L, title.durationMs)
        assertEquals(listOf(DiscPart("VTS_02_1.VOB", DiscExtent(2048, 2048)), DiscPart("VTS_02_2.VOB", DiscExtent(0, 2048))), title.parts)
    }

    @Test
    fun readsAcrossExtentsAndSeeksBack() {
        val temp = File.createTempFile("disc", ".iso")
        try {
            temp.writeText("123456789")
            val parts = listOf(DiscPart("a", DiscExtent(5, 2)), DiscPart("b", DiscExtent(1, 3)))
            DiscStream(parts) { FileArchiveByteSource(temp) }.use {
                assertEquals("67234", String(it.discBytes(0, 5)))
                assertEquals("34", String(it.discBytes(3, 2)))
                assertEquals("72", String(it.discBytes(1, 2)))
            }
        } finally {
            temp.delete()
        }
    }

    @Test
    fun videoOriginUsesFirstVideoPesTimestamp() {
        val packet = ByteBuffer.allocate(192)
        packet.putInt(4, 0x47401110)
        packet.putInt(8, 0x1e0)
        packet.put(15, 0x80.toByte())
        packet.put(17, 0x21)
        packet.putShort(18, 5)
        packet.putShort(20, 1)
        assertEquals(65536L, videoPts(packet.array()))
    }

    @Test
    fun iso9660ResolvesPlaylistAndStreamExtents() {
        val image = ByteBuffer.allocate(24 * 2048).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        image.position(16 * 2048)
        image.put(1).put("CD001".toByteArray())
        fun record(offset: Int, name: String, block: Int, directory: Boolean): Int {
            val length = (34 + name.length) and -2
            image.put(offset, length.toByte()).putInt(offset + 2, block).putInt(offset + 10, 2048)
            if (directory) image.put(offset + 25, 2)
            image.put(offset + 32, name.length.toByte()).position(offset + 33)
            image.put(name.toByteArray())
            return offset + length
        }
        record(16 * 2048 + 156, "R", 17, true)
        record(17 * 2048, "BDMV", 18, true)
        val next = record(18 * 2048, "PLAYLIST", 19, true)
        record(next, "STREAM", 20, true)
        record(19 * 2048, "00800.MPLS;1", 21, false)
        record(20 * 2048, "00800.M2TS;1", 22, false)
        image.position(21 * 2048)
        val playlist = image.slice()
        playlist.put("MPLS0200".toByteArray()).putInt(40).putShort(46, 1)
        playlist.position(50)
        playlist.putShort(32).put("00800M2TS".toByteArray()).putInt(64, 0).putInt(68, 90000)
        val temp = File.createTempFile("feature", ".iso")
        try {
            temp.writeBytes(image.array())
            val program = FileArchiveByteSource(temp).use { imagePrograms(it) }.single()
            assertEquals("00800.MPLS · 0:00:02", program.label)
            val title = FileArchiveByteSource(temp).use { readDiscImage(it) }.single()
            assertEquals("00800.m2ts", title.name)
            assertEquals(2000L, title.durationMs)
            assertEquals(DiscExtent(22L * 2048, 2048), title.parts.single().range)
        } finally {
            temp.delete()
        }
    }
}
