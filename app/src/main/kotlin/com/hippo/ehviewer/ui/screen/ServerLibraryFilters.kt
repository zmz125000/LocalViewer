package com.hippo.ehviewer.ui.screen

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ehviewer.core.i18n.R
import com.ehviewer.core.preferences.edit
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.library.BrowseEntryRemote
import com.hippo.ehviewer.library.serverLibraryIdentity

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
    LastPlayedDescending(BrowseSortMode.LastPlayed, false, R.string.server_last_played_newest),
    LastPlayedAscending(BrowseSortMode.LastPlayed, true, R.string.server_last_played_oldest),
    ;

    fun <T : BrowseEntryRemote> order(entries: List<T>): List<T> = entries.sortedForBrowseFolderUi(
        mode,
        ascending,
        nameOf = { it.name },
        dateOf = { it.lastModifiedMs },
    )
}

@Composable
internal fun rememberServerLibrarySort(sourceId: Long, path: String?, episodes: Boolean = false): Pair<ServerLibrarySort, (ServerLibrarySort) -> Unit> {
    val (selection, save) = rememberStoredServerLibrarySort(sourceId, path, if (episodes) "episodes" else "titles")
    val default = if (episodes) ServerLibrarySort.ReleaseDescending else ServerLibrarySort.NameAscending
    val current = ServerLibrarySort.entries.firstOrNull { it.name == selection } ?: default
    return current to { sort -> save(sort.name) }
}

@Composable
internal fun rememberServerLibraryFolderSort(sourceId: Long, path: String?): Pair<Int?, (Int) -> Unit> {
    val (selection, save) = rememberStoredServerLibrarySort(sourceId, path, "folder")
    return selection?.toIntOrNull() to { order -> save(order.toString()) }
}

@Composable
private fun rememberStoredServerLibrarySort(sourceId: Long, path: String?, slot: String): Pair<String?, (String) -> Unit> {
    val key = path?.let(::serverLibraryIdentity)?.let { "$sourceId/$it/$slot=" }
    val settings by Settings.serverLibrarySorts.collectAsState()
    val selection = key?.let { prefix -> settings.firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix) }
    return selection to { sort ->
        if (key != null) {
            Settings.edit { prefs ->
                prefs[serverLibrarySorts] = prefs[serverLibrarySorts].filterNot { it.startsWith(key) }.toSet() + (key + sort)
            }
        }
    }
}

internal val BrowseEntryRemote.serverGenres: List<String>
    get() = when (this) {
        is BrowseEntryRemote.Directory -> plexMetadata?.genres.orEmpty()
        is BrowseEntryRemote.VideoFile -> plexMetadata?.genres.orEmpty()
        else -> emptyList()
    }

@Composable
internal fun ServerLibrarySortMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    sort: ServerLibrarySort,
    onSort: (ServerLibrarySort) -> Unit,
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        for (choice in ServerLibrarySort.entries) {
            DropdownMenuItem(
                text = { Text(stringResource(choice.label)) },
                trailingIcon = if (choice == sort) ({ Icon(Icons.Default.Check, null) }) else null,
                onClick = {
                    onDismiss()
                    onSort(choice)
                },
            )
        }
    }
}

@Composable
internal fun ServerLibrarySortButton(
    sort: ServerLibrarySort,
    onSort: (ServerLibrarySort) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }, modifier = Modifier.size(40.dp)) {
            Icon(Icons.Default.SwapVert, stringResource(R.string.sort_by))
        }
        ServerLibrarySortMenu(expanded, { expanded = false }, sort, onSort)
    }
}
