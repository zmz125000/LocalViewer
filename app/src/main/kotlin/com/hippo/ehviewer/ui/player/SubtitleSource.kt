package com.hippo.ehviewer.ui.player

import com.hippo.ehviewer.library.ArchiveByteSource
import java.io.IOException

// SubtitleExtractor reopens and skips the input on seek even after parsing the cues.
// Keep one complete copy per track for this player, independent of the video window.
internal fun cachedSubtitleSource(open: () -> ArchiveByteSource): () -> ArchiveByteSource {
    val snapshot by lazy {
        open().use { source ->
            val size = source.size
            if (size <= 0) throw IOException("Empty subtitle")
            if (size > 4L * 1024 * 1024) return@lazy null
            val bytes = ByteArray(size.toInt())
            var offset = 0
            while (offset < bytes.size) {
                val count = source.readAt(offset.toLong(), bytes, offset, bytes.size - offset)
                if (count <= 0) throw IOException("Incomplete subtitle at $offset")
                offset += count
            }
            object : ArchiveByteSource {
                override val size = bytes.size.toLong()

                override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
                    if (offset >= size) return 0
                    val count = minOf(len, bytes.size - offset.toInt())
                    bytes.copyInto(buf, off, offset.toInt(), offset.toInt() + count)
                    return count
                }

                override fun close() = Unit
            }
        }
    }
    return { snapshot ?: open() }
}
