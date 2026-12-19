package com.hippo.ehviewer.ui.reader

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FastTapPairTest {
    private val pair = FastTapPair()

    private fun tap(down: Long, up: Long): Boolean {
        if (pair.down(down, minimum = 40, timeout = 200)) return true
        pair.released(up)
        pair.confirmClick()
        return false
    }

    @Test
    fun firstClickIsImmediateAndPairResets() {
        assertFalse(tap(0, 50))
        assertTrue(tap(90, 140))
        assertFalse(tap(200, 260))
    }

    @Test
    fun secondTapNeedsNoClickFromReplacementPage() {
        assertFalse(tap(0, 50))
        assertTrue(pair.down(150, minimum = 40, timeout = 200))
        // No page click callback during the transition.
        assertFalse(tap(230, 280))
    }

    @Test
    fun timingUsesFirstReleaseAndSecondDown() {
        assertFalse(tap(0, 100))
        assertTrue(tap(299, 340))
        assertFalse(tap(500, 550))
        assertFalse(tap(750, 790))
        assertFalse(tap(810, 840))
    }

    @Test
    fun dragDoesNotStartOrCompletePair() {
        assertFalse(tap(0, 40))
        pair.down(100, minimum = 40, timeout = 200)
        pair.released(140)
        assertFalse(tap(190, 230))
    }

    @Test
    fun sideTapBreaksCenterPair() {
        assertFalse(tap(0, 40))
        for (time in listOf(100L, 200L, 300L)) {
            assertFalse(pair.down(time, 40, 200, eligible = false))
            pair.confirmClick()
        }
        assertFalse(tap(400, 450))
        assertTrue(tap(520, 560))
    }
}
