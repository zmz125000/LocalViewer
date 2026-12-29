package com.hippo.ehviewer.ui.player

import com.hippo.ehviewer.library.ArchiveByteSource
import java.nio.ByteBuffer
import java.nio.ByteOrder

@kotlinx.serialization.Serializable
internal data class DiscExtent(val offset: Long, val length: Long)

internal fun ArchiveByteSource.discBytes(offset: Long, length: Int): ByteArray {
    require(length in 0..8388608 && offset >= 0 && offset <= size - length)
    val data = ByteArray(length)
    var done = 0
    while (done < length) {
        val n = readAt(offset + done, data, done, length - done)
        require(n > 0)
        done += n
    }
    return data
}

internal fun List<DiscExtent>.sliceDisc(start: Long, length: Long): List<DiscExtent> = buildList {
    var skip = start
    var left = length
    for (part in this@sliceDisc) {
        if (left == 0L) break
        if (skip >= part.length) {
            skip -= part.length
            continue
        }
        val count = minOf(left, part.length - skip)
        add(DiscExtent(part.offset + skip, count))
        left -= count
        skip = 0
    }
    require(left == 0L)
}

private fun ByteBuffer.u16(i: Int) = getShort(i).toInt() and 65535
private fun ByteBuffer.u32(i: Int) = getInt(i).toLong() and 0xffffffffL
private fun ByteArray.little() = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)

internal data class DiscEntry(val name: String, val directory: Boolean, val size: Long = 0, val lastModifiedMs: Long = 0)

// Optical discs use 2048-byte logical sectors. Only visit the title directories.
internal class DiscImage(private val source: ArchiveByteSource, private val audioOnly: Boolean = false) {
    private var browse: String? = null
    private val children = linkedMapOf<String, DiscEntry>()
    private var selected: String? = null

    fun list(path: String): List<DiscEntry> {
        browse = path.uppercase()
        index()
        return children.values.toList()
    }

    fun hasVideoRoot(roots: List<DiscEntry> = list("")): Boolean = roots.any { root ->
        root.directory && (
            root.name.equals("BDMV", true) ||
                (
                    root.name.equals("VIDEO_TS", true) && DiscImage(source).list(root.name).any {
                        !it.directory && it.name.endsWith(".vob", true)
                    }
                    )
            )
    }

    fun file(path: String): List<DiscExtent> {
        selected = path.uppercase()
        return index().getValue(path.uppercase())
    }

    private fun visiting(path: String): Boolean {
        val target = browse ?: selected ?: return directory(path)
        return target == path || target.startsWith("$path/")
    }

    private fun record(parent: String, name: String, dir: Boolean, size: Long = 0) {
        if (browse == parent && name.isNotEmpty() && name != "." && name != ".." && '/' !in name && '\\' !in name) {
            children[name] = DiscEntry(name, dir, size)
        }
    }

    private val files = mutableMapOf<String, MutableList<DiscExtent>>()
    private var remainingEntries = 32768
    private var remainingExtensions = 4096
    private fun sector(n: Long) = source.discBytes(n * 2048, 2048).little()
    private fun directory(path: String) = if (audioOnly) path == "AUDIO_TS" else path in setOf("BDMV", "BDMV/STREAM", "BDMV/CLIPINF", "BDMV/PLAYLIST", "VIDEO_TS")
    private fun child(parent: String, name: String) = if (parent.isEmpty()) name.uppercase() else "$parent/${name.uppercase()}"

    fun index(): Map<String, List<DiscExtent>> {
        if (source.size >= 257 * 2048) {
            val anchor = sector(256)
            if (anchor.u16(0) == 2) runCatching { udf(anchor) }.onFailure { files.clear() }
        }
        if (files.isEmpty() && children.isEmpty() && !listed) {
            val pvd = (16L..31L).asSequence().map(::sector).first { it.get(0).toInt() == 1 && String(it.array(), 1, 5) == "CD001" }
            iso("", pvd.u32(158), pvd.u32(166))
        }
        return files
    }

    private fun iso(parent: String, block: Long, size: Long) {
        require(size <= 8388608)
        val data = source.discBytes(block * 2048, size.toInt()).little()
        var i = 0
        while (i < data.limit()) {
            val length = data.get(i).toInt() and 255
            if (length == 0) {
                i = (i / 2048 + 1) * 2048
                continue
            }
            require(--remainingEntries >= 0 && length >= 34)
            val name = String(data.array(), i + 33, data.get(i + 32).toInt() and 255).substringBefore(';')
            val path = child(parent, name)
            val lba = data.u32(i + 2)
            val bytes = data.u32(i + 10)
            val dir = data.get(i + 25).toInt() and 2 != 0
            if (name != "\u0000" && name != "\u0001") record(parent, name, dir, bytes)
            if (dir) {
                if (visiting(path)) {
                    iso(path, lba, bytes)
                }
            } else if (browse == null && (selected == null || selected == path)) {
                files.getOrPut(path) { mutableListOf() }.add(DiscExtent(lba * 2048, bytes))
            }
            i += length
        }
    }

