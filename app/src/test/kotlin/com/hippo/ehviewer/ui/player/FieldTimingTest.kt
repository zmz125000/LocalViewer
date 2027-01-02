package com.hippo.ehviewer.ui.player

import androidx.media3.decoder.ffmpeg.FieldTiming
import org.junit.Assert.assertEquals
import org.junit.Test

class FieldTimingTest {
    @Test
    fun dvdResolutionUsesTheShortEdgeAndExcludes720p() {
        assertEquals(true, FieldTiming.isDvdResolution(720, 576))
        assertEquals(true, FieldTiming.isDvdResolution(480, 720))
        assertEquals(true, FieldTiming.isDvdResolution(1280, 720))
        assertEquals(false, FieldTiming.isDvdResolution(1920, 1080))
        assertEquals(false, FieldTiming.isDvdResolution(1080, 1920))
        assertEquals(false, FieldTiming.isDvdResolution(-1, 576))
    }

    @Test
    fun autoFollowsScanChangesAndFieldOrder() {
        val scans = listOf(0, 1, 2, 0)
        assertEquals(scans, scans.map { FieldTiming.firstField(FieldTiming.AUTO, it, 0) })
        assertEquals(listOf(false, true, true, false), scans.map { FieldTiming.doubleRate(FieldTiming.AUTO, it) })
        for (scan in scans) {
            assertEquals(false, FieldTiming.doubleRate(FieldTiming.SINGLE, scan))
            assertEquals(true, FieldTiming.doubleRate(FieldTiming.FORCE, scan))
            assertEquals(0, FieldTiming.firstField(FieldTiming.OFF, scan, 0))
        }
        assertEquals(1, FieldTiming.firstField(FieldTiming.FORCE, 0, 0))
        assertEquals(2, FieldTiming.firstField(FieldTiming.FORCE, 2, 0))
    }

    @Test
    fun manualOrderOverridesParityWithoutForcingProgressiveFrames() {
        assertEquals(0, FieldTiming.firstField(FieldTiming.AUTO, 0, 2))
        assertEquals(1, FieldTiming.firstField(FieldTiming.AUTO, 2, 1))
        assertEquals(2, FieldTiming.firstField(FieldTiming.FORCE, 1, 2))
        assertEquals(2, FieldTiming.firstField(FieldTiming.SINGLE, 0, 2))
        assertEquals(0, FieldTiming.firstField(FieldTiming.OFF, 1, 2))
    }

    @Test
    fun palOutputsFiftyEvenlySpacedFieldsPerSecond() {
        val timing = FieldTiming(25f)
        val times = (0L until 25L).flatMap {
            val frame = it * 40_000
            listOf(frame, timing.secondFieldUs(frame))
        }
        assertEquals(List(50) { it * 20_000L }, times)
    }

    @Test
    fun repeatedMatroskaTimestampsKeepBothFieldsInOrder() {
        val timing = FieldTiming(60f)
        val times = listOf(117_000L, 117_000L, 117_000L, 218_000L).flatMap {
            val picture = timing.interlacedPictureTimeUs(it)
            listOf(picture, timing.secondFieldUs(picture, true))
        }
        assertEquals(
            listOf(117_000L, 133_666L, 150_333L, 166_999L, 183_666L, 200_332L, 218_000L, 235_167L),
            times,
        )
        timing.reset()
        assertEquals(218_000L, timing.interlacedPictureTimeUs(218_000L))
    }

    @Test
    fun followsPresentationTimesAndResetsOnSeek() {
        val timing = FieldTiming(29.97f)
        assertEquals(16_683L, timing.secondFieldUs(0))
        assertEquals(50_049L, timing.secondFieldUs(33_366))
        assertEquals(93_366L, timing.secondFieldUs(73_366))
        timing.reset()
        assertEquals(130_049L, timing.secondFieldUs(113_366))
    }
}
