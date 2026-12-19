package com.hippo.ehviewer.ui.player

import androidx.annotation.Keep
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import com.hippo.ehviewer.library.ArchiveByteSource
import com.hippo.ehviewer.ui.music.MusicTrack
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.Serializable

@Serializable
internal data class VideoChapter(val startMs: Long, val name: String = "")

internal fun List<VideoChapter>.chapterIndex(position: Long): Int {
    val index = binarySearchBy(position) { it.startMs }
    return if (index >= 0) index else -index - 2
}

internal fun List<VideoChapter>.adjacentChapter(position: Long, delta: Int): VideoChapter? {
    val current = chapterIndex(position)
    return getOrNull(current + delta)
}

@Keep
private class ContainerChapters(private val source: ArchiveByteSource) {
    val entries = mutableListOf<VideoChapter>()
    private var remaining = 8 * 1024 * 1024

    private fun readAt(position: Long, data: ByteArray): Int {
        if (remaining <= 0) return -1
        return source.readAt(position, data, 0, minOf(remaining, data.size)).also { remaining -= it.coerceAtLeast(0) }
    }

    private fun add(ms: Long, name: ByteArray) {
        if (ms >= 0) entries += VideoChapter(ms, name.decodeToString().trim())
    }

    external fun probe(size: Long)
}

// Interrupt blocking SMB/WebDAV waits and stop native probes issuing further ranges
// even if a transport consumes the thread interrupt.
internal suspend fun <T> MusicTrack.withChapterInput(block: (ArchiveByteSource) -> T): T {
    val context = currentCoroutineContext()
    return runInterruptible {
        context.ensureActive()
        open(readahead = false).use { input ->
            context.ensureActive()
            block(object : ArchiveByteSource by input {
                override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int = if (context.isActive) input.readAt(offset, buf, off, len) else -1
            })
        }
    }
}

@UnstableApi
internal suspend fun InternalVideoSource.videoChapters(): List<VideoChapter> {
    val extension = displayName.substringAfterLast('.').lowercase()
    val matroska = extension in setOf("mkv", "webm", "mk3d")
    if (!matroska && (extension !in setOf("mp4", "m4v", "mov", "3gp", "3g2", "wmv", "asf", "ogv", "ogg") || !FfmpegLibrary.isAvailable())) return emptyList()
    return discTrack().withChapterInput { input ->
        if (matroska) ChapterIndex(input).markers() else ContainerChapters(input).apply { probe(input.size) }.entries
    }.distinctBy { it.startMs }.sortedBy { it.startMs }
}
