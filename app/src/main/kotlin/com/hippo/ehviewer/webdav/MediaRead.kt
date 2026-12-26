package com.hippo.ehviewer.webdav

import com.hippo.ehviewer.library.RemoteRangeNotSupportedException
import java.io.EOFException

/** Shared by the send hook and the body consumer for one logical read. */
internal class MediaRead {
    var sends = 0
    var remainingMs = 20_000L
    var failed: () -> Unit = {}
    var succeeded: () -> Unit = {}
    var committed = 0L
    var writing = false
    var validator: String? = null
        private set
    var total: Long? = null
        private set

    val canReplay get() = sends == 1 && remainingMs > 0 && !writing && (committed == 0L || validator != null && total != null)

    fun validate(
        path: String,
        offset: Long,
        end: Long?,
        expectedSize: Long?,
        code: Int,
        range: String?,
        length: Long?,
        etag: String?,
        encoding: String?,
    ) {
        fun invalid(): Nothing = throw RemoteRangeNotSupportedException(path, offset, "Inconsistent media response")
        if (encoding != null && !encoding.equals("identity", ignoreCase = true)) invalid()
        val tag = etag?.takeIf { it.length >= 2 && it.startsWith('"') && it.endsWith('"') }
        if (validator != null && tag != validator) invalid()
        val size = when (code) {
            206 -> {
                val match = range?.let { contentRange.matchEntire(it.trim()) } ?: invalid()
                val first = match.groupValues[1].toLongOrNull() ?: invalid()
                val last = match.groupValues[2].toLongOrNull() ?: invalid()
                val size = match.groupValues[3].toLongOrNull() ?: invalid()
                if (first != offset || last < first || last != minOf(end ?: Long.MAX_VALUE, size - 1)) invalid()
                if (length != null && length != last - first + 1) invalid()
                size
            }
            200 -> {
                if (offset != 0L || committed != 0L) invalid()
                length
            }
            else -> invalid()
        }
        if (expectedSize != null && size != null && expectedSize != size || total != null && total != size) invalid()
        total = size ?: expectedSize
        validator = tag
    }

    fun checkComplete() {
        if (total != null && committed != total) throw EOFException("Incomplete media download")
    }

    private companion object {
        val contentRange = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)", RegexOption.IGNORE_CASE)
    }
}
