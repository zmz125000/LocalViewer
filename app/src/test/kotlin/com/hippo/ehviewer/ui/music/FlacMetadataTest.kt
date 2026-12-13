package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.ArchiveByteSource
import com.hippo.ehviewer.ui.main.BrowseCover
import java.nio.ByteBuffer
import java.nio.ByteOrder
import okio.Path.Companion.toPath
import org.junit.Assert.assertEquals
import org.junit.Test

class FlacMetadataTest {
    private fun metadata(type: Int, block: ByteArray): FlacMetadata {
        val bytes = ByteBuffer.allocate(46 + block.size).apply {
            put("fLaC".toByteArray())
            putInt(34)
            position(18)
            putInt(44100 shl 12)
            position(42)
            putInt(((128 or type) shl 24) or block.size)
            put(block)
        }.array()
        return object : ArchiveByteSource {
            override val size = bytes.size.toLong()
            override fun close() = Unit
            override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
                bytes.copyInto(buf, off, offset.toInt(), offset.toInt() + len)
                return len
            }
        }.flacMetadata()
    }

    @Test
    fun embeddedCueUsesContainingFileAndIndexOne() {
        val field = """
            cuesheet=TITLE "Album"
            FILE "original.wav" WAVE
            TRACK 01 AUDIO
              TITLE "First"
              INDEX 01 00:00:00
            TRACK 02 AUDIO
              INDEX 00 02:46:63
              INDEX 01 02:49:25
        """.trimIndent().toByteArray()
        val block = ByteBuffer.allocate(12 + field.size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0).putInt(1).putInt(field.size).put(field)
        val tags = MusicTags(cue = metadata(4, block.array()).cue)
        val track = MusicTrack("renamed.flac", BrowseCover.Local("/renamed.flac".toPath()), 0, 0)
        val album = requireNotNull(track.embeddedAlbum(tags))
        assertEquals("Album", album.title)
        assertEquals("First", album.tracks.first().entry?.title)
        assertEquals(169333333L, album.tracks.first().entry?.endUs)
        assertEquals(169333333L, album.tracks.last().entry?.startUs)
        assertEquals("renamed.flac", album.tracks.last().entry?.path)
        assertEquals("index:1", album.tracks.last().progressKey)
    }

    @Test
    fun nativeBlockUsesSampleOffsetsAndExcludesLeadOut() {
        val block = ByteBuffer.allocate(396 + 36 * 3 + 24)
        block.position(395)
        block.put(3)
        repeat(3) { i ->
            block.putLong(i * 441000L).put((i + 1).toByte())
            block.position(block.position() + 26)
            if (i == 2) {
                block.put(0)
            } else {
                block.put(1).putLong(i * 44100L).put(1)
                block.position(block.position() + 3)
            }
        }
        val cue = metadata(5, block.array()).cue
        assertEquals(listOf(0L, 11000000L), cue.map { it.startUs })
        assertEquals(listOf(11000000L, 20000000L), cue.map { it.endUs })
    }
}
