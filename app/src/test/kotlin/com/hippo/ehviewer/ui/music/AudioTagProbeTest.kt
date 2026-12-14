package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.ArchiveByteSource
import com.hippo.ehviewer.library.ReadAheadArchiveByteSource
import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class AudioTagProbeTest {
    @Test
    fun selfExtractingWavPackOffsetsIncludeTrailingTags() {
        val data = ByteArray(33792 + 48)
        "MZwvpk".encodeToByteArray().copyInto(data)
        "wvpk".encodeToByteArray().copyInto(data, 33792)
        val header = java.nio.ByteBuffer.wrap(data).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        header.putInt(33792 + 4, 32)
        header.putShort(33792 + 8, 0x406)
        header.putInt(33792 + 20, 44100)
        "APETAGEX".encodeToByteArray().copyInto(data, data.size - 8)
        val source = object : ArchiveByteSource {
            override val size = data.size.toLong()
            override fun close() = Unit
            override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
                val n = minOf(len, 4096, data.size - offset.toInt())
                data.copyInto(buf, off, offset.toInt(), offset.toInt() + n)
                return n
            }
        }
        val audio = source.wavPackPayload()
        assertEquals(48L, audio.size)
        assertEquals("APETAGEX", audio.dsdBytes(40, 8).decodeToString())
        assertEquals("wvpk", audio.dsdBytes(0, 4).decodeToString())
        assertTrue(audio === audio.wavPackPayload())
        data[33792] = 0
        assertTrue(source === source.wavPackPayload())
    }

    @Test
    fun amrFrameSamplingIsBounded() {
        val source = object : ArchiveByteSource {
            override val size = 6L + 32 * 4000
            override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
                require(offset == 0L && len <= 6200)
                "#!AMR\n".toByteArray().copyInto(buf)
                for (i in 6 until len step 32) buf[i] = 0x3c
                return len
            }
            override fun close() = Unit
        }
        assertEquals(80000L, source.amrTags().durationMs)
    }

    @Test
    fun generatedAudioRanges() {
        val library = System.getenv("LV_TAG_LIBRARY")
        val directory = System.getenv("LV_TAG_SAMPLES")
        assumeTrue(library != null && directory != null)
        System.load(requireNotNull(library))
        val covers = setOf("mp3", "flac", "m4a", "mka")
        val untagged = setOf("ac3", "eac3", "dts", "aac", "mp2", "w64")
        for (ext in covers + untagged + listOf("opus", "ogg", "m4b", "aiff", "au", "wav", "wma", "weba", "wv")) {
            val file = File(directory, "sample.$ext")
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
            val (tags, art) = ReadAheadArchiveByteSource(source, pipeline = false).use {
                when (ext) {
                    "flac" -> it.flacMetadata().let { meta -> meta.tags() to meta.picture?.invoke() }
                    "opus" -> requireNotNull(it.opusMetadata())
                    else -> requireNotNull(AudioTagProbe(it).read(ext)) { ext }
                }
            }
            println("$ext: $bytes of ${file.length()}, $tags")
            assertEquals(ext, 48000, tags.rate)
            assertTrue(ext, requireNotNull(tags.durationMs) in 38000..42000)
            if (ext !in untagged) assertEquals(ext, "夜曲", tags.title)
            if (ext in covers) assertArrayEquals(ext, File(directory, "cover.jpg").readBytes(), art)
            assertTrue("$ext read $bytes", bytes <= 256 * 1024)
        }
    }
}
