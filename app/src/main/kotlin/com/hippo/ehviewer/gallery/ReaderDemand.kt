package com.hippo.ehviewer.gallery

import com.ehviewer.core.model.GalleryInfo
import com.hippo.ehviewer.image.Image
import com.hippo.ehviewer.library.ExplorerWindows
import com.hippo.ehviewer.library.TransferLocation
import com.hippo.ehviewer.library.ZipAsDirListing
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okio.Path

/** Reader sessions that never decode a camera RAW. */
internal val NoRawLoaded: StateFlow<Boolean> = MutableStateFlow(false)

/** Small reader-facing seam; source/decode callbacks remain private to its implementation. */
interface ReaderSession : AutoCloseable {
    val info: GalleryInfo?
    val title: String
    val size: Int
    val pages: List<Page>
    var startPage: Int

    fun navigate(navigation: ReaderNavigation)
    fun replan()
    fun restart()

    /** Additional decode demand held while preparing a page transition. */
    fun setTransitionPages(indices: Set<Int>)

    /** Configure loader-owned slide traversal and matching decode/source lookahead. */
    fun setSlideshowShuffle(enabled: Boolean, pagesPerSlide: Int = 1, firstPageAlone: Boolean = false)

    /** Real page index of the next shuffled slide, or null at the end of this pass. */
    fun nextSlideshowPage(currentPage: Int, repeat: Boolean = false): Int?

    /** Camera RAW pages reload when HDR display changes, because the bitmap itself changes. */
    fun containsRawStill(): Boolean = false
    fun hasHdrDependentDecode(): Boolean = false

    /**
     * Becomes true after this session decodes a camera RAW page, and stays true.
     * Reading-mode RAW controls wait for this.
     */
    val rawLoaded: StateFlow<Boolean>
        get() = NoRawLoaded
    fun onForeground()

    /** Flush [startPage] to DB. Safe to call often; no-op without [info]. */
    fun persistProgress()
    fun retryPage(index: Int, orgImg: Boolean = false)

    /**
     * Decode file resolution once and keep it beside the 4096 px page.
     * Zoom in and out switch those two; [releaseHiResFull] drops the original.
     */
    fun retainHiResFull(index: Int) = Unit

    /** Drop a bitmap held by [retainHiResFull]. The 4096 px page stays. */
    fun releaseHiResFull(index: Int) = Unit

    /** File-resolution bitmap for [index], or null until [retainHiResFull] finishes. */
    fun hiResFullFlow(index: Int): StateFlow<Image?> = MutableStateFlow(null)
    fun getImageFilename(index: Int): String?
    fun save(index: Int, file: Path): Boolean

    /** Original file name, including a JXL / JXR / RAW extension when the page has one. */
    fun sourceLeafName(index: Int): String? = getImageFilename(index)

    /** Capture the original location, rather than a decoded/converted cache file. */
    fun originalFile(index: Int): ReaderOriginalFile? = null

    /** Only real standalone files can use the folder browser's upload flow. */
    fun uploadSource(index: Int): TransferLocation? {
        val source = when (val original = originalFile(index)) {
            is ReaderOriginalFile.Smb -> TransferLocation(ExplorerWindows.Kind.Smb, original.sourceId, original.relativePath)
            is ReaderOriginalFile.WebDav -> TransferLocation(ExplorerWindows.Kind.WebDav, original.sourceId, original.relativePath)
            null -> return null
        }
        // Do not let uploadRoot turn an archive member into an upload of the entire archive.
        return source.takeIf { ZipAsDirListing.splitZipBrowsePath(it.path) == null }
    }

    /**
     * Copy the original page bytes. Unlike [save], this does not substitute a
     * cached Ultra HDR JPEG.
     */
    fun saveOriginal(index: Int, file: Path): Boolean = save(index, file)

    /**
     * Ensure page [index] is on disk for photo-grid thumbs (extract only, no decode).
     * Default no-op for sessions that are not document extract.
     */
    fun requestPageSource(index: Int) = Unit

    /**
     * The photo-grid cell for [index] left composition. Drop a grid-only extract
     * so it does not keep an extract handle after the cell is gone.
     */
    fun releasePageSource(index: Int) = Unit
}

/** Why the reader's viewport changed. All indices are real image indices. */
enum class NavigationKind {
    Scroll,
    Settled,
    Jump,
}

/**
 * Complete loading input from the reader UI.
 *
 * [visiblePages] contains only pages intersecting the viewport. Compose cache / pager
 * beyond-viewport items must not be included, otherwise composition controls decode-ahead.
 */
data class ReaderNavigation(
    val anchor: Int,
    val visiblePages: IntRange,
    val kind: NavigationKind,
)

enum class ReadingDirection {
    Forward,
    Backward,
}