    private var listed = false
    private var partition = 0L
    private var metadata = emptyList<DiscExtent>()
    private fun address(block: Long, map: Int, bytes: Long): List<DiscExtent> = when (map) {
        0 -> listOf(DiscExtent((partition + block) * 2048, bytes))
        1 -> metadata.sliceDisc(block * 2048, bytes)
        else -> error("Unsupported UDF partition")
    }

    private fun udf(anchor: ByteBuffer) {
        var logical: ByteBuffer? = null
        // One range request for the adjacent volume descriptors on network sources.
        val count = minOf(anchor.u32(16) / 2048, 128L).toInt()
        val sequence = source.discBytes(anchor.u32(20) * 2048, count * 2048)
        for (i in 0 until count) {
            val descriptor = sequence.copyOfRange(i * 2048, (i + 1) * 2048).little()
            when (descriptor.u16(0)) {
                5 -> partition = descriptor.u32(188)
                6 -> logical = descriptor
                8 -> break
            }
        }
        val volume = requireNotNull(logical)
        require(volume.getInt(212) == 2048)
        // BD-ROM UDF 2.50 puts the file set and directories in a metadata partition.
        if (volume.getInt(268) == 2) {
            val map = 440 + (volume.get(441).toInt() and 255)
            require(String(volume.array(), map + 5, 23).startsWith("*UDF Metadata Partition"))
            metadata = entry(volume.u32(map + 40), 0)
        }
        val fsd = sector(address(volume.u32(252), volume.u16(256), 2048).first().offset / 2048)
        require(fsd.u16(0) == 256)
        walk("", entry(fsd.u32(404), fsd.u16(408)))
    }

    private fun entry(block: Long, map: Int): List<DiscExtent> {
        val pos = address(block, map, 2048).first().offset
        val fe = sector(pos / 2048)
        val header = when (fe.u16(0)) {
            261 -> 176
            266 -> 216
            else -> error("Invalid UDF file entry")
        }
        val size = fe.getLong(56)
        require(size in 0..source.size)
        val start = header + fe.getInt(header - 8)
        val end = start + fe.getInt(header - 4)
        require(start in header..2048 && end in start..2048)
        val stride = when (fe.u16(34) and 7) {
            0 -> 8
            1 -> 16
            3 -> return listOf(DiscExtent(pos + start, size.also { require(it <= end - start) }))
            else -> error("Unsupported UDF allocation")
        }
        return buildList {
            // Interleaved Blu-ray streams can chain many allocation extent descriptors.
            var descriptor = fe
            var i = start
            var limit = end
            while (i < limit) {
                require(i + stride <= limit)
                val length = descriptor.getInt(i)
                val target = address(descriptor.u32(i + 4), if (stride == 8) map else descriptor.u16(i + 8), (length and 0x3fffffff).toLong())
                when (length ushr 30) {
                    0 -> {
                        addAll(target)
                        i += stride
                    }
                    3 -> {
                        require(--remainingExtensions >= 0)
                        descriptor = sector(target.first().offset / 2048)
                        require(descriptor.u16(0) == 258)
                        i = 24
                        limit = i + descriptor.getInt(20)
                        require(limit in i..2048)
                    }
                    else -> throw IllegalArgumentException("Unrecorded UDF extent")
                }
            }
        }.sliceDisc(0, size)
    }

    private fun walk(parent: String, parts: List<DiscExtent>) {
        if (parent == browse) listed = true
        val size = parts.sumOf { it.length }
        require(size <= 8388608)
        val data = ByteBuffer.allocate(size.toInt()).order(ByteOrder.LITTLE_ENDIAN)
        for (part in parts) data.put(source.discBytes(part.offset, part.length.toInt()))
        var i = 0
        while (i + 38 <= data.limit()) {
            if (data.u16(i) == 0) {
                i = (i / 2048 + 1) * 2048
                continue
            }
            if (data.u16(i) != 257) break
            require(--remainingEntries >= 0)
            val length = data.get(i + 19).toInt() and 255
            val start = i + 38 + data.u16(i + 36)
            val flags = data.get(i + 18).toInt()
            if (length > 1 && flags and 12 == 0) {
                val encoding = if (data.get(start).toInt() == 16) Charsets.UTF_16BE else Charsets.ISO_8859_1
                val name = String(data.array(), start + 1, length - 1, encoding)
                val path = child(parent, name)
                val dir = flags and 2 != 0
                record(parent, name, dir)
                val wanted = when {
                    dir -> visiting(path)
                    browse != null -> false
                    selected != null -> path == selected
                    audioOnly -> path.startsWith("AUDIO_TS/") && path.substringAfterLast('.') in setOf("IFO", "AOB")
                    else -> path.substringAfterLast('.') in setOf("IFO", "VOB", "M2TS", "MTS", "CLPI", "MPLS")
                }
                if (wanted) {
                    val partsForEntry = try {
                        entry(data.u32(i + 24), data.u16(i + 28))
                    } catch (_: IllegalArgumentException) {
                        // A damaged clip must not invalidate the remaining playlists.
                        i = (start + length + 3) and -4
                        continue
                    }
                    if (flags and 2 == 0) {
                        files[path] = partsForEntry.toMutableList()
                    } else if (visiting(path)) {
                        walk(path, partsForEntry)
                    }
                }
            }
            i = (start + length + 3) and -4
        }
    }
}
