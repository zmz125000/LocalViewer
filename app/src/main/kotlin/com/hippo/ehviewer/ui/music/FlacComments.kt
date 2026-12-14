package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.ArchiveByteSource
import com.hippo.ehviewer.library.ReadAheadArchiveByteSource
import java.nio.ByteBuffer
import java.nio.ByteOrder

// Vorbis comments are UTF-8. Android's retriever can apply legacy charset detection to them.
internal data class FlacMetadata(val comments: Map<String, String> = emptyMap(), val cue: List<PlaylistEntry> = emptyList(), val rate: Int = 0, val duration: Long = 0, val picture: (() -> ByteArray?)? = null) {
    fun tags() = comments.commentTags().copy(rate = rate.takeIf { it > 0 }, durationMs = duration, cue = cue)
}

// Coalesce nearby headers without pulling the default 64 KiB of embedded art
// per track. Larger requests (comments or the selected picture) stay exact.
internal fun ArchiveByteSource.flacTagSource() = ReadAheadArchiveByteSource(this, randomWindow = 4096, pipeline = false)

internal fun ArchiveByteSource.flacMetadata(): FlacMetadata {
    fun read(position: Long, length: Int): ByteArray {
        val bytes = ByteArray(length)
        var done = 0
        while (done < length) {
            val count = readAt(position + done, bytes, done, length - done)
            require(count > 0)
            done += count
        }
        return bytes
    }
    if (read(0, 4).decodeToString() != "fLaC") return FlacMetadata()
    var comments = emptyMap<String, String>()
    var cue = emptyList<PlaylistEntry>()
    var rate = 0
    var duration = 0L
    var picture: (() -> ByteArray?)? = null
    var budget = 16 * 1024 * 1024
    var offset = 4L
    repeat(128) {
        val header = ByteBuffer.wrap(read(offset, 4)).int
        val length = header and 0xffffff
        offset += 4
        if (offset + length > size) return FlacMetadata()
        val type = (header ushr 24) and 127
        if (type == 0 && length == 34) {
            val stream = ByteBuffer.wrap(read(offset + 10, 8)).long
            rate = (stream ushr 44).toInt()
            if (rate > 0) duration = (stream and 0xfffffffffL) * 1000 / rate
        }
        if (type == 6 && length in 32..budget && picture == null) {
            // The picture can precede the album comments. Keep the offset until we know the album.
            val start = offset
            picture = { runCatching { flacPicture(read(start, length)) }.getOrNull() }
        }
        if (type == 5 && rate > 0 && length in 396..minOf(budget, 1_048_576) && cue.isEmpty()) {
            budget -= length
            cue = runCatching { nativeCue(read(offset, length), rate) }.getOrDefault(emptyList())
        }
        if (type == 4 && length in 8..minOf(budget, 2 * 1024 * 1024)) {
            budget -= length
            val data = ByteBuffer.wrap(read(offset, length)).order(ByteOrder.LITTLE_ENDIAN)
            comments = vorbisComments(data)
            comments["CUESHEET"]?.let { text ->
                val entries = runCatching { cueTracks(text, embedded = true) }.getOrNull()
                if (!entries.isNullOrEmpty()) cue = entries
            }
        }
        if (header < 0) return FlacMetadata(comments, cue, rate, duration, picture)
        offset += length
    }
    return FlacMetadata(comments, cue, rate, duration, picture)
}

// FLAC block 5 stores sample offsets relative to the track, including the pregap.
private fun nativeCue(bytes: ByteArray, rate: Int): List<PlaylistEntry> = buildList {
    val data = ByteBuffer.wrap(bytes)
    data.position(395)
    val count = data.get().toInt() and 255
    repeat(count) { index ->
        val offset = data.long
        val number = data.get().toInt() and 255
        data.position(data.position() + 12)
        val audio = data.get() >= 0
        data.position(data.position() + 13)
        var start = offset
        repeat(data.get().toInt() and 255) {
            val relative = data.long
            if (data.get().toInt() == 1) start += relative
            data.position(data.position() + 3)
        }
        require(start in 0 until (1L shl 36))
        val time = start * 1_000_000 / rate
        if (isNotEmpty()) {
            require(time > last().startUs)
            if (last().endUs == null) this[lastIndex] = last().copy(endUs = time)
        }
        if (audio && index < count - 1) add(PlaylistEntry("embedded", startUs = time, trackNumber = number))
    }
}

internal fun vorbisComments(data: ByteBuffer): Map<String, String> {
    fun string(): String {
        val n = data.int
        require(n in 0..data.remaining())
        return ByteArray(n).also { data.get(it) }.decodeToString()
    }
    string()
    return buildMap {
        repeat(data.int.coerceIn(0, 4096)) {
            val entry = string()
            val value = entry.substringAfter('=', "").trim()
            if (value.isNotEmpty()) putIfAbsent(entry.substringBefore('=').uppercase(), value)
        }
    }
}

internal fun Map<String, String>.commentTags() = MusicTags(
    title = this["TITLE"],
    artist = this["ARTIST"] ?: this["PERFORMER"],
    album = this["ALBUM"],
    albumArtist = this["ALBUMARTIST"] ?: this["ALBUM ARTIST"],
    number = this["TRACKNUMBER"]?.substringBefore('/')?.toIntOrNull(),
    disc = this["DISCNUMBER"]?.substringBefore('/')?.toIntOrNull(),
    year = this["DATE"]?.substringBefore('-') ?: this["YEAR"],
)

internal fun flacPicture(bytes: ByteArray): ByteArray {
    val block = ByteBuffer.wrap(bytes)
    block.position(4) // Skip picture type
    repeat(2) {
        val n = block.int
        require(n in 0..block.remaining())
        block.position(block.position() + n)
    }
    block.position(block.position() + 16)
    val length = block.int
    require(length in 1..block.remaining())
    return ByteArray(length).also { block.get(it) }
}
