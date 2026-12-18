package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.ArchiveByteSource
import com.hippo.ehviewer.library.RemoteRangeNotSupportedException
import com.hippo.ehviewer.library.VideoBackendHolder
import com.hippo.ehviewer.smb.SmbReadCancelledException
import java.io.FileNotFoundException
import java.io.IOException

/** One remote handle across binary seek probes. A paused loader may retain
 * its DataSource beyond the idle timeout, so resolve the handle on each read.
 */
internal class MusicPlaybackSource(
    internal val holder: VideoBackendHolder = VideoBackendHolder(),
    private val open: () -> ArchiveByteSource,
) : AutoCloseable {
    @Volatile private var released = false

    private fun file(): ArchiveByteSource {
        if (released) throw IOException("Track released")
        holder.touch()
        val file = holder.currentSource() ?: holder.acquire("music", "music", open)
        if (released) {
            holder.evict()
            throw IOException("Track released")
        }
        return file
    }

    // Reopen once at the same logical offset, including for converted DSD/PCM streams.
    private inline fun <T> checked(block: (ArchiveByteSource) -> T): T {
        var retried = false
        while (true) {
            try {
                return block(file())
            } catch (e: Exception) {
                holder.evict()
                if (retried || released || Thread.currentThread().isInterrupted ||
                    e !is IOException || e is SmbReadCancelledException ||
                    e is RemoteRangeNotSupportedException || e is FileNotFoundException
                ) {
                    throw e
                }
                retried = true
            }
        }
    }

    fun acquire(): ArchiveByteSource {
        val initial = checked { it }
        return object : ArchiveByteSource by initial {
            override val size: Long
                get() = checked {
                    it.size.also { size -> if (size <= 0L) throw IOException("Unknown audio size") }
                }

            override fun close() = Unit

            override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int = checked { source ->
                val count = source.readAt(offset, buf, off, len)
                if (count <= 0 && len > 0 && offset < source.size) throw IOException("Remote audio read failed at $offset")
                count
            }
        }
    }

    override fun close() {
        released = true
        holder.evict()
    }
}
