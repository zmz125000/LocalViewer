package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.ArchiveByteSource
import com.hippo.ehviewer.library.videothumb.Ebml
import com.hippo.ehviewer.library.videothumb.MkvIndex
import java.nio.ByteBuffer

private const val ATTACHMENTS = 0x1941A469L
private data class Element(val id: Long, val body: Long, val end: Long) {
    val size get() = end - body
}

private fun ArchiveByteSource.element(at: Long, limit: Long): Element? {
    if (at < 0 || limit - at < 2) return null
    val header = dsdBytes(at, minOf(12L, limit - at).toInt())
    val id = Ebml.id(header, 0) ?: return null
    val length = Ebml.size(header, id.length) ?: return null
    val body = at + id.length + length.length
    if (length.value > limit - body) return null
    return Element(id.value, body, if (length.value < 0) limit else body + length.value)
}

private fun ArchiveByteSource.findAttachments(): Element? {
    val header = element(0, size)?.takeIf { it.id == 0x1A45DFA3L } ?: return null
    val segment = element(header.end, size)?.takeIf { it.id == 0x18538067L } ?: return null
    var pos = segment.body
    repeat(128) {
        val item = element(pos, segment.end) ?: return null
        when (item.id) {
            ATTACHMENTS -> return item
            0x1F43B675L -> return null // Never walk audio clusters looking for art.
            0x114D9B74L -> if (item.size in 1..65536) {
                val targets = mutableMapOf<Long, Long>()
                MkvIndex.readSeekHead(dsdBytes(item.body, item.size.toInt()), targets)
                val relative = targets[ATTACHMENTS]
                if (relative != null && relative in 0 until segment.size) {
                    val target = element(segment.body + relative, segment.end)
                    if (target?.id == ATTACHMENTS) return target
                }
            }
        }
        pos = item.end
    }
    return null
}

private fun ArchiveByteSource.attachedImage(attachments: Element): ByteArray? {
    var pos = attachments.body
    var budget = 1024
    var selected: Element? = null
    while (pos < attachments.end && --budget > 0) {
        val file = element(pos, attachments.end) ?: break
        pos = file.end
        if (file.id != 0x61A7L) continue
        var field = file.body
        var name = ""
        var image = false
        var data: Element? = null
        while (field < file.end && --budget > 0) {
            val item = element(field, file.end) ?: break
            when (item.id) {
                0x466EL -> if (item.size in 1..512) name = dsdBytes(item.body, item.size.toInt()).decodeToString()
                0x4660L -> if (item.size in 1..128) image = dsdBytes(item.body, item.size.toInt()).decodeToString().startsWith("image/", true)
                0x465CL -> if (item.size in 1..16 * 1024 * 1024) data = item
            }
            field = item.end
        }
        if (image && data != null) {
            if (name.startsWith("cover.", true)) return dsdBytes(data.body, data.size.toInt())
            if (selected == null) selected = data
        }
    }
    return selected?.let { dsdBytes(it.body, it.size.toInt()) }
}

internal fun ArchiveByteSource.matroskaPicture(): ContainerPicture? {
    val attachments = findAttachments() ?: return null
    if (attachments.size !in 9..Int.MAX_VALUE.toLong()) return null
    // Keep SeekHead offsets and the Attachments element intact. One EBML Void
    // replaces its children, including any fonts or other non-image files.
    val empty = ByteBuffer.allocate(9).put(0xec.toByte()).putLong((1L shl 56) or (attachments.size - 9)).array()
    return ContainerPicture(this, attachments.body, attachments.end, empty) { attachedImage(attachments) }
}
