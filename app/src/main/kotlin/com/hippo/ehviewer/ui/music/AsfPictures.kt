package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.ArchiveByteSource
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

// ASF object GUIDs in their on-disk byte order.
private const val HEADER = "3026b2758e66cf11a6d900aa0062ce6c"
private const val EXTENSION = "b503bf5f2ea9cf118ee300c00c205365"
private const val EXTENDED_CONTENT = "40a4d0d207e3d21197f000a0c95ea850"
private const val METADATA = "eacbf8c5af5b77488467aa8c44fa4cca"
private const val LIBRARY = "941c23449894d149a1411d134e457054"

private fun ArchiveByteSource.little(at: Long, length: Int) = ByteBuffer.wrap(dsdBytes(at, length)).order(ByteOrder.LITTLE_ENDIAN)
private fun ByteBuffer.word() = short.toInt() and 65535

internal fun ArchiveByteSource.asfPicture(): ContainerPicture? {
    if (size < 30) return null
    val header = little(0, 30)
    if (header.array().toHexString(0, 16) != HEADER) return null
    val limit = header.getLong(16)
    if (limit !in 30..size) return null
    var pos = 30L
    var view: ContainerPicture? = null
    var picture: (() -> ByteArray?)? = null
    var budget = 2048
    var replacements = 0
    while (pos <= limit - 24) {
        if (--budget < 0) return null
        val obj = little(pos, 24)
        val length = obj.getLong(16)
        if (length !in 24..limit - pos) return null
        val type = obj.array().toHexString(0, 16)
        val body = pos + 24
        pos += length
        if (type == EXTENSION && length >= 46) {
            pos = body + 22 // Nested metadata objects follow the extension prefix.
            continue
        }
        if (type != EXTENDED_CONTENT && type != METADATA && type != LIBRARY) continue
        if (length < 26) return null
        var at = body + 2
        val fields = little(body, 2).word()
        val text = ByteArrayOutputStream()
        var kept = 0
        repeat(fields) {
            if (--budget < 0) return null
            val extended = type == EXTENDED_CONTENT
            val prefix = if (extended) 2 else 12
            if (pos - at < prefix) return null
            val info = little(at, prefix)
            if (!extended) info.position(4)
            val nameSize = info.word()
            val nameAt = at + prefix
            val value = nameAt + nameSize + if (extended) 4 else 0
            if (value > pos) return null
            val sizes = if (extended) little(value - 4, 4) else info
            val binary = sizes.word() == 1
            val bytes = if (extended) sizes.word() else sizes.int
            if (bytes < 0 || bytes > pos - value) return null
            val cover = binary && (nameSize == 20 || nameSize == 22) &&
                String(dsdBytes(nameAt, nameSize), Charsets.UTF_16LE).trimEnd('\u0000').equals("WM/Picture", true)
            if (cover) {
                if (bytes >= 9) {
                    val image = little(value, 5)
                    val front = image.get().toInt() == 3
                    val n = image.int
                    // The image follows two variable-length UTF-16 strings and ends at the record boundary.
                    if (n in 1..minOf(bytes - 9, 16 * 1024 * 1024) && (front || picture == null)) {
                        picture = { dsdBytes(value + bytes - n, n) }
                    }
                }
            } else {
                val n = value + bytes - at
                if (n > 1024 * 1024 - text.size()) return null
                text.write(dsdBytes(at, n.toInt()))
                kept++
            }
            at = value + bytes
        }
        if (kept != fields) {
            if (++replacements > 8) return null
            // Keep the original object length. FFmpeg seeks past the unused padding.
            val compact = byteArrayOf(kept.toByte(), (kept shr 8).toByte()) + text.toByteArray()
            view = ContainerPicture(view ?: this, body, pos, compact) { picture?.invoke() }
        }
    }
    return view
}
