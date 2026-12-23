package com.hippo.ehviewer.ui.player

import com.hippo.ehviewer.library.ArchiveByteSource
import com.hippo.ehviewer.library.mimeTypeForFileName
import com.hippo.ehviewer.provider.StreamDocumentProvider
import com.hippo.ehviewer.provider.StreamDocumentRegistry
import com.hippo.ehviewer.ui.main.BrowseCover
import com.hippo.ehviewer.ui.music.MusicTrack
import com.hippo.ehviewer.ui.music.resolveSong
import java.nio.ByteBuffer
import java.util.Locale
import okio.Path.Companion.toPath

@kotlinx.serialization.Serializable
internal data class DiscPart(val file: String, val range: DiscExtent)

// Byte ranges are relative to DiscStream, even when a cell crosses VOBs or ISO extents.
@kotlinx.serialization.Serializable
internal data class VideoSpan(val offset: Long, val length: Long, val durationMs: Long, val clipStartMs: Long? = null, val inTicks: Long? = null)

@kotlinx.serialization.Serializable
internal data class DiscTitle(val name: String, val durationMs: Long, val parts: List<DiscPart>, val inTicks: Long? = null, val subtitles: DvdSubtitles? = null, val spans: List<VideoSpan> = emptyList(), val listName: String = name, val chapters: List<VideoChapter> = emptyList(), val clipInfo: List<DiscPart> = emptyList(), @kotlinx.serialization.Transient val languages: Map<Int, String> = emptyMap()) {
    val byteSize get() = parts.sumOf { it.range.length }
    val label get() = when {
        durationMs > 0 -> String.format(Locale.ROOT, "%s · %d:%02d:%02d", listName, durationMs / 3600000, durationMs / 60000 % 60, durationMs / 1000 % 60)
        listName != name -> listName
        byteSize >= 1L shl 30 -> String.format(Locale.ROOT, "%s · %.2f GB", name, byteSize / 1073741824.0)
        byteSize > 0 -> "$name · ${com.hippo.ehviewer.ui.main.browseListSizeLabel(byteSize)}"
        else -> name
    }
}

internal class DiscStream(private val parts: List<DiscPart>, private val open: (String) -> ArchiveByteSource) : ArchiveByteSource {
    override val size = parts.sumOf { it.range.length }
    private var current: String? = null
    private var reader: ArchiveByteSource? = null

    override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
        var skip = offset
        for ((file, range) in parts) {
            if (skip < range.length) {
                if (current != file) {
                    close()
                    reader = open(file)
                    current = file
                }
                return requireNotNull(reader).readAt(range.offset + skip, buf, off, minOf(len.toLong(), range.length - skip).toInt())
            }
            skip -= range.length
        }
        return 0
    }

    override fun requestReconnect() {
        reader?.requestReconnect()
    }

    override fun close() {
        current = null
        reader?.close()
        reader = null
    }
}

private fun ByteBuffer.word(i: Int) = getShort(i).toInt() and 65535
private fun ByteBuffer.byte(i: Int) = get(i).toInt() and 255
private fun ByteBuffer.bcd(i: Int) = byte(i) / 16 * 10 + byte(i) % 16

internal fun bluRayTitles(bytes: ByteArray, file: (String) -> List<DiscPart>): List<DiscTitle> = buildList {
    val b = ByteBuffer.wrap(bytes)
    require(String(bytes, 0, 4) == "MPLS")
    val table = b.getInt(8)
    var i = table + 10
    repeat(b.word(table + 6).also { require(it <= 4096) }) {
        val size = b.word(i)
        require(size >= 20 && i + 2 + size <= bytes.size)
        val clip = String(bytes, i + 2, 5)
        require(clip.all { it in '0'..'9' } && String(bytes, i + 7, 4) == "M2TS")
        val ticks = (b.getInt(i + 18) - b.getInt(i + 14)).toUInt().toLong()
        val name = "$clip.m2ts"
        val parts = file(name)
        if (parts.isNotEmpty() && ticks > 0) add(DiscTitle(name, ticks / 45, parts, b.getInt(i + 14).toUInt().toLong()))
        i += size + 2
    }
}

@kotlinx.serialization.Serializable
internal data class DvdSubtitles(val idx: String, val languages: Map<Int, String>)