data class ReaderLoadPolicy(
    val sourceAhead: Int,
    val decodeAhead: Int,
    val decodeBehind: Int = 0,
) {
    init {
        require(sourceAhead >= 0)
        require(decodeAhead >= 0)
        require(decodeBehind >= 0)
    }
}

/** A priority-ordered, non-overlapping loading plan. */
data class ReaderDemand(
    val navigation: ReaderNavigation,
    val direction: ReadingDirection,
    /** Live source lookahead used for this plan, including progressive catalog discovery. */
    val sourceAhead: Int,
    val visibleDecode: List<Int>,
    val decodeAhead: List<Int>,
    val sourceOnly: List<Int>,
) {
    val decodedPages: Set<Int> = (visibleDecode + decodeAhead).toSet()
    val sourcePages: Set<Int> = (visibleDecode + decodeAhead + sourceOnly).toSet()
}

/**
 * High-water target for sources whose catalog grows while reading (solid archives, TAR, PDF).
 *
 * [sourcePages] is intentionally clamped to the currently published catalog and is therefore
 * suitable only for acquisition. Discovery must cross that boundary or the catalog can never
 * reveal its next page. It always advances from the furthest visible page, independent of the
 * current reading direction; progressive catalogs can only discover toward increasing indices.
 */
@PublishedApi
internal fun ReaderDemand.progressiveDiscoveryTarget(lookahead: Int): Int {
    val visibleEnd = maxOf(navigation.anchor, navigation.visiblePages.last)
    return visibleEnd + lookahead.coerceAtLeast(1)
}

/**
 * Stateful direction tracker and pure window calculator.
 *
 * Direction is semantic page order: increasing indices are forward regardless of RTL or
 * scroll axis. A stationary update retains the last real movement direction.
 */
class ReaderDemandPlanner(
    initialDirection: ReadingDirection = ReadingDirection.Forward,
) {
    private var previousAnchor: Int? = null
    private var direction = initialDirection

    fun plan(
        navigation: ReaderNavigation,
        pageCount: Int,
        policy: ReaderLoadPolicy,
        forceForward: Boolean = false,
    ): ReaderDemand {
        if (pageCount <= 0) {
            return ReaderDemand(
                navigation = navigation,
                direction = direction,
                sourceAhead = policy.sourceAhead,
                visibleDecode = emptyList(),
                decodeAhead = emptyList(),
                sourceOnly = emptyList(),
            )
        }

        val lastPage = pageCount - 1
        val anchor = navigation.anchor.coerceIn(0, lastPage)
        previousAnchor?.let { previous ->
            direction = when {
                anchor > previous -> ReadingDirection.Forward
                anchor < previous -> ReadingDirection.Backward
                else -> direction
            }
        }
        previousAnchor = anchor
        if (forceForward) direction = ReadingDirection.Forward

        val visibleStart = navigation.visiblePages.first.coerceIn(0, lastPage)
        val visibleEnd = navigation.visiblePages.last.coerceIn(visibleStart, lastPage)
        val visible = (visibleStart..visibleEnd).toList()
            .sortedBy { kotlin.math.abs(it - anchor) }

        fun ahead(count: Int): List<Int> {
            if (count <= 0) return emptyList()
            return when (direction) {
                ReadingDirection.Forward ->
                    ((visibleEnd + 1)..minOf(lastPage, visibleEnd + count)).toList()
                ReadingDirection.Backward ->
                    (visibleStart - 1 downTo maxOf(0, visibleStart - count)).toList()
            }
        }

        // A card swipe can expose either neighbour before the anchor crosses halfway.
        val behind = when (direction) {
            ReadingDirection.Forward -> visibleStart - 1 downTo maxOf(0, visibleStart - policy.decodeBehind)
            ReadingDirection.Backward -> (visibleEnd + 1)..minOf(lastPage, visibleEnd + policy.decodeBehind)
        }
        val decode = ahead(policy.decodeAhead) + behind
        val decoded = (visible + decode).toHashSet()
        val sourceOnly = ahead(policy.sourceAhead).filterNot(decoded::contains)
        return ReaderDemand(
            navigation = navigation.copy(anchor = anchor, visiblePages = visibleStart..visibleEnd),
            direction = direction,
            sourceAhead = policy.sourceAhead,
            visibleDecode = visible,
            decodeAhead = decode,
            sourceOnly = sourceOnly,
        )
    }
}

/** Keep the current viewport and transition destination decoded together. */
internal fun ReaderDemand.withTransitionPages(indices: Set<Int>, replaceLookahead: Boolean = false): ReaderDemand {
    val lookahead = if (replaceLookahead) emptyList() else decodeAhead
    val decode = indices.filterNot(visibleDecode::contains) + lookahead.filterNot(indices::contains)
    val decoded = (visibleDecode + decode).toSet()
    return copy(decodeAhead = decode, sourceOnly = sourceOnly.filterNot(decoded::contains))
}
