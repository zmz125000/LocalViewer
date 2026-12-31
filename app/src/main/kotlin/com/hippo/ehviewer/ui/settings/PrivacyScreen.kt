package com.hippo.ehviewer.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.ehviewer.core.i18n.R
import com.ehviewer.core.util.launch
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.EhApplication.Companion.searchDatabase
import com.hippo.ehviewer.EhApplication.Companion.thumbCache
import com.hippo.ehviewer.EhApplication.Companion.thumbMemoryCache
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.asMutableState
import com.hippo.ehviewer.library.BrowseModePersist
import com.hippo.ehviewer.library.LocalLibrary
import com.hippo.ehviewer.library.NetworkFolderIndexCache
import com.hippo.ehviewer.ui.Screen
import com.hippo.ehviewer.ui.externalOpen
import com.hippo.ehviewer.ui.isAuthenticationSupported
import com.hippo.ehviewer.ui.main.HttpShare
import com.hippo.ehviewer.ui.main.NavigationIcon
import com.hippo.ehviewer.ui.main.UploadTransfers
import com.hippo.ehviewer.ui.main.shareToUpload
import com.hippo.ehviewer.ui.screen.HistorySection
import com.hippo.ehviewer.ui.screen.adaptiveTopAppBarColors
import com.hippo.ehviewer.ui.tools.observed
import com.hippo.ehviewer.util.AppConfig
import com.hippo.ehviewer.util.ArchivePasswordStore
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import moe.tarsin.snackbar

