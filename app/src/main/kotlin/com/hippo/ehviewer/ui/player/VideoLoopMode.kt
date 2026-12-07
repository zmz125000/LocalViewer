package com.hippo.ehviewer.ui.player

internal enum class VideoLoopMode {
    OFF,
    VIDEO,
    PLAYLIST,
    NEXT,
    EXIT,
    ;

    fun adjacentIndex(
        current: Int,
        count: Int,
        delta: Int,
        shouldSkip: (Int) -> Boolean = { false },
    ): Int? {
        if (count < 2 || current !in 0 until count || delta == 0) return null
        var index = current
        repeat(count - 1) {
            val next = index + delta
            index = if (this == PLAYLIST) {
                Math.floorMod(next, count)
            } else {
                next.takeIf { it in 0 until count } ?: return null
            }
            if (index == current) return null
            if (!shouldSkip(index)) return index
        }
        return null
    }
}