internal fun dvdSubtitles(b: ByteBuffer, pgc: Int): DvdSubtitles? {
    if (b.limit() < 0x256) return null
    val video = b.byte(0x200)
    val wide = video and 12 == 12
    val height = if (video and 0x30 == 0x10) 576 else 480
    val languages = buildMap {
        repeat(minOf(32, b.word(0x254), (b.limit() - 0x256) / 6)) { index ->
            val control = pgc + 28 + index * 4
            if (b.byte(control) and 128 == 0) return@repeat
            val stream = b.byte(if (wide) control + 1 else control) and 31
            val lang = 0x258 + index * 6
            val code = "${b.byte(lang).toChar()}${b.byte(lang + 1).toChar()}"
            put(stream, code.takeIf { it.all { c -> c in 'a'..'z' } }.orEmpty())
        }
    }
    if (languages.isEmpty()) return null
    // Each PGC has its own 16-entry studio-range Y, Cr, Cb palette.
    val palette = (0..15).joinToString(", ") {
        val pos = pgc + 164 + it * 4
        val y = (b.byte(pos + 1) - 16) * 298
        val cr = b.byte(pos + 2) - 128
        val cb = b.byte(pos + 3) - 128
        fun channel(delta: Int) = ((y + delta + 128) shr 8).coerceIn(0, 255)
        val rgb = (channel(409 * cr) shl 16) or (channel(-100 * cb - 208 * cr) shl 8) or channel(516 * cb)
        rgb.toString(16).padStart(6, '0')
    }
    return DvdSubtitles("size: 720x$height\npalette: $palette", languages)
}

private fun ByteBuffer.dvdTimeMs(at: Int): Long {
    val seconds = bcd(at) * 3600 + bcd(at + 1) * 60 + bcd(at + 2)
    val frames = byte(at + 3) and 63
    return seconds * 1000L + (frames / 16 * 10 + frames % 16) * 1000 / if (byte(at + 3) >= 192) 30 else 25
}

internal fun dvdTitles(prefix: String, bytes: ByteArray, file: (String) -> List<DiscPart>): List<DiscTitle> = buildList {
    require(String(bytes, 0, 12) == "DVDVIDEO-VTS")
    val b = ByteBuffer.wrap(bytes)
    val chains = Math.multiplyExact(b.getInt(204), 2048)
    val vobs = mutableListOf<DiscPart>()
    var available = 0L
    var number = 1
    // Title program chains contain sector addresses across the concatenated title VOBs.
    for (index in 0 until b.word(chains).coerceAtMost(1024)) {
        val descriptor = chains + 8 + index * 8
        if (b.byte(descriptor) and 128 == 0) continue
        val pgc = chains + b.getInt(descriptor + 4)
        val cells = pgc + b.word(pgc + 232)
        val map = b.word(pgc + 230)
        val programs = b.byte(pgc + 2)
        val starts = if (map >= 236 && pgc + map + programs <= bytes.size) {
            List(programs) { b.byte(pgc + map + it) - 1 }.toSet()
        } else {
            emptySet()
        }
        val chapters = mutableListOf<VideoChapter>()
        var elapsed = 0L
        val parts = mutableListOf<DiscPart>()
        val spans = mutableListOf<VideoSpan>()
        var offset = 0L
        for (cell in 0 until b.byte(pgc + 3)) {
            val p = cells + cell * 24
            if (b.byte(p) and 0x30 == 0x10 && b.byte(p) shr 6 > 1) continue
            var start = (b.getInt(p + 8).toLong() and 0xffffffffL) * 2048
            val end = ((b.getInt(p + 20).toLong() and 0xffffffffL) + 1) * 2048
            while (available < end && number <= 9) {
                val next = file("${prefix}_${number++}.VOB")
                if (next.isEmpty()) {
                    number = 10
                    break
                }
                vobs += next
                available += next.sumOf { it.range.length }
            }
            if (end > available || start >= end) {
                parts.clear()
                break
            }
            // Only split at STC resets. Seamless cells may depend on the preceding GOP.
            if (cell in starts) chapters += VideoChapter(elapsed)
            val duration = b.dvdTimeMs(p + 4)
            elapsed += duration
            val length = end - start
            if (spans.isEmpty() || b.byte(p) and 2 != 0) {
                spans += VideoSpan(offset, length, duration)
            } else {
                val last = spans.last()
                spans[spans.lastIndex] = last.copy(length = last.length + length, durationMs = last.durationMs + duration)
            }
            offset += length
            var left = length
            for ((name, range) in vobs) {
                if (start < range.length) {
                    val length = minOf(range.length - start, left)
                    parts += DiscPart(name, DiscExtent(range.offset + start, length))
                    left -= length
                    start = 0
                    if (left == 0L) break
                } else {
                    start -= range.length
                }
            }
        }
        if (parts.isEmpty()) continue
        val ms = b.dvdTimeMs(pgc + 4)
        // The PGC total is authoritative when cell frame rounding differs.
        val tail = ms - spans.dropLast(1).sumOf { it.durationMs }
        val timeline = if (tail > 0 && spans.dropLast(1).all { it.durationMs > 0 }) {
            spans[spans.lastIndex] = spans.last().copy(durationMs = tail)
            spans
        } else {
            emptyList()
        }
        add(DiscTitle(parts.first().file.substringAfterLast('/'), ms, parts, subtitles = dvdSubtitles(b, pgc), spans = timeline, chapters = chapters.distinctBy { it.startMs }))
    }
}

