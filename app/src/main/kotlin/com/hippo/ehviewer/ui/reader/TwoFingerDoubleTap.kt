package com.hippo.ehviewer.ui.reader

import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import com.ehviewer.core.i18n.R
import com.hippo.ehviewer.Settings
import eu.kanade.tachiyomi.ui.reader.setting.ReadingModeQuickSwitch
import eu.kanade.tachiyomi.ui.reader.setting.ReadingModeType
import eu.kanade.tachiyomi.ui.reader.setting.ScaleFitCycle

internal const val DEFAULT_PRESS_HOLD_ZOOM = 160
private const val TWO_FINGER_DOUBLE_TAP_MIN_TIMEOUT_MS = 400L
private const val TWO_FINGER_SLOP_MULTIPLIER = 1.5f

@Stable
enum class TwoFingerDoubleTapAction(
    val prefValue: Int,
    val stringRes: Int,
) {
    OFF(0, R.string.pref_keep_screen_on_off),
    READING_MODE(1, R.string.viewer),
    PRESS_HOLD_ZOOM(2, R.string.pref_press_hold_zoom),
    SLIDESHOW(3, R.string.slideshow_viewer),
    SCREEN_WIDGET(4, R.string.pref_slideshow_screen_widget),
    CROP_BORDERS(5, R.string.pref_crop_borders),
    FIT_SCREEN(6, R.string.scale_type_fit_screen),
    FIRST_PAGE(7, R.string.go_to_first_page),
    ;

    companion object {
        fun fromPreference(preference: Int): TwoFingerDoubleTapAction = entries.find { it.prefValue == preference } ?: OFF
    }
}

internal fun resolveReadingModeDoubleTapTarget(
    quickSwitch: ReadingModeQuickSwitch,
    current: ReadingModeType,
    previous: ReadingModeType?,
): ReadingModeType? {
    val effective = if (quickSwitch == ReadingModeQuickSwitch.MENU) {
        ReadingModeQuickSwitch.LAST_USE
    } else {
        quickSwitch
    }
    return effective.resolveTapTarget(current, previous)
}

/** @return `(nextCurrent, nextLastUsed)` */
internal fun togglePressHoldZoomValue(current: Int, lastUsed: Int): Pair<Int, Int> = if (current > 0) {
    0 to current
} else {
    val restore = lastUsed.takeIf { it > 0 } ?: DEFAULT_PRESS_HOLD_ZOOM
    restore to restore
}

/** @return `(nextCurrent, nextLastUsed)` */
internal fun toggleScreenWidgetPosition(
    current: Int,
    lastUsed: Int,
    defaultPosition: Int,
): Pair<Int, Int> = if (current in 1..5) {
    0 to current
} else {
    val restore = lastUsed.takeIf { it in 1..5 } ?: defaultPosition
    restore to restore
}

internal fun performTwoFingerDoubleTapAction(
    action: TwoFingerDoubleTapAction,
    isDocument: Boolean = false,
    onGoToFirstPage: (() -> Unit)? = null,
) {
    when (action) {
        TwoFingerDoubleTapAction.OFF -> Unit
        TwoFingerDoubleTapAction.READING_MODE -> {
            val quickSwitch = ReadingModeQuickSwitch.fromPreference(Settings.readingModeQuickSwitch.value)
            val current = ReadingModeType.fromPreference(Settings.readingMode.value)
            val previous = ReadingModeType.entries.find {
                it.prefValue == Settings.previousReadingMode.value && it != current
            }
            val target = resolveReadingModeDoubleTapTarget(quickSwitch, current, previous)
            if (target != null) {
                Settings.selectReadingMode(target.prefValue)
            }
        }
        TwoFingerDoubleTapAction.PRESS_HOLD_ZOOM -> {
            val (next, nextLast) = togglePressHoldZoomValue(
                current = Settings.pressHoldZoom.value,
                lastUsed = Settings.lastPressHoldZoom.value,
            )
            Settings.lastPressHoldZoom.value = nextLast
            Settings.pressHoldZoom.value = next
        }
        TwoFingerDoubleTapAction.SLIDESHOW -> {
            if (isDocument) return
            val current = ReadingModeType.fromPreference(Settings.readingMode.value)
            val previous = ReadingModeType.entries.find {
                it.prefValue == Settings.previousReadingMode.value && it != current
            }
            val target = ReadingModeQuickSwitch.SLIDESHOW.resolveTapTarget(current, previous)
            if (target != null) {
                Settings.selectReadingMode(target.prefValue)
            }
        }
        TwoFingerDoubleTapAction.SCREEN_WIDGET -> {
            if (isDocument) return
            val slideshow = ReadingModeType.fromPreference(Settings.readingMode.value) == ReadingModeType.SLIDESHOW
            val posPref = if (slideshow) Settings.slideshowScreenWidgetPosition else Settings.readerScreenWidgetPosition
            val lastPref = if (slideshow) Settings.lastSlideshowScreenWidgetPosition else Settings.lastReaderScreenWidgetPosition
            val defaultPos = if (slideshow) 5 else 1
            val (next, nextLast) = toggleScreenWidgetPosition(
                current = posPref.value,
                lastUsed = lastPref.value,
                defaultPosition = defaultPos,
            )
            lastPref.value = nextLast
            posPref.value = next
        }
        TwoFingerDoubleTapAction.CROP_BORDERS -> {
            if (isDocument) return
            Settings.cropBorder.value = !Settings.cropBorder.value
        }
        TwoFingerDoubleTapAction.FIT_SCREEN -> {
            val slideshow = !isDocument &&
                ReadingModeType.fromPreference(Settings.readingMode.value) == ReadingModeType.SLIDESHOW
            if (slideshow) {
                val enable = !(Settings.slideshowAutoScroll.value || Settings.slideshowFillScreen.value)
                Settings.slideshowFillScreen.value = enable
                Settings.slideshowAutoScroll.value = enable
            } else {
                val scaleFit = ScaleFitCycle.fromPreference(Settings.imageScaleType.value)
                Settings.imageScaleType.value = ScaleFitCycle.next(scaleFit.prefValue).prefValue
            }
        }
        TwoFingerDoubleTapAction.FIRST_PAGE -> {
            onGoToFirstPage?.invoke()
        }
    }
}

