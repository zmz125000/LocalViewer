package com.hippo.ehviewer.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class SubtitleChipTest {
    @Test
    fun formatsAndLanguagesShareTheSubtitleMenu() {
        assertEquals(listOf("ASS"), subtitleChipLabels("text/x-ssa", null, "und"))
        assertEquals(listOf("SRT"), subtitleChipLabels("application/x-media3-cues", "application/x-subrip", null))
        assertEquals(listOf("Subtitles · en", "PGS"), subtitleChipLabels("application/pgs", null, "en"))
        assertEquals(listOf("Subtitles"), subtitleChipLabels(null, null, null))
    }
}
