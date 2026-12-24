package com.hippo.ehviewer.ui.player

import com.hippo.ehviewer.library.ArchiveByteSource
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

private const val SNAPSHOT_LIMIT = 4 * 1024 * 1024

// A Plex stream's HEAD or range length can differ from the decoded GET body.
// Read through EOF before publishing anything to Media3.
internal fun readSubtitleBody(input: InputStream): ByteArray? {
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(16384)
    while (true) {
        val count = input.read(buffer)
        if (count == -1) break
        if (count == 0) throw IOException("Stalled subtitle read")
        if (bytes.size() + count > SNAPSHOT_LIMIT) return null
        bytes.write(buffer, 0, count)
    }
    if (bytes.size() == 0) throw IOException("Empty subtitle")
    return bytes.toByteArray()
}

internal class ServerSubtitleSource(
    load: () -> ByteArray?,
    private val fallback: () -> ArchiveByteSource,
) : () -> ArchiveByteSource {
    private val snapshot by lazy { load()?.let(::SubtitleSnapshot) }

    override fun invoke(): ArchiveByteSource = snapshot ?: fallback()
}

private class SubtitleSnapshot(private val bytes: ByteArray) : ArchiveByteSource {
    override val size = bytes.size.toLong()

    override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
        if (offset >= size) return 0
        val count = minOf(len, bytes.size - offset.toInt())
        bytes.copyInto(buf, off, offset.toInt(), offset.toInt() + count)
        return count
    }

    override fun close() = Unit
}

// SubtitleExtractor reopens and skips the input on seek even after parsing the cues.
// Keep one complete copy per track for this player, independent of the video window.
internal fun cachedSubtitleSource(open: () -> ArchiveByteSource): () -> ArchiveByteSource {
    val snapshot by lazy {
        open().use { source ->
            val size = source.size
            if (size <= 0) throw IOException("Empty subtitle")
            if (size > SNAPSHOT_LIMIT) return@lazy null
            val bytes = ByteArray(size.toInt())
            var offset = 0
            while (offset < bytes.size) {
                val count = source.readAt(offset.toLong(), bytes, offset, bytes.size - offset)
                if (count <= 0) throw IOException("Incomplete subtitle at $offset")
                offset += count
            }
            SubtitleSnapshot(bytes)
        }
    }
    return { snapshot ?: open() }
}
