package com.hippo.ehviewer.ui.screen

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ehviewer.core.i18n.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.asMutableState
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.library.BrowseContentMode
import com.hippo.ehviewer.library.BrowseFolderId
import com.hippo.ehviewer.library.BrowseHiddenFilesPersist
import com.hippo.ehviewer.library.BrowseLayoutPersist
import com.hippo.ehviewer.library.BrowseModeMatch
import com.hippo.ehviewer.library.BrowseModePersist
import com.hippo.ehviewer.library.BrowseSquareGridPersist
import com.hippo.ehviewer.library.BrowseTogglePersist
import com.hippo.ehviewer.library.BrowseVirtualGalleryPersist
import com.hippo.ehviewer.library.BrowseVirtualKind
import com.hippo.ehviewer.library.HistoryHideMode
import com.hippo.ehviewer.library.HistoryHidePersist
import com.hippo.ehviewer.library.browseUseGrid
import com.hippo.ehviewer.library.naturalCompare
import com.hippo.ehviewer.ui.main.SquareGridMode
import com.hippo.ehviewer.ui.showBriefToast
import kotlinx.coroutines.launch

/** Folder-view UI sort field ([Settings.browseSortMode]). Separate from [LibrarySortMode]. */
enum class BrowseSortMode(val prefValue: Int) {
    Name(0),
    Date(1),
    Size(2),
    ;

    companion object {
        fun fromPref(value: Int): BrowseSortMode = when (value) {
            Date.prefValue -> Date
            Size.prefValue -> Size
            else -> Name
        }
    }
}

internal fun browseVirtualSortStart(
    name: String,
    virtual: Boolean,
    virtualOnTop: Boolean,
): Int = if (!virtualOnTop && virtual && name.startsWith('@')) 1 else 0

/**
 * UI-only folder listing order. Listing / scan / thumbs / open-gallery keep name order.
 */
fun <T> Iterable<T>.sortedForBrowseFolderUi(
    mode: BrowseSortMode,
    ascending: Boolean,
    nameOf: (T) -> String,
    dateOf: (T) -> Long,
    sizeOf: (T) -> Long = { 0L },
    virtualOnTop: Boolean = true,
    isVirtual: (T) -> Boolean = { false },
    pinToFront: (T) -> Boolean = { false },
): List<T> {
    val nameCmp = Comparator<T> { a, b ->
        val rawA = nameOf(a)
        val rawB = nameOf(b)
        val startA = browseVirtualSortStart(rawA, isVirtual(a), virtualOnTop)
        val startB = browseVirtualSortStart(rawB, isVirtual(b), virtualOnTop)
        val byKey = naturalCompare(rawA, rawB, startA, startB)
        if (byKey != 0) byKey else naturalCompare(rawA, rawB)
    }
    val cmp = when (mode) {
        BrowseSortMode.Name -> nameCmp
        BrowseSortMode.Date -> Comparator { a, b ->
            val byDate = dateOf(a).compareTo(dateOf(b))
            if (byDate != 0) byDate else nameCmp.compare(a, b)
        }
        BrowseSortMode.Size -> Comparator { a, b ->
            val bySize = sizeOf(a).compareTo(sizeOf(b))
            if (bySize != 0) bySize else nameCmp.compare(a, b)
        }
    }
    val sorted = sortedWith(if (ascending) cmp else cmp.reversed())
    if (sorted.size < 2) return sorted
    val (pinned, rest) = sorted.partition(pinToFront)
    return if (pinned.isEmpty()) sorted else pinned + rest
}

/**
 * Photo-grid page order. Name is the open order. Date/Size are visit-only overrides:
 * it does not follow [Settings.browseSortMode]. No modified times keeps name order.
 */
fun <T> Iterable<T>.sortedPhotoGridPages(
    mode: BrowseSortMode,
    ascending: Boolean,
    nameOf: (T) -> String,
    dateOf: (T) -> Long,
    sizeOf: (T) -> Long = { 0L },
): List<T> {
    val named = sortedWith { a, b -> naturalCompare(nameOf(a), nameOf(b)) }
    if (mode == BrowseSortMode.Size) {
        return named.sortedForBrowseFolderUi(mode, ascending, nameOf, dateOf, sizeOf)
    }
    if (mode != BrowseSortMode.Date) {
        return if (ascending) named else named.asReversed()
    }
    if (named.none { dateOf(it) > 0L }) return named
    return named.sortedForBrowseFolderUi(BrowseSortMode.Date, ascending, nameOf, dateOf)
}

