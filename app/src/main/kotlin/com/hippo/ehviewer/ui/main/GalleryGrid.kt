package com.hippo.ehviewer.ui.main

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.plus
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CardColors
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ShapeDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.window.core.layout.WindowSizeClass.Companion.WIDTH_DP_MEDIUM_LOWER_BOUND
import com.ehviewer.core.ui.util.LocalWindowSizeClass
import com.ehviewer.core.ui.util.isMediumWidthOrWider
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.coil.CoverThumb
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.library.isEbookFileName
import com.hippo.ehviewer.library.isHistoryGalleryEbookFileName

internal fun captionBelowGridShape(aspectRatio: Float = SquareGridMode.SQUARE_ASPECT_RATIO) = if (aspectRatio < SquareGridMode.SQUARE_ASPECT_RATIO) {
    ShapeDefaults.Medium
} else {
    RoundedCornerShape(20.dp)
}

internal val GridCoverCaptionColor = Color(0xFFF5F5F5)

internal enum class MusicCaptionMode(val titleLines: Int, val artistLines: Int) {
    TwoLines(1, 1),
    ThreeLines(2, 1),
    FullArtist(1, Int.MAX_VALUE),
    FullTitle(Int.MAX_VALUE, 1),
    FullText(Int.MAX_VALUE, Int.MAX_VALUE),
    FourLines(3, 1),
    ;

    val lineLimit get() = when (this) {
        TwoLines -> 2
        ThreeLines -> 3
        FourLines -> 4
        else -> Int.MAX_VALUE
    }

    companion object {
        fun fromPref(value: Int) = entries.getOrNull(value) ?: FullTitle
    }
}

internal enum class CaptionKind { Grid, Book, Music }

internal fun captionKind(isGallery: Boolean, aspectRatio: Float, book: Boolean, music: Boolean): CaptionKind = when {
    music -> CaptionKind.Music
    book || (isGallery && aspectRatio < SquareGridMode.SQUARE_ASPECT_RATIO) -> CaptionKind.Book
    else -> CaptionKind.Grid
}

internal fun captionLineLimit(mode: Int): Int = when (mode) {
    0 -> Int.MAX_VALUE
    3 -> 3
    4 -> 4
    else -> 2
}

internal fun fixedCaptionLines(aspectRatio: Float) = if (aspectRatio < SquareGridMode.SQUARE_ASPECT_RATIO) 3 else 2

@Composable
internal fun libraryCaptionOverride(aspectRatio: Float): Int? = if (Settings.folderOnlyCaptions.collectAsState().value) fixedCaptionLines(aspectRatio) else null

@Composable
internal fun libraryCaptionMaxLines(name: String, isGallery: Boolean, aspectRatio: Float) = libraryCaptionOverride(aspectRatio) ?: gridCaptionMaxLines(name, isGallery, aspectRatio)

@Composable
internal fun gridCaptionMaxLines(name: String, isGallery: Boolean, aspectRatio: Float): Int = gridCaptionMaxLines(
    isGallery,
    aspectRatio,
    book = isHistoryGalleryEbookFileName(name) || isEbookFileName(name),
    music = false,
)

@Composable
internal fun gridCaptionMaxLines(isGallery: Boolean, aspectRatio: Float, book: Boolean, music: Boolean): Int {
    val setting = when (captionKind(isGallery, aspectRatio, book, music)) {
        CaptionKind.Music -> return MusicCaptionMode.fromPref(Settings.musicCaptionMode.collectAsState().value).lineLimit
        CaptionKind.Book -> Settings.bookCaptionMode
        CaptionKind.Grid -> Settings.gridCaptionMode
    }
    return captionLineLimit(setting.collectAsState().value)
}

@Composable
internal fun captionBelowNameHeight(maxLines: Int = 2): Dp = with(LocalDensity.current) {
    (MaterialTheme.typography.labelMedium.lineHeight * maxLines).toDp()
}

@Composable
internal fun CaptionBelowPageBadge(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .padding(4.dp)
            .defaultMinSize(minWidth = 28.dp)
            .height(20.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.error)
            .padding(horizontal = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onError)
    }
}

@Composable
internal fun CaptionBelowGridFrame(
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    Column(
        modifier = modifier.fillMaxWidth().combinedClickable(
            interactionSource = null,
            indication = null,
            onClick = onClick,
            onLongClick = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onLongClick()
            },
        ),
        content = content,
    )
}

/**
 * Aspect-ratio mode for Library / Folder / History grid cells and list thumbnails
 * ([Settings.squareGrid]).
 *
 * - [Off] (0): ISO B portrait (`1 : √2`) for folders, files, and galleries.
 * - [On] (1): ISO B portrait for gallery cells (grid and list view); square (`1:1`) for others.
 * - [All] (2): Square (`1:1`) for everything (default).
 */
enum class SquareGridMode(val prefValue: Int) {
    Off(0),
    On(1),
    All(2),
    ;

