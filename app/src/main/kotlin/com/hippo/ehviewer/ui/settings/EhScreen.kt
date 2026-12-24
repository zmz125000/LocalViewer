package com.hippo.ehviewer.ui.settings

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.integerArrayResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import com.ehviewer.core.i18n.R
import com.ehviewer.core.util.launch
import com.ehviewer.core.util.launchIO
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.asMutableState
import com.hippo.ehviewer.library.SMB_PROMOTE_MAX_LEAVES
import com.hippo.ehviewer.ui.DefaultPdfReader
import com.hippo.ehviewer.ui.DefaultVideoPlayer
import com.hippo.ehviewer.ui.Screen
import com.hippo.ehviewer.ui.destinations.LibraryScreenDestination
import com.hippo.ehviewer.ui.main.NavigationIcon
import com.hippo.ehviewer.ui.player.videoResumeOptions
import com.hippo.ehviewer.ui.screen.adaptiveTopAppBarColors
import com.hippo.ehviewer.ui.theme.ThemeSelectorRequest
import com.hippo.ehviewer.ui.tools.awaitSelectItem
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import me.zhanghai.compose.preference.DropdownListPreference
import moe.tarsin.snackbar

/**
 * General app appearance / library list settings.
 * EH account, site, tags, and gallery-detail prefs were removed from the UI.
 */
