package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.ArchiveByteSource
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference

/**
 * Media3 closes and reopens the data source for each binary seek probe.
 * Keep the remote file and its read window alive for one progressive track.
 */
internal class MusicPlaybackSource(private val open: () -> ArchiveByteSource) : AutoCloseable {
    private val current = AtomicReference<ArchiveByteSource?>()

    @Volatile private var released = false

    fun acquire(): ArchiveByteSource {
        if (released) throw IOException("Track released")
        val file = current.get() ?: open().also {
            if (!current.compareAndSet(null, it)) {
                it.close()
                throw IOException("Track already opened")
            }
            if (released) {
                close()
                throw IOException("Track released")
            }
        }
        return object : ArchiveByteSource by file {
            override val size: Long
                get() = checked {
                    file.size.also { if (it <= 0L) throw IOException("Unknown audio size") }
                }

            override fun close() = Unit

            override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int = checked {
                val count = file.readAt(offset, buf, off, len)
                if (count <= 0 && len > 0 && offset < file.size) throw IOException("Remote audio read failed at $offset")
                count
            }

            private inline fun <T> checked(block: () -> T): T = try {
                block()
            } catch (e: Exception) {
                if (current.compareAndSet(file, null)) file.close()
                throw e
            }
        }
    }

    override fun close() {
        released = true
        current.getAndSet(null)?.close()
    }
}
