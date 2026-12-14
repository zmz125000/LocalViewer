package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.ArchiveByteSource
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class StereoDsdTest {
    private fun sample(name: String): ArchiveByteSource {
        val file = listOf(File("samples", name), File("../samples", name)).firstOrNull { it.isFile }
        assumeTrue("Local sample not installed", file != null)
        val input = RandomAccessFile(requireNotNull(file), "r")
        return object : ArchiveByteSource {
            override val size = input.length()
            override fun close() = input.close()
            override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
                input.seek(offset)
                return input.read(buf, off, len)
            }
        }
    }

    // FFmpeg FATE dst/dst-64fs44-2ch.dff and a host build of dst.cpp.
    @Test
    fun compressedDstFramesAndSeek() {
        val library = System.getenv("LV_DST_LIBRARY")
        assumeTrue(library != null)
        System.load(requireNotNull(library))
        sample("dst-64fs44-2ch.dff").use { input ->
            val layout = input.dffLayout()
            assertEquals(94080L, layout.length)
            val decoded = layout.read(input, 0, layout.length.toInt())
            val hash = java.security.MessageDigest.getInstance("SHA-256").digest(decoded)
            assertEquals("ee40773c17776868b67c4690e9d7a0ea8b253bd11c44f876eaed85db6d231f0c", hash.toHexString())
            assertArrayEquals(decoded.copyOfRange(9200, 12000), layout.read(input, 9200, 2800))

            // Repacketize the reference frames as DST sectors to exercise disc seeking.
            val sectors = java.io.ByteArrayOutputStream()
            var offset = 148L
            repeat(10) { frame ->
                val length = ByteBuffer.wrap(input.dsdBytes(offset + 4, 8)).long.toInt()
                val bytes = input.dsdBytes(offset + 12, length)
                offset += 12 + length + (length and 1)
                var pos = 0
                while (pos < bytes.size) {
                    val n = minOf(2000, bytes.size - pos)
                    val sector = ByteBuffer.allocate(2048)
                    sector.put(if (pos == 0) 0x25 else 0x21)
                    sector.putShort(((if (pos == 0) 0x9000 else 0x1000) or n).toShort())
                    if (pos == 0) sector.putInt(frame shl 8)
                    sector.put(bytes, pos, n)
                    sectors.write(sector.array())
                    pos += n
                }
            }
            val disc = object : ArchiveByteSource {
                val data = sectors.toByteArray()
                override val size = data.size.toLong()
                override fun close() = Unit
                override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
                    data.copyInto(buf, off, offset.toInt(), offset.toInt() + len)
                    return len
                }
            }
            val frames = disc.discFrames(0, disc.size, 2, true)
            assertArrayEquals(decoded, frames.read(0, decoded.size))
            assertArrayEquals(decoded.copyOfRange(9200, 12000), frames.read(9200, 2800))
        }
    }

    @Test
    fun indexedDstWithZeroExtendedFrames() {
        val library = System.getenv("LV_DST_LIBRARY")
        assumeTrue(library != null)
        System.load(requireNotNull(library))
        sample("1.dff").use { input ->
            val layout = input.dffLayout()
            assertEquals(25436L * 9408, layout.length)
            assertArrayEquals(ByteArray(9408) { 0x2d }, layout.read(input, 0, 9408))
            val music = layout.read(input, 245L * 9408, 9408)
            assertTrue(music.any { it != 0x2d.toByte() })
            checkOutputs(input, layout)
            val native = DsfPcmSource(input, layout = layout, nativeDsd = true)
            assertArrayEquals(music, layout.read(input, 245L * 9408, 9408))
            assertArrayEquals(ByteArray(32) { 0x2d }, native.dsdBytes(44, 32))
        }
    }

    @Test
    fun everyDsdByte() {
        for ((name, hash) in listOf(
            "02 - 跟我说爱我.dff" to "7dd835f5a55c7879db2af8bf981119277c75d4ccb00a2267c1d5b0c08da089a5",
            "陳慧嫻 - Get Up & Dance.iso" to "cee338546ae7de9ef9f6ea3e40bfc2146da1dfafd26c3d013882fe9ba8022c7c",
        )) {
            sample(name).use { input ->
                val layout = if (name.endsWith(".iso")) input.sacdLayout() else input.dffLayout()
                val file = DsfPcmSource(input, true, layout)
                val digest = java.security.MessageDigest.getInstance("SHA-256")
                var pos = 44L
                val block = ByteArray(8192)
                while (pos < file.size) {
                    val size = file.readAt(pos, block, 0, block.size)
                    for (i in 0 until size step 4) {
                        val a = block[i]
                        block[i] = block[i + 1]
                        block[i + 1] = block[i + 3]
                        block[i + 3] = block[i + 2]
                        block[i + 2] = a
                    }
                    digest.update(block, 0, size)
                    pos += size
                }
                assertEquals(hash, digest.digest().toHexString())
            }
        }
    }

    @Test
    fun uncompressedDff() {
        sample("02 - 跟我说爱我.dff").use { input ->
            val layout = input.dffLayout()
            assertEquals(2822400, layout.rate)
            assertEquals("ID3", String(input.dsdBytes(layout.id3, 3)))
            val dop = DsfPcmSource(input, true, layout)
            assertArrayEquals(byteArrayOf(0xcd.toByte(), 0xcc.toByte(), 0x6a, 0x9a.toByte()), dop.dsdBytes(44, 4))
            checkOutputs(input, layout)
        }
    }

    @Test
    fun sacdAlbumAndTrackSeeks() {
        sample("陳慧嫻 - Get Up & Dance.iso").use { input ->
            val layout = input.sacdLayout()
            val framed = input.discFrames(layout.start, layout.start + layout.length / 2016 * 2048, 2, false)
            for (offset in listOf(0L, 9390L, 847200L, 84600L, 432L)) {
                assertArrayEquals(layout.read(input, offset, 12000), framed.read(offset, 12000))
            }
            val album = requireNotNull(layout.album)
            assertEquals("Get Up & Dance", album.album)
            val tracks = requireNotNull(album.cue)
            assertEquals(8, tracks.size)
            assertEquals("Ji Shi Zai Jian [Airport Mix]", tracks[1].title)
            assertEquals("Priscilla Chan", tracks.last().artist)
            val pcm = DsfPcmSource(input, false, layout)
            for (entry in tracks.reversed()) {
                val start = 44 + entry.startUs * 88200 / 1000000 * 8
                assertTrue(pcm.dsdBytes(start + 705600, 4096).any { it != 0.toByte() })
            }
            checkOutputs(input, layout)
        }
    }

    private fun checkOutputs(input: ArchiveByteSource, layout: StereoDsd) {
        for (dop in listOf(false, true)) {
            val file = DsfPcmSource(input, dop, layout)
            val rate = ByteBuffer.wrap(file.dsdBytes(24, 4)).order(ByteOrder.LITTLE_ENDIAN).int
            assertEquals(if (dop) 176400 else 88200, rate)
            val sequential = file.dsdBytes(44, 32768)
            assertTrue(file.dsdBytes(file.size - 256, 256).any { it != 0.toByte() })
            assertArrayEquals(sequential.copyOfRange(8130, 8430), file.dsdBytes(44 + 8130, 300))
        }
    }
}