private val discExtensions = setOf("mpls", "ifo", "iso")

internal class DiscOpener(val title: DiscTitle, private val open: (String) -> ArchiveByteSource) : () -> ArchiveByteSource {
    override fun invoke() = DiscStream(title.parts, open)
}

class DiscPlaylist internal constructor(
    internal val titles: List<DiscTitle>,
    internal val initialIndex: Int = 0,
    internal val streamSources: List<InternalVideoSource>? = null,
    internal val folderBundle: Boolean = false,
    private val opener: (String) -> ArchiveByteSource,
) {
    init {
        require(initialIndex in titles.indices)
        require(streamSources == null || streamSources.size == titles.size)
    }

    internal fun openTitle(index: Int) = DiscStream(titles[index].parts, opener)

    suspend fun prepare(index: Int): PreparedInternalVideo = com.ehviewer.core.util.withIOContext {
        val selected = titles[index]
        val origins = mutableMapOf<DiscPart, Long?>()
        fun startMs(offset: Long, length: Long, ticks: Long): Long {
            var remaining = offset
            val part = selected.parts.first { part ->
                if (remaining < part.range.length) {
                    true
                } else {
                    remaining -= part.range.length
                    false
                }
            }
            val origin = origins.getOrPut(part) {
                DiscStream(selected.parts, opener).use { stream ->
                    videoPts(stream.discBytes(offset, minOf(192L * 512, length).toInt()))
                }
            } ?: (ticks * 2)
            return ((ticks * 2 - origin) / 90).coerceAtLeast(0)
        }
        val title = selected.copy(
            languages = if (selected.clipInfo.isEmpty()) selected.languages else clipLanguages(selected.clipInfo, opener),
            spans = selected.spans.map { span ->
                span.inTicks?.let { span.copy(clipStartMs = startMs(span.offset, span.length, it)) } ?: span
            },
        )
        val mime = mimeTypeForFileName(title.name)
        val clip = title.inTicks?.let { ticks ->
            val start = startMs(0, title.byteSize, ticks)
            start until start + title.durationMs
        }
        val token = StreamDocumentRegistry.register(title.name, mime, title.parts.sumOf { it.range.length }, DiscOpener(title, opener))
        PreparedInternalVideo(token, StreamDocumentProvider.uriFor(token, title.name), title.name, mime, true, clip = clip)
    }
}

// MPLS uses absolute 45 kHz timestamps. Media3 exposes the stream relative to its first PTS.
internal fun videoPts(prefix: ByteArray): Long? {
    val b = ByteBuffer.wrap(prefix)
    for (ts in 4..prefix.size - 188 step 192) {
        if (b.byte(ts) != 0x47 || b.byte(ts + 1) and 0x40 == 0) continue
        val flags = b.byte(ts + 3)
        if (flags and 0x10 == 0) continue
        val pes = ts + 4 + if (flags and 0x20 != 0) 1 + b.byte(ts + 4) else 0
        if (pes + 14 > ts + 188 || b.getInt(pes) !in 0x1e0..0x1ef || b.byte(pes + 7) and 128 == 0) continue
        return ((b.byte(pes + 9) and 14).toLong() shl 29) or
            ((b.word(pes + 10) shr 1).toLong() shl 15) or (b.word(pes + 12) shr 1).toLong()
    }
    return null
}

internal suspend fun InternalVideoSource.discPlaylist(): DiscPlaylist? {
    if (displayName.substringAfterLast('.').lowercase() !in discExtensions) return null
    return com.ehviewer.core.util.withIOContext { readPlaylist() }
}

internal fun InternalVideoSource.discTrack(): MusicTrack {
    val cover = when (this) {
        is InternalVideoSource.Local -> BrowseCover.Local(path.toPath())
        is InternalVideoSource.Smb -> BrowseCover.Smb(sourceId, remotePath)
        is InternalVideoSource.WebDav -> BrowseCover.WebDav(sourceId, remotePath)
    }
    return MusicTrack(displayName, cover, 0, 0)
}

