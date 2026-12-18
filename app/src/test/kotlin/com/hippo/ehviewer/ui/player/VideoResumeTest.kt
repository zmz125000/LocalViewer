package com.hippo.ehviewer.ui.player

import com.hippo.ehviewer.Settings
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoResumeTest {
    @Test
    fun durationThresholdIncludesExactBoundary() {
        for (minutes in videoDurationMinutes) {
            val seconds = minutes * 60
            assertFalse(shouldResumeVideo(seconds, seconds * 1000L - 1))
            assertTrue(shouldResumeVideo(seconds, seconds * 1000L))
        }
    }

    @Test
    fun originalModesKeepTheirBehavior() {
        assertFalse(shouldResumeVideo(Settings.MEDIA3_RESUME_AUTO, 180_000L))
        assertTrue(shouldResumeVideo(Settings.MEDIA3_RESUME_AUTO, 180_001L))
        assertTrue(shouldResumeVideo(Settings.MEDIA3_RESUME_ON, 30_000L))
        assertFalse(shouldResumeVideo(Settings.MEDIA3_RESUME_ON, -1L))
        assertFalse(shouldResumeVideo(Settings.MEDIA3_RESUME_OFF, 3_600_000L))
    }
}
