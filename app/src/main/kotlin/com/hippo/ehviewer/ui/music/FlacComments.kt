package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.ArchiveByteSource
import java.nio.ByteBuffer
import java.nio.ByteOrder

// Vorbis comments are UTF-8. Android's retriever can apply legacy charset detection to them.
internal data class FlacMetadata(val comments: Map<String, String> = emptyMap(), val cue: List<PlaylistEntry> = emptyList())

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
    var offset = 4L
    repeat(128) {
        val header = ByteBuffer.wrap(read(offset, 4)).int
        val length = header and 0xffffff
        offset += 4
        if (offset + length > size) return FlacMetadata()
        val type = (header ushr 24) and 127
        if (type == 0 && length == 34) rate = ByteBuffer.wrap(read(offset + 10, 4)).int ushr 12
        if (type == 5 && rate > 0 && length in 396..1_048_576 && cue.isEmpty()) {
            cue = runCatching { nativeCue(read(offset, length), rate) }.getOrDefault(emptyList())
        }
        if (type == 4) {
            if (length > 2 * 1024 * 1024) return FlacMetadata()
            val data = ByteBuffer.wrap(read(offset, length)).order(ByteOrder.LITTLE_ENDIAN)
            fun string(): String {
                val n = data.int
                require(n in 0..data.remaining())
                return ByteArray(n).also { data.get(it) }.decodeToString()
            }
            string()
            comments = buildMap {
                repeat(data.int.coerceIn(0, 4096)) {
                    val entry = string()
                    val value = entry.substringAfter('=', "").trim()
                    if (value.isNotEmpty()) putIfAbsent(entry.substringBefore('=').uppercase(), value)
                }
            }
            comments["CUESHEET"]?.let { text ->
                val entries = runCatching { cueTracks(text, embedded = true) }.getOrNull()
                if (!entries.isNullOrEmpty()) return FlacMetadata(comments, entries)
            }
        }
        if (header < 0) return FlacMetadata(comments, cue)
        offset += length
    }
    return FlacMetadata(comments, cue)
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
        if (audio && index < count - 1) add(PlaylistEntry("embedded", "Track $number", startUs = time, trackNumber = number))
    }
}