internal fun MusicTrack.openDiscIndex() = com.hippo.ehviewer.library.ReadAheadArchiveByteSource(open(readahead = false), randomWindow = 65536, sequentialWindow = 131072, pipeline = false)

internal fun InternalVideoSource.readPlaylist(): DiscPlaylist {
    val root = discTrack()
    fun relative(path: String) = root.copy(name = path.substringAfterLast('/'), source = requireNotNull(root.resolveSong(path)))
    if (displayName.endsWith(".iso", true)) {
        val titles = root.openDiscIndex().use { readDiscImage(it) }
        return DiscPlaylist(titles) { root.open(sticky = true, readahead = false) }
    }
    fun bytes(track: MusicTrack) = track.open().use { it.discBytes(0, Math.toIntExact(it.size)) }
    val cache = mutableMapOf<String, List<DiscPart>>()
    fun file(path: String): List<DiscPart> = cache.getOrPut(path) {
        val size = runCatching { relative(path).open().use { it.size } }.getOrNull() ?: return@getOrPut emptyList()
        if (size > 0) listOf(DiscPart(path, DiscExtent(0, size))) else emptyList()
    }
    val data = bytes(root)
    val titles = when (String(data, 0, 4)) {
        "MPLS" -> listOf(
            bluRayProgram(displayName, data) { name ->
                val parts = file("../STREAM/$name").ifEmpty { file("../STREAM/${name.uppercase()}") }.ifEmpty { file("../stream/$name") }.ifEmpty { file(name) }
                DiscTitle(name, 0, parts)
            }.title,
        )
        else -> {
            val upper = displayName.endsWith(".IFO")
            fun dvd(name: String) = if (upper) name else name.lowercase()
            if (displayName.equals("VIDEO_TS.IFO", true)) {
                dvdSets(data).flatMap { prefix ->
                    val info = runCatching { bytes(relative(dvd("${prefix}_0.IFO"))) }.getOrNull() ?: return@flatMap emptyList()
                    dvdTitles(prefix, info) { file(dvd(it)) }
                }
            } else {
                dvdTitles(displayName.substringBeforeLast('_'), data) { file(dvd(it)) }
            }
        }
    }
    return DiscPlaylist(titles) { relative(it).open(sticky = true, readahead = false) }
}

private fun dvdSets(data: ByteArray): List<String> {
    require(String(data, 0, 12) == "DVDVIDEO-VMG")
    val b = ByteBuffer.wrap(data)
    val table = Math.multiplyExact(b.getInt(196), 2048)
    return List(b.word(table).coerceAtMost(99)) { b.byte(table + 8 + 12 * it + 6) }.distinct().map { "VTS_${it.toString().padStart(2, '0')}" }
}

@kotlinx.serialization.Serializable
internal data class DiscProgram(val name: String, val title: DiscTitle, val menuLoop: Boolean = false) {
    val label get() = title.label
}

internal fun readDiscImage(source: ArchiveByteSource): List<DiscTitle> = imagePrograms(source).playerPrograms().map { it.title }

// CLPI ProgramInfo describes streams by transport PID, independent of FFmpeg discovery order.
internal fun parseClipLanguages(data: ByteArray): Map<Int, String> = buildMap {
    if (data.size < 16 || String(data, 0, 4) != "HDMV") return@buildMap
    val b = ByteBuffer.wrap(data)
    val table = b.getInt(12)
    if (table !in 16..data.size - 6) return@buildMap
    val size = b.getInt(table)
    if (size !in 2..data.size - table - 4) return@buildMap
    val end = table + 4 + size
    var pos = table + 6
    repeat(b.byte(table + 5)) {
        if (pos + 8 > end) return@buildMap
        val count = b.byte(pos + 6)
        pos += 8
        repeat(count) {
            if (pos + 3 > end) return@buildMap
            val pid = b.word(pos)
            val length = b.byte(pos + 2)
            pos += 3
            if (length == 0 || pos + length > end) return@buildMap
            val offset = when (b.byte(pos)) {
                in 0x80..0x86, 0xa1, 0xa2 -> 2
                0x90, 0x91 -> 1
                else -> length
            }
            if (offset + 3 <= length) {
                val code = String(data, pos + offset, 3, Charsets.US_ASCII).lowercase()
                if (code != "und" && code.all { it in 'a'..'z' }) putIfAbsent(pid, code)
            }
            pos += length
        }
    }
}