@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.EhScreen(navigator: DestinationsNavigator) = Screen(navigator) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    fun launchSnackbar(message: String) = launch { snackbar(message) }
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(id = R.string.settings_general)) },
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
            val colorfulDark = Settings.colorfulDarkTheme.asMutableState()
            SwitchPreference(
                title = stringResource(id = R.string.colorful_dark_theme),
                state = colorfulDark,
            )
            Preference(title = stringResource(R.string.theme_selector)) {
                ThemeSelectorRequest.open = true
                if (!navigator.popBackStack(LibraryScreenDestination, inclusive = false)) {
                    navigator.navigate(LibraryScreenDestination) { launchSingleTop = true }
                }
            }
            SimpleMenuPreferenceInt(
                title = stringResource(id = R.string.color_theme),
                entry = com.hippo.ehviewer.R.array.color_theme_entries,
                entryValueRes = com.hippo.ehviewer.R.array.color_theme_values,
                state = Settings.colorPalette.asMutableState(),
            )
            SimpleMenuPreferenceInt(
                title = stringResource(id = R.string.color_theme_dark),
                entry = com.hippo.ehviewer.R.array.dark_color_theme_entries,
                entryValueRes = com.hippo.ehviewer.R.array.dark_color_theme_values,
                state = Settings.darkColorPalette.asMutableState(),
            )
            SimpleMenuPreferenceInt(
                title = stringResource(id = R.string.dark_theme),
                entry = com.hippo.ehviewer.R.array.night_mode_entries,
                entryValueRes = com.hippo.ehviewer.R.array.night_mode_values,
                state = Settings.theme.asMutableState(),
            )
            AnimatedVisibility(visible = !colorfulDark.value) {
                Column {
                    SwitchPreference(
                        title = stringResource(id = R.string.default_background_color),
                        state = Settings.defaultBackgroundColor.asMutableState(),
                    )
                    SwitchPreference(
                        title = stringResource(id = R.string.black_dark_theme),
                        state = Settings.blackDarkTheme.asMutableState(),
                    )
                }
            }
            val listMode = Settings.listMode.asMutableState()
            SimpleMenuPreferenceInt(
                title = stringResource(id = R.string.settings_eh_list_mode),
                entry = com.hippo.ehviewer.R.array.list_mode_entries,
                entryValueRes = com.hippo.ehviewer.R.array.list_mode_entry_values,
                state = listMode,
            )
            AnimatedVisibility(visible = listMode.value == 0) {
                IntSliderPreference(
                    maxValue = 60,
                    minValue = 20,
                    step = 7,
                    title = stringResource(id = R.string.list_tile_thumb_size),
                    state = Settings.listThumbSize.asMutableState(),
                )
            }
            IntSliderPreference(
                maxValue = Settings.GRID_CELL_MAX_DP,
                minValue = Settings.GRID_CELL_MIN_DP,
                step = (Settings.GRID_CELL_MAX_DP - Settings.GRID_CELL_MIN_DP) / Settings.GRID_CELL_STEP_DP - 1,
                title = stringResource(id = R.string.settings_eh_thumb_columns),
                state = Settings.gridCellSize.asMutableState(),
            )
            SimpleMenuPreferenceInt(
                title = stringResource(id = R.string.settings_square_grid),
                entry = com.hippo.ehviewer.R.array.square_grid_entries,
                entryValueRes = com.hippo.ehviewer.R.array.square_grid_values,
                state = Settings.squareGrid.asMutableState(),
            )
            val gallerySorting = Settings.gallerySorting.asMutableState()
            val galleryOptions = mapOf(
                0 to stringResource(R.string.browse_mode_auto),
                1 to stringResource(R.string.library_sort_name),
                2 to stringResource(R.string.library_sort_date),
            )
            DropdownListPreference(
                state = gallerySorting,
                items = galleryOptions,
                title = { Text(stringResource(R.string.pref_reader_gallery_sorting)) },
                summary = { Text(galleryOptions[gallerySorting.value] ?: galleryOptions.getValue(0)) },
            )
            SimpleMenuPreferenceInt(
                title = stringResource(R.string.settings_grid_caption_mode),
                entry = com.hippo.ehviewer.R.array.caption_mode_entries,
                entryValueRes = com.hippo.ehviewer.R.array.caption_mode_values,
                state = Settings.gridCaptionMode.asMutableState(),
            )
            SimpleMenuPreferenceInt(
                title = stringResource(R.string.settings_music_caption_mode),
                entry = com.hippo.ehviewer.R.array.music_caption_mode_entries,
                entryValueRes = com.hippo.ehviewer.R.array.music_caption_mode_values,
                state = Settings.musicCaptionMode.asMutableState(),
            )
            SimpleMenuPreferenceInt(
                title = stringResource(R.string.settings_book_caption_mode),
                entry = com.hippo.ehviewer.R.array.book_caption_mode_entries,
                entryValueRes = com.hippo.ehviewer.R.array.book_caption_mode_values,
                state = Settings.bookCaptionMode.asMutableState(),
            )
            SimpleMenuPreferenceInt(
                title = stringResource(R.string.settings_ebook_caption_mode),
                entry = com.hippo.ehviewer.R.array.metadata_caption_mode_entries,
                entryValueRes = com.hippo.ehviewer.R.array.metadata_caption_mode_values,
                state = Settings.ebookCaptionMode.asMutableState(),
            )
            SimpleMenuPreferenceInt(
                title = stringResource(R.string.settings_movie_caption_mode),
                entry = com.hippo.ehviewer.R.array.metadata_caption_mode_entries,
                entryValueRes = com.hippo.ehviewer.R.array.metadata_caption_mode_values,
                state = Settings.movieCaptionMode.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(R.string.settings_folder_only_captions),
                state = Settings.folderOnlyCaptions.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(R.string.settings_music_reuse_album_cover),
                state = Settings.musicReuseAlbumCover.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(id = R.string.settings_eh_show_gallery_pages),
                state = Settings.showGalleryPages.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(id = R.string.settings_eh_show_reading_progress),
                state = Settings.showReadingProgress.asMutableState(),
            )
            val enableFileDeletion = Settings.enableFileDeletion.asMutableState()
            SwitchPreference(
                title = stringResource(R.string.settings_enable_file_deletion),
                state = enableFileDeletion,
            )
            if (enableFileDeletion.value) {
                SwitchPreference(
                    title = stringResource(R.string.settings_use_trash_bin),
                    state = Settings.useTrashBin.asMutableState(),
                )
            }
            SwitchPreference(
                title = stringResource(id = R.string.browse_folder_thumbs),
                state = Settings.browseFolderThumbs.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(id = R.string.settings_video_folder_cover),
                state = Settings.videoFolderCover.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(id = R.string.settings_library_overflow_menu),
                summary = stringResource(id = R.string.settings_library_overflow_menu_summary),
                state = Settings.libraryOverflowMenu.asMutableState(),
            )
            @Composable
            fun CaptionOverflowPreference(title: Int, state: androidx.compose.runtime.MutableState<Int>) {
                SimpleMenuPreferenceInt(
                    title = stringResource(title),
                    summary = if (state.value == 1) stringResource(R.string.settings_overflow_caption_summary) else null,
                    entry = com.hippo.ehviewer.R.array.caption_overflow_entries,
                    entryValueRes = com.hippo.ehviewer.R.array.caption_overflow_values,
                    state = state,
                )
            }
            CaptionOverflowPreference(R.string.settings_folder_overflow_menu, Settings.folderOverflowMenu.asMutableState())
            CaptionOverflowPreference(R.string.settings_music_overflow_menu, Settings.musicOverflowMenu.asMutableState())
            val alwaysExitToDir = Settings.alwaysExitToDir.asMutableState()
            val historyDirBackToUpper = Settings.historyDirBackToUpper.asMutableState()
            val sidePanelDirBackToUpper = Settings.sidePanelDirBackToUpper.asMutableState()
            SwitchPreference(
                title = stringResource(id = R.string.settings_general_back_to_upper_dir),
                state = alwaysExitToDir,
            )
            // Nested: only when parent is off. Enabling parent one-way turns these on.
            // Turning parent off does not change these values.
            AnimatedVisibility(visible = !alwaysExitToDir.value) {
                Column {
                    SwitchPreference(
                        title = stringResource(id = R.string.settings_general_side_panel_dir_back_to_upper),
                        state = sidePanelDirBackToUpper,
                    )
                    SwitchPreference(
                        title = stringResource(id = R.string.settings_general_history_dir_back_to_upper),
                        state = historyDirBackToUpper,
                    )
                }
            }
            // One-way follow: parent ON → children ON (never auto-off).
            LaunchedEffect(alwaysExitToDir.value) {
                if (alwaysExitToDir.value && !historyDirBackToUpper.value) {
                    historyDirBackToUpper.value = true
                }
                if (alwaysExitToDir.value && !sidePanelDirBackToUpper.value) {
                    sidePanelDirBackToUpper.value = true
                }
            }
            SwitchPreference(
                title = stringResource(id = R.string.settings_network_folder_index_cache),
                state = Settings.networkFolderIndexCache.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(id = R.string.settings_network_folder_index_quick_scan),
                state = Settings.networkFolderIndexQuickScan.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(id = R.string.settings_browse_archive_page_count),
                state = Settings.browseArchivePageCount.asMutableState(),
            )
            SimpleMenuPreferenceInt(
                title = stringResource(R.string.settings_ansi_code_page),
                entry = com.hippo.ehviewer.R.array.ebook_charset,
                entryValueRes = com.hippo.ehviewer.R.array.ebook_charset_values,
                state = Settings.ebookCharset.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(id = R.string.settings_ebook_check_file_change),
                summary = stringResource(id = R.string.settings_ebook_check_file_change_summary),
                state = Settings.ebookCheckFileChange.asMutableState(),
            )
            val context = LocalContext.current
            val pdfReaderMode = Settings.pdfReaderMode.asMutableState()
            val pdfModeEntries = stringArrayResource(id = com.hippo.ehviewer.R.array.pdf_reader_mode_entries)
            val pdfModeValues = integerArrayResource(id = com.hippo.ehviewer.R.array.pdf_reader_mode_values)
            val pdfModeIndex = pdfModeValues.indexOf(pdfReaderMode.value).let { if (it >= 0) it else 0 }
            val pdfModeLabel = pdfModeEntries.getOrElse(pdfModeIndex) { pdfModeEntries.firstOrNull().orEmpty() }
            SimpleMenuPreferenceInt(
                title = stringResource(id = R.string.settings_pdf_reader),
                summary = stringResource(id = R.string.settings_pdf_reader_summary, pdfModeLabel),
                entry = com.hippo.ehviewer.R.array.pdf_reader_mode_entries,
                entryValueRes = com.hippo.ehviewer.R.array.pdf_reader_mode_values,
                state = pdfReaderMode,
            )
            var defaultPdfReader by Settings.defaultPdfReaderComponent.asMutableState()
            val alwaysAskPdf = stringResource(id = R.string.settings_default_video_player_always_ask)
            val noPdfApps = stringResource(id = R.string.settings_default_pdf_reader_none)
            Preference(
                title = stringResource(id = R.string.settings_default_pdf_reader),
                summary = DefaultPdfReader.summary(context, defaultPdfReader, alwaysAskPdf),
            ) {
                launchIO {
                    val candidates = DefaultPdfReader.listCandidates(context)
                    if (candidates.isEmpty() && defaultPdfReader.isBlank()) {
                        launchSnackbar(noPdfApps)
                        return@launchIO
                    }
                    val labels = buildList {
                        add(alwaysAskPdf)
                        candidates.forEach { c ->
                            add("${c.label}\n${c.flattened}")
                        }
                    }
                    val selected = when {
                        defaultPdfReader.isBlank() -> 0
                        else -> {
                            val i = candidates.indexOfFirst { it.flattened == defaultPdfReader }
                            if (i >= 0) i + 1 else 0
                        }
                    }
                    val index = awaitSelectItem(
                        items = labels,
                        title = R.string.settings_default_pdf_reader,
                        selected = selected,
                    )
                    defaultPdfReader = if (index <= 0) {
                        ""
                    } else {
                        candidates[index - 1].flattened
                    }
                }
            }
            val openHtmlWithBrowser = Settings.openHtmlWithBrowser.asMutableState()
            SwitchPreference(
                title = stringResource(id = R.string.settings_open_html_with_browser),
                state = openHtmlWithBrowser,
            )
            AnimatedVisibility(visible = openHtmlWithBrowser.value) {
                SwitchPreference(
                    title = stringResource(id = R.string.settings_open_html_in_incognito),
                    state = Settings.openHtmlInIncognito.asMutableState(),
                )
            }
            val useMedia3Player = Settings.useMedia3Player.asMutableState()
            SwitchPreference(
                title = stringResource(id = R.string.settings_use_media3_player),
                state = useMedia3Player,
            )
            Media3FrameGrabPreference()
            AnimatedVisibility(visible = useMedia3Player.value) {
                Column {
                    SwitchPreference(
                        title = stringResource(id = R.string.settings_media3_skip_unsupported_formats),
                        state = Settings.media3SkipUnsupportedFormats.asMutableState(),
                    )
                    val playbackResume = Settings.media3PlaybackResume.asMutableState()
                    val resumeOptions = context.videoResumeOptions()
                    DropdownListPreference(
                        state = playbackResume,
                        items = resumeOptions,
                        title = { Text(stringResource(R.string.settings_media3_playback_resume)) },
                        summary = {
                            val label = resumeOptions[playbackResume.value] ?: resumeOptions.values.first()
                            Text(stringResource(R.string.settings_media3_playback_resume_summary, label))
                        },
                    )
                }
            }
            AnimatedVisibility(visible = !useMedia3Player.value) {
                Column {
                    SwitchPreference(
                        title = stringResource(id = R.string.settings_use_media3_player_for_library),
                        state = Settings.useMedia3PlayerForLibrary.asMutableState(),
                    )
                    SwitchPreference(
                        title = stringResource(id = R.string.settings_use_media3_player_for_local_files),
                        state = Settings.useMedia3PlayerForLocalFiles.asMutableState(),
                    )
                }
            }
            SimpleMenuPreferenceInt(
                title = stringResource(id = R.string.settings_video_scroll_to_next),
                entry = com.hippo.ehviewer.R.array.video_scroll_to_next_entries,
                entryValueRes = com.hippo.ehviewer.R.array.video_scroll_to_next_values,
                state = Settings.videoScrollToNext.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(id = R.string.settings_media3_swap_level_gestures),
                state = Settings.media3SwapLevelGestures.asMutableState(),
            )
            var defaultVideoPlayer by Settings.defaultVideoPlayerComponent.asMutableState()
            val alwaysAsk = stringResource(id = R.string.settings_default_video_player_always_ask)
            val noVideoApps = stringResource(id = R.string.settings_default_video_player_none)
            Preference(
                title = stringResource(id = R.string.settings_default_video_player),
                summary = DefaultVideoPlayer.summary(context, defaultVideoPlayer, alwaysAsk),
            ) {
                launchIO {
                    val candidates = DefaultVideoPlayer.listCandidates(context)
                    if (candidates.isEmpty() && defaultVideoPlayer.isBlank()) {
                        launchSnackbar(noVideoApps)
                        return@launchIO
                    }
                    val labels = buildList {
                        add(alwaysAsk)
                        candidates.forEach { c ->
                            add("${c.label}\n${c.flattened}")
                        }
                    }
                    val selected = when {
                        defaultVideoPlayer.isBlank() -> 0
                        else -> {
                            val i = candidates.indexOfFirst { it.flattened == defaultVideoPlayer }
                            if (i >= 0) i + 1 else 0
                        }
                    }
                    val index = awaitSelectItem(
                        items = labels,
                        title = R.string.settings_default_video_player,
                        selected = selected,
                    )
                    defaultVideoPlayer = if (index <= 0) {
                        ""
                    } else {
                        candidates[index - 1].flattened
                    }
                }
            }
            val externalVideoAccessDir = Settings.externalVideoAccessDir.asMutableState()
            SwitchPreference(
                title = stringResource(id = R.string.settings_external_video_access_dir),
                summary = stringResource(id = R.string.settings_external_video_access_dir_summary),
                state = externalVideoAccessDir,
            )
            val passFolderPlaylist = Settings.externalVideoPassFolderPlaylist.asMutableState()
            AnimatedVisibility(visible = externalVideoAccessDir.value) {
                Column {
                    SwitchPreference(
                        title = stringResource(id = R.string.settings_external_video_pass_folder_playlist),
                        summary = stringResource(id = R.string.settings_external_video_pass_folder_playlist_summary),
                        state = passFolderPlaylist,
                    )
                    AnimatedVisibility(visible = passFolderPlaylist.value) {
                        SwitchPreference(
                            title = stringResource(id = R.string.settings_external_video_playlist_include_previous),
                            summary = stringResource(id = R.string.settings_external_video_playlist_include_previous_summary),
                            state = Settings.externalVideoPlaylistIncludePrevious.asMutableState(),
                        )
                    }
                }
            }
            SwitchPreference(
                title = stringResource(id = R.string.settings_external_video_randomize_token),
                state = Settings.externalVideoRandomizeToken.asMutableState(),
            )
            val showSmallGalleries = Settings.browseShowSmallGalleries.asMutableState()
            SwitchPreference(
                title = stringResource(id = R.string.settings_browse_menu_small_galleries),
                state = showSmallGalleries,
            )
            AnimatedVisibility(visible = !showSmallGalleries.value) {
                IntSliderPreference(
                    maxValue = 20,
                    minValue = 1,
                    title = stringResource(id = R.string.settings_browse_small_gallery_min_pages),
                    summary = stringResource(id = R.string.settings_browse_small_gallery_min_pages_summary),
                    state = Settings.browseSmallGalleryMinPages.asMutableState(),
                )
            }
            IntSliderPreference(
                maxValue = SMB_PROMOTE_MAX_LEAVES,
                minValue = 1,
                title = stringResource(id = R.string.settings_virtual_gallery_max_subfolders),
                state = Settings.browseVirtualGalleryMaxSubfolders.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(id = R.string.settings_virtual_gallery_on_top),
                state = Settings.browseVirtualGalleryOnTop.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(id = R.string.settings_library_startup_scan),
                state = Settings.libraryStartupScan.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(id = R.string.settings_library_live_update),
                state = Settings.libraryLiveUpdate.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(id = R.string.settings_download_remote_thumbs),
                state = Settings.downloadRemoteThumbs.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(id = R.string.settings_download_network_archive_thumbs),
                state = Settings.downloadNetworkArchiveThumbs.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(id = R.string.settings_download_network_video_thumbs),
                state = Settings.downloadNetworkVideoThumbs.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(id = R.string.settings_browse_zip_as_dir),
                state = Settings.browseZipAsDir.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(id = R.string.settings_photo_grid_mode),
                state = Settings.photoGridMode.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(id = R.string.settings_photo_grid_scroll_to_progress),
                state = Settings.photoGridScrollToProgress.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(id = R.string.settings_download_network_photo_grid_thumb),
                state = Settings.downloadNetworkPhotoGridThumb.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(id = R.string.settings_save_photo_grid_original_cache),
                state = Settings.saveThumbOriginalCache.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(id = R.string.settings_persist_main_nav),
                state = Settings.persistMainNav.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(id = R.string.settings_hide_back_to_fab),
                state = Settings.hideBackToFab.asMutableState(),
            )
        }
    }
}
