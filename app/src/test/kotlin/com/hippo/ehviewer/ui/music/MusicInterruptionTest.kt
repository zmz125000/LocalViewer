package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.ui.music.MusicInterruption.Action
import org.junit.Assert.assertEquals
import org.junit.Test

class MusicInterruptionTest {
    private val policy = MusicInterruption()

    @Test
    fun videoResumesOnlyOnceAfterReturningToForeground() {
        assertEquals(Action.Pause, policy.update(true, videoBlocks = true, backgroundBlocks = false))
        assertEquals(Action.None, policy.update(false, videoBlocks = false, backgroundBlocks = true))
        assertEquals(Action.Resume, policy.update(false, videoBlocks = false, backgroundBlocks = false))
        assertEquals(Action.None, policy.update(false, videoBlocks = false, backgroundBlocks = false))
    }

    @Test
    fun pausedMusicStaysPaused() {
        assertEquals(Action.None, policy.update(false, videoBlocks = true, backgroundBlocks = false))
        assertEquals(Action.None, policy.update(false, videoBlocks = false, backgroundBlocks = false))
    }

    @Test
    fun manualPauseCancelsPendingResume() {
        assertEquals(Action.Pause, policy.update(true, videoBlocks = true, backgroundBlocks = false))
        policy.reset()
        assertEquals(Action.None, policy.update(false, videoBlocks = false, backgroundBlocks = false))
    }

    @Test
    fun backgroundPauseAloneDoesNotRequestResume() {
        assertEquals(Action.None, policy.update(true, videoBlocks = false, backgroundBlocks = false))
        assertEquals(Action.Pause, policy.update(true, videoBlocks = false, backgroundBlocks = true))
        assertEquals(Action.None, policy.update(false, videoBlocks = false, backgroundBlocks = false))
    }
}
