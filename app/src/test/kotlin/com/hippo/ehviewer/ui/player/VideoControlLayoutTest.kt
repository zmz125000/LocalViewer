package com.hippo.ehviewer.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoControlLayoutTest {
    @Test
    fun compactLandscapeKeepsFourShortcutsAndMore() {
        for (available in 544 until 720) {
            val layout = videoControlLayout(available, 48, 48, phonePortrait = false, allowSteps = false)
            assertEquals(5, layout.slots)
            assertTrue(layout.width in 40..48)
            assertEquals(144, layout.transportWidth)
        }
    }

    @Test
    fun centeredTransportClearsBothGroups() {
        for (available in 300..1400) {
            for (tablet in listOf(false, true)) {
                val play = if (tablet) 56 else 48
                val layout = videoControlLayout(available, 48, play, phonePortrait = false, allowSteps = tablet)
                assertTrue(2 * layout.slots * layout.width + layout.transportWidth <= available)
                if (layout.steps) assertTrue(tablet && layout.transportWidth == 4 * 48 + play)
            }
        }
    }

    @Test
    fun wideTabletAndPortraitPhone() {
        assertEquals(VideoControlLayout(6, 48, 248, true), videoControlLayout(900, 48, 56, phonePortrait = false, allowSteps = true))
        assertEquals(VideoControlLayout(2, 48, 144, false), videoControlLayout(360, 48, 48, phonePortrait = true, allowSteps = false))
    }
}
