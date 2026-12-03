package com.hippo.ehviewer.ui.reader

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.ContentScale
import eu.kanade.tachiyomi.ui.reader.setting.ReadingModeQuickSwitch
import eu.kanade.tachiyomi.ui.reader.setting.ReadingModeType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SlideshowTest {
    @Test
    fun fillScreenCoversViewportWithoutDistortingImageInEitherOrientation() {
        for (image in listOf(Size(600f, 800f), Size(2400f, 600f))) {
            for (viewport in listOf(Size(800f, 1200f), Size(1200f, 800f))) {
                val factor = ContentScale.fromPreferences(7, image, viewport).computeScaleFactor(image, viewport)
                assertEquals(factor.scaleX, factor.scaleY, 0.0001f)
                val width = image.width * factor.scaleX
                val height = image.height * factor.scaleY
                assertTrue(width >= viewport.width - 0.001f)
                assertTrue(height >= viewport.height - 0.001f)
                assertTrue(width > viewport.width || height > viewport.height)
            }
        }
    }

    @Test
    fun pdfFallsBackForSlideshowAndHorizontalStripWithoutChangingOtherModes() {
        assertEquals(ReadingModeType.fromPdfPreference(0), ReadingModeType.fromPdfPreference(6))
        assertEquals(ReadingModeType.RIGHT_TO_LEFT, ReadingModeType.fromPdfPreference(6))
        assertEquals(ReadingModeType.WEBTOON, ReadingModeType.fromPdfPreference(ReadingModeType.HORIZONTAL_STRIP.prefValue))
        for (
        mode in ReadingModeType.entries.filter {
            it != ReadingModeType.DEFAULT &&
                it != ReadingModeType.SLIDESHOW &&
                it != ReadingModeType.HORIZONTAL_STRIP
        }
        ) {
            assertEquals(mode, ReadingModeType.fromPdfPreference(mode.prefValue))
        }
    }

    @Test
    fun quickSwitchCoversAllReadingModesAndResolvesTapTargets() {
        assertNull(ReadingModeQuickSwitch.MENU.resolveTapTarget(ReadingModeType.WEBTOON, ReadingModeType.RIGHT_TO_LEFT))

        // Last used: switches to previous mode or falls back to opening menu when unset.
        assertEquals(
            ReadingModeType.LEFT_TO_RIGHT,
            ReadingModeQuickSwitch.LAST_USE.resolveTapTarget(ReadingModeType.WEBTOON, ReadingModeType.LEFT_TO_RIGHT),
        )
        assertNull(ReadingModeQuickSwitch.LAST_USE.resolveTapTarget(ReadingModeType.WEBTOON, null))
        assertNull(ReadingModeQuickSwitch.LAST_USE.resolveTapTarget(ReadingModeType.WEBTOON, ReadingModeType.WEBTOON))

        // Every ReadingModeType has a corresponding quick-switch entry.
        val mappedTargets = ReadingModeQuickSwitch.entries.mapNotNull { it.targetMode }
        assertEquals(ReadingModeType.entries, mappedTargets)

        for (option in ReadingModeQuickSwitch.entries.filter { it.targetMode != null }) {
            val target = option.targetMode!!
            val other = if (target == ReadingModeType.RIGHT_TO_LEFT) {
                ReadingModeType.LEFT_TO_RIGHT
            } else {
                ReadingModeType.RIGHT_TO_LEFT
            }
            // When not in target mode, tapping switches to target.
            assertEquals(target, option.resolveTapTarget(current = other, previous = ReadingModeType.VERTICAL))
            // When already in target mode, tapping switches back to previous.
            assertEquals(other, option.resolveTapTarget(current = target, previous = other))
            // When already in target mode with no previous, falls back to another mode.
            val fallback = option.resolveTapTarget(current = target, previous = null)
            assertTrue(fallback != null && fallback != target)
        }
    }

    @Test
    fun slideshowUsesHorizontalPager() {
        assertEquals(ReadingModeType.SLIDESHOW, ReadingModeType.fromPreference(6))
        assertFalse(ReadingModeType.isWebtoon(ReadingModeType.SLIDESHOW))
        assertFalse(ReadingModeType.isVertical(ReadingModeType.SLIDESHOW))
    }

    @Test
    fun keepScreenOnModesMatchExpectedDurations() {
        assertNull(KeepScreenOnMode.OFF.timeoutMs)
        assertNull(KeepScreenOnMode.ON.timeoutMs)
        assertEquals(60_000L, KeepScreenOnMode.MIN_1.timeoutMs)
        assertEquals(30 * 60_000L, KeepScreenOnMode.MIN_30.timeoutMs)
        assertEquals(60 * 60_000L, KeepScreenOnMode.HOUR_1.timeoutMs)
        assertEquals(24 * 60 * 60_000L, KeepScreenOnMode.HOUR_24.timeoutMs)
        assertEquals(
            listOf(0, -1, 1, 5, 10, 20, 30, 60, 120, 300, 480, 720, 1440),
            KeepScreenOnMode.entries.map { it.prefValue },
        )
        assertEquals(KeepScreenOnMode.MIN_10, KeepScreenOnMode.fromPreference(999))
    }

    @Test
    fun twoFingerDoubleTapHelpersResolveExpectedTargets() {
        assertEquals(TwoFingerDoubleTapAction.OFF, TwoFingerDoubleTapAction.fromPreference(999))
        assertEquals(
            ReadingModeType.LEFT_TO_RIGHT,
            resolveReadingModeDoubleTapTarget(
                quickSwitch = ReadingModeQuickSwitch.MENU,
                current = ReadingModeType.WEBTOON,
                previous = ReadingModeType.LEFT_TO_RIGHT,
            ),
        )
        assertNull(
            resolveReadingModeDoubleTapTarget(
                quickSwitch = ReadingModeQuickSwitch.MENU,
                current = ReadingModeType.WEBTOON,
                previous = null,
            ),
        )
        assertEquals(
            ReadingModeType.SLIDESHOW,
            resolveReadingModeDoubleTapTarget(
                quickSwitch = ReadingModeQuickSwitch.SLIDESHOW,
                current = ReadingModeType.WEBTOON,
                previous = ReadingModeType.LEFT_TO_RIGHT,
            ),
        )

        // Press & hold zoom: defaults to 1.6x (160) when no previous value, otherwise toggles last used.
        assertEquals(160 to 160, togglePressHoldZoomValue(current = 0, lastUsed = 0))
        assertEquals(0 to 180, togglePressHoldZoomValue(current = 180, lastUsed = 160))
        assertEquals(180 to 180, togglePressHoldZoomValue(current = 0, lastUsed = 180))

        // Screen widget: toggles between off (0) and last used (or default).
        assertEquals(0 to 3, toggleScreenWidgetPosition(current = 3, lastUsed = 1, defaultPosition = 1))
        assertEquals(3 to 3, toggleScreenWidgetPosition(current = 0, lastUsed = 3, defaultPosition = 1))
        assertEquals(5 to 5, toggleScreenWidgetPosition(current = 0, lastUsed = 0, defaultPosition = 5))
    }
}
