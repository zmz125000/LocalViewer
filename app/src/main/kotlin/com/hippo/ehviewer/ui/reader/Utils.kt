package com.hippo.ehviewer.ui.reader

import android.app.Activity
import android.view.WindowManager
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Stable
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.FixedScale
import androidx.compose.ui.layout.times
import com.hippo.ehviewer.Settings
import eu.kanade.tachiyomi.ui.reader.setting.OrientationType
import eu.kanade.tachiyomi.ui.reader.setting.PageTransitionType
import me.saket.telephoto.zoomable.ZoomableState

/**
 * Forces the user preferred [orientation] on the activity.
 */
fun Activity.setOrientation(orientation: Int) {
    val newOrientation = OrientationType.fromPreference(orientation)
    if (newOrientation.flag != requestedOrientation) {
        requestedOrientation = newOrientation.flag
    }
}

/**
 * Sets the brightness of the screen. Range is [-75, 100].
 * From -75 to -1 a semi-transparent black view is overlaid with the minimum brightness.
 * From 1 to 100 it sets that value as brightness.
 * 0 sets system brightness and hides the overlay.
 */
fun Activity.setCustomBrightnessValue(value: Int) {
    val readerBrightness = when {
        value > 0 -> value / 100f
        value < 0 -> 0.01f
        else -> WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
    }

    window.attributes = window.attributes.apply { screenBrightness = readerBrightness }
}

@Stable
fun Alignment.Companion.fromPreferences(value: Int, isRtl: Boolean, isVertical: Boolean) = when (value) {
    1 -> when {
        // Overflow, rather than pager orientation, decides which axis needs a start edge.
        // applyPagerContentAlignment centers the horizontal axis when it fits.
        isRtl && !isVertical -> AbsoluteAlignment.Right
        else -> AbsoluteAlignment.Left
    }
    2 -> AbsoluteAlignment.Left
    3 -> AbsoluteAlignment.Right
    else -> CenterHorizontally
}

fun ZoomableState.applyPagerContentAlignment(
    size: Size,
    contentScale: ContentScale,
    layoutSize: Size,
    alignment: Alignment.Horizontal,
) {
    val contentSize = if (contentScale is FixedScale) {
        size
    } else {
        size * contentScale.computeScaleFactor(size, layoutSize)
    }
    val horizontalAlignment = if (contentSize.width > layoutSize.width) {
        alignment
    } else {
        Alignment.CenterHorizontally
    }
    val verticalAlignment = if (contentSize.height > layoutSize.height) {
        Alignment.Top
    } else {
        Alignment.CenterVertically
    }
    contentAlignment = horizontalAlignment + verticalAlignment
}

@Stable
fun ContentScale.Companion.fromPreferences(value: Int, srcSize: Size, dstSize: Size) = when (value) {
    2 -> Crop
    3 -> FillWidth
    4 -> FillHeight
    5 -> FixedScale(1 / Inside.computeScaleFactor(srcSize, dstSize).scaleX)
    6 -> if (srcSize.width > srcSize.height) FillHeight else FillWidth
    7 -> Crop
    else -> Fit
}

suspend fun PagerState.performScrollToPage(page: Int) {
    val handler = PagerTransitionHandlers[this]
    if (handler != null) {
        handler { page }
    } else {
        when (PageTransitionType.fromPreference(Settings.effectivePageTransition())) {
            PageTransitionType.DEFAULT -> animateScrollToPage(page)
            PageTransitionType.SLIDE -> animateScrollToPage(page, animationSpec = tween(450, easing = PageTransitionEaseOut))
            PageTransitionType.CARD -> animateScrollToPage(page, animationSpec = CardTurnSpec)
            else -> scrollToPage(page)
        }
    }
}

private suspend fun PagerState.moveByPage(offset: Int) {
    val target = { PagerTransitionHandlers.navigationPage(this) + offset }
    val handler = PagerTransitionHandlers[this]
    if (handler != null) {
        handler(target)
    } else {
        val page = target()
        if (page in 0 until pageCount) performScrollToPage(page)
    }
}

suspend fun PagerState.moveToPrevious() = moveByPage(-1)

suspend fun PagerState.moveToNext() = moveByPage(1)

suspend fun ScrollableState.performScrollBy(value: Float) {
    when (PageTransitionType.fromPreference(Settings.effectivePageTransition())) {
        PageTransitionType.NONE -> scrollBy(value)
        PageTransitionType.SLIDE -> animateScrollBy(value, animationSpec = tween(450, easing = PageTransitionEaseOut))
        else -> animateScrollBy(value)
    }
}

suspend fun LazyListState.scrollUp() {
    performScrollBy(-scrollDistanceVertical)
}

suspend fun LazyListState.scrollDown() {
    performScrollBy(scrollDistanceVertical)
}

/**
 * Horizontal continuous (landscape dual webtoon): decrease list index.
 * With reverseLayout RTL strip this is visual scroll toward the right (previous pages).
 */
suspend fun LazyListState.scrollLeft() {
    performScrollBy(-scrollDistanceHorizontal)
}

/**
 * Horizontal continuous: increase list index (next pages).
 * With reverseLayout RTL strip this is visual scroll toward the left.
 */
suspend fun LazyListState.scrollRight() {
    performScrollBy(scrollDistanceHorizontal)
}

suspend fun WebtoonStripState.scrollUp() {
    performScrollBy(-scrollDistanceVertical)
}

suspend fun WebtoonStripState.scrollDown() {
    performScrollBy(scrollDistanceVertical)
}

suspend fun WebtoonStripState.scrollLeft() {
    performScrollBy(-scrollDistanceHorizontal)
}

suspend fun WebtoonStripState.scrollRight() {
    performScrollBy(scrollDistanceHorizontal)
}

private val LazyListState.scrollDistanceVertical
    get() = layoutInfo.viewportSize.height * SCROLL_FRACTION

private val LazyListState.scrollDistanceHorizontal
    get() = layoutInfo.viewportSize.width * SCROLL_FRACTION

private val WebtoonStripState.scrollDistanceVertical
    get() = layoutInfo.viewportSize.height * SCROLL_FRACTION

private val WebtoonStripState.scrollDistanceHorizontal
    get() = layoutInfo.viewportSize.width * SCROLL_FRACTION

/** Tap / volume-key scroll step as a fraction of the viewport. */
const val SCROLL_FRACTION = 0.75f

/**
 * Lazy list keep-around window (fraction of viewport ahead + behind).
 *
 * Portrait webtoon: few tall items → [SCROLL_FRACTION] is cheap.
 * Landscape dual strip: many narrow pages; with **Original** decode each is multi‑MP,
 * so a large window pins 6–10 full-res textures and janks scroll. Keep a short window;
 * [PageLoader] prefetch still warms neighbors without composing them.
 */
const val WEBTOON_HORIZONTAL_CACHE_FRACTION = 0.15f
