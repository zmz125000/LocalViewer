package com.hippo.ehviewer.ui.player

import org.junit.Assert.assertEquals
import org.junit.Test

class SeekScrubTest {
    @Test
    fun doubleTapUsesOuterQuartersAndAccumulatesUntilDirectionChanges() {
        assertEquals(-10, videoTapSeekSeconds(249f, 1000))
        assertEquals(0, videoTapSeekSeconds(250f, 1000))
        assertEquals(0, videoTapSeekSeconds(749f, 1000))
        assertEquals(10, videoTapSeekSeconds(750f, 1000))
        assertEquals(listOf(0, 10, 20, 30, -10, -20, 10), listOf(10, 10, 10, -10, -10, 10).runningFold(0, ::accumulateTapSeek))
    }

    @Test
    fun fullWidthDragDependsOnOrientation() {
        val width = 1000
        val movie = 20 * 60_000L
        assertEquals(60_000L, SCRUB_WINDOW_PORTRAIT_MS)
        assertEquals(120_000L, SCRUB_WINDOW_LANDSCAPE_MS)
        assertEquals(120_000L, SCRUB_WINDOW_TABLET_PORTRAIT_MS)
        assertEquals(180_000L, SCRUB_WINDOW_TABLET_LANDSCAPE_MS)
        assertEquals(SCRUB_WINDOW_PORTRAIT_MS, scrubWindowMs(viewWidthPx = 1080, viewHeightPx = 1920))
        assertEquals(SCRUB_WINDOW_LANDSCAPE_MS, scrubWindowMs(viewWidthPx = 1920, viewHeightPx = 1080))
        assertEquals(
            SCRUB_WINDOW_TABLET_PORTRAIT_MS,
            scrubWindowMs(viewWidthPx = 1600, viewHeightPx = 2560, tablet = true),
        )
        assertEquals(
            SCRUB_WINDOW_TABLET_LANDSCAPE_MS,
            scrubWindowMs(viewWidthPx = 2560, viewHeightPx = 1600, tablet = true),
        )
        assertEquals(
            SCRUB_WINDOW_PORTRAIT_MS,
            scrubSeekDeltaMs(width.toFloat(), width, movie, SCRUB_WINDOW_PORTRAIT_MS),
        )
        assertEquals(
            -SCRUB_WINDOW_LANDSCAPE_MS,
            scrubSeekDeltaMs(-width.toFloat(), width, movie, SCRUB_WINDOW_LANDSCAPE_MS),
        )
    }

    @Test
    fun videosLongerThanTwentyMinutesDoubleTheSeekDistance() {
        val movie = 20 * 60_000L + 1
        assertEquals(120_000L, scrubSeekDeltaMs(1000f, 1000, movie, SCRUB_WINDOW_PORTRAIT_MS))
        assertEquals(-240_000L, scrubSeekDeltaMs(-1000f, 1000, movie, SCRUB_WINDOW_LANDSCAPE_MS))
    }

    @Test
    fun shortVideoUsesItsOwnDuration() {
        assertEquals(15_000L, scrubSeekDeltaMs(500f, 1000, durationMs = 30_000L))
    }

    @Test
    fun unknownDurationOrWidthDoesNotSeek() {
        assertEquals(0L, scrubSeekDeltaMs(400f, 1000, durationMs = -1L))
        assertEquals(0L, scrubSeekDeltaMs(400f, 0, durationMs = 60_000L))
    }

    @Test
    fun verticalGesturesReserveTheMiddleHalfForThePlaylist() {
        assertEquals(VideoLevelControl.VOLUME, videoLevelControlAt(249f, 1000, swapped = false))
        assertEquals(VideoLevelControl.BRIGHTNESS, videoLevelControlAt(750f, 1000, swapped = false))
        assertEquals(VideoLevelControl.BRIGHTNESS, videoLevelControlAt(249f, 1000, swapped = true))
        assertEquals(VideoLevelControl.VOLUME, videoLevelControlAt(750f, 1000, swapped = true))
        for (swapped in listOf(false, true)) {
            assertEquals(null, videoLevelControlAt(250f, 1000, swapped))
            assertEquals(null, videoLevelControlAt(749f, 1000, swapped))
        }
    }

    @Test
    fun verticalLevelDragUsesSliderStepsAndClampsToItsRange() {
        assertEquals(7, videoDragLevel(7, -4f, 1000, 0..15, tablet = false))
        assertEquals(10, videoDragLevel(7, -100f, 1000, 0..15, tablet = false))
        assertEquals(13, videoDragLevel(7, -100f, 1000, 0..15, tablet = true))
        assertEquals(15, videoDragLevel(0, -250f, 1000, 0..15, tablet = true))
        assertEquals(0, videoDragLevel(7, 600f, 1000, 0..15, tablet = false))
        assertEquals(83, videoDragLevel(50, -50f, 600, 1..100, tablet = true))
        assertEquals(1, videoDragLevel(50, 300f, 600, 1..100, tablet = false))
        assertEquals(100, videoDragLevel(50, -300f, 600, 1..100, tablet = false))
    }
}
