package com.hippo.ehviewer.ui.reader

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FastTapPairTest {
    private val pair = FastTapPair()

    private fun tap(down: Long, up: Long): Boolean {
        pair.down(down, minimum = 40, timeout = 300)
        pair.released(up)
        return pair.click()
    }

    @Test
    fun firstClickIsImmediateAndPairResets() {
        assertFalse(tap(0, 50))
        assertTrue(tap(90, 140))
        assertFalse(tap(200, 260))
    }

    @Test
    fun timingUsesFirstReleaseAndSecondDown() {
        assertFalse(tap(0, 100))
        assertTrue(tap(399, 440))
        assertFalse(tap(500, 550))
        assertFalse(tap(850, 890))
        assertFalse(tap(910, 940))
    }

    @Test
    fun dragDoesNotStartOrCompletePair() {
        assertFalse(tap(0, 40))
        pair.down(100, minimum = 40, timeout = 300)
        pair.released(140)
        assertFalse(tap(190, 230))
    }
}
