package com.hippo.ehviewer.ui.player

import java.nio.ByteBuffer

// PlayItems carry absolute 45 kHz timestamps. Chapter marks reference a PlayItem,
// so repeated clips and seamless branches must retain their order.
internal fun bluRayProgram(name: String, data: ByteArray, stream: (String) -> DiscTitle?): DiscProgram {
    val b = ByteBuffer.wrap(data)
    fun word(i: Int) = b.getShort(i).toInt() and 65535
    val clips = bluRayTitles(data) { requireNotNull(stream(it)).parts }
    require(clips.isNotEmpty() && clips.size == word(b.getInt(8) + 6))
    val times = clips.runningFold(0L) { time, clip -> time + clip.durationMs }
    val marks = b.getInt(12)
    val chapters = sortedSetOf<Long>()
    if (marks in 1..data.size - 6) {
        repeat(minOf(word(marks + 4), (data.size - marks - 6) / 14)) { index ->
            val pos = marks + 6 + index * 14
            if (b.get(pos + 1).toInt() != 1) return@repeat
            val item = word(pos + 2)
            val clip = clips.getOrNull(item) ?: return@repeat
            val delta = b.getInt(pos + 4).toUInt().toLong() - requireNotNull(clip.inTicks)
            if (delta >= 0 && delta / 45 < clip.durationMs) chapters += times[item] + delta / 45
        }
    }
    var offset = 0L
    val spans = if (clips.size == 1) {
        emptyList()
    } else {
        clips.map { clip ->
            VideoSpan(offset, clip.byteSize, clip.durationMs, inTicks = clip.inTicks).also { offset = Math.addExact(offset, clip.byteSize) }
        }
    }
    val first = clips.first()
    val source = requireNotNull(stream(first.name))
    val title = first.copy(
        name = source.name,
        durationMs = times.last(),
        parts = clips.flatMap { it.parts },
        inTicks = clips.singleOrNull()?.inTicks,
        spans = spans,
        listName = name,
        chapters = chapters.map { VideoChapter(it) },
        clipInfo = source.clipInfo,
    )
    // Menu backgrounds can repeat hundreds of times and outlast the feature.
    val loop = clips.size >= 10 && clips.groupingBy { Triple(it.name, it.inTicks, it.durationMs) }
        .eachCount().values.any { it * 2 > clips.size }
    return DiscProgram(name, title, menuLoop = loop)
}

internal fun List<DiscProgram>.playerPrograms(selected: DiscProgram? = null): List<DiscProgram> {
    if (none { it.name.endsWith(".m2ts", true) || it.name.endsWith(".mts", true) || it.name.endsWith(".mpls", true) }) return this
    val sorted = filterNot { it.menuLoop && it != selected }
        .sortedWith(compareBy<DiscProgram> { it.menuLoop }.thenByDescending { it.title.durationMs })
    return sorted.filterIndexed { index, program ->
        index == 0 || program == selected || if (program.name.endsWith(".mpls", true)) {
            program.title.durationMs >= 300_000
        } else {
            program.title.byteSize >= 100L * 1024 * 1024
        }
    }
}