    fun aspectRatio(isGallery: Boolean): Float = when (this) {
        Off -> ISO_B_ASPECT_RATIO
        On -> if (isGallery) ISO_B_ASPECT_RATIO else SQUARE_ASPECT_RATIO
        All -> SQUARE_ASPECT_RATIO
    }

    /** History cells use ISO B for both [Off] and [On], and square only for [All]. */
    fun historyAspectRatio(): Float = when (this) {
        Off, On -> ISO_B_ASPECT_RATIO
        All -> SQUARE_ASPECT_RATIO
    }

    fun listLeadHeight(isGallery: Boolean, width: Dp = CoverThumb.ListDisplay): Dp = width / aspectRatio(isGallery)

    fun historyListLeadHeight(width: Dp = CoverThumb.ListDisplay): Dp = width / historyAspectRatio()

    /** Quick-menu toggle between [Off] and [All]. */
    fun toggleOffAll(): SquareGridMode = if (this == All) Off else All

    companion object {
        const val SQUARE_ASPECT_RATIO = 1f
        const val ISO_B_ASPECT_RATIO = 1f / 1.41421356f

        fun fromPref(value: Int): SquareGridMode = entries.firstOrNull { it.prefValue == value } ?: All
    }
}

/**
 * Optional per-folder override for [GalleryGridDefaults.squareGridMode], provided by
 * folder browsers so locked folders and their subfolders use [SquareGridMode.Off]
 * without altering the global preference.
 */
val LocalSquareGridModeOverride = compositionLocalOf<SquareGridMode?> { null }
internal val LocalBrowseCoverAspectRatio = compositionLocalOf<Float?> { null }

/**
 * Shared Library / Browse thumb-grid layout.
 *
 * [Settings.gridCellSize] is the minimum cell edge. [GridCells.Adaptive] then
 * stretches cells so the row fills the width; [gutter] and [margin] stay fixed.
 * Column count follows the window, including fold and free-form sizes.
 */
object GalleryGridDefaults {
    /** M3 NavigationRail container width. Medium+ windows place it beside the grid. */
    private val MainNavRailWidth = 80.dp

    @Composable
    fun squareGridMode(): SquareGridMode {
        LocalSquareGridModeOverride.current?.let { return it }
        val pref by Settings.squareGrid.collectAsState()
        return SquareGridMode.fromPref(pref)
    }

    @Composable
    fun cellAspectRatio(isGallery: Boolean): Float = LocalBrowseCoverAspectRatio.current ?: squareGridMode().aspectRatio(isGallery)

    @Composable
    fun historyAspectRatio(): Float = squareGridMode().historyAspectRatio()

    @Composable
    fun listLeadWidth(): Dp = CoverThumb.listDisplay()

    @Composable
    fun listLeadHeight(isGallery: Boolean, width: Dp = listLeadWidth()): Dp = width / cellAspectRatio(isGallery)

    @Composable
    fun historyListLeadHeight(width: Dp = listLeadWidth()): Dp = squareGridMode().historyListLeadHeight(width)

    @Composable
    fun listLeadModifier(isGallery: Boolean, width: Dp = listLeadWidth()): Modifier = Modifier
        .width(width)
        .aspectRatio(cellAspectRatio(isGallery))

    @Composable
    fun historyListLeadModifier(width: Dp = listLeadWidth()): Modifier = Modifier
        .width(width)
        .aspectRatio(historyAspectRatio())

    @Composable
    fun cellSize(): Dp {
        val stored by Settings.gridCellSize.collectAsState()
        val dp = stored.coerceIn(Settings.GRID_CELL_MIN_DP, Settings.GRID_CELL_MAX_DP)
        return dp.dp
    }

    /**
     * Columns that fit [cellSize] in the current content width, using the same
     * count as [GridCells.Adaptive]. Extra pixels are shared by the cells.
     */
    @Composable
    fun columnCount(): Int {
        val minCell = cellSize()
        val gutter = gutter()
        val available = contentWidth()
        val density = LocalDensity.current
        return remember(minCell, gutter, available, density) {
            with(density) {
                adaptiveColumnCount(
                    available.roundToPx(),
                    minCell.roundToPx(),
                    gutter.roundToPx(),
                )
            }
        }
    }

    @Composable
    fun columns(): GridCells = GridCells.Adaptive(cellSize())

    /** Decode edge for a fitted grid cell (after stretch), not the raw minimum. */
    @Composable
    fun gridDecodePx(): Int {
        val columns = columnCount()
        val gutter = gutter()
        val available = contentWidth()
        val density = LocalDensity.current
        return remember(columns, gutter, available, density) {
            val cols = columns.coerceAtLeast(1)
            val cell = ((available - gutter * (cols - 1)) / cols).coerceAtLeast(1.dp)
            CoverThumb.decodePx(with(density) { cell.roundToPx() })
        }
    }

