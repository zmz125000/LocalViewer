package com.hippo.ehviewer.ui.reader

import eu.kanade.tachiyomi.ui.reader.setting.PageTransitionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageTransitionTypeTest {
    @Test
    fun existingPreferencesKeepTheirMeaning() {
        assertEquals(PageTransitionType.DEFAULT, PageTransitionType.fromPreference(0))
        assertEquals(PageTransitionType.FADE, PageTransitionType.fromPreference(1))
        assertEquals(PageTransitionType.NONE, PageTransitionType.fromPreference(2))
        assertEquals(PageTransitionType.FADE_BLEND, PageTransitionType.fromPreference(3))
        assertEquals(PageTransitionType.SLIDE, PageTransitionType.fromPreference(4))
        assertEquals(PageTransitionType.CARD, PageTransitionType.fromPreference(5))
        assertEquals(PageTransitionType.DEFAULT, PageTransitionType.fromPreference(99))
    }

    @Test
    fun cardKeepsTheOutgoingPageAboveTheDestinationInBothDirections() {
        assertEquals(4, cardFrontPage(4, 4, 0.49f))
        assertEquals(4, cardFrontPage(4, 5, -0.49f))
        assertEquals(4, cardFrontPage(4, 3, 0.1f))
        assertEquals(5, cardFrontPage(4, 5, 0f))
        assertEquals(6, cardFrontPage(4, 7, -0.25f))
        assertEquals(2, cardFrontPage(4, 1, 0.25f))
    }

    @Test
    fun cardTurnsKeepTheTiltVisibleLongerThanSlide() {
        val card = CardTurnSpec.easing
        assertEquals(0f, card.transform(0f), 0.0001f)
        assertEquals(1f, card.transform(1f), 0.0001f)
        val halfway = card.transform(0.5f)
        assertTrue(halfway < PageTransitionEaseOut.transform(0.5f))
        assertTrue(cardTilt(halfway, 1080f, 2400f) > 4f)
    }

    @Test
    fun cardTiltFollowsTheSwipeAndResetsAtBothEnds() {
        fun tilt(offset: Float) = cardTilt(offset, 1080f, 2400f)
        assertEquals(0f, tilt(0f), 0f)
        assertEquals(0f, tilt(1f), 0f)
        assertEquals(0f, tilt(-1f), 0f)
        assertTrue(tilt(0.5f) > tilt(0.1f))
        assertEquals(-tilt(0.5f), tilt(-0.5f), 0f)
        assertTrue(cardTilt(0.5f, 2400f, 1080f) <= 10f)
    }

    @Test
    fun slideshowSupportsEveryTransitionAndCanInheritGeneralChoice() {
        for (type in PageTransitionType.entries) {
            assertEquals(type, PageTransitionType.resolve(0, type.prefValue, slideshow = true))
            assertEquals(type, PageTransitionType.resolve(type.prefValue, -1, slideshow = true))
            assertEquals(type, PageTransitionType.resolve(type.prefValue, 2, slideshow = false))
        }
    }

    @Test
    fun cardAndFadesWaitForImagesAndSlideshowWaitsForEveryType() {
        for (type in PageTransitionType.entries) {
            assertTrue(type.needsPageReady(slideshow = true))
            if (type == PageTransitionType.CARD || type == PageTransitionType.FADE || type == PageTransitionType.FADE_BLEND) {
                assertTrue(type.needsPageReady(slideshow = false))
            } else {
                assertFalse(type.needsPageReady(slideshow = false))
            }
        }
    }

    @Test
    fun easingStartsQuicklyAndSlowsBeforeStoppingWithoutOvershoot() {
        assertEquals(0f, PageTransitionEaseOut.transform(0f), 0.0001f)
        assertEquals(1f, PageTransitionEaseOut.transform(1f), 0.0001f)
        var previous = 0f
        for (step in 1..100) {
            val value = PageTransitionEaseOut.transform(step / 100f)
            assertTrue(value >= previous && value <= 1f)
            previous = value
        }
        val earlyMotion = PageTransitionEaseOut.transform(0.1f)
        val finalMotion = 1f - PageTransitionEaseOut.transform(0.9f)
        assertTrue(PageTransitionEaseOut.transform(0.5f) > 0.5f)
        assertTrue(finalMotion < earlyMotion / 10f)
    }
}
