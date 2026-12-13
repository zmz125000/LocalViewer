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
            val album = requireNotNull(layout.album)
            assertEquals("Get Up & Dance", album.album)
            val tracks = requireNotNull(album.cue)
            assertEquals(8, tracks.size)
            assertEquals("Ji Shi Zai Jian [Airport Mix]", tracks[1].title)
            assertEquals("Priscilla Chan", tracks.last().artist)
            val pcm = DsfPcmSource(input, false, layout)
            for (entry in tracks.reversed()) {
                val start = 44 + entry.startUs * 88200 / 1000000 * 4
                assertTrue(pcm.dsdBytes(start + 352800, 4096).any { it != 0.toByte() })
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
