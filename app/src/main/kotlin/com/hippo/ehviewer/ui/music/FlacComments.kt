package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.ArchiveByteSource
import java.nio.ByteBuffer
import java.nio.ByteOrder

// Vorbis comments are UTF-8. Android's retriever can apply legacy charset detection to them.
internal fun ArchiveByteSource.flacComments(): Map<String, String> {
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
    if (read(0, 4).decodeToString() != "fLaC") return emptyMap()
    var offset = 4L
    repeat(128) {
        val header = ByteBuffer.wrap(read(offset, 4)).int
        val length = header and 0xffffff
        offset += 4
        if (offset + length > size) return emptyMap()
        if ((header ushr 24) and 127 == 4) {
            if (length > 2 * 1024 * 1024) return emptyMap()
            val data = ByteBuffer.wrap(read(offset, length)).order(ByteOrder.LITTLE_ENDIAN)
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
        if (header < 0) return emptyMap()
        offset += length
    }
    return emptyMap()
}