/** Changes when photo-grid page order changes, so progress scroll runs again. */
fun photoGridProgressOrderKey(
    mode: BrowseSortMode,
    ascending: Boolean,
    names: List<String>,
): Int {
    var hash = mode.ordinal * 2 + if (ascending) 1 else 0
    for (name in names) hash = 31 * hash + name.hashCode()
    return hash
}

/** In-memory sort for the current photo grid. */
class PhotoGridSortControls(
    val mode: BrowseSortMode,
    val ascending: Boolean,
    val onSelect: (BrowseSortMode) -> Unit,
    /** Visit-only. Photo grid still opens as a grid; List does not write [Settings.listMode]. */
    val useList: Boolean,
    val onUseList: (Boolean) -> Unit,
)

@Composable
fun rememberPhotoGridSort(folderKey: Any?, startWithDateSort: Boolean = false): PhotoGridSortControls {
    var mode by remember(folderKey, startWithDateSort) {
        mutableStateOf(if (startWithDateSort) BrowseSortMode.Date else BrowseSortMode.Name)
    }
    var ascending by remember(folderKey, startWithDateSort) {
        mutableStateOf(!startWithDateSort)
    }
    var useList by remember(folderKey) { mutableStateOf(false) }
    return PhotoGridSortControls(
        mode = mode,
        ascending = ascending,
        onSelect = { selected ->
            if (selected == mode) {
                ascending = !ascending
            } else {
                mode = selected
                ascending = selected != BrowseSortMode.Date
            }
        },
        useList = useList,
        onUseList = { useList = it },
    )
}

/**
 * Effective content filter for [folder]: own persist, inherited persist, RAM override,
 * or the global pref.
 */
@Composable
fun rememberEffectiveBrowseContentMode(
    folder: BrowseFolderId?,
    skipAncestorKeys: Set<String> = emptySet(),
): BrowseContentMode {
    val persistRev by BrowseModePersist.revision.collectAsState()
    val persistModes by Settings.persistBrowseModes.collectAsState()
    val globalPref by Settings.browseContentMode.collectAsState()
    return remember(folder, persistRev, persistModes, globalPref, skipAncestorKeys) {
        BrowseModePersist.effective(folder, skipAncestorKeys)
            ?: BrowseContentMode.fromPref(globalPref)
    }
}

@Composable
private fun rememberBrowseLayoutMatch(folder: BrowseFolderId?, skipAncestorKeys: Set<String>): BrowseModeMatch<Int>? {
    val revision by BrowseLayoutPersist.revision.collectAsState()
    val saved by Settings.persistBrowseLayouts.collectAsState()
    return remember(folder, skipAncestorKeys, revision, saved) {
        folder?.let { BrowseLayoutPersist.resolve(it, skipAncestorKeys) }
    }
}

@Composable
internal fun rememberEffectiveBrowseLayout(folder: BrowseFolderId?, skipAncestorKeys: Set<String> = emptySet()): Int {
    val defaultLayout by Settings.listMode.collectAsState()
    return rememberBrowseLayoutMatch(folder, skipAncestorKeys)?.effective ?: defaultLayout
}

@Composable
internal fun BrowseTogglePersist.rememberEffective(
    folder: BrowseFolderId?,
    skipAncestorKeys: Set<String> = emptySet(),
): Boolean {
    val rev by revision.collectAsState()
    val saved by locks.collectAsState()
    val default by global.collectAsState()
    return remember(folder, skipAncestorKeys, rev, saved, default) {
        effective(folder, skipAncestorKeys)
    }
}

@Composable
fun rememberEffectiveSquareGridMode(
    folder: BrowseFolderId?,
    skipAncestorKeys: Set<String> = emptySet(),
): SquareGridMode {
    val revision by BrowseSquareGridPersist.revision.collectAsState()
    val saved by Settings.persistSquareGrid.collectAsState()
    val global by Settings.squareGrid.collectAsState()
    return remember(folder, skipAncestorKeys, revision, saved, global) {
        BrowseSquareGridPersist.effective(folder, skipAncestorKeys)
    }
}