    /**
     * Width the main grid actually lays out in: window width, minus the nav rail
     * on medium+ windows, minus horizontal [margin].
     */
    @Composable
    private fun contentWidth(): Dp {
        val screenWidthDp = LocalConfiguration.current.screenWidthDp
        val rail = if (LocalWindowSizeClass.current.isMediumWidthOrWider) {
            MainNavRailWidth
        } else {
            0.dp
        }
        val horizontalInset = margin() * 2
        return (screenWidthDp.dp - rail - horizontalInset).coerceAtLeast(0.dp)
    }

    /**
     * Phone/tablet × portrait/landscape from [Configuration.smallestScreenWidthDp]
     * (stable across rotation) plus orientation. Tablet = sw ≥ 600dp.
     */
    @Composable
    internal fun listLayout(): WindowListLayout {
        val configuration = LocalConfiguration.current
        val smallestWidthDp = configuration.smallestScreenWidthDp
        val landscape =
            configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        return remember(smallestWidthDp, landscape) {
            windowListLayout(smallestWidthDp, landscape)
        }
    }

    @Composable
    fun listColumnCount(): Int = listLayout().columns

    @Composable
    fun capReaderSheet(): Boolean = listLayout().capReaderSheet

    @Composable
    fun listColumns(): GridCells = GridCells.Fixed(listColumnCount())

    /** Keep grid cards at the theme's raised surface level in dark mode. */
    @Composable
    fun cardColors(): CardColors = if (isSystemInDarkTheme()) {
        CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
    } else {
        CardDefaults.elevatedCardColors()
    }

    @Composable
    fun margin(): Dp = dimensionResource(R.dimen.gallery_grid_margin)

    @Composable
    fun gutter(): Dp = dimensionResource(R.dimen.gallery_grid_gutter)

    @Composable
    fun contentPadding(scaffoldPadding: PaddingValues = PaddingValues(0.dp)): PaddingValues {
        val m = margin()
        return scaffoldPadding + PaddingValues(m)
    }

    /** Top and bottom match [contentPadding]. No horizontal inset, so list rows stay full width. */
    @Composable
    fun listVerticalContentPadding(): PaddingValues {
        val m = margin()
        return PaddingValues(top = m, bottom = m)
    }

    @Composable
    fun spacedBy(): Arrangement.HorizontalOrVertical = Arrangement.spacedBy(gutter())

    @Composable
    fun nameHeight(maxLines: Int = 2): Dp = if (maxLines <= 2) {
        dimensionResource(R.dimen.gallery_grid_name_height)
    } else {
        dimensionResource(R.dimen.gallery_grid_name_height) + with(LocalDensity.current) {
            (MaterialTheme.typography.labelMedium.lineHeight * (maxLines - 2)).toDp()
        }
    }

    @Composable
    fun namePaddingH(): Dp = dimensionResource(R.dimen.gallery_grid_name_padding_h)

    @Composable
    fun namePaddingBottom(): Dp = dimensionResource(R.dimen.gallery_grid_name_padding_bottom)
}

/**
 * Column count for [androidx.compose.foundation.lazy.grid.GridCells.Adaptive]:
 * `(available + gutter) / (minCell + gutter)`, at least 1.
 * Leftover width is not a gap; the grid splits it across the cells.
 */
internal fun adaptiveColumnCount(availablePx: Int, minCellPx: Int, gutterPx: Int): Int {
    val min = minCellPx.coerceAtLeast(1)
    val gutter = gutterPx.coerceAtLeast(0)
    val available = availablePx.coerceAtLeast(0)
    return ((available + gutter) / (min + gutter)).coerceAtLeast(1)
}

/**
 * Phone portrait 1 col / phone landscape 2 / tablet 2 / tablet landscape 3.
 * Reader sheets cap at 0.7 except phone landscape, which fills the screen.
 */
internal data class WindowListLayout(
    val columns: Int,
    val capReaderSheet: Boolean,
)

internal fun windowListLayout(smallestWidthDp: Int, landscape: Boolean): WindowListLayout {
    val tablet = smallestWidthDp >= WIDTH_DP_MEDIUM_LOWER_BOUND
    return when {
        tablet && landscape -> WindowListLayout(columns = 3, capReaderSheet = true)
        tablet -> WindowListLayout(columns = 2, capReaderSheet = true)
        landscape -> WindowListLayout(columns = 2, capReaderSheet = false)
        else -> WindowListLayout(columns = 1, capReaderSheet = true)
    }
}

// Fade above the measured caption so even the first line sits on a dark backdrop.
// The surrounding card clips the gradient to its rounded corners.
internal fun Modifier.coverCaptionScrim() = drawWithCache {
    val fade = 8.dp.toPx()
    val height = fade + size.height
    val brush = Brush.verticalGradient(
        0f to Color.Transparent,
        fade / height to Color.Black.copy(alpha = 0.32f),
        1f to Color.Black.copy(alpha = 0.48f),
        startY = -fade,
        endY = size.height,
    )
    onDrawBehind { drawRect(brush, topLeft = Offset(0f, -fade), size = Size(size.width, height)) }
}
