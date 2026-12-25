package com.hippo.ehviewer.ui.screen

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ehviewer.core.i18n.R
import com.hippo.ehviewer.library.BrowseEntryRemote
import soup.compose.material.motion.animation.materialSharedAxisXIn
import soup.compose.material.motion.animation.materialSharedAxisXOut
import soup.compose.material.motion.animation.rememberSlideDistance

internal enum class ServerVideoFilter(val label: Int) {
    Series(R.string.plex_shows),
    Movies(R.string.plex_movies),
    Episodes(R.string.plex_episodes),
    Categories(R.string.plex_categories),
}

internal enum class ServerLibrarySort(val mode: BrowseSortMode, val ascending: Boolean, val label: Int) {
    NameAscending(BrowseSortMode.Name, true, R.string.title_asc),
    NameDescending(BrowseSortMode.Name, false, R.string.title_desc),
    ReleaseDescending(BrowseSortMode.Date, false, R.string.plex_release_newest),
    ReleaseAscending(BrowseSortMode.Date, true, R.string.plex_release_oldest),
    AddedDescending(BrowseSortMode.Added, false, R.string.added_time_desc),
    AddedAscending(BrowseSortMode.Added, true, R.string.added_time_asc),
    ;

    fun <T : BrowseEntryRemote> order(entries: List<T>): List<T> = entries.sortedForBrowseFolderUi(
        mode,
        ascending,
        nameOf = { it.name },
        dateOf = { it.lastModifiedMs },
    )
}

internal val BrowseEntryRemote.serverGenres: List<String>
    get() = when (this) {
        is BrowseEntryRemote.Directory -> plexMetadata?.genres.orEmpty()
        is BrowseEntryRemote.VideoFile -> plexMetadata?.genres.orEmpty()
        else -> emptyList()
    }

@Composable
internal fun ServerLibraryActions(
    sort: ServerLibrarySort,
    onSort: (ServerLibrarySort) -> Unit,
    onRefresh: () -> Unit,
) {
    var sortOpen by remember { mutableStateOf(false) }
    var overflowOpen by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { sortOpen = true }, modifier = Modifier.size(40.dp)) {
            Icon(Icons.AutoMirrored.Filled.Sort, stringResource(R.string.sort_by))
        }
        DropdownMenu(expanded = sortOpen, onDismissRequest = { sortOpen = false }) {
            for (choice in ServerLibrarySort.entries) {
                DropdownMenuItem(
                    text = { Text(stringResource(choice.label)) },
                    trailingIcon = if (choice == sort) ({ Icon(Icons.Default.Check, null) }) else null,
                    onClick = {
                        sortOpen = false
                        onSort(choice)
                    },
                )
            }
        }
    }
    Box {
        IconButton(onClick = { overflowOpen = true }, modifier = Modifier.size(40.dp)) {
            Icon(Icons.Default.MoreVert, stringResource(R.string.browse_item_more))
        }
        DropdownMenu(expanded = overflowOpen, onDismissRequest = { overflowOpen = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.refresh)) },
                onClick = {
                    overflowOpen = false
                    onRefresh()
                },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ServerBrowserRefreshBox(
    musicTransition: MutableTransitionState<Boolean>?,
    forward: Boolean,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    PullToRefreshBox(isRefreshing, onRefresh, modifier) {
        if (musicTransition == null) {
            content()
        } else {
            val distance = rememberSlideDistance()
            AnimatedVisibility(
                visibleState = musicTransition,
                enter = materialSharedAxisXIn(forward, distance),
                exit = materialSharedAxisXOut(forward, distance),
            ) {
                content()
            }
        }
    }
}