@Composable
fun rememberSquareGridLockedOff(
    folder: BrowseFolderId?,
    skipAncestorKeys: Set<String> = emptySet(),
): Boolean {
    val revision by BrowseSquareGridPersist.revision.collectAsState()
    val saved by Settings.persistSquareGrid.collectAsState()
    return remember(folder, skipAncestorKeys, revision, saved) {
        BrowseSquareGridPersist.isLockedOff(folder, skipAncestorKeys)
    }
}

internal class BrowseFilterPreview {
    var explicitMode by mutableStateOf<BrowseContentMode?>(null)
    var mode by mutableStateOf<BrowseContentMode?>(null)
    var hiddenFiles by mutableStateOf<Boolean?>(null)
    var virtualGalleries by mutableStateOf<Boolean?>(null)
}

/**
 * View-mode control for folder browsers: content filter, list/grid layout,
 * Name/Date UI sort (separate from Library), and display toggles.
 *
 * - **Tap** the icon → open this menu.
 * - **Long-press** the icon → toggle list ↔ grid.
 *
 * [folder] is the current directory identity. Null (root picker / Library / History)
 * disables per-folder persistence for content filters and layouts.
 * [hideContentModes] hides Media/Galleries/Video/Document/Folder for [BrowseVirtualKind] layers
 * (RPC share list, photo grid, mixed zip folder) — virtual listings, not regular folder-view mode.
 */