private fun clipLanguages(parts: List<DiscPart>, opener: (String) -> ArchiveByteSource): Map<Int, String> = try {
    DiscStream(parts, opener).use { stream ->
        val head = stream.discBytes(0, minOf(stream.size, 4096).toInt())
        val start = ByteBuffer.wrap(head).getInt(12)
        require(start in 16..1048576)
        val size = if (start + 4 <= head.size) ByteBuffer.wrap(head).getInt(start) else ByteBuffer.wrap(stream.discBytes(start.toLong(), 4)).int
        require(size in 2..65536)
        parseClipLanguages(if (start + 4 + size <= head.size) head else stream.discBytes(0, start + 4 + size))
    }
} catch (e: java.util.concurrent.CancellationException) {
    throw e
} catch (_: Exception) {
    emptyMap()
}

// A Blu-ray playlist may repeat a menu loop, trim a feature, or refer to missing clips.
// For bundled discs use each actual STREAM file exactly once, without clipping.
internal fun bluRayStreams(files: Map<String, List<DiscExtent>>, clipInfo: (String) -> List<DiscPart> = { emptyList() }): List<DiscProgram> = files.mapNotNull { (path, extents) ->
    if (!path.endsWith(".m2ts", true) && !path.endsWith(".mts", true)) return@mapNotNull null
    val parts = extents.filter { it.length > 0 }.map { DiscPart(path, it) }
    if (parts.isEmpty()) return@mapNotNull null
    val name = path.substringAfterLast('/')
    DiscProgram(name, DiscTitle(name, 0, parts, clipInfo = clipInfo(name.substringBeforeLast('.') + ".CLPI")))
}.sortedWith(compareByDescending<DiscProgram> { it.title.byteSize }.thenBy { it.name })

internal fun imagePrograms(source: ArchiveByteSource, step: (Int) -> Unit = {}): List<DiscProgram> {
    val files = DiscImage(source).index()
    fun parts(path: String) = files[path.uppercase()].orEmpty().map { DiscPart(path, it) }
    fun bytes(path: String): ByteArray {
        val extents = files.getValue(path)
        val size = extents.sumOf { it.length }
        require(size <= 8388608)
        val data = ByteBuffer.allocate(size.toInt())
        for (e in extents) data.put(source.discBytes(e.offset, e.length.toInt()))
        return data.array()
    }
    val streams = bluRayStreams(files.filterKeys { it.startsWith("BDMV/STREAM/") }) { parts("BDMV/CLIPINF/$it") }
    if (streams.isNotEmpty()) {
        val byName = streams.associateBy { it.name.uppercase() }
        val lists = files.keys.filter { it.startsWith("BDMV/PLAYLIST/") && it.endsWith(".MPLS") }
        val programs = lists.mapNotNull { path ->
            step(lists.size)
            try {
                bluRayProgram(path.substringAfterLast('/'), bytes(path)) { byName[it.uppercase()]?.title }
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
        return programs.sortedByDescending { it.title.durationMs } + streams
    }
    val paths = files.keys.filter { it.startsWith("VIDEO_TS/") }
    return dvdPrograms(paths, step, ::bytes) { parts("VIDEO_TS/$it") }
}

internal fun dvdPrograms(
    paths: List<String>,
    step: (Int) -> Unit,
    bytes: (String) -> ByteArray,
    file: (String) -> List<DiscPart>,
): List<DiscProgram> {
    val ifos = paths.filter { it.endsWith("_0.ifo", true) }.sortedWith(String.CASE_INSENSITIVE_ORDER)
    val vobs = paths.filter { it.endsWith(".vob", true) }.sortedWith(String.CASE_INSENSITIVE_ORDER)
    val count = ifos.size + vobs.size
    val ranges = mutableMapOf<String, List<DiscPart>>()
    fun parts(name: String) = ranges.getOrPut(name.uppercase()) { file(name).filter { it.range.length > 0 } }
    return buildList {
        for (path in ifos) {
            step(count)
            val name = path.substringAfterLast('/')
            val titles = try {
                dvdTitles(name.substringBeforeLast('_'), bytes(path), ::parts)
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (_: Exception) {
                continue
            }
            require(size + titles.size <= 65536)
            titles.forEachIndexed { index, title ->
                val label = if (titles.size == 1) name else "$name #${index + 1}"
                // Keep the VOB extension for demuxing and use the IFO name for display.
                add(DiscProgram(name, title.copy(listName = label)))
            }
        }
        for (path in vobs) {
            step(count)
            val name = path.substringAfterLast('/')
            val data = parts(name)
            if (data.isNotEmpty()) add(DiscProgram(name, DiscTitle(name, 0, data)))
        }
    }
}
