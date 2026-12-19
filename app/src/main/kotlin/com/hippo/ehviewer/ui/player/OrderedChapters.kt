package com.hippo.ehviewer.ui.player

import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.library.ArchiveByteSource
import com.hippo.ehviewer.library.videothumb.Ebml
import com.hippo.ehviewer.ui.OpenFileExternally
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

internal data class Chapter(val uid: UUID?, val startMs: Long, val endMs: Long, val name: String = "", val hidden: Boolean = false)

private fun ByteArray.uid(at: Int, length: Long) = if (length == 16L) UUID(Ebml.uint(this, at, 8), Ebml.uint(this, at + 8, 8)) else null

// Follow the SeekHead instead of reading clusters or attachments. Only the
// playlist needs Chapters. Siblings contribute their SegmentUID and size.
internal class ChapterIndex(private val source: ArchiveByteSource) {
    private val head = source.discBytes(0, minOf(source.size, 16384L).toInt())
    private val offsets = mutableMapOf<Long, Long>()
    private val inline = mutableMapOf<Long, ByteArray>()

    init {
        require(Ebml.id(head, 0)?.value == 0x1a45dfa3L)
        val header = requireNotNull(Ebml.size(head, 4))
        require(header.value in 0..16384)
        val pos = 4 + header.length + header.value.toInt()
        require(Ebml.id(head, pos)?.value == 0x18538067L)
        val segment = pos + 4 + requireNotNull(Ebml.size(head, pos + 4)).length
        Ebml.children(head, segment, head.size) { id, at, size ->
            if (id == 0x1549a966L || id == 0x1043a770L) {
                inline[id] = head.copyOfRange(at, at + size.toInt())
            }
            if (id == 0x114d9b74L) {
                Ebml.children(head, at, at + size.toInt()) { entry, p, n ->
                    if (entry == 0x4dbbL) {
                        var key = 0L
                        var offset = -1L
                        Ebml.children(head, p, p + n.toInt()) { field, i, len ->
                            if (field == 0x53abL) key = Ebml.uint(head, i, len)
                            if (field == 0x53acL) offset = Ebml.uint(head, i, len)
                        }
                        if (offset in 0 until source.size - segment) offsets[key] = segment + offset
                    }
                }
            }
        }
    }

    private fun element(id: Long): ByteArray? {
        inline[id]?.let { return it }
        val offset = offsets[id] ?: return null
        val data = if (offset < head.size - 12) head else source.discBytes(offset, minOf(source.size - offset, 8192).toInt())
        val pos = if (data === head) offset.toInt() else 0
        if (Ebml.id(data, pos)?.value != id) return null
        val size = Ebml.size(data, pos + 4) ?: return null
        if (size.value !in 1..1048576L) return null
        val start = pos + 4 + size.length
        val length = size.value.toInt()
        return if (start + length <= data.size) data.copyOfRange(start, start + length) else source.discBytes(offset + 4 + size.length, length)
    }

    fun uid(): UUID? {
        val info = element(0x1549a966) ?: return null
        Ebml.children(info, 0, info.size) { id, at, len ->
            if (id == 0x73a4L) return info.uid(at, len)
        }
        return null
    }

    val chapterData by lazy { MatroskaChapters(element(0x1043a770)) }

    fun ordered() = chapterData.ordered()

    fun markers() = chapterData.markers()
}

// Retain only the small Chapters element, never the open file, until first frame.
internal class MatroskaChapters(private val chapterData: ByteArray?) {

    fun ordered() = edition(true)

    fun markers() = edition(false).filterNot { it.hidden }.map { VideoChapter(it.startMs, it.name) }.distinctBy { it.startMs }.sortedBy { it.startMs }

