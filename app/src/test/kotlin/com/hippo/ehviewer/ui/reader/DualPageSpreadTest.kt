package com.hippo.ehviewer.ui.reader

import androidx.compose.ui.geometry.Size
import com.hippo.ehviewer.Settings
import eu.kanade.tachiyomi.ui.reader.setting.ReadingModeType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DualPageSpreadTest {
    @Test
    fun `narrow pair uses full height and centers width`() {
        val viewport = Size(1920f, 1080f)
        val fitted = fitSpreadSize(1.4f, viewport)
        assertEquals(1080f * 1.4f, fitted.width, 0.5f)
        assertEquals(1080f, fitted.height, 0.01f)
        assertTrue(fitted.width < viewport.width)
    }

    @Test
    fun `wide pair uses full width and shrinks height`() {
        val viewport = Size(1920f, 1080f)
        val fitted = fitSpreadSize(2.4f, viewport)
        assertEquals(1920f, fitted.width, 0.01f)
        assertEquals(1920f / 2.4f, fitted.height, 0.5f)
        assertTrue(fitted.height < viewport.height)
    }

    @Test
    fun `unscaled pair is height-aligned`() {
        val size = unscaledSpreadSize(
            left = Size(1400f, 2000f),
            right = Size(1400f, 2000f),
            leftAspect = 0.7f,
            rightAspect = 0.7f,
        )
        assertEquals(2800f, size.width, 0.5f)
        assertEquals(2000f, size.height, 0.01f)
    }

    @Test
    fun `unscaled solo is the one decoded page`() {
        val size = unscaledSpreadSize(
            left = Size(1400f, 2000f),
            right = null,
            leftAspect = 0.7f,
            rightAspect = 0f,
        )
        assertEquals(1400f, size.width, 0.5f)
        assertEquals(2000f, size.height, 0.01f)
    }

    @Test
    fun `unscaled waits for a decoded height`() {
        assertEquals(Size.Zero, unscaledSpreadSize(null, null, 0.7f, 0.7f))
    }

    @Test
    fun `small square pair stays smaller than viewport-fitted spread`() {
        val viewport = Size(2400f, 1080f)
        val unscaled = unscaledSpreadSize(
            left = Size(1000f, 1000f),
            right = Size(1000f, 1000f),
            leftAspect = 1f,
            rightAspect = 1f,
        )
        val fitted = fitSpreadSize(2f, viewport)
        assertEquals(2000f, unscaled.width, 0.01f)
        assertEquals(1000f, unscaled.height, 0.01f)
        assertEquals(2160f, fitted.width, 0.5f)
        assertEquals(1080f, fitted.height, 0.01f)
        assertTrue(unscaled.width < fitted.width)
        assertTrue(unscaled.height < fitted.height)
        val inside = insideSpreadSize(unscaled, viewport)
        assertEquals(unscaled.width, inside.width, 0.01f)
        assertEquals(unscaled.height, inside.height, 0.01f)
    }

    @Test
    fun `large pair inside size matches viewport fit`() {
        val viewport = Size(2400f, 1080f)
        val unscaled = unscaledSpreadSize(
            left = Size(1400f, 2000f),
            right = Size(1400f, 2000f),
            leftAspect = 0.7f,
            rightAspect = 0.7f,
        )
        val inside = insideSpreadSize(unscaled, viewport)
        val fitted = fitSpreadSize(1.4f, viewport)
        assertEquals(fitted.width, inside.width, 0.5f)
        assertEquals(fitted.height, inside.height, 0.5f)
        assertTrue(inside.width <= viewport.width)
        assertTrue(inside.height <= viewport.height)
    }

    @Test
    fun `gutter is left of center when left page is narrower`() {
        val viewport = Size(1920f, 1080f)
        val gutter = spreadGutterX(leftAspect = 0.5f, rightAspect = 0.9f, viewport = viewport)
        val fitted = fitSpreadSize(1.4f, viewport)
        val origin = (viewport.width - fitted.width) / 2f
        assertEquals(origin + fitted.width * (0.5f / 1.4f), gutter, 0.5f)
        assertTrue(gutter < viewport.width / 2f)
    }

    @Test
    fun `cover off keeps even odd pairing`() {
        assertEquals(3, dualSpreadCount(5, cover = false))
        assertEquals(0, dualSpreadIndex(0, cover = false))
        assertEquals(0, dualSpreadIndex(1, cover = false))
        assertEquals(1, dualSpreadIndex(2, cover = false))
        assertEquals(0, dualFirstPageIndex(0, cover = false))
        assertEquals(2, dualFirstPageIndex(1, cover = false))
        assertEquals(0 to 1, dualLeftRight(0, 5, isRtl = false, cover = false))
        assertEquals(3 to 2, dualLeftRight(1, 5, isRtl = true, cover = false))
    }

    @Test
    fun `landscape cover solos page 0 and pairs the rest`() {
        assertEquals(3, dualSpreadCount(5, cover = true))
        assertEquals(1, dualSpreadCount(1, cover = true))
        assertEquals(0, dualSpreadIndex(0, cover = true))
        assertEquals(1, dualSpreadIndex(1, cover = true))
        assertEquals(1, dualSpreadIndex(2, cover = true))
        assertEquals(2, dualSpreadIndex(3, cover = true))
        assertEquals(0, dualFirstPageIndex(0, cover = true))
        assertEquals(1, dualFirstPageIndex(1, cover = true))
        assertEquals(3, dualFirstPageIndex(2, cover = true))
        assertEquals(0, dualLastPageIndex(0, 5, cover = true))
        assertEquals(2, dualLastPageIndex(1, 5, cover = true))
        assertEquals(4, dualLastPageIndex(2, 5, cover = true))
        assertEquals(0 to null, dualLeftRight(0, 5, isRtl = false, cover = true))
        assertEquals(null to 0, dualLeftRight(0, 5, isRtl = true, cover = true))
        assertEquals(1 to 2, dualLeftRight(1, 5, isRtl = false, cover = true))
        assertEquals(4 to 3, dualLeftRight(2, 5, isRtl = true, cover = true))
    }

    @Test
    fun `horizontal strip mode is webtoon horizontal in portrait and landscape`() {
        assertTrue(ReadingModeType.isWebtoon(ReadingModeType.HORIZONTAL_STRIP))
        assertFalse(ReadingModeType.isVertical(ReadingModeType.HORIZONTAL_STRIP))
        for (landscape in listOf(false, true)) {
            for (pref in listOf(
                Settings.WEBTOON_LANDSCAPE_OFF,
                Settings.WEBTOON_LANDSCAPE_HORIZONTAL,
                Settings.WEBTOON_LANDSCAPE_DUAL,
            )) {
                assertTrue(isWebtoonHorizontalMode(pref, landscape, ReadingModeType.HORIZONTAL_STRIP))
                assertFalse(isWebtoonDualMode(pref, landscape, ReadingModeType.HORIZONTAL_STRIP))
            }
        }
    }
}