/**
 * Observes [PointerEventPass.Initial] without consuming events so single-finger taps,
 * scrolling, and pinch-to-zoom continue uninterrupted, and triggers [action] on a
 * clean two-finger double-tap.
 */
fun Modifier.readerTwoFingerDoubleTap(
    action: TwoFingerDoubleTapAction,
    isDocument: Boolean = false,
    onGoToFirstPage: (() -> Unit)? = null,
): Modifier {
    if (action == TwoFingerDoubleTapAction.OFF) return this
    return pointerInput(action, isDocument, onGoToFirstPage) {
        awaitPointerEventScope {
            var lastTwoFingerTapUpTime = 0L
            val maxMove = viewConfiguration.touchSlop * TWO_FINGER_SLOP_MULTIPLIER
            val tapTimeoutMs = viewConfiguration.longPressTimeoutMillis
            val doubleTapTimeoutMs = maxOf(
                viewConfiguration.doubleTapTimeoutMillis,
                TWO_FINGER_DOUBLE_TAP_MIN_TIMEOUT_MS,
            )

            while (true) {
                var event = awaitPointerEvent(PointerEventPass.Initial)
                if (!event.changes.any { it.changedToDownIgnoreConsumed() }) continue

                val downPositions = mutableMapOf<PointerId, Offset>()
                for (change in event.changes) {
                    if (change.pressed) {
                        downPositions[change.id] = change.position
                    }
                }
                val gestureStartTime = event.changes.first().uptimeMillis
                var maxConcurrentPointers = downPositions.size
                var maxUniquePointers = downPositions.size
                var movedTooFar = false
                var lastUpTime = gestureStartTime

                while (event.changes.any { it.pressed }) {
                    event = awaitPointerEvent(PointerEventPass.Initial)
                    var pressedCount = 0
                    for (change in event.changes) {
                        if (change.pressed) {
                            pressedCount++
                            val startPos = downPositions[change.id]
                            if (startPos == null) {
                                downPositions[change.id] = change.position
                            } else if ((change.position - startPos).getDistance() > maxMove) {
                                movedTooFar = true
                            }
                        } else if (change.changedToUpIgnoreConsumed()) {
                            val startPos = downPositions[change.id]
                            if (startPos != null && (change.position - startPos).getDistance() > maxMove) {
                                movedTooFar = true
                            }
                            lastUpTime = change.uptimeMillis
                        }
                    }
                    if (pressedCount > maxConcurrentPointers) maxConcurrentPointers = pressedCount
                    if (downPositions.size > maxUniquePointers) maxUniquePointers = downPositions.size
                    if (maxConcurrentPointers >= 2 && !movedTooFar) {
                        // Cancel downstream single-finger tap / double-tap detectors
                        // without consuming down/move events needed for pinch-to-zoom.
                        for (change in event.changes) {
                            if (change.changedToUpIgnoreConsumed()) {
                                change.consume()
                            }
                        }
                    }
                }

                val duration = lastUpTime - gestureStartTime
                val isTwoFingerTap = !movedTooFar &&
                    maxConcurrentPointers == 2 &&
                    maxUniquePointers == 2 &&
                    duration in 0..tapTimeoutMs

                if (isTwoFingerTap) {
                    if (lastTwoFingerTapUpTime > 0L && gestureStartTime - lastTwoFingerTapUpTime <= doubleTapTimeoutMs) {
                        lastTwoFingerTapUpTime = 0L
                        performTwoFingerDoubleTapAction(action, isDocument, onGoToFirstPage)
                    } else {
                        lastTwoFingerTapUpTime = lastUpTime
                    }
                } else {
                    lastTwoFingerTapUpTime = 0L
                }
            }
        }
    }
}