@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.PrivacyScreen(navigator: DestinationsNavigator) = Screen(navigator) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    fun launchSnackbar(message: String) = launch { snackbar(message) }
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(id = R.string.settings_privacy)) },
                windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top),
                colors = adaptiveTopAppBarColors(),
                navigationIcon = { NavigationIcon() },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(rememberScrollState()),
        ) {
            val security = Settings.security.asMutableState()
            SwitchPreference(
                title = stringResource(id = R.string.settings_privacy_require_unlock),
                state = security,
                enabled = isAuthenticationSupported(),
            )
            AnimatedVisibility(visible = security.value) {
                val securityDelay = Settings.securityDelay.asMutableState()
                val summary = if (securityDelay.value == 0) {
                    stringResource(id = R.string.settings_privacy_require_unlock_delay_summary_immediately)
                } else {
                    stringResource(id = R.string.settings_privacy_require_unlock_delay_summary, securityDelay.value)
                }
                IntSliderPreference(
                    maxValue = 30,
                    title = stringResource(id = R.string.settings_privacy_require_unlock_delay),
                    summary = summary,
                    state = securityDelay,
                    enabled = isAuthenticationSupported(),
                )
            }
            SwitchPreference(
                title = stringResource(id = R.string.settings_privacy_secure),
                state = Settings.enabledSecurity.asMutableState(),
            )
            val context = LocalContext.current
            SwitchPreference(
                title = stringResource(com.hippo.ehviewer.R.string.privacy_external_open),
                state = context::externalOpen.observed,
            )
            // Re-read Android's persisted alias state when the upload options panel closes.
            key(UploadTransfers.choosingDestination) {
                SwitchPreference(
                    title = stringResource(R.string.transfer_share_to_upload),
                    state = context::shareToUpload.observed,
                )
            }
            SwitchPreference(
                title = stringResource(R.string.allow_implicit_http_connections),
                summary = stringResource(R.string.allow_implicit_http_connections_summary),
                state = Settings.allowImplicitHttpConnections.asMutableState(),
            )
            val saveHistory = Settings.saveHistory.asMutableState()
            var previousSaveHistory by remember { mutableStateOf(saveHistory.value) }
            SwitchPreference(
                title = stringResource(id = R.string.settings_privacy_save_history),
                state = saveHistory,
            )
            // Nested storage and file-type history toggles.
            AnimatedVisibility(visible = saveHistory.value) {
                Column {
                    SwitchPreference(
                        title = stringResource(R.string.settings_privacy_save_usb_history),
                        state = Settings.saveUsbHistory.asMutableState(),
                    )
                    SwitchPreference(
                        title = stringResource(R.string.settings_privacy_save_sd_card_history),
                        state = Settings.saveSdCardHistory.asMutableState(),
                    )
                    SwitchPreference(
                        title = stringResource(id = R.string.settings_privacy_save_file_history),
                        state = Settings.saveFileHistory.asMutableState(),
                    )
                    SwitchPreference(
                        title = stringResource(id = R.string.settings_privacy_save_video_history),
                        state = Settings.saveVideoHistory.asMutableState(),
                    )
                    SwitchPreference(
                        title = stringResource(R.string.history_network_covers),
                        state = Settings.fetchNetworkHistoryCovers.asMutableState(),
                    )
                    SwitchPreference(
                        title = stringResource(R.string.history_server_covers),
                        state = Settings.fetchPlexHistoryPosters.asMutableState(),
                    )
                    SwitchPreference(
                        title = stringResource(R.string.history_server_recents),
                        state = Settings.fetchPlexHistoryRecents.asMutableState(),
                        enabled = Settings.saveVideoHistory.asMutableState().value && Settings.syncPlexMediaHistory.asMutableState().value,
                    )
                    SwitchPreference(
                        title = stringResource(R.string.media_sync),
                        state = Settings.syncPlexMediaHistory.asMutableState(),
                        enabled = Settings.saveVideoHistory.asMutableState().value,
                    )
                    SwitchPreference(
                        title = stringResource(R.string.music_server_sync),
                        state = Settings.syncPlexMusicHistory.asMutableState(),
                        enabled = Settings.saveFileHistory.asMutableState().value,
                    )
                    SwitchPreference(
                        title = stringResource(id = R.string.settings_privacy_plex_url_warming),
                        state = Settings.plexUrlWarming.asMutableState(),
                    )
                    SwitchPreference(
                        title = stringResource(id = R.string.settings_privacy_save_ebook_history),
                        state = Settings.saveEbookHistory.asMutableState(),
                    )
                    SwitchPreference(
                        title = stringResource(id = R.string.settings_privacy_save_gallery_history),
                        state = Settings.saveGalleryHistory.asMutableState(),
                    )
                }
            }
            SimpleMenuPreferenceInt(
                title = stringResource(id = R.string.settings_privacy_history_listing),
                entry = com.hippo.ehviewer.R.array.history_listing_entries,
                entryValueRes = com.hippo.ehviewer.R.array.history_listing_values,
                state = Settings.historyListingMode.asMutableState(),
            )
            HistoryDefaultFilterPreference()
            SimpleMenuPreferenceInt(
                title = stringResource(com.hippo.ehviewer.R.string.history_pagination),
                entry = com.hippo.ehviewer.R.array.history_page_entries,
                entryValueRes = com.hippo.ehviewer.R.array.history_page_values,
                state = Settings.historyPageSize.asMutableState(),
            )
            Media3FrameGrabPreference()
            SimpleMenuPreferenceInt(
                title = stringResource(R.string.settings_media3_smart_history),
                entry = com.hippo.ehviewer.R.array.media3_smart_history_entries,
                entryValueRes = com.hippo.ehviewer.R.array.media3_smart_history_values,
                state = Settings.media3SmartHistory.asMutableState(),
            )
            // Turning master history off also wipes browse history and device search history.
            LaunchedEffect(saveHistory.value) {
                if (previousSaveHistory && !saveHistory.value) {
                    withIOContext {
                        EhDB.clearHistoryInfo()
                        searchDatabase.searchDao().clear()
                    }
                }
                previousSaveHistory = saveHistory.value
            }
            val scanHiddenFiles = Settings.scanHiddenFiles.asMutableState()
            val hiddenFileHistoryMode = Settings.hiddenFileHistoryMode.asMutableState()
            var previousHiddenFileHistoryMode by remember { mutableStateOf(hiddenFileHistoryMode.value) }
            LaunchedEffect(hiddenFileHistoryMode.value) {
                val now = hiddenFileHistoryMode.value
                if (previousHiddenFileHistoryMode != now) {
                    previousHiddenFileHistoryMode = now
                    if (now == Settings.HIDDEN_FILE_HISTORY_SHOW) {
                        withIOContext { EhDB.clearHiddenHistoryInfo() }
                    }
                }
            }
            SimpleMenuPreferenceInt(
                title = stringResource(id = R.string.settings_privacy_hidden_file_history),
                entry = com.hippo.ehviewer.R.array.hidden_file_history_entries,
                entryValueRes = com.hippo.ehviewer.R.array.hidden_file_history_values,
                state = hiddenFileHistoryMode,
            )
            SimpleMenuPreferenceInt(
                title = stringResource(R.string.settings_privacy_hidden_indicator),
                entry = com.hippo.ehviewer.R.array.hidden_indicator_entries,
                entryValueRes = com.hippo.ehviewer.R.array.hidden_indicator_values,
                state = Settings.hiddenIndicator.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(id = R.string.settings_privacy_clear_history_on_startup),
                state = Settings.clearHistoryOnStartup.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(id = R.string.settings_privacy_clear_search_on_startup),
                state = Settings.clearSearchOnStartup.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(id = R.string.settings_privacy_scan_hidden_files),
                state = scanHiddenFiles,
            )
            // Rescan when the hidden-files gate changes. rescanAll is NonCancellable so
            // leaving this screen does not drop the write after the walk finishes.
            var previousScanHidden by remember { mutableStateOf(scanHiddenFiles.value) }
            LaunchedEffect(scanHiddenFiles.value) {
                val now = scanHiddenFiles.value
                if (previousScanHidden != now) {
                    previousScanHidden = now
                    runCatching { LocalLibrary.rescanAll() }
                }
            }
            SwitchPreference(
                title = stringResource(id = R.string.settings_privacy_library_recent_open),
                state = Settings.libraryRecentOpen.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(id = R.string.settings_privacy_library_show_recent),
                state = Settings.libraryShowRecent.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(id = R.string.settings_privacy_save_file_markers),
                state = Settings.saveFileMarkers.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(id = R.string.settings_privacy_save_plex_markers),
                state = Settings.savePlexMarkers.asMutableState(),
            )
            val searchHistoryCleared = stringResource(id = R.string.search_history_cleared)
            Preference(
                title = stringResource(id = R.string.clear_search_history),
            ) {
                launch {
                    searchDatabase.searchDao().clear()
                    launchSnackbar(searchHistoryCleared)
                }
            }
            val folderHideCleared = stringResource(id = R.string.folder_hide_from_history_cleared)
            Preference(
                title = stringResource(id = R.string.settings_privacy_clear_folder_hide_from_history),
            ) {
                launch {
                    withIOContext { EhDB.clearHistoryHiddenByFolderMarks() }
                    launchSnackbar(folderHideCleared)
                }
            }
            val folderBrowseModeCleared = stringResource(id = R.string.folder_browse_mode_cleared)
            Preference(
                title = stringResource(id = R.string.settings_privacy_clear_folder_browse_mode),
            ) {
                launch {
                    withIOContext { BrowseModePersist.clearAll() }
                    launchSnackbar(folderBrowseModeCleared)
                }
            }
            val folderIndexCacheCleared = stringResource(id = R.string.folder_index_cache_cleared)
            Preference(
                title = stringResource(id = R.string.settings_privacy_clear_folder_index_cache),
            ) {
                launch {
                    withIOContext { NetworkFolderIndexCache.clearAll() }
                    launchSnackbar(folderIndexCacheCleared)
                }
            }
            val httpShareAccessCleared = stringResource(id = R.string.http_share_access_cleared)
            Preference(
                title = stringResource(id = R.string.settings_privacy_clear_http_share_access),
            ) {
                launch {
                    withIOContext { HttpShare.revokeAllAccess() }
                    launchSnackbar(httpShareAccessCleared)
                }
            }
            val archivePasswordsCleared = stringResource(id = R.string.archive_passwords_cleared)
            Preference(
                title = stringResource(id = R.string.settings_privacy_clear_archive_passwords),
            ) {
                launch {
                    withIOContext { ArchivePasswordStore.clearAll() }
                    launchSnackbar(archivePasswordsCleared)
                }
            }
            val appCacheCleared = stringResource(id = R.string.app_cache_cleared)
            WorkPreference(
                title = stringResource(id = R.string.settings_privacy_clear_cache),
            ) {
                thumbMemoryCache.clear()
                runCatching { thumbCache.clear() }
                AppConfig.clearAppCacheFolders()
                launchSnackbar(appCacheCleared)
            }
        }
    }
}

@Composable
private fun HistoryDefaultFilterPreference() {
    var mask by Settings.historyDefaultFilter.asMutableState()
    var expanded by remember { mutableStateOf(false) }
    val all = HistorySection.allMask
    val selected = HistorySection.categories.filter { mask and it.bit != 0 }
    Box {
        Preference(
            title = stringResource(com.hippo.ehviewer.R.string.history_default_filter),
            summary = if (mask == all) stringResource(HistorySection.All.label) else selected.map { stringResource(it.label) }.joinToString(),
        ) { expanded = true }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            for (section in HistorySection.categories + HistorySection.All) {
                val isAll = section == HistorySection.All
                val checked = if (isAll) mask == all else section in selected
                DropdownMenuItem(
                    text = { Text(stringResource(section.label)) },
                    leadingIcon = { Checkbox(checked = checked, onCheckedChange = null) },
                    enabled = isAll || mask != section.bit,
                    onClick = {
                        mask = if (isAll) all else mask xor section.bit
                        if (isAll) expanded = false
                    },
                )
            }
        }
    }
}
