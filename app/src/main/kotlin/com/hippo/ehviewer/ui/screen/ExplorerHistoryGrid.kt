package com.hippo.ehviewer.ui.screen

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.ehviewer.core.database.model.GalleryEntity
import com.ehviewer.core.ui.component.FastScrollLazyVerticalGrid
import com.ehviewer.core.ui.icons.EhIcons
import com.ehviewer.core.ui.icons.big.History
import com.ehviewer.core.ui.util.thenIf
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.library.HistoryListingMode
import com.hippo.ehviewer.ui.LocalSnackBarHostState
import com.hippo.ehviewer.ui.MainActivity
import com.hippo.ehviewer.ui.main.GalleryGridDefaults
import com.hippo.ehviewer.ui.main.HistoryGridItem
import com.hippo.ehviewer.ui.main.hiddenBadge
import com.hippo.ehviewer.webdav.isMediaServer
import com.hippo.ehviewer.webdav.isNavidrome
import com.hippo.ehviewer.webdav.isOpds
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

@OptIn(ExperimentalCoroutinesApi::class)
@Composable
internal fun ExplorerHistoryGrid(
    sources: ExplorerSources?,
    navigator: DestinationsNavigator,
    tablet: Boolean,
    onNavigated: () -> Unit,
) {
    val context = LocalContext.current
    val activity = context as? MainActivity ?: return
    val snackbarHostState = LocalSnackBarHostState.current
    val scope = rememberCoroutineScope()
    val webDav = sources?.webDav.orEmpty()
    val catalogSources = remember(webDav) {
        webDav.filter { it.isOpds || it.isMediaServer }.associateBy { it.id }
    }
    val catalogs = remember(catalogSources) {
        catalogSources.mapValues { (_, source) ->
            when {
                source.isOpds -> HistorySection.Opds
                source.isNavidrome -> HistorySection.Music
                else -> HistorySection.Plex
            }
        }
    }
    val historySectionPref by Settings.historySection.collectAsState()
    val requestedSection = HistorySection.fromPref(historySectionPref)
    val historySection = if (requestedSection in listOf(HistorySection.Opds, HistorySection.Plex) && requestedSection !in catalogs.values) {
        HistorySection.Media
    } else {
        requestedSection
    }
    val defaultMask by Settings.historyDefaultFilter.collectAsState()
    val historyListingPref by Settings.historyListingMode.collectAsState()
    val listingMode = HistoryListingMode.fromPref(historyListingPref)
    val pageSize by Settings.historyPageSize.collectAsState()
    val limits = remember(pageSize) { MutableStateFlow(pageSize) }
    val window by remember(limits) {
        historyWindows(EhDB.historyFolderPins, limits, EhDB::historyFiles)
            .flatMapLatest { page ->
                visibleHistoryRows(page.rows).map { page.copy(rows = it) }
            }
            .flowOn(Dispatchers.Default)
    }.collectAsState(initial = null)
    val historySource = window?.rows ?: HistoryListMemory.source<GalleryEntity>()
    LaunchedEffect(window) {
        window?.let { HistoryListMemory.store(it.rows) }
    }
    val hiddenIndicators = rememberHiddenHistoryIndicators(historySource)
    val historyKey = HistoryListKey(
        catalogs = catalogs,
        defaultMask = defaultMask,
        keyword = "",
        section = historySection,
        listingMode = if (listingMode == HistoryListingMode.Omni) HistoryListingMode.Pdf else listingMode,
    )
    val sourceReady = window != null || historySource.isNotEmpty()
    var lastSnapshot by remember {
        mutableStateOf(if (sourceReady) HistoryListMemory.display(historySource, historyKey) else null)
    }
    val cached = if (sourceReady) HistoryListMemory.peek(historySource, historyKey) else null
    val snapshot = cached ?: lastSnapshot
    LaunchedEffect(historySource, historyKey, sourceReady) {
        if (!sourceReady) return@LaunchedEffect
        lastSnapshot = cached ?: withContext(Dispatchers.Default) {
            HistoryListMemory.prepare(historySource, historyKey)
        }
    }
    val directoryItems = snapshot?.directories.orEmpty()
    val historyItems = snapshot?.shownFiles.orEmpty()
    val showPages by Settings.showGalleryPages.collectAsState()
    val showProgress by Settings.showReadingProgress.collectAsState()
    val animateItems by Settings.animateItems.collectAsState()
    val filterScroll = rememberScrollState()
    val gridState = remember(historySection) { LazyGridState() }
    val panelCell = GalleryGridDefaults.cellSize() * if (tablet) 0.6f else 0.8f
    val inset = GalleryGridDefaults.margin()

    LaunchedEffect(gridState, window?.hasMore, historyItems.size, pageSize) {
        if (window?.hasMore != true) return@LaunchedEffect
        snapshotFlow {
            val lastVisible = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            val total = gridState.layoutInfo.totalItemsCount
            total > 0 && lastVisible >= total - 8
        }.distinctUntilChanged().collect { nearEnd ->
            if (nearEnd && window?.hasMore == true) {
                limits.value += pageSize
            }
        }
    }

    fun openEntry(info: GalleryEntity) {
        with(navigator) {
            with(scope) {
                with(snackbarHostState) {
                    with(activity) {
                        openHistoryRecord(context, info)
                    }
                }
            }
        }
        onNavigated()
    }

    fun openFolder(info: GalleryEntity) {
        with(navigator) {
            with(scope) {
                with(snackbarHostState) {
                    with(activity) {
                        openFolderFromHistory(context, info)
                    }
                }
            }
        }
        onNavigated()
    }

    val sections = remember(catalogs) {
        HistorySection.entries.filter { section ->
            (section != HistorySection.Opds && section != HistorySection.Plex) || section in catalogs.values
        }
    }

    Column(Modifier.fillMaxSize()) {
        BrowseFilterButtons(
            choices = sections,
            active = historySection,
            label = HistorySection::label,
            select = { Settings.historySection.value = it.prefValue },
            scroll = filterScroll,
        )
        if (directoryItems.isEmpty() && historyItems.isEmpty() && window?.hasMore == false) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = EhIcons.Big.Default.History,
                    contentDescription = null,
                    modifier = Modifier.padding(16.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        } else {
            FastScrollLazyVerticalGrid(
                columns = GridCells.Adaptive(panelCell),
                state = gridState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = inset, top = 4.dp, end = inset, bottom = inset),
                verticalArrangement = GalleryGridDefaults.spacedBy(),
                horizontalArrangement = GalleryGridDefaults.spacedBy(),
            ) {
                if (directoryItems.isNotEmpty()) {
                    items(directoryItems, key = { "dir-${it.gid}" }) { info ->
                        HistoryGridItem(
                            info = info,
                            onClick = { openEntry(info) },
                            onCaptionLongClick = { openFolder(info) },
                            showPages = showPages,
                            showProgress = showProgress,
                            modifier = Modifier.thenIf(animateItems) { animateItem() }.hiddenBadge(info.gid in hiddenIndicators, grid = true),
                            catalog = catalogs[info.historyWebDavSourceId()],
                            catalogIcon = catalogSources[info.historyWebDavSourceId()]?.sourceIcon(),
                        )
                    }
                    if (historyItems.isNotEmpty()) {
                        item(key = "dir-spacer", span = { GridItemSpan(maxLineSpan) }) {
                            Box(Modifier.padding(vertical = 2.dp))
                        }
                    }
                }
                items(historyItems, key = { it.gid }) { info ->
                    HistoryGridItem(
                        info = info,
                        onClick = { openEntry(info) },
                        onCaptionLongClick = { openFolder(info) },
                        showPages = showPages,
                        showProgress = showProgress,
                        modifier = Modifier.thenIf(animateItems) { animateItem() }.hiddenBadge(info.gid in hiddenIndicators, grid = true),
                        catalog = catalogs[info.historyWebDavSourceId()],
                        catalogIcon = catalogSources[info.historyWebDavSourceId()]?.sourceIcon(),
                    )
                }
            }
        }
    }
}
