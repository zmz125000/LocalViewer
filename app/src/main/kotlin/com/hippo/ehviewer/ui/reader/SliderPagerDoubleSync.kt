package com.hippo.ehviewer.ui.reader

import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.hippo.ehviewer.gallery.ReaderSession
import kotlin.math.abs
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull

@Stable
class SliderPagerDoubleSync(
    private val webtoonStripState: WebtoonStripState,
    private val pagerState: PagerState,
    private val pageLoader: ReaderSession,
) {
    private var sliderFollowPager by mutableStateOf(true)
    private var pendingJumpIndex by mutableIntStateOf(-1)

    /** Latest landscape-cover bit. Not snapshot state, so a mark write does not fake a page turn. */
    private var landscapeCover: Boolean = false
    var sliderValue by mutableIntStateOf(pageLoader.startPage + 1)
        private set

    /** Real zero-based target while a seek is in flight; null otherwise. */
    val pendingJumpPage: Int?
        get() = pendingJumpIndex.takeIf { it >= 0 }

    fun sliderScrollTo(index: Int) {
        sliderFollowPager = false
        // Always real page indices (1-based).
        sliderValue = index.coerceIn(1, pageLoader.size.coerceAtLeast(1))
        val target = sliderValue - 1
        pendingJumpIndex = target
    }

    fun reset() {
        pendingJumpIndex = -1
        sliderFollowPager = true
    }

    /** Align the newly active viewport with the last real page anchor. */
    suspend fun alignToPage(
        webtoon: Boolean,
        pagerDual: Boolean,
        webtoonDual: Boolean = false,
        landscapeCover: Boolean = this.landscapeCover,
    ) {
        if (pagerDual || webtoonDual) this.landscapeCover = landscapeCover
        val page = pageLoader.startPage.coerceIn(0, (pageLoader.size - 1).coerceAtLeast(0))
        if (webtoon) {
            val target = if (webtoonDual) dualSpreadIndex(page, landscapeCover) else page
            webtoonStripState.scrollToItem(target)
        } else {
            val target = if (pagerDual) dualSpreadIndex(page, landscapeCover) else page
            pagerState.scrollToPage(
                target.coerceIn(0, (pagerState.pageCount - 1).coerceAtLeast(0)),
            )
        }
    }

    /**
     * @param webtoon continuous / webtoon list
     * @param pagerDual true when pager uses spread indices (LTR/RTL/Vertical dual)
     * @param webtoonHorizontal landscape dual webtoon (LazyRow reverseLayout RTL)
     * @param webtoonDual landscape dual-page vertical webtoon (spread indices)
     */
    fun currentPageFlow(
        webtoon: Boolean,
        pagerDual: Boolean,
        webtoonHorizontal: Boolean,
        webtoonDual: Boolean = false,
    ) = if (webtoon) {
        snapshotFlow {
            val raw = webtoonStripState.layoutInfo.webtoonReadingIndex(horizontal = webtoonHorizontal)
            if (raw != null && webtoonDual) dualFirstPageIndex(raw, landscapeCover) else raw
        }.filterNotNull()
    } else if (pagerDual) {
        // Pager page = spread; expose first real page of the spread.
        snapshotFlow { dualFirstPageIndex(pagerState.currentPage, landscapeCover) }
    } else {
        snapshotFlow { pagerState.currentPage }
    }

    @Composable
    fun Sync(
        webtoon: Boolean,
        pagerDual: Boolean = false,
        webtoonHorizontal: Boolean = false,
        webtoonDual: Boolean = false,
        landscapeCover: Boolean = false,
    ) {
        if (pagerDual || webtoonDual) this.landscapeCover = landscapeCover
        // Drag on the strip/pager reclaims follow (volume keys / fling after seek).
        val listDragged by webtoonStripState.interactionSource.collectIsDraggedAsState()
        val pagerDragged by pagerState.interactionSource.collectIsDraggedAsState()
        LaunchedEffect(listDragged, pagerDragged) {
            if (listDragged || pagerDragged) {
                pendingJumpIndex = -1
                sliderFollowPager = true
            }
        }

        val currentIndexFlow = remember(webtoon, pagerDual, webtoonHorizontal, webtoonDual, webtoonStripState, pagerState) {
            currentPageFlow(webtoon, pagerDual, webtoonHorizontal, webtoonDual)
        }
        if (sliderFollowPager) {
            LaunchedEffect(currentIndexFlow, pageLoader) {
                currentIndexFlow.distinctUntilChanged().collect { index ->
                    // Always store real page index.
                    sliderValue = index + 1
                    pageLoader.startPage = index
                }
            }
        } else {
            LaunchedEffect(webtoon, pagerDual, webtoonDual, pageLoader) {
                snapshotFlow { sliderValue - 1 }.collectLatest { index ->
                    val safe = index.coerceIn(0, (pageLoader.size - 1).coerceAtLeast(0))
                    if (webtoon) {
                        val target = if (webtoonDual) {
                            dualSpreadIndex(safe, this@SliderPagerDoubleSync.landscapeCover)
                        } else {
                            safe
                        }
                        webtoonStripState.scrollToItem(target)
                    } else if (pagerDual) {
                        pagerState.performScrollToPage(
                            dualSpreadIndex(safe, this@SliderPagerDoubleSync.landscapeCover),
                        )
                    } else {
                        pagerState.performScrollToPage(safe)
                    }
                    pageLoader.startPage = safe
                    pendingJumpIndex = -1
                    // Resume follow only after the jump lands. onValueChangeFinished
                    // runs in the same frame as a tap and would cancel this scroll.
                    sliderFollowPager = true
                }
            }
        }
    }
}

/**
 * Index that drives the seek bar / progress for webtoon.
 *
 * Vertical: historical "last item still in the upper portion" heuristic.
 *
 * Horizontal dual (reverseLayout RTL from e4682de): item offsets are often negative,
 * so the vertical predicate matches nothing and the slider freezes. Use the item
 * closest to the viewport center instead.
 */
internal fun LazyListLayoutInfo.webtoonReadingIndex(horizontal: Boolean): Int? {
    val items = visibleItemsInfo
    if (items.isEmpty()) return null
    if (!horizontal) {
        return items.lastOrNull {
            it.offset <= maxOf(viewportStartOffset, viewportEndOffset - it.size)
        }?.index
    }
    val viewCenter = (viewportStartOffset + viewportEndOffset) / 2
    return items.minByOrNull { item ->
        abs(item.offset + item.size / 2 - viewCenter)
    }?.index
}

@Stable
@Composable
fun rememberSliderPagerDoubleSyncState(
    webtoonStripState: WebtoonStripState,
    pagerState: PagerState,
    pageLoader: ReaderSession,
): SliderPagerDoubleSync = remember(webtoonStripState, pagerState, pageLoader) {
    SliderPagerDoubleSync(webtoonStripState, pagerState, pageLoader)
}
