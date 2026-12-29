package com.hippo.ehviewer.ui.music

import androidx.annotation.Keep
import com.hippo.ehviewer.library.ArchiveByteSource

/** Synchronous, read-only AVIO. The caller owns the source for the entire probe. */
@Keep
internal class AudioTagProbe(private val file: ArchiveByteSource) {
    private external fun probe(size: Long, demuxer: String, info: LongArray): Array<ByteArray?>?

    private fun readRaw(offset: Long, dst: ByteArray) = file.readAt(offset, dst, 0, dst.size)

    fun read(extension: String): Pair<MusicTags, ByteArray?>? {
        val demuxer = when (extension) {
            "mp1", "mp2", "mp3" -> "mp3"
            "m4a", "m4b" -> "mov"
            "ogg", "oga", "opus" -> "ogg"
            "wav", "rf64" -> "wav"
            "aif", "aiff", "aifc" -> "aiff"
            "au", "snd" -> "au"
            "wma" -> "asf"
            "mka", "weba" -> "matroska"
            "ec3", "eac3" -> "eac3"
            "aob" -> "mpeg"
            "mlp" -> "mlp"
            "dtshd", "dts" -> "dts"
            "wv", "ape", "tak", "w64", "ac3", "aac" -> extension
            else -> return null
        }
        val info = LongArray(2)
        val fields = probe(file.size, demuxer, info) ?: return null
        fun field(i: Int) = fields[i]?.decodeToString()?.trim()?.takeIf(String::isNotEmpty)
        return MusicTags(
            title = field(0),
            artist = field(1),
            album = field(2),
            albumArtist = field(3) ?: field(7) ?: field(11),
            number = (field(4) ?: field(9))?.substringBefore('/')?.toIntOrNull(),
            disc = (field(5) ?: field(10))?.substringBefore('/')?.toIntOrNull(),
            year = (field(6) ?: field(8))?.substringBefore('-'),
            rate = info[0].toInt().takeIf { it > 0 },
            durationMs = info[1].coerceAtLeast(0),
        ) to fields.last()
    }
}

// AMR has no duration field. Sample up to 2 seconds of 20 ms frames for a bitrate estimate.
internal fun ArchiveByteSource.amrTags(): MusicTags {
    val data = dsdBytes(0, minOf(6200L, size).toInt())
    val wide = data.size >= 9 && data.ascii(0, 9) == "#!AMR-WB\n"
    require(wide || data.ascii(0, 6) == "#!AMR\n")
    val sizes = if (wide) intArrayOf(18, 24, 33, 37, 41, 47, 51, 59, 61, 6) else intArrayOf(13, 14, 16, 18, 20, 21, 27, 32, 6)
    val start = if (wide) 9 else 6
    var offset = start
    var frames = 0
    while (offset < data.size && frames < 100) {
        val type = data.u8(offset) shr 3 and 15
        val length = sizes.getOrNull(type) ?: if (type >= 14) 1 else break
        if (offset + length > data.size) break
        offset += length
        frames++
    }
    require(frames > 0)
    return MusicTags(rate = if (wide) 16000 else 8000, durationMs = (size - start) * 20 * frames / (offset - start))
}
