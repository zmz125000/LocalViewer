package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.ArchiveByteSource
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

private data class ApeFooter(val audioEnd: Long, val items: Long, val footer: Long, val count: Int)

private fun ArchiveByteSource.apeFooter(): ApeFooter? {
    if (!isRandomAccess || size < 32) return null
    val tail = dsdBytes(maxOf(0L, size - 160), minOf(size, 160L).toInt())
    val footer = when {
        tail.ascii(tail.size - 32, 8) == "APETAGEX" -> tail.size - 32
        tail.size == 160 && tail.ascii(32, 3) == "TAG" && tail.ascii(0, 8) == "APETAGEX" -> 0
        else -> return null
    }
    val end = size - tail.size + footer + 32
    val data = ByteBuffer.wrap(tail, footer, 32).slice().order(ByteOrder.LITTLE_ENDIAN)
    val length = data.getInt(12)
    val count = data.getInt(16)
    val flags = data.getInt(20)
    if (data.getInt(8) != 2000 || length !in 32..64 * 1024 * 1024 || count !in 1..4096 || flags and 0x60000000 != 0) return null
    val items = end - length
    val audioEnd = if (flags < 0) items - 32 else items
    if (audioEnd <= 0 || count > (length - 32) / 11) return null
    if (flags < 0 && dsdBytes(audioEnd, 8).ascii(0, 8) != "APETAGEX") return null
    return ApeFooter(audioEnd, items, end - 32, count)
}

// The PCM decoder needs only the audio. In particular it must not parse the
// original picture again after the folder scanner has already cached it.
internal fun ArchiveByteSource.losslessAudio(): ArchiveByteSource {
    val raw = this
    val tag = apeFooter() ?: return raw
    return object : ArchiveByteSource by raw {
        override val size = tag.audioEnd
        override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
            if (offset >= size) return 0
            return raw.readAt(offset, buf, off, minOf(len.toLong(), size - offset).toInt())
        }
    }
}

// FFmpeg can seek straight to the footer. Supply a compact, footer-only APEv2
// tag so its AVIO buffer never needs to span a binary field.
internal fun ArchiveByteSource.apePicture(): ContainerPicture? {
    val tag = apeFooter() ?: return null
    val text = ByteArrayOutputStream()
    var count = 0
    var offset = tag.items
    var picture: (() -> ByteArray?)? = null
    repeat(tag.count) {
        val remaining = tag.footer - offset
        if (remaining < 11) return null
        val header = dsdBytes(offset, minOf(264L, remaining).toInt())
        val data = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val length = data.int
        val flags = data.int
        val keyEnd = (8 until header.size).firstOrNull { header[it] == 0.toByte() } ?: return null
        val value = offset + keyEnd + 1
        if (keyEnd < 10 || length < 0 || length > tag.footer - value) return null
        val key = header.ascii(8, keyEnd - 8)
        if (flags and 6 == 2 && key.startsWith("Cover Art (", true)) {
            if (length > 0 && (picture == null || key.equals("Cover Art (Front)", true))) {
                picture = {
                    if (length > 16 * 1024 * 1024) {
                        null
                    } else {
                        val bytes = dsdBytes(value, length)
                        val separator = bytes.indexOf(0)
                        if (separator in 0 until bytes.lastIndex) bytes.copyOfRange(separator + 1, bytes.size) else null
                    }
                }
            }
        } else {
            if (text.size() + length > 1024 * 1024) return null
            text.write(header, 0, keyEnd + 1)
            text.write(dsdBytes(value, length))
            count++
        }
        offset = value + length
    }
    if (offset != tag.footer || picture == null) return null
    text.write(
        ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
            .put("APETAGEX".encodeToByteArray()).putInt(2000).putInt(text.size() + 32).putInt(count).array(),
    )
    val end = tag.audioEnd + text.size()
    return ContainerPicture(this, tag.audioEnd, end, text.toByteArray(), size = end, picture = requireNotNull(picture))
}
