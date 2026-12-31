package com.hippo.ehviewer.ui.player

import com.hippo.ehviewer.R
import kotlin.math.roundToInt

internal enum class VideoLevelControl(val title: Int) {
    VOLUME(R.string.video_volume),
    BRIGHTNESS(R.string.video_brightness),
    ;

    fun icon(level: Int?): Int = when (this) {
        VOLUME -> if (level == 0) R.drawable.ic_video_volume_muted else R.drawable.ic_video_volume
        BRIGHTNESS -> R.drawable.ic_video_brightness
    }
}

/** Levels and callbacks use the same units as the corresponding slider. */
internal class VideoLevelAdjustment(
    val range: IntRange,
    val level: Int?,
    val systemLevel: () -> Int,
    val adjustable: Boolean = true,
    val setLevel: (Int?) -> Int?,
)

private enum class VideoSide { LEFT, RIGHT }

private fun videoSide(x: Float, viewWidth: Int): VideoSide? = when {
    viewWidth <= 0 -> null
    x < viewWidth * .25f -> VideoSide.LEFT
    x >= viewWidth * .75f -> VideoSide.RIGHT
    else -> null
}

internal fun videoTapSeekSeconds(x: Float, viewWidth: Int, stepSeconds: Int = 10): Int {
    if (stepSeconds <= 0) return 0
    return when (videoSide(x, viewWidth)) {
        VideoSide.LEFT -> -stepSeconds
        VideoSide.RIGHT -> stepSeconds
        null -> 0
    }
}

internal fun accumulateTapSeek(previous: Int, step: Int): Int = if (previous * step > 0) previous + step else step

internal fun videoLevelControlAt(x: Float, viewWidth: Int, swapped: Boolean): VideoLevelControl? = when (videoSide(x, viewWidth)) {
    VideoSide.LEFT -> if (swapped) VideoLevelControl.BRIGHTNESS else VideoLevelControl.VOLUME
    VideoSide.RIGHT -> if (swapped) VideoLevelControl.VOLUME else VideoLevelControl.BRIGHTNESS
    null -> null
}

internal fun videoDragLevel(start: Int, dragY: Float, viewHeight: Int, range: IntRange, tablet: Boolean): Int {
    val steps = (range.last - range.first).toFloat()
    val fullRangeDrag = viewHeight.coerceAtLeast(1) * if (tablet) .25f else .5f
    return (start - dragY * steps / fullRangeDrag).roundToInt().coerceIn(range)
}