    private fun edition(requireOrdered: Boolean): List<Chapter> {
        val data = chapterData ?: return emptyList()
        Ebml.children(data, 0, data.size) { id, at, length ->
            if (id != 0x45b9L) return@children
            var ordered = false
            Ebml.children(data, at, at + length.toInt()) { type, p, n ->
                if (type == 0x45ddL) ordered = Ebml.uint(data, p, n) == 1L
            }
            if (ordered != requireOrdered) return@children
            val chapters = mutableListOf<Chapter>()
            Ebml.children(data, at, at + length.toInt()) atom@{ type, p, n ->
                if (type != 0xb6L) return@atom
                var uid: UUID? = null
                var start = -1L
                var end = -1L
                var enabled = true
                var hidden = false
                var name = ""
                Ebml.children(data, p, p + n.toInt()) { field, i, len ->
                    when (field) {
                        0x6e67L -> uid = data.uid(i, len) ?: return emptyList()
                        0x98L -> hidden = Ebml.uint(data, i, len) != 0L
                        0x80L -> Ebml.children(data, i, i + len.toInt()) { tag, text, size ->
                            if (tag == 0x85L && name.isBlank()) name = data.decodeToString(text, text + size.toInt()).trim()
                        }
                        0x91L -> start = Ebml.uint(data, i, len)
                        0x92L -> end = Ebml.uint(data, i, len)
                        0x4598L -> enabled = Ebml.uint(data, i, len) != 0L
                    }
                }
                if (enabled && start >= 0 && (!requireOrdered || end / 1000000 > start / 1000000)) {
                    if (chapters.size >= 512) return emptyList()
                    chapters += Chapter(uid, start / 1000000, end / 1000000, name, hidden)
                }
            }
            return chapters
        }
        return emptyList()
    }
}

private inline fun <T> probeChapter(block: () -> T): T? = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

internal suspend fun InternalVideoSource.orderedVideo(onMarkers: (MatroskaChapters) -> Unit): PreparedInternalVideo? = withIOContext {
    val current = this@orderedVideo
    val track = current.discTrack()
    val (chapters, own, size) = probeChapter {
        track.open(readahead = false).use {
            val index = ChapterIndex(it)
            val chapters = index.ordered()
            if (chapters.isEmpty()) {
                onMarkers(index.chapterData)
                return@use null
            }
            Triple(chapters, index.uid(), it.size)
        }
    } ?: return@withIOContext null
    val needed = chapters.mapNotNullTo(mutableSetOf()) { it.uid?.takeUnless { id -> id == own } }
    val files = mutableMapOf<UUID?, DiscPart>()
    val tracks = mutableMapOf(current.identity to track)
    val root = DiscPart(current.identity, DiscExtent(0, size))
    files[null] = root
    files[own] = root
    if (needed.isNotEmpty()) {
        val siblings = probeChapter { OpenFileExternally.loadInternalVideoSiblings(current) } ?: return@withIOContext null
        for (other in siblings) {
            ensureActive()
            if (other == current || !other.displayName.endsWith(".mkv", true)) continue
            val candidate = other.discTrack()
            probeChapter {
                candidate.open(readahead = false).use {
                    val uid = ChapterIndex(it).uid()
                    if (uid != null && uid in needed) {
                        tracks[other.identity] = candidate
                        files[uid] = DiscPart(other.identity, DiscExtent(0, it.size))
                    }
                }
            }
            if (files.keys.containsAll(needed)) break
        }
    }
    val parts = mutableListOf<DiscPart>()
    val offsets = mutableMapOf<String, Long>()
    var offset = 0L
    val spans = chapters.map { chapter ->
        val file = files[chapter.uid] ?: return@withIOContext null
        val base = offsets.getOrPut(file.file) {
            parts += file
            offset.also { offset = Math.addExact(offset, file.range.length) }
        }
        VideoSpan(base, file.range.length, chapter.endMs - chapter.startMs, chapter.startMs)
    }
    var elapsed = 0L
    val markers = chapters.mapNotNull { chapter ->
        val start = elapsed
        elapsed += chapter.endMs - chapter.startMs
        if (chapter.hidden) null else VideoChapter(start, chapter.name)
    }
    val title = DiscTitle(current.displayName, elapsed, parts, spans = spans, chapters = markers)
    DiscPlaylist(listOf(title)) { tracks.getValue(it).open(sticky = true, readahead = false) }.prepare(0)
}