@Composable
internal fun BrowseViewModeMenu(
    filterPreview: BrowseFilterPreview,
    modifier: Modifier = Modifier,
    folder: BrowseFolderId? = null,
    /** Virtual folder layers still inherit this setting from their real path. */
    virtualGalleriesFolder: BrowseFolderId? = folder,
    /** History controls also apply to photo grids, which have no content-mode persistence. */
    historyFolder: BrowseFolderId? = virtualGalleriesFolder,
    skipAncestorKeys: Set<String> = emptySet(),
    hideContentModes: Boolean = false,
    /**
     * Temporary content-mode override for the current folder (e.g. auto-fallback to Folder
     * when the active filter hides every file). A clock identifies a temporary Folder fallback.
     */
    tempContentMode: BrowseContentMode? = null,
    /**
     * Photo-grid sort. When set, those rows do not write [Settings.browseSortMode].
     * Leaving the grid drops the override, so the next open is name order again.
     */
    ephemeralSort: BrowseSortMode? = null,
    ephemeralAscending: Boolean = true,
    onEphemeralSort: ((BrowseSortMode) -> Unit)? = null,
    /** Photo-grid List/Grid. Null uses [Settings.listMode]. True shows list for this visit. */
    ephemeralUseList: Boolean? = null,
    onEphemeralLayout: ((Boolean) -> Unit)? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    val toastScope = rememberCoroutineScope()
    val globalLayout by Settings.listMode.collectAsState()
    val layoutMatch = rememberBrowseLayoutMatch(folder, skipAncestorKeys)
    val listMode = layoutMatch?.effective ?: globalLayout
    val persistRev by BrowseModePersist.revision.collectAsState()
    val persistModes by Settings.persistBrowseModes.collectAsState()
    var contentModePref by Settings.browseContentMode.asMutableState()
    val match = remember(folder, persistRev, persistModes, skipAncestorKeys) {
        folder?.let { BrowseModePersist.resolve(it, skipAncestorKeys) }
    }
    val realContentMode = match?.effective ?: BrowseContentMode.fromPref(contentModePref)
    val selectedMode = filterPreview.mode ?: realContentMode
    val contentMode = tempContentMode ?: selectedMode
    val folderFallback = tempContentMode == BrowseContentMode.Folder && selectedMode != BrowseContentMode.Folder

    // Preview an unlocked choice in this folder until the user locks it or closes the menu.
    fun dismissMenu() {
        filterPreview.mode?.let { BrowseModePersist.tap(folder, it, skipAncestorKeys) }
        filterPreview.mode = null
        filterPreview.virtualGalleries?.let { Settings.browseShowVirtualGalleries.value = it }
        filterPreview.virtualGalleries = null
        filterPreview.hiddenFiles?.let { Settings.browseShowHiddenFiles.value = it }
        filterPreview.hiddenFiles = null
        expanded = false
    }
    val showContentModeLock = (tempContentMode == null || folderFallback) && match?.showLock == true
    val squareGridMode = rememberEffectiveSquareGridMode(virtualGalleriesFolder, skipAncestorKeys)
    val squareGridRevision by BrowseSquareGridPersist.revision.collectAsState()
    val squareGridSaved by Settings.persistSquareGrid.collectAsState()
    val squareGridMatch = remember(virtualGalleriesFolder, skipAncestorKeys, squareGridRevision, squareGridSaved, squareGridMode) {
        virtualGalleriesFolder?.let { BrowseSquareGridPersist.resolve(it, skipAncestorKeys) }
    }
    val squareGridLockedOff = squareGridMatch?.effective == SquareGridMode.Off
    val useGrid = if (onEphemeralLayout != null) {
        ephemeralUseList != true
    } else {
        browseUseGrid(listMode, contentMode, BrowseVirtualKind.None, squareGridLockedOff)
    }
    var browseSortModePref by Settings.browseSortMode.asMutableState()
    var browseSortAscending by Settings.browseSortAscending.asMutableState()
    val browseSortMode = BrowseSortMode.fromPref(browseSortModePref)
    var browseZipAsDir by Settings.browseZipAsDir.asMutableState()
    var showSmallGalleries by Settings.browseShowSmallGalleries.asMutableState()
    val showHiddenFiles = filterPreview.hiddenFiles ?: BrowseHiddenFilesPersist.rememberEffective(virtualGalleriesFolder, skipAncestorKeys)
    val savedVirtualGalleries = BrowseVirtualGalleryPersist.rememberEffective(virtualGalleriesFolder, skipAncestorKeys)
    val showVirtualGalleries = filterPreview.virtualGalleries ?: savedVirtualGalleries
    var quickButtons by Settings.browseQuickButtons.asMutableState()
    var scrollingNames by Settings.browseScrollingNames.asMutableState()
    var favoritesOnTop by Settings.browseFavoritesOnTop.asMutableState()
    var photoGridMode by Settings.photoGridMode.asMutableState()
    var browseRecentOpen by Settings.browseRecentOpen.asMutableState()
    var browseRecentExpanded by Settings.browseRecentExpanded.asMutableState()
    val historyHideFolders by Settings.historyHideFolders.collectAsState()
    val historyHideMode = remember(historyFolder, historyHideFolders) {
        historyFolder?.let { HistoryHidePersist.effective(it) } ?: HistoryHideMode.Off
    }
    val haptic = LocalHapticFeedback.current

    var tagSort by Settings.musicTagSort.asMutableState()
    val musicSort = contentMode == BrowseContentMode.Music && !hideContentModes && onEphemeralSort == null
    val sortMode = if (musicSort && tagSort != 0) null else ephemeralSort ?: browseSortMode
    val sortAscending = if (onEphemeralSort != null) ephemeralAscending else browseSortAscending

    fun selectBrowseSort(mode: BrowseSortMode) {
        if (onEphemeralSort != null) {
            onEphemeralSort(mode)
            return
        }
        if (musicSort) tagSort = 0
        if (sortMode == mode) {
            browseSortAscending = !browseSortAscending
        } else {
            browseSortModePref = mode.prefValue
        }
    }

    Box(modifier) {
        // IconButton has no onLongClick; match its 48dp target with combinedClickable.
        Box(
            modifier = Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .combinedClickable(
                    onClick = { expanded = true },
                    onLongClick = {
                        if (onEphemeralLayout != null) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onEphemeralLayout(ephemeralUseList != true)
                            return@combinedClickable
                        }
                        if (contentMode.forceList) return@combinedClickable
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        BrowseLayoutPersist.tap(folder, if (listMode == 0) 1 else 0, skipAncestorKeys)
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            val icon = if (useGrid) Icons.Default.GridView else Icons.AutoMirrored.Filled.ViewList
            Icon(
                imageVector = icon,
                contentDescription = stringResource(R.string.browse_view_mode),
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = ::dismissMenu,
        ) {
            var tappedMode by remember(expanded, folder) { mutableStateOf<BrowseContentMode?>(null) }
            if (!hideContentModes) {
                @Composable
                fun ModeItem(mode: BrowseContentMode, label: Int) {
                    ContentModeItem(
                        label = stringResource(label),
                        mark = when {
                            folderFallback && mode == BrowseContentMode.Folder -> ModeMark.Clock
                            mode != (if (folderFallback) selectedMode else contentMode) -> ModeMark.None
                            showContentModeLock -> ModeMark.Lock
                            tappedMode == mode -> ModeMark.OpenLock
                            else -> ModeMark.Tick
                        },
                        onClick = {
                            filterPreview.explicitMode = mode
                            if (folder != null) tappedMode = mode
                            if (folder != null && match == null) {
                                filterPreview.mode = mode
                            } else {
                                BrowseModePersist.tap(folder, mode, skipAncestorKeys)
                            }
                        },
                        onToggleLock = folder?.let { id ->
                            {
                                tappedMode = mode
                                filterPreview.explicitMode = mode
                                filterPreview.mode = null
                                val locked = BrowseModePersist.longPress(id, mode, skipAncestorKeys)
                                if (locked && mode == BrowseContentMode.Music) {
                                    BrowseVirtualGalleryPersist.setLock(id, showVirtualGalleries)
                                    filterPreview.virtualGalleries = null
                                }
                            }
                        },
                    )
                }
                ModeItem(BrowseContentMode.Auto, R.string.browse_mode_auto)
                ModeItem(BrowseContentMode.Media, R.string.browse_mode_media)
                ModeItem(BrowseContentMode.Galleries, R.string.browse_mode_galleries)
                ModeItem(BrowseContentMode.Music, com.hippo.ehviewer.R.string.music_title)
                ModeItem(BrowseContentMode.Video, R.string.browse_mode_video)
                ModeItem(BrowseContentMode.Document, R.string.browse_mode_document)
                ModeItem(BrowseContentMode.Folder, R.string.browse_mode_folder)
                HorizontalDivider()
            }
            @Composable
            fun LayoutItem(layout: Int, label: Int) {
                val grid = layout == 1
                ContentModeItem(
                    label = stringResource(label),
                    mark = when {
                        layoutMatch?.showLock == true && layoutMatch.saved == layout -> ModeMark.Lock
                        useGrid == grid -> ModeMark.Tick
                        else -> ModeMark.None
                    },
                    onClick = {
                        if (onEphemeralLayout != null) {
                            onEphemeralLayout(!grid)
                        } else {
                            BrowseLayoutPersist.tap(folder, layout, skipAncestorKeys)
                        }
                        dismissMenu()
                    },
                    onToggleLock = folder?.takeIf { onEphemeralLayout == null }?.let { id ->
                        { BrowseLayoutPersist.longPress(id, layout, skipAncestorKeys) }
                    },
                )
            }
            LayoutItem(0, R.string.browse_layout_list)
            LayoutItem(1, R.string.browse_layout_grid)
            if (virtualGalleriesFolder != null) {
                ContentModeItem(
                    label = stringResource(R.string.browse_book_cover),
                    mark = when {
                        squareGridMatch?.showLock == true -> ModeMark.Lock
                        squareGridMode != SquareGridMode.All -> ModeMark.Tick
                        else -> ModeMark.None
                    },
                    onClick = { BrowseSquareGridPersist.toggleLock(virtualGalleriesFolder, skipAncestorKeys) },
                    onToggleLock = { BrowseSquareGridPersist.toggleLock(virtualGalleriesFolder, skipAncestorKeys) },
                    onLongClick = { BrowseSquareGridPersist.toggleGlobal() },
                )
            }
            // Under List/Grid: folder sort with ↑↓ (separate from Library sort).
            SortMenuItem(
                label = stringResource(R.string.library_sort_name),
                selected = sortMode == BrowseSortMode.Name,
                ascending = sortAscending,
                onClick = { selectBrowseSort(BrowseSortMode.Name) },
            )
            if (musicSort) {
                @Composable
                fun TagSortItem(label: Int, field: Int) {
                    SortMenuItem(
                        label = stringResource(label),
                        selected = kotlin.math.abs(tagSort) == field,
                        ascending = tagSort > 0,
                        onClick = { tagSort = if (tagSort == field) -field else field },
                    )
                }
                TagSortItem(com.hippo.ehviewer.R.string.music_sort_artist, 1)
                TagSortItem(com.hippo.ehviewer.R.string.music_sort_year, 2)
            }
            SortMenuItem(
                label = stringResource(R.string.library_sort_date),
                selected = sortMode == BrowseSortMode.Date,
                ascending = sortAscending,
                onClick = { selectBrowseSort(BrowseSortMode.Date) },
            )
            SortMenuItem(
                label = stringResource(R.string.key_size),
                selected = sortMode == BrowseSortMode.Size,
                ascending = sortAscending,
                onClick = { selectBrowseSort(BrowseSortMode.Size) },
            )
            // Tap shows or hides Recent and does not change the lock.
            // Long-press sets the default for a newly opened folder: lock = full list, tick = preview rows.
            LockableMenuItem(
                label = stringResource(R.string.library_sort_last_open),
                checked = browseRecentOpen,
                locked = browseRecentExpanded,
                onClick = { browseRecentOpen = !browseRecentOpen },
                onToggleLock = {
                    if (!browseRecentOpen || !browseRecentExpanded) {
                        browseRecentOpen = true
                        browseRecentExpanded = true
                    } else {
                        browseRecentExpanded = false
                    }
                },
            )
            // Tap: hide this folder's tree from the History screen, still record it.
            // Long-press: lock, do not record. Long-press again returns to hide-but-record.
            if (historyFolder != null) {
                val context = LocalContext.current
                LockableMenuItem(
                    label = stringResource(R.string.browse_menu_hide_from_history),
                    checked = historyHideMode != HistoryHideMode.Off,
                    locked = historyHideMode == HistoryHideMode.NoRecord,
                    onClick = { HistoryHidePersist.tap(historyFolder) },
                    onToggleLock = {
                        val locking = HistoryHidePersist.effective(historyFolder) != HistoryHideMode.NoRecord
                        HistoryHidePersist.longPress(historyFolder)
                        if (locking) {
                            toastScope.launch { context.showBriefToast(context.getString(R.string.browse_history_locked)) }
                        }
                    },
                )
            }
            HorizontalDivider()
            ToggleMenuItem(
                label = stringResource(R.string.browse_menu_photo_grid),
                checked = photoGridMode,
                onClick = { photoGridMode = !photoGridMode },
            )
            ToggleMenuItem(
                label = stringResource(R.string.browse_menu_zip_as_dir),
                checked = browseZipAsDir,
                onClick = { browseZipAsDir = !browseZipAsDir },
            )
            ToggleMenuItem(
                label = stringResource(com.hippo.ehviewer.R.string.library_quick_buttons),
                checked = quickButtons,
                onClick = { quickButtons = !quickButtons },
            )
            ToggleMenuItem(
                label = stringResource(R.string.browse_menu_scrolling_names),
                checked = scrollingNames,
                onClick = { scrollingNames = !scrollingNames },
            )
            ToggleMenuItem(
                label = stringResource(R.string.browse_menu_favorites_on_top),
                checked = favoritesOnTop,
                onClick = { favoritesOnTop = !favoritesOnTop },
            )
            ToggleMenuItem(
                label = stringResource(R.string.browse_menu_small_galleries),
                checked = showSmallGalleries,
                onClick = { showSmallGalleries = !showSmallGalleries },
            )
            @Composable
            fun FolderToggle(label: Int, persist: BrowseTogglePersist, enabled: Boolean, preview: (Boolean?) -> Unit) {
                val current = virtualGalleriesFolder
                var tapped by remember(expanded, current) { mutableStateOf(false) }
                val revision by persist.revision.collectAsState()
                val locks by persist.locks.collectAsState()
                val lock = remember(current, skipAncestorKeys, revision, locks) {
                    current?.let { persist.resolve(it, skipAncestorKeys) }
                }
                ContentModeItem(
                    label = stringResource(label),
                    mark = when {
                        lock?.showLock == true -> ModeMark.Lock
                        !enabled -> ModeMark.None
                        tapped -> ModeMark.OpenLock
                        else -> ModeMark.Tick
                    },
                    onClick = {
                        tapped = current != null
                        if (current != null && lock == null) {
                            preview(!enabled)
                        } else {
                            persist.tap(current, skipAncestorKeys)
                        }
                    },
                    onToggleLock = current?.let { folderId ->
                        {
                            tapped = true
                            persist.setLock(folderId, if (lock?.showLock == true) null else enabled)
                            preview(null)
                        }
                    },
                )
            }
            FolderToggle(R.string.browse_menu_virtual_galleries, BrowseVirtualGalleryPersist, showVirtualGalleries) { filterPreview.virtualGalleries = it }
            FolderToggle(R.string.browse_menu_hidden_files, BrowseHiddenFilesPersist, showHiddenFiles) { filterPreview.hiddenFiles = it }
        }
    }
}

@Composable
internal fun LockableMenuItem(
    label: String,
    checked: Boolean,
    locked: Boolean,
    onClick: () -> Unit,
    onToggleLock: () -> Unit,
    onLongClick: () -> Unit = onToggleLock,
) {
    // Only offer the open lock while editing this row in the current menu.
    var touched by remember(label) { mutableStateOf(false) }
    ContentModeItem(
        label = label,
        mark = when {
            !checked -> ModeMark.None
            locked -> ModeMark.Lock
            touched -> ModeMark.OpenLock
            else -> ModeMark.Tick
        },
        onClick = {
            touched = true
            onClick()
        },
        onToggleLock = {
            touched = true
            onToggleLock()
        },
        onLongClick = {
            touched = true
            onLongClick()
        },
    )
}

private enum class ModeMark { None, Tick, Clock, OpenLock, Lock }

@Composable
private fun ContentModeItem(
    label: String,
    mark: ModeMark,
    onClick: () -> Unit,
    onToggleLock: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = onToggleLock,
) {
    val haptic = LocalHapticFeedback.current
    // Do not use DropdownMenuItem — its clickable consumes the press and
    // long-press on a modifier never fires.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .sizeIn(minWidth = 112.dp, minHeight = 48.dp)
            .combinedClickable(
                interactionSource = null,
                indication = null,
                onClick = onClick,
                onLongClick = onLongClick?.let { longClick ->
                    {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        longClick()
                    }
                },
            )
            .padding(MenuDefaults.DropdownMenuItemContentPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.labelLarge,
        )
        if (onToggleLock != null && (mark == ModeMark.Lock || mark == ModeMark.OpenLock)) {
            val action = if (mark == ModeMark.Lock) R.string.browse_unlock else R.string.browse_lock
            Box(
                modifier = Modifier.size(24.dp).combinedClickable(
                    interactionSource = null,
                    indication = null,
                    onClickLabel = stringResource(action, label),
                    onClick = onToggleLock,
                    onLongClick = onToggleLock,
                ),
            ) {
                MenuMarkSlot(mark)
            }
        } else {
            MenuMarkSlot(mark)
        }
    }
}

/** Name / Date row: selected shows ↑ (asc) or ↓ (desc); retap flips direction. */
@Composable
private fun SortMenuItem(
    label: String,
    selected: Boolean,
    ascending: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .sizeIn(minWidth = 112.dp, minHeight = 48.dp)
            .combinedClickable(onClick = onClick)
            .padding(MenuDefaults.DropdownMenuItemContentPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.labelLarge,
        )
        Box(
            modifier = Modifier.size(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Icon(
                    imageVector = if (ascending) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                    contentDescription = null,
                )
            }
        }
    }
}

/** Toggle that stays open so several settings can be flipped without reopening. */
@Composable
private fun ToggleMenuItem(
    label: String,
    checked: Boolean,
    onClick: () -> Unit,
) {
    ContentModeItem(label, if (checked) ModeMark.Tick else ModeMark.None, onClick)
}

/** Fixed-width trailing slot so menu width does not jump when the tick/lock appears. */
@Composable
private fun MenuMarkSlot(mark: ModeMark) {
    Box(
        modifier = Modifier.size(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        val icon = when (mark) {
            ModeMark.None -> return@Box
            ModeMark.Tick -> Icons.Default.Check
            ModeMark.Clock -> Icons.Default.Schedule
            ModeMark.OpenLock -> Icons.Default.LockOpen
            ModeMark.Lock -> Icons.Default.Lock
        }
        Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp))
    }
}
