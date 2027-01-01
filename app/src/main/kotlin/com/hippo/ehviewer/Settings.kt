@file:Suppress("SameParameterValue")

package com.hippo.ehviewer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisallowComposableCalls
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesFileSerializer
import androidx.datastore.preferences.core.edit
import com.ehviewer.core.preferences.DataStorePreferences
import com.ehviewer.core.preferences.PrefDelegate
import com.ehviewer.core.preferences.Snapshot
import com.ehviewer.core.preferences.edit
import com.hippo.ehviewer.ui.reader.DEFAULT_PRESS_HOLD_ZOOM
import com.hippo.ehviewer.ui.reader.KeepScreenOnMode
import com.hippo.ehviewer.ui.reader.TwoFingerDoubleTapAction
import com.hippo.ehviewer.ui.screen.HistorySection
import eu.kanade.tachiyomi.ui.reader.setting.AutoRotateMode
import eu.kanade.tachiyomi.ui.reader.setting.DecodeSizeType
import eu.kanade.tachiyomi.ui.reader.setting.OrientationType
import eu.kanade.tachiyomi.ui.reader.setting.PageTransitionType
import eu.kanade.tachiyomi.ui.reader.setting.ReadingModeQuickSwitch
import eu.kanade.tachiyomi.ui.reader.setting.ReadingModeType
import eu.kanade.tachiyomi.ui.reader.setting.SlideshowPlaybackMode
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.reflect.KProperty
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapMerge
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private val settingsStateScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
private val settingsSnapshotState: MutableState<Snapshot> by lazy {
    mutableStateOf(Settings.currentSnapshot()).also { state ->
        settingsStateScope.launch {
            Settings.data.collect { state.value = it }
        }
    }
}
private val prefStates = ConcurrentHashMap<PrefDelegate<*>, State<Any?>>()

@Stable
@Composable
inline fun <R, T> PrefDelegate<T>.collectAsState(crossinline transform: @DisallowComposableCalls (T) -> R): State<R> {
    val state = collectAsState()
    return remember(state) { derivedStateOf { transform(state.value) } }
}

@Suppress("UNCHECKED_CAST")
@Stable
@Composable
fun <T> PrefDelegate<T>.collectAsState(): State<T> = prefStates.getOrPut(this) {
    derivedStateOf { settingsSnapshotState.value[this] }
} as State<T>

@Stable
@Composable
fun <T> PrefDelegate<T>.asMutableState(): MutableState<T> {
    val readOnly = collectAsState()
    return remember {
        object : MutableState<T> {
            override var value: T
                get() = readOnly.value
                set(value) {
                    this@asMutableState.value = value
                }
            override fun component1() = readOnly.value
            override fun component2() = this@asMutableState::value::set
        }
    }
}

object Settings : DataStorePreferences(null) {
    // Device secrets and consent must never migrate or be reset by an imported file.
    private val deviceOnly = setOf(
        "external_video_token_salt",
        "plugins_enabled",
        "plugin_easytier",
        "plugin_openlist",
        "music_skip_host_warning",
        "music_skip_native_warning",
        "music_skip_direct_dop_warning",
        "music_skip_dop_warning",
    )

    internal suspend fun exportPreferences(output: java.io.OutputStream) {
        val values = dataStore.data.first().toMutablePreferences()
        values.asMap().keys.toList().filter { it.name in deviceOnly }.forEach { values.remove(it) }
        PreferencesFileSerializer.writeTo(values, output)
    }

    internal suspend fun restorePreferences(values: Preferences) {
        validateImportedPreferences(values)
        dataStore.edit { prefs ->
            values.asMap().forEach { (key, value) ->
                if (key.name !in deviceOnly) {
                    @Suppress("UNCHECKED_CAST")
                    prefs[key as Preferences.Key<Any>] = value
                }
            }
        }
    }

    val pluginsEnabled = boolPref("plugins_enabled", true)
    val enableEasyTier = boolPref("plugin_easytier", false)
    val enableOpenList = boolPref("plugin_openlist", false)
    val easyTierAllowed get() = pluginsEnabled.value && enableEasyTier.value
    val openListAllowed get() = pluginsEnabled.value && enableOpenList.value

    @Suppress("ktlint:standard:backing-property-naming")
    private val _favFlow = MutableSharedFlow<Unit>()
    val favChangesFlow = _favFlow.debounce(1000)
    var favCat by stringArrayPref("fav_cat", 10, "Favorites").emitTo(_favFlow)
    var favCount by intArrayPref("fav_count", 10).emitTo(_favFlow)
    var favCloudCount by intPref("fav_cloud", 0).emitTo(_favFlow)

    // Eh
    val gallerySite = intPref("gallery_site_2", 0).observed(::updateWhenGallerySiteChanges)
    val defaultFavSlot = intPref("default_favorite_slot", -2)
    val theme = intPref("theme_2", -1).observed(::updateWhenThemeChanges)

    /** 0 = Android dynamic colors; positive values select built-in palettes. */
    val colorPalette = intPref("color_palette", 22) // Charcoal Mint

    /** -1 follows [colorPalette]; 0 uses dynamic dark colors; positive values select a dark palette. */
    val darkColorPalette = intPref("dark_color_palette", 21) // Glacier Mist
    val defaultBackgroundColor = boolPref("default_background_color", false)
    val colorfulDarkTheme = boolPref("colorful_dark_theme", true).observed(::updateWhenColorfulDarkThemeChanges)
    val gridCards = false
    val blackDarkTheme = boolPref("black_dark_theme", false)
    val harmonizeCategoryColor = boolPref("harmonize_category_color", true)
    val launchPage = intPref("launch_page_2", 0)

    /** 0 = detail (list), 1 = thumb (grid). Default: thumb. */
    val listMode = intPref("list_mode_2", 1)

    /**
     * Folder browser content filter: 0=Galleries (default), 1=Media, 2=Video, 3=Folder, 4=Document, 5=Auto.
     * See [com.hippo.ehviewer.library.BrowseContentMode].
     */
    val browseContentMode = intPref("browse_content_mode", 5)

    /**
     * Folder-view UI listing sort field: 0 = Name, 1 = Date, 2 = Size.
     * Separate from [librarySortMode]. Does not change DirectoryListing / gallery scan /
     * folder-thumb / open-gallery name order. Default Name.
     */
    val browseSortMode = intPref("browse_sort_mode", 0)
    internal val musicTagSort = intPref("music_artist_sort", 0) // 0 follows folder sort, ±1 artist, ±2 year

    /**
     * Folder-view UI listing direction for [browseSortMode].
     * Default ascending (A→Z / oldest→newest / smallest→largest).
     */
    val browseSortAscending = boolPref("browse_sort_ascending", true)
    val browseSortDirections = stringSetPref("browse_sort_directions", emptySet())
    internal val serverLibrarySorts = stringSetPref("server_library_sorts", emptySet())
    val serverFolderSort = intPref("server_folder_sort", 0)

    // Use the legacy toggle until a global Browse mode is selected.
    val browseRecentOpen = boolPref("browse_recent_open", true)
    val browseLastOpened = intPref("browse_last_opened", -1)
    val serverLastOpened = intPref("server_last_opened", 1)

    // Default expansion for Recents and server previews.
    val browseRecentExpanded = boolPref("browse_recent_expanded", false)

    /** Folder view Recents horizontal strip. */
    val browseRecentStrip = boolPref("browse_recent_strip", true)

    /**
     * When true, folder cells show a cover thumb from lazy-scan metadata (direct image,
     * else first image from ≤3 leaf peeks): folder-browser directories, history directory
     * pins, and folder favourites. Off = folder icon layout, and those cells do not
     * resolve or fetch a thumb. Default on; also exposed under Settings → General.
     */
    val browseFolderThumbs = boolPref("browse_folder_thumbs", true)

    /**
     * When true (default), folder rows may paint a stored platform-video cover.
     * Listing still discovers and stores that cover path; off only skips thumb
     * display / extract. Zip interiors never store a video cover.
     * Settings → General.
     */
    val videoFolderCover = boolPref("video_folder_cover", true)

    /**
     * Persist completed SMB/WebDAV/local-folder lazy-scan listings, one JSON file per folder
     * under a per-source directory. Off keeps listings in RAM only; on also restores them
     * from disk across app restarts.
     */
    val networkFolderIndexCache = boolPref("network_folder_index_cache", true)

    /**
     * Before the PDF viewer opens a network text book, stat the remote file and
     * drop the saved body when the size changed. Off reopens the saved body and
     * does not contact the server for that check.
     */
    val ebookCheckFileChange = boolPref("ebook_check_file_change", false)

    /**
     * On any RAM or disk listing-cache hit, run the fast current-directory scan that detects
     * added and deleted child folders. Off returns the cached listing without re-list work.
     * Applies to network and local folder browse.
     */
    val networkFolderIndexQuickScan = boolPref("network_folder_index_quick_scan", true)

    /**
     * When true, local folder listing / slim / library scan count archive image pages
     * and persist the archive's own seek index (ZIP CD / EPUB / PDF). Off skips that
     * work; already-cached listing and reader indexes still show. Settings → General.
     */
    val browseArchivePageCount = boolPref("browse_archive_page_count", false)

    /**
     * When true (default): tap video → in-app Media3 player; long-press → external app.
     * When false: tap → external; long-press → Media3.
     * Settings → General.
     */
    val useMedia3Player = boolPref("use_media3_player_v2", true)
    val media3KeepScreenOnMode = intPref("media3_keep_screen_on_mode", KeepScreenOnMode.ON.prefValue)
    val plexLocalQuality = intPref("plex_local_quality", 0)
    val plexRemoteQuality = intPref("plex_remote_quality", 0)
    val plexCellularQuality = intPref("plex_cellular_quality", 0)
    val media3DarkTheme = boolPref("media3_dark_theme", true)
    val media3Stats = boolPref("media3_stats", false)
    val media3HoldSpeedPercent = intPref("media3_hold_speed_percent", 200)
    val media3DoubleTapSeekSeconds = intPref("media3_double_tap_seek_seconds", 10)
    internal val media3DeinterlaceMode = stringPref("media3_deinterlace_mode", "auto_dvd")
    val media3FastSeeking = boolPref("media3_fast_seeking", true)
    val media3SkipUnsupportedFormats = boolPref("media3_skip_unsupported_formats", true)

    const val MEDIA3_FRAME_GRAB_OFF = 0
    const val MEDIA3_FRAME_GRAB_ON = 1
    const val MEDIA3_FRAME_GRAB_HIDDEN_LONG_PRESS = 2
    const val MEDIA3_FRAME_GRAB_HIDDEN_OFF = 3
    val media3SmartHistory = intPref("media3_smart_history", 0)
    const val FRAME_CAPTURE_AUTO = 0
    const val FRAME_CAPTURE_GRAB = 1
    const val FRAME_CAPTURE_SCREEN = 2
    const val FRAME_CAPTURE_SURFACE = 3
    val media3FrameCaptureMode = intPref("media3_frame_capture_mode", FRAME_CAPTURE_AUTO)

    val media3FrameGrab = intPref("media3_frame_grab", MEDIA3_FRAME_GRAB_HIDDEN_LONG_PRESS)

    /**
     * Shown when [useMedia3Player] is off. On: a video opened from the library
     * all-videos list or a library video folder uses Media3.
     */
    val useMedia3PlayerForLibrary = boolPref("use_media3_player_for_library", true)

    /**
     * Shown when [useMedia3Player] is off. On: a video opened from local folder
     * browsing (Browse → folder) uses Media3.
     */
    val useMedia3PlayerForLocalFiles = boolPref("use_media3_player_for_local_files", true)

    // Maximum video length in minutes for playlist swipes (-1 = always, 0 = off).
    val videoScrollToNext = intPref("video_scroll_to_next_mode", -1)
    val media3FilenameToastMinutes = intPref("media3_filename_toast_minutes", 10)
    val media3SwapLevelGestures = boolPref("media3_swap_level_gestures", true)

    /**
     * When true (default): tap HTML → loopback HTTP + default browser, serving the
     * parent directory (relative CSS/JS/images and subdir listings). Incognito
     * follows [openHtmlInIncognito].
     * When false: tap opens the built-in reader. Overflow still has both.
     */
    val openHtmlWithBrowser = boolPref("open_html_with_browser", true)

    /**
     * When true (default) and [openHtmlWithBrowser] is on: tap HTML opens an
     * isolated Chrome Custom Tab (ephemeral / private, Chrome 136+). Hidden in
     * settings when HTML-in-browser is off.
     */
    val openHtmlInIncognito = boolPref("open_html_in_incognito", true)

    /**
     * Preferred external video player as flattened [android.content.ComponentName]
     * (`package/class`). Empty = system chooser. Settings → General.
     */
    val defaultVideoPlayerComponent = stringPref("default_video_player_component", "")

    /**
     * Tap PDF: 0 = image reader (default), 1 = built-in PDF reader, 2 = external app,
     * 3 = auto (image PDFs in the gallery, text PDFs in the PDF reader).
     * Long-press opens the other built-in reader, or the image reader when External is selected.
     * Settings → General.
     */
    val pdfReaderMode = intPref("pdf_reader_mode", 1)

    /**
     * Preferred external PDF app as flattened [android.content.ComponentName]
     * (`package/class`). Empty = system chooser. Settings → General.
     */
    val defaultPdfReaderComponent = stringPref("default_pdf_reader_component", "")

    /**
     * When true, external HTTP video open exposes **all** videos and subtitle files in the
     * current directory (playlist / next-prev friendly). When false, only the
     * opened video plus matching subtitle/audio sidecars are published. Settings → General.
     */
    val externalVideoAccessDir = boolPref("external_video_access_dir", true)
        .observed(::updateWhenExternalVideoAccessDirChanges)

    /**
     * When true (and [externalVideoAccessDir] is on), external open hands the folder to the
     * player as a loopback **m3u8** playlist of every video in the directory (current file
     * first). When false, the opened video URI is the intent data and multi-file extras are
     * attached best-effort. Settings → General (nested under folder access).
     */
    val externalVideoPassFolderPlaylist = boolPref("external_video_pass_folder_playlist", false)

    /**
     * When [externalVideoPassFolderPlaylist] is on: if true, include videos before the
     * current file in the generated m3u8 playlist (current file first, then remaining videos).
     * If false, include only the current file and videos after it.
     */
    val externalVideoPlaylistIncludePrevious = boolPref("external_video_playlist_include_previous", false)

    /**
     * When true, external HTTP video sessions use the previous random UUID token.
     * Default false: derive a stable opaque SHA-256 token so external players can match
     * the same playback URL for resume.
     */
    val externalVideoRandomizeToken = boolPref("external_video_randomize_token", false)
        .observed(::updateWhenExternalVideoRandomizeTokenChanges)

    /**
     * Private per-install salt for stable external HTTP session tokens. Generated lazily;
     * never shown in URLs or settings.
     */
    val externalVideoTokenSalt = stringPref("external_video_token_salt", "")

    /**
     * Loopback port reused while stable external video URLs are enabled.
     * Zero until the first successful bind chooses and persists a port.
     */
    val externalVideoStablePort = intPref("external_video_stable_port", 0)

    /**
     * When true, folder-view shows folder galleries below [browseSmallGalleryMinPages].
     * Default false: UI hides those rows (scanner listing is unchanged).
     */
    val browseShowSmallGalleries = boolPref("browse_show_small_galleries", true)

    /**
     * Folder top-bar: show rows tagged [BrowseEntry.hidden] (dot names / `.nomedia` dirs).
     * Default off — UI hides them; lazy scan still tags and skips deep-scan when off.
     */
    val browseShowHiddenFiles = boolPref("browse_show_hidden_files", false)

    /** Folder view: manually hidden item keys (reuses BrowseFolderId key format). */
    val browseManualHiddenItems = stringSetPref("browse_manual_hidden_items", emptySet())

    const val HIDDEN_FILE_HISTORY_OFF = 0
    const val HIDDEN_FILE_HISTORY_HIDE = 1
    const val HIDDEN_FILE_HISTORY_SHOW = 2

    /** Privacy: hidden file history mode (0 = Off, 1 = Hide [default], 2 = Show). */
    val hiddenFileHistoryMode = intPref("hidden_file_history_mode", HIDDEN_FILE_HISTORY_HIDE)

    /**
     * Folder top-bar: show lazy-scan promoted `@…` galleries/videos/dirs.
     * Default on. When off, hide promotions and show [DirPresence.PromotedShell] real dirs.
     */
    val browseShowVirtualGalleries = boolPref("browse_show_virtual_galleries", true)

    /**
     * Folder view display limit for promoted subfolders per folder (1..3, default 2).
     * Listing and index cache always scan up to [com.hippo.ehviewer.library.SMB_PROMOTE_MAX_LEAVES];
     * this only filters the folder UI (e.g. 1 = promote only when a folder has 1 subfolder).
     */
    val browseVirtualGalleryMaxSubfolders = intPref("browse_virtual_gallery_max_subfolders", 2)

    /**
     * Folder view sorting: when true (default), promoted `@…` rows sort with the `@` prefix
     * (near the top). When false, promoted `@…` rows sort without the leading `@` so they
     * interleave alphabetically with normal rows.
     */
    val browseVirtualGalleryOnTop = boolPref("browse_virtual_gallery_on_top", false)

    /**
     * Privacy: include hidden (dot / `.nomedia`) trees in the **library** SAF/FS scanner.
     * Default off. Toggling triggers a library rescan.
     */
    val scanHiddenFiles = boolPref("scan_hidden_files", false)

    /**
     * When true (default), favourited directories are listed first in the Directories section
     * of folder browsers (order within each group is unchanged). Top-bar view menu toggle.
     */
    val browseFavoritesOnTop = boolPref("browse_favorites_on_top", true)
    val browseQuickButtons = boolPref("browse_quick_buttons", true)
    val browseScrollingNames = boolPref("browse_scrolling_names", false)

    /**
     * Minimum image count for a folder gallery when [browseShowSmallGalleries] is off.
     * Galleries with fewer pages are hidden in the UI only. Default 3.
     */
    val browseSmallGalleryMinPages = intPref("browse_small_gallery_min_pages", 3)

    /**
     * When true, keep the main NavigationBar/Rail visible on nested Browse/History folder
     * screens and Settings children so re-tapping the tab returns to that root.
     * When false (default on phones), hide the bar on those screens and use the
     * “Back to browse/history” FAB instead. Large screens always use a rail and never the FAB.
     */
    val persistMainNav = boolPref("persist_main_nav", false)

    /**
     * When true, hide the “Back to Browse/History/Library” FAB on folder screens and make the
     * top-bar back button run that same jump instead of climbing one path segment.
     * Default false (current: FAB when main nav is hidden; top-bar back = go up).
     */
    val hideBackToFab = boolPref("hide_back_to_fab", false)
    val listThumbSize = intPref("list_tile_size", 40)
    val detailSize = intPref("detail_size_2", 0)

    /** Slider bounds for [gridCellSize]. Step divides the range so every stop lands on a dp. */
    const val GRID_CELL_MIN_DP = 50
    const val GRID_CELL_MAX_DP = 200
    const val GRID_CELL_STEP_DP = 10
    const val GRID_CELL_DEFAULT_DP = 100

    /**
     * Target grid-cell edge in dp. The grid uses this as a minimum, then stretches
     * cells so each row fills the window. Gutters stay the fixed dimens; column
     * count follows the window, so a fold and a free-form window share one setting.
     * Default 100dp is about three columns on a phone.
     */
    val gridCellSize = intPref("grid_cell_size", GRID_CELL_DEFAULT_DP)

    /**
     * Grid & list thumbnail aspect ratio for Library / Folder / History:
     * 0 = Off (ISO B portrait for folders, files, and galleries),
     * 1 = On (ISO B portrait for gallery cells in grid and list view; square for others),
     * 2 = All (square 1:1 for everything, default).
     */
    val squareGrid = intPref("square_grid", 2)
    internal fun serverSquareCover(folderKey: String) = boolPref("server_square_cover_$folderKey", false)
    val gridCaptionMode = intPref("grid_caption_mode", 2)
    val folderOnlyCaptions = boolPref("folder_only_captions", true)
    val musicReuseAlbumCover = boolPref("music_reuse_album_cover", true)
    val musicCaptionMode = intPref("music_caption_mode_2", 3)
    val ebookCaptionMode = intPref("ebook_caption_mode", 1)
    val movieCaptionMode = intPref("movie_caption_mode", 1)
    val bookCaptionMode = intPref("book_caption_mode", 3)

    val enableFileDeletion = boolPref("enable_file_deletion", true)
    val useTrashBin = boolPref("use_trash_bin", true)

    /**
     * When false, SMB/WebDAV **folder gallery** image covers are not downloaded
     * (already-cached thumbs still show). Useful for remote / metered access.
     * Default true (download covers as usual).
     *
     * Archive/document covers (ZIP/RAR/7z/PDF/EPUB first page) use [downloadNetworkArchiveThumbs].
     */
    val downloadRemoteThumbs = boolPref("download_remote_thumbs", true)

    /**
     * When false, SMB/WebDAV **archive/document** browse thumbs are not extracted over the network
     * (cached thumb / solid_extract / document_extract page 0 still show). Separate from
     * [downloadRemoteThumbs] so first-page extract can stay off without disabling folder image covers.
     * Default true.
     */
    val downloadNetworkArchiveThumbs = boolPref("download_network_archive_thumbs", true)

    /**
     * When false, SMB/WebDAV **video** browse thumbs are not extracted over the network
     * (already-cached file in [com.hippo.ehviewer.library.VideoThumbnail] still shows).
     * Local video always uses disk cache extraction. Default true.
     */
    val downloadNetworkVideoThumbs = boolPref("download_network_video_thumbs", true)

    /**
     * Browse ZIP/CBZ like folders (listing / photo-grid / DirectoryListing classify).
     * Off = always open zip/cbz as archive reader. Default on. Settings → General / browse menu.
     */
    val browseZipAsDir = boolPref("browse_zip_as_dir", true)

    /**
     * Default folder-gallery open gesture.
     * On: tap → photo-grid virtual folder; long-press → reader.
     * Off (default): tap → reader; long-press → photo-grid virtual folder.
     */
    val photoGridMode = boolPref("photo_grid_mode", false)

    /**
     * Library-only folder-gallery open gesture (Library overflow menu "Photo grid").
     * Independent of [photoGridMode] (Settings / Browse / History).
     * On: tap → photo-grid virtual folder; long-press → reader.
     * Off (default): tap → reader; long-press → photo-grid virtual folder.
     */
    val libraryPhotoGridMode = boolPref("library_photo_grid_mode", false)

    /**
     * When opening a photo-grid virtual folder, scroll the grid to the last reader page
     * (same progress gid as the folder reader). Off keeps the last photo-grid scroll position.
     * Default on.
     */
    val photoGridScrollToProgress = boolPref("photo_grid_scroll_to_progress", true)

    /**
     * Allow downloading SMB/WebDAV images for photo thumbs (photo-grid virtual folder **and**
     * Folder-mode image files; decode to small JPEG like browse covers). Cached thumbs still
     * show when off. Default true.
     */
    val downloadNetworkPhotoGridThumb = boolPref("download_network_photo_grid_thumb", true)

    /**
     * When downloading a network image thumb (gallery cover, photo-grid, or Folder-mode
     * image): also store the **original** full file in page cache (`smb_cache` /
     * `webdav_cache` / zip-as-dir `zip_folder_pages`) as the gallery first pic.
     * Thumbs always go to `*_thumb_cache`. Independent of the download-thumb toggles.
     * Pref key kept for upgrades.
     */
    val saveThumbOriginalCache = boolPref("save_photo_grid_original_cache", false)

    val showGalleryPages = boolPref("show_gallery_pages", true)
    val showReadingProgress = boolPref("show_reading_progress", false)

    /**
     * When true (default), app start runs [com.hippo.ehviewer.library.LocalLibrary.startupMaintenance]
     * (MediaStore roots skip a full dump when generation / DATE_MODIFIED fingerprint match;
     * archive-mode sources walk for new folders/archives and skip known zips).
     */
    val libraryStartupScan = boolPref("library_startup_scan", false)

    /**
     * When true (default), [com.hippo.ehviewer.library.MediaStoreWatch] applies new
     * MediaStore images and videos while the library screen is resumed, without
     * waiting for the next startup scan. It does not listen in the background.
     */
    val libraryLiveUpdate = boolPref("library_live_update", true)
        .observed(::updateWhenLibraryLiveUpdateChanges)

    /**
     * Per-root MediaStore skip stamps for library startup:
     * `{rootId}:{generation}:{count}:{maxDateModifiedSecs}:{idXor}`.
     */
    val libraryMediaStoreStamps = stringSetPref("library_ms_stamps", emptySet())

    /**
     * Library favourites strip. Keys:
     * `local:{rootId}`, `smb:{id}`, `webdav:{id}`,
     * `gallery:{galleryId}`,
     * `lf:{rootId}:{rel}`, `sf:{sourceId}:{rel}`, `wf:{sourceId}:{rel}`.
     */
    val favoriteBrowseSources = stringSetPref("favorite_browse_sources", emptySet())

    /**
     * Optional cover keys for folder favourites (`lf:` / `sf:` / `wf:`).
     * Entries: `{favKey}\u0001{thumbKey}` where thumbKey is a local absolute path or
     * [com.hippo.ehviewer.library.HistoryThumbKey] (`smb-thumb:` / `dav-thumb:`).
     */
    val favoriteBrowseThumbs = stringSetPref("favorite_browse_thumbs", emptySet())

    /**
     * Explorer side-panel saved paths, newest first, one key per line.
     * `local:{rootId}:{rel}` / `smb:{sourceId}:{rel}` / `webdav:{sourceId}:{rel}`.
     * In-memory windows are not stored here; they die with the process.
     */
    val savedExplorerPaths = stringPref("saved_explorer_paths", "")
    val savedUploads = stringPref("saved_uploads", "")

    /**
     * Per-folder browse-mode persist. Entries: `{lf|sf|wf}:{id}:{rel}={prefInt}`.
     * See [com.hippo.ehviewer.library.BrowseModePersist].
     */
    val persistBrowseModes = stringSetPref("persist_browse_modes", emptySet())

    val persistBrowseSorts = stringSetPref("persist_browse_sorts", emptySet())
    val gallerySorting = intPref("gallery_sorting", 0)

    /** Per-folder List (0) and Grid (1) locks, inherited by descendants. */
    val persistBrowseLayouts = stringSetPref("persist_browse_layouts", emptySet())

    const val HIDDEN_INDICATOR_OFF = 0
    const val HIDDEN_INDICATOR_ALL = 2
    val hiddenIndicator = intPref("hidden_indicator_mode", HIDDEN_INDICATOR_ALL)

    /** Per-folder hidden-file and virtual-gallery locks, inherited by descendants. */
    val persistHiddenFiles = stringSetPref("persist_hidden_files", emptySet())
    val persistVirtualGalleries = stringSetPref("persist_virtual_galleries", emptySet())

    /** Per-folder square-grid Off locks (`{lf|sf|wf}:{id}:{rel}`), inherited by descendants. */
    val persistSquareGrid = stringSetPref("persist_square_grid", emptySet())

    /**
     * Per-folder history hide. Entries: `{lf|sf|wf}:{id}:{rel}={0|1|2}`
     * (off / hide from History screen / do not record). See [com.hippo.ehviewer.library.HistoryHidePersist].
     */
    val historyHideFolders = stringSetPref("history_hide_folders", emptySet())
    val showVoteStatus = boolPref("show_vote_status", false)
    val showComments = boolPref("show_gallery_comments", true)
    val commentThreshold = intPref("comment_threshold", -100)
    val showTagTranslations = boolPref("show_tag_translations", false).observed(::updateWhenTagTranslationChanges)
    val meteredNetworkWarning = boolPref("cellular_network_warning", false)
    val showJpnTitle = boolPref("show_jpn_title", false)
    val requestNews = boolPref("request_news", false).observed { updateWhenRequestNewsChanges() }
    val hideHvEvents = boolPref("hide_hv_events", false)

    // Download
    val mediaScan = boolPref("media_scan", true).observed(::updateWhenKeepMediaStatusChanges)

    /**
     * SMB concurrent connections **per host** (Advanced). Default: 3.
     * Shared by all sources on the same host:port; stays well under Win11 Pro’s ~20 inbound cap.
     */
    val multiThreadDownload = intPref("download_thread_2", 3)

    /**
     * SMB multiplex: overlapping file/list ops per TCP session (smbj message IDs).
     * Advanced slider 1–20, default 10. Changing drops pools so new sessions pick up the budget.
     */
    val smbOpsPerSession = intPref("smb_ops_per_session", 15).observed {
        com.hippo.ehviewer.smb.SmbGateway.onPoolBudgetChanged()
    }

    /** Fill existing browse/reader multiplex slots before growing the data connection pool. */
    val smbPreferMultiplex = boolPref("smb_prefer_multiplex", true)

    /** Prefer SMB 3.x only (disable SMB 2.0.2 / 2.1 dialects). Default off. */
    val smb3Only = boolPref("smb3_only", false).observed {
        com.hippo.ehviewer.smb.SmbGateway.onProtocolSettingsChanged()
    }

    /** Require SMB3 encryption when negotiating. Default off. */
    val smbEncryptData = boolPref("smb_encrypt_data", false).observed {
        com.hippo.ehviewer.smb.SmbGateway.onProtocolSettingsChanged()
    }

    /**
     * smbj async NIO transport (list / browse / video channel groups). Default on.
     * Off falls back to one blocking Packet Reader thread per TCP.
     * Toggle drops browse pools and sticky video/FUSE so the next op uses the new transport.
     */
    val smbAsyncTransport = boolPref("smb_async_transport", true).observed {
        com.hippo.ehviewer.smb.SmbGateway.onProtocolSettingsChanged()
    }

    /**
     * Multicast DNS for SMB hostnames (Advanced). Default off.
     * On: `.local` and single-label names are resolved with DNS and mDNS together.
     * IP literals and other dotted names stay on system DNS. WebDAV is unchanged.
     * Toggling drops the proven-address cache, browse pools, and sticky video/FUSE
     * sessions so the next connect resolves again instead of reusing the old TCP.
     */
    val smbMdns = boolPref("smb_mdns", true).observed {
        com.hippo.ehviewer.smb.SmbMdns.clear()
        com.hippo.ehviewer.smb.SmbGateway.onProtocolSettingsChanged()
    }

    /** Show the connected SMB address and a short reason when a connection fails. */
    val smbConnectionNotices = boolPref("smb_connection_notices", false)
    val plexConnectionNotices = boolPref("plex_connection_notices", false)
    val downloadDelay = intPref("download_delay_3", 1000)
    val timeoutSpeed = intPref("timeout_speed_level", 6)

    /** Source files/pages to download or extract ahead of the reader anchor. */
    val preloadImage = intPref("preload_image_2", 3)

    /**
     * Skip reader page-image writes: SMB/WebDAV folders, stream archives, and document
     * pages (PDF / EPUB / MOBI in the image reader and PDF direct image, local or network).
     * Decode from RAM; leftover files may still be read. Local folders already skip a
     * page cache. Indexed-color PDF pages are re-encoded WebP and still saved, as are
     * text-ebook pictures, which are not page images.
     * Camera RAW can still be written while this is on: [readerAllowNetworkCacheRaw].
     */
    val disableReaderNetworkCache = boolPref("disable_reader_network_cache", true)

    /**
     * Shown under [disableReaderNetworkCache]. Preload writes camera RAW to the page
     * cache and keeps only the newest ten files, instead of holding each file in RAM
     * or waiting for the shared origin LRU.
     */
    val readerAllowNetworkCacheRaw = boolPref("reader_allow_network_cache_raw", true)

    /**
     * Shown under [disableReaderNetworkCache]. Keeps extracted solid archive (RAR/7z)
     * pages in [com.hippo.ehviewer.library.SolidExtractCache] when network cache is off.
     * ZIP/TAR stream archives still skip disk cache.
     */
    val readerAllowNetworkCacheArchives = boolPref("reader_allow_network_cache_archives", true)

    val readerAllowNetworkCacheCloud = boolPref("reader_allow_network_cache_cloud", true)

    fun isReaderNetworkCacheDisabled(isCloudSource: Boolean): Boolean = disableReaderNetworkCache.value && !(isCloudSource && readerAllowNetworkCacheCloud.value)

    /**
     * Network page cache compression for inefficient formats (PNG, JXR, BMP, JP2).
     * 0 = Original, 1 = Auto (WebP for SDR, JXL for HDR), 2 = WebP, 3 = JPG, 4 = JXL.
     */
    val readerNetworkCacheCompression = intPref("reader_network_cache_compression", 1)

    val readerNetworkCacheCompressLossy = boolPref("reader_network_cache_compress_lossy", false)

    /** Decoded images to keep ahead independently of [preloadImage]. */
    val readerDecodeAhead = intPref("pref_reader_decode_ahead", 3)

    /**
     * Concurrent full-size decodes (lib-direct and platform high bit depth).
     * 1 keeps them serial. 2 allows one extra decode. Other values count as 1.
     */
    val heavyDecode = intPref("heavy_decode", 2)
    val downloadOriginImage = boolPref("download_origin_image", false)
    val saveAsCbz = boolPref("save_as_cbz", false)
    val archiveMetadata = boolPref("archive_metadata", true)

    // Privacy
    val security = boolPref("require_unlock", false)
    val securityDelay = intPref("require_unlock_delay", 0)
    val enabledSecurity = boolPref("enable_secure", false)
    val httpShareIpAccessControl = boolPref("http_share_ip_access_control", false)
    val httpShareAllowedIps = stringPref("http_share_allowed_ips", "")

    /**
     * Master history switch. When false, nothing is written and Privacy toggle clears
     * existing rows + device search history. Nested file/gallery prefs only apply when on.
     */
    val fetchPlexMusicHistory = boolPref("fetch_plex_music_history", true)
    val syncPlexMusicHistory = boolPref("sync_plex_music_history", true)
    val allowImplicitHttpConnections = boolPref("allow_implicit_http_connections", false)
    val libraryTabs = boolPref("library_tabs", false)
    val musicTabs = boolPref("music_tabs", true)
    val libraryPinnedTabs = stringPref("library_pinned_tabs", "")
    val musicPinnedTabs = stringPref("music_pinned_tabs", "")
    val disabledNetworkServices = stringPref("disabled_network_services", "")
    val fetchNetworkHistoryCovers = boolPref("fetch_network_history_covers", false)
    val fetchPlexHistoryPosters = boolPref("fetch_plex_history_posters", true)
    val fetchPlexHistoryRecents = boolPref("fetch_plex_history_recents", true)
    val syncPlexMediaHistory = boolPref("sync_plex_media_history", true)
    val saveHistory = boolPref("save_history", true)

    /** Storage-specific history gates, applied in addition to master and file-type switches. */
    val saveUsbHistory = boolPref("save_usb_history", true)
    val saveSdCardHistory = boolPref("save_sd_card_history", true)

    /**
     * When [saveHistory] is on: record opened **files** (archives, stream archives,
     * and other non-dir files, including library archive galleries). Default on.
     * Videos use [saveVideoHistory]. Ebooks use [saveEbookHistory]. Opening one of
     * these also skips the parent directory pin when this is off.
     */
    val saveFileHistory = boolPref("save_file_history", true)

    /**
     * When [saveHistory] is on: record opened **videos**. Default on. Independent of
     * [saveFileHistory]. Opening a video also skips the parent directory pin when this is off.
     */
    val saveVideoHistory = boolPref("save_video_history", true)

    /**
     * When [saveHistory] is on: record opened **galleries** (library folder galleries and
     * browse folder-galleries). Default on. Opening a gallery also skips the
     * parent directory pin when this is off.
     */
    val saveGalleryHistory = boolPref("save_gallery_history", true)

    /**
     * When [saveHistory] is on: record opened **ebooks** (TXT / EPUB / HTML / FB2 /
     * Markdown). Default on. Independent of [saveFileHistory]. Opening an ebook
     * also skips the parent directory pin when this is off.
     */
    val saveEbookHistory = boolPref("save_ebook_history", true)

    /** Each process start deletes browse and reading history. */
    val clearHistoryOnStartup = boolPref("privacy_clear_history_on_startup", false)

    /** Each process start deletes device search keywords (library, history, and folders). */
    val clearSearchOnStartup = boolPref("privacy_clear_search_on_startup", false)

    /**
     * Back to upper directory when opening a folder from History / Library / Favourites / side panel.
     * Applies to folder opens only (not photo-grid or reader opens).
     * On: system back from an opened folder walks the parent browse path.
     * Off (default): back returns to History/Library (or the prior stack), except
     * History folder opens when [historyDirBackToUpper] is on, and side-panel folder
     * opens when [sidePanelDirBackToUpper] is on.
     * Turning this on also forces [historyDirBackToUpper] and [sidePanelDirBackToUpper]
     * on (one-way follow).
     */
    val alwaysExitToDir = boolPref("always_exit_to_dir", false)

    /**
     * When [alwaysExitToDir] is off: folders opened from History still walk upper dirs
     * on back (default on). Hidden in UI while [alwaysExitToDir] is on; enabling
     * [alwaysExitToDir] turns this on and never auto-turns it off.
     */
    val historyDirBackToUpper = boolPref("history_dir_back_to_upper", true)

    /**
     * When [alwaysExitToDir] is off: folders opened from the explorer side panel walk
     * upper dirs on back (default on), independent of the History or Library tab.
     * Hidden in UI while [alwaysExitToDir] is on; enabling [alwaysExitToDir] turns
     * this on and never auto-turns it off.
     */
    val sidePanelDirBackToUpper = boolPref("side_panel_dir_back_to_upper", false)

    /**
     * Library list pin: when true (default), recently opened galleries (HISTORY time)
     * float above the Name/Date secondary sort. Toggle lives in the Library view menu.
     */
    val libraryRecentOpen = boolPref("library_recent_open", true)

    /**
     * Library Recent section. On (default): show non-folder history at the top of Library.
     * Off: hide that section. Privacy “Library shows recents” and the Library menu Recent item.
     */
    val libraryShowRecent = boolPref("library_show_recent", true)

    /**
     * Long-press of the Library Recent menu item. On (lock): the strip starts fully expanded.
     * Off (default, tick): one grid row or two list rows until the header is tapped.
     * Does not change [browseRecentExpanded].
     */
    val libraryRecentExpanded = boolPref("library_recent_expanded", false)

    /** Library & Music Recents horizontal strip in tabs mode. */
    val libraryRecentStrip = boolPref("library_recent_strip", true)

    /**
     * Library Favorites section. On (default): show the favorites strip on Library.
     * Off: hide that section. Library menu Favorites item.
     */
    val libraryShowFavorites = boolPref("library_show_favorites", false)

    /** Library gallery/video caption overflow menu: off = long-press caption, on = tap caption. */
    val libraryOverflowMenu = boolPref("library_overflow_menu", false)
    val folderOverflowMenu = intPref("folder_overflow_menu", 2)
    val musicOverflowMenu = intPref("music_overflow_menu", 2)

    /**
     * Long-press of the Library Favorites menu item. On (lock): the strip starts fully
     * expanded. Off (default, tick): one grid row or two list rows until the header is tapped.
     */
    val libraryFavoritesExpanded = boolPref("library_favorites_expanded", false)

    /**
     * Library gallery secondary sort: 0 = name, 1 = date (latest image / archive file
     * mtime from scan). Combined with [libraryRecentOpen] pin. Default name.
     * (Legacy pref value 2 = old exclusive Last-open sort → treated as name.)
     */
    val librarySortMode = intPref("library_sort_mode", 1)
    internal val libraryStartupMode = intPref("library_startup_mode", 0)
    internal val libraryStartupTab = intPref("library_startup_tab", 0)
    internal val libraryLastMusic = boolPref("library_last_music", false)
    internal val libraryLastExtraTab = stringPref("library_last_extra_tab", "")
    internal val libraryMusicLastExtraTab = stringPref("library_music_last_extra_tab", "")
    internal val libraryShowMedia = boolPref("library_show_media", false)
    internal val libraryMediaExpanded = boolPref("library_media_expanded", false)
    internal val libraryShowPhoto = boolPref("library_show_photo", false)
    internal val libraryPhotoExpanded = boolPref("library_photo_expanded", false)
    internal val libraryShowVideo = boolPref("library_show_video", false)
    internal val libraryVideoExpanded = boolPref("library_video_expanded", false)
    internal val librarySwitchToMusic = boolPref("library_switch_to_music", true)
    internal val libraryArtistOpenActions = intPref("library_artist_open_actions", 0)
    internal val libraryQuickButtons = intPref("library_quick_buttons", 2)
    internal val libraryShowMusic = boolPref("library_show_music", false)
    internal val libraryShowArtists = boolPref("library_show_artists", false)
    internal val libraryMusicExpanded = boolPref("library_music_expanded", false)
    internal val libraryArtistsExpanded = boolPref("library_artists_expanded", false)
    internal val libraryGroupByAlbum = boolPref("library_group_by_album", true)
    internal val libraryMusicByArtist = boolPref("library_music_by_artist", false)
    internal val libraryMusicRecentOpen = boolPref("library_music_recent_open", true)
    internal val libraryMusicShowFavorites = boolPref("library_music_show_favorites", false)
    internal val libraryMusicFavoritesExpanded = boolPref("library_music_favorites_expanded", false)
    internal val libraryMusicShowRecent = boolPref("library_music_show_recent", true)
    internal val libraryMusicRecentExpanded = boolPref("library_music_recent_expanded", false)
    internal val libraryMusicSort = intPref("library_music_sort", 0)

    /**
     * Library gallery reader and photo-grid open order. Off (default) is name.
     * On is newest modified time, then name. Does not sort the library list.
     * All photos stays date-sorted on its own.
     */
    val libraryPhotoSortByDate = boolPref("library_photo_sort_by_date", false)

    /**
     * Library screen section: 0 = photos (default), 1 = videos.
     * Toggled by tapping the Photos / Videos section header.
     */
    val librarySection = intPref("library_section", 0)

    /**
     * HistorySection preference. Default (0) and Ebook (1) retain the original values.
     * Browse-directory pins are not filtered. Re-tapping History on the bottom
     * nav swaps the two lists when [historyListingMode] is not Omni.
     */
    val historyPageSize = intPref("history_page_size", 500)
    val historyDefaultFilter = intPref("history_default_filter", HistorySection.defaultMask)
    val historySection = intPref("history_section", 0)

    /**
     * History listing split mode:
     * 0 = Omni (all files together, no separate section),
     * 1 = PDF (media vs ebooks/PDF/text section, default),
     * 2 = Textbook (media + packaged ebooks vs text-only section).
     */
    val historyListingMode = intPref("history_listing_mode", 1)

    /**
     * Library Videos listing via the All videos toggle: 0 = folders that contain
     * videos (off, default), 1 = flat list of every video file (on).
     */
    val libraryVideoMode = intPref("library_video_mode", 0)

    /**
     * Library Galleries listing via the All photos toggle: 0 = folder galleries
     * (off, default), 1 = flat list of every image file (on). Archives (pdf/zip/rar)
     * stay as gallery rows in both modes.
     */
    val libraryPhotoMode = intPref("library_photo_mode", 0)

    /**
     * Per-file skip / failure notes (video thumb `.failed` and similar sidecars).
     * Lives in app data, not [android.content.Context.getCacheDir]. Default off.
     * Turning this off deletes existing markers.
     */
    val savePlexMarkers = boolPref("save_plex_markers", true).observed(::updateWhenSavePlexMarkersChanges)
    val plexUrlWarming = boolPref("plex_url_warming", true)
    val saveFileMarkers = boolPref("save_file_markers", false).observed(::updateWhenSaveFileMarkersChanges)

    // Advanced
    val saveParseErrorBody = boolPref("save_parse_error_body", true)
    val saveCrashLog = boolPref("save_crash_log", false)
    val readCacheSize = intPref("read_cache_size_2", 640)
    val enableCronet = boolPref("enable_cronet", true)

    /** Cronet QUIC for the main app HTTP client. Stub for WebDAV (unused). */
    val enableQuic = boolPref("enable_quic", true)

    /**
     * WebDAV HTTP/2 via OkHttp (Advanced). Default on.
     * Off: Ktor CIO HTTP/1.1. Rebuilds [WebDavClient] on change.
     */
    val webDavHttp2 = boolPref("webdav_http2", true).observed {
        runCatching {
            com.hippo.ehviewer.webdav.WebDavClient.resetClient()
            com.hippo.ehviewer.webdav.WebDavClient.resetStickyClient()
        }
    }

    /**
     * WebDAV subfolder PROPFIND / zip-root fan-out (Advanced). Default: 5.
     */
    val webDavConcurrentListing = intPref("webdav_concurrent_listing", 5)

    /**
     * WebDAV parallel page / Range GET fan-out (Advanced). Default: 4.
     */
    val webDavDownloadSlots = intPref("webdav_download_slots", 4)
    internal val cloudMediaScanning = stringSetPref("cloud_media_scanning", emptySet())
    val alistWebDavConcurrentListing = intPref("alist_webdav_concurrent_listing", 3)
    val alistWebDavDownloadSlots = intPref("alist_webdav_download_slots", 2)

    /**
     * WebDAV: trust any TLS certificate / skip hostname verify (self-signed LAN HTTPS).
     * Default off — normal system trust for https://. Rebuilds [WebDavClient] on change.
     * Cleartext http:// is controlled by network security config (explicit http URLs only).
     */
    val webDavInsecureTls = boolPref("webdav_insecure_tls", false).observed {
        runCatching { com.hippo.ehviewer.webdav.WebDavClient.resetClient() }
    }

    /**
     * Slim FGS for external HTTP / streamdoc.
     *
     * **Default off (limited):** idle HTTP session + FGS **20 minutes**, then stop. Screen off
     * drops sticky sockets unless a transfer is in flight.
     *
     * **On (unlimited):** keep HTTP listener + session map until Recents swipe. No wake lock.
     * Screen off keeps the connection only while playing (background playback).
     */
    val streamKeepAliveUnlimited = boolPref("stream_keep_alive_unlimited", false)
        .observed(::updateWhenStreamKeepAliveUnlimitedChanges)

    /**
     * While a folder batch is not finished, hold [com.hippo.ehviewer.provider.StreamKeepAliveService]
     * so the work can continue in the background. Default off.
     */
    val browseTaskForegroundService = boolPref("browse_task_foreground_service", false)
        .observed(::updateWhenBrowseTaskForegroundServiceChanges)

    /**
     * When a folder batch finishes with nothing queued, dismiss it as Done (clear selection)
     * instead of waiting for the user to tap Done. Default off.
     */
    val deletionAutoFinish = boolPref("deletion_auto_finish", false)
    val browseTaskAutoFinish = boolPref("browse_task_auto_finish", false)

    val uploadAutoStart = boolPref("upload_auto_start", false)
    val uploadParallel = boolPref("upload_parallel", true)
    val uploadSmbMultiplex = boolPref("upload_smb_multiplex", true)
    val uploadSkipExisting = boolPref("upload_skip_existing", true) // Legacy preference for migration.
    val uploadConflictPolicy = intPref("upload_conflict_policy", -1)
    val uploadPreserveDate = boolPref("upload_preserve_date", true)
    val uploadConflictDialog = boolPref("upload_conflict_dialog", true)
    val uploadConflictRemember = boolPref("upload_conflict_remember", false)

    /**
     * Run more than one save/convert job at a time. Slot count follows the CPU
     * count and how many decoded frames fit in the Java heap. Default off.
     */
    val browseTaskParallel = boolPref("browse_task_parallel", false)
    val browseConvertAcceptSdr = boolPref("browse_convert_accept_sdr", false)

    /** Ask for a destination for each conversion instead of using the saved folder. */
    val browseAskWhereToSave = boolPref("browse_ask_where_to_save", true)

    /** Save to… actions use the Download location when prompts are disabled. */
    val askWhereToSave = boolPref("ask_where_to_save", true)
    val imageConversionLocation = stringOrNullPref("image_conversion_location")
    val frameGrabAskWhereToSave = boolPref("frame_grab_ask_where_to_save", false)
    val frameGrabLocation = stringOrNullPref("frame_grab_location")

    /** 0 lossless (JPEG Q95), 1 high (Q95), 2 mid (Q90), 3 low (Q85), 4 custom. JPEG always uses 4:4:4. */
    val imageConversionQuality = intPref("image_conversion_quality", 2)
    val imageConversionKeepExif = boolPref("image_conversion_keep_exif", true)
    val imageConversionExtendedSrgbBt2020 = boolPref("image_conversion_scrgb_bt2020", true)
    val imageConversionToneMapper = intPref("image_conversion_sdr_tone_mapper", 2)
    val imageConversionAutoToneCurve = boolPref("image_conversion_auto_tone_curve", true)
    val imageConversionToneShoulder = intPref("image_conversion_tone_shoulder_v2", 50)
    val imageConversionToneRange = intPref("image_conversion_tone_range", 10000)
    val imageConversionSrgbClamp = boolPref("image_conversion_srgb_clamp", false)
    val imageConversionJxlXyb = boolPref("image_conversion_jxl_xyb", true)
    val imageConversionJxlJpegTranscoding = boolPref("image_conversion_jxl_jpeg_transcoding", false)

    // JXL distance in hundredths: 0 is lossless; lower distances retain more detail.
    val imageConversionJxlDistance = intPref("image_conversion_jxl_distance", 100)
    val imageConversionCustomQuality = intPref("image_conversion_custom_quality", 90)
    val imageConversionFloat32 = boolPref("image_conversion_float32", false)
    val imageConversionAvif12Bit = boolPref("image_conversion_avif_12_bit", false)
    val imageConversionDownsizeGainMap = boolPref("image_conversion_downsize_gain_map", false)

    /** RAW HDR exports: 0 source headroom, 1 default controls boost, 2 current controls. */
    val rawHdrConversionMode = intPref("raw_hdr_conversion_mode", 1)
    val rawAutoExposureProtectHighlights = boolPref("raw_auto_exposure_protect_highlights", true)
    val rawHdrConversionAutoExposure = boolPref("raw_hdr_conversion_auto_exposure", false)

    val hardwareBitmapThreshold = intPref("hardware_bitmap_threshold", 16384)
    val preloadThumbAggressively = boolPref("preload_thumb_aggressively", false)

    /** Image/PDF thumbnail conversion and encoding jobs. */
    val thumbnailConvertSlots = intPref("thumbnail_convert_slots", 3)
    val archiveExtractSlots = intPref("archive_extract_slots", 3)
    val preferNativeHeifAvif = boolPref("prefer_native_heif_avif", false)
    val thumbnailMemoryBudget = boolPref("thumbnail_memory_budget", false)
    val animateItems = boolPref("animate_items", true)
    val desktopSite = boolPref("desktop_site", true)

    // About
    val backupBeforeUpdate = boolPref("backup_before_update", false)

    // Default off: release channel uses public GitHub Releases (recommended for LocalViewer).
    // CI channel needs Actions artifact access and is for snapshot builds only.
    val useCIUpdateChannel = boolPref("ci_update_channel", false)
    val updateIntervalDays = intPref("update_interval_days", 7)

    // Misc
    val languageFilter = intPref("language_filter", -1)
    val downloadSortMode = intPref("download_sort_mode", 0)
    val downloadFilterMode = intPref("download_filter_mode", 0)
    val hasSignedIn = boolPref("has_signed_in", false)

    // Local viewer: never force EH sign-in
    val needSignIn = boolPref("need_sign_in", false)
    val gridView = boolPref("grid_view", false)
    val qSSaveProgress = boolPref("qs_save_progress", true)
    val displayName = stringOrNullPref("display_name")
    val avatar = stringOrNullPref("avatar")
    val recentDownloadLabel = stringOrNullPref("recent_download_label")

    var downloadScheme by stringOrNullPref("image_scheme")
    var downloadAuthority by stringOrNullPref("image_authority")
    var downloadPath by stringOrNullPref("image_path")
    var downloadQuery by stringOrNullPref("image_query")
    var downloadFragment by stringOrNullPref("image_fragment")
    var archivePasswds by stringSetPref("archive_passwds")
    val archiveRememberPassword = boolPref("archive_remember_password", true)
    val archiveUsePasswordBook = boolPref("archive_use_password_book", true)
    val archiveAddToPasswordBook = boolPref("archive_add_to_password_book", false)
    var appLinkVerifyTip by boolPref("app_link_verify_tip", false)
    var hasDefaultDownloadLabel by boolPref("has_default_download_label", false)
    var removeImageFiles by boolPref("include_pic", true)
    var recentFavCat by intPref("recent_fav_cat", -2)
    var clipboardTextHashCode by intPref("clipboard_text_hash_code", 0)
    var requestNewsTime by intPref("request_news_time", 0).observed { updateWhenRequestNewsChanges() }
    var lastDawnDays by intPref("last_dawn_days", 0)
    var recentToplist by stringPref("recent_toplist", "11")
    var defaultDownloadLabel by stringOrNullPref("default_download_label")
    var lastUpdateTime by longPref("last_update_time", BuildConfig.COMMIT_TIME)

    // Reader
    val cropBorder = boolPref("crop_borders", false)
    val colorFilter = boolPref("pref_color_filter_key", false)
    val colorFilterValue = intPref("color_filter_value", 0)
    val colorFilterMode = intPref("color_filter_mode", 0)

    // Bit flags: sepia = 1, contrast = 2. Preserves the old exclusive selections.
    val comicColorFilter = intPref("comic_color_filter", 0)
    val comicSepiaStrength = intPref("comic_sepia_strength", 100)
    val comicContrastStrength = intPref("comic_contrast_strength", 50)
    val comicLevelsEnabled = boolPref("comic_levels_enabled", false)
    val comicBlackLevel = intPref("comic_black_level", 0)
    val comicWhiteLevel = intPref("comic_white_level", 255)
    val readerGrayscaleDithering = boolPref("reader_grayscale_dithering", false)
    val customBrightness = boolPref("pref_custom_brightness_key", false)
    val customBrightnessValue = intPref("custom_brightness_value", 0)
    val readingMode = intPref("pref_default_reading_mode_key", ReadingModeType.WEBTOON.prefValue)
    val readingModeQuickSwitch = intPref("reader_reading_mode_quick_switch", ReadingModeQuickSwitch.MENU.prefValue)
    internal val previousReadingMode = intPref("reader_previous_reading_mode", -1)

    internal fun selectReadingMode(mode: Int) = edit { prefs ->
        val current = prefs[readingMode]
        if (mode != current) {
            prefs[previousReadingMode] = current
            prefs[readingMode] = mode
        }
    }

    const val EBOOK_FONT_SERIF = 0
    const val EBOOK_FONT_SANS = 1
    const val EBOOK_FONT_SYSTEM = 2
    const val EBOOK_ALIGN_START = 0
    const val EBOOK_ALIGN_JUSTIFY = 1
    const val EBOOK_ALIGN_START_HYPHEN = 2
    const val EBOOK_ALIGN_JUSTIFY_HYPHEN = 3

    /** Ebook text font: 0=serif, 1=sans, 2=system. PDF reader ebooks only. */
    val ebookFont = intPref("pref_ebook_font", EBOOK_FONT_SYSTEM)

    const val EBOOK_PARA_AUTO = 0
    const val EBOOK_PARA_HARD = 1
    const val EBOOK_PARA_SOFT = 2

    const val EBOOK_CHARSET_AUTO = 0
    const val EBOOK_CHARSET_AUTO_ZH = 1
    const val EBOOK_CHARSET_AUTO_JA = 2
    const val EBOOK_CHARSET_AUTO_KO = 3
    const val EBOOK_CHARSET_UTF8 = 4
    const val EBOOK_CHARSET_UTF16LE = 5
    const val EBOOK_CHARSET_UTF16BE = 6
    const val EBOOK_CHARSET_GBK = 7
    const val EBOOK_CHARSET_GB18030 = 8
    const val EBOOK_CHARSET_BIG5 = 9
    const val EBOOK_CHARSET_SJIS = 10
    const val EBOOK_CHARSET_EUCKR = 11
    const val EBOOK_CHARSET_1252 = 12

    /** Body type size 6–30, larger = larger glyphs. Fraction of page width, not content width. */
    val ebookFontSize = intPref("pref_ebook_font_size", 24)

    /**
     * TXT/HTML/FB2/Markdown decode. 0=auto (default), then language-biased auto
     * 1=Chinese / 2=Japanese / 3=Korean, then UTF-8 / UTF-16LE / UTF-16BE /
     * GBK / GB18030 / Big5 / Shift_JIS / EUC-KR / Windows-1252.
     * Language-biased auto still prefers UTF-8 when the sample is well-formed.
     */
    val ebookSeamlessScrolling = boolPref("pref_ebook_seamless_scrolling", true)
    val ebookCharset = intPref("pref_ebook_charset", 0)

    /** 0=auto, 1=hard-wrap join, 2=one paragraph per line (extra blanks collapse). */
    val ebookParagraphMode = intPref("pref_ebook_paragraph_mode", EBOOK_PARA_AUTO)

    /** Line height as percent of em (100–200). Default 150 (1.5). */
    val ebookLineHeight = intPref("pref_ebook_line_height", 150)

    /** Extra space after a paragraph as percent of em (0–200). Default 100 (1 em). */
    val ebookParagraphSpacing = intPref("pref_ebook_paragraph_spacing", 100)

    /** First-line indent in em (0 / 1 / 2). Default 2. */
    val ebookIndent = intPref("pref_ebook_indent", 2)

    /** 0=start, 1=justify, 2=start with hyphenation, 3=justify with hyphenation. */
    val ebookAlign = intPref("pref_ebook_align", EBOOK_ALIGN_JUSTIFY_HYPHEN)

    /**
     * When on, left / center / right / justify in the book replaces [ebookAlign]
     * for that paragraph. Off keeps the reader alignment for every paragraph.
     */
    val ebookBookAlign = boolPref("pref_ebook_book_align", true)

    /** EPUB/MOBI pictures. Off shows text only. Default on. */
    val ebookShowPictures = boolPref("pref_ebook_show_pictures", true)

    /**
     * PDF/text continuous scroll. Off (default): compose a page when it reaches the screen.
     * On: compose and draw the next page before it scrolls in.
     */
    val vectorComposeAhead = boolPref("pref_vector_compose_ahead", false)

    /** Left and right page margin as percent of page width (4–12). Default 7. */
    val ebookMargin = intPref("pref_ebook_margin", 7)

    /** Top and bottom inset as percent of page height (0–12). Default 2. */
    val ebookVerticalMargin = intPref("pref_ebook_vertical_margin", 2)
    val orientationMode = intPref("pref_default_orientation_type_key", OrientationType.DEFAULT.prefValue)
    val showReaderSeekbar = boolPref("pref_show_reader_seekbar", true)
    val readerHideFab = boolPref("pref_reader_hide_fab", false)
    val showPageNumber = boolPref("pref_show_page_number_key", true)

    /** Hide reader title/top app bar (bottom bar + seekbar still show when chrome is visible). Default on. */
    val readerHideTopBar = boolPref("pref_reader_hide_top_bar", true)

    /**
     * Reader bottom bar: photo-grid button instead of decode size.
     * Default on. RAR / 7z / EPUB / TAR keep decode size either way.
     */
    val readerPhotoGrid = boolPref("pref_reader_photo_grid", true)

    /**
     * After a reader page decodes, write a 768px photo-grid thumb for later grid use.
     * Default on.
     */
    val readerGeneratePageThumb = boolPref("pref_reader_generate_page_thumb", false)

    /**
     * PDF reader. On: image PDFs use embedded images for pages and the photo grid.
     * Off: every page is [android.graphics.pdf.PdfRenderer].
     * Comic ebooks use [comicEbookDirectImage]. The image reader does not read this flag.
     * Stored default is off.
     */
    val pdfFileOpenToast = boolPref("pdf_file_open_toast", true)
    val pdfDirectImage = boolPref("pref_pdf_direct_image", false)

    /**
     * PDF reader. On: MOBI/AZW/AZW3 comics use embedded images for pages and the photo grid.
     * Off: those comics stay ebook page bitmaps. Text novels stay reflowed either way.
     * The image reader does not read this flag. Stored default is off.
     */
    val comicEbookDirectImage = boolPref("pref_comic_ebook_direct_image", false)

    /** Last open tab in the reader settings bottom sheet (0=mode, 1=general, 2=filter). */
    val readerSettingsTab = intPref("pref_reader_settings_tab", 0)
    val readerTheme = intPref("pref_reader_theme_key", 1)

    /**
     * Ebook page + reader backdrop. Same values as [readerTheme]
     * (0 white, 1 black, 2 gray, 3 auto, 4 Solarized Light, 5 Solarized Dark).
     * Image/PDF reader keep [readerTheme].
     */
    val ebookTheme = intPref("pref_ebook_theme_key", 3)

    const val DOUBLE_TAP_OFF = 0
    const val DOUBLE_TAP_ZOOM = 1
    const val DOUBLE_TAP_GALLERY = 2
    const val DOUBLE_TAP_EXIT = 3
    val readerDoubleTapAction = intPref("reader_double_tap_action", DOUBLE_TAP_GALLERY)
    val readerFastTap = boolPref("reader_fast_tap", false)

    /**
     * Fit-rotate mode: 0=off, 1=CW, 2=CCW ([eu.kanade.tachiyomi.ui.reader.setting.AutoRotateMode]).
     * Default CW (matches previous auto-on + clockwise).
     */
    val autoRotateMode = intPref("pref_auto_rotate_mode", 0)

    /**
     * In-app video player: turn the screen to match the video (landscape video to landscape).
     * Default on, which is the previous always-on behavior. The player button toggles this.
     */
    val videoRotateWithVideo = boolPref("video_rotate_with_video", true)

    /** Seek only when the video is longer than 3 minutes. */
    const val MEDIA3_RESUME_AUTO = 0

    /** Always seek to the saved position. */
    const val MEDIA3_RESUME_ON = 1

    /** Start at the beginning. */
    const val MEDIA3_RESUME_OFF = 2

    /**
     * In-app player position restore. [MEDIA3_RESUME_AUTO] seeks only when the
     * video is longer than 3 minutes. [MEDIA3_RESUME_ON] always. [MEDIA3_RESUME_OFF] starts at 0.
     */
    const val MEDIA3_HDR = 0
    const val MEDIA3_SKIV = 1
    const val MEDIA3_SKIV_WCG = 2
    const val MEDIA3_SKIV_PIECEWISE = 3
    const val MEDIA3_SKIV_PIECEWISE_WCG = 4
    const val MEDIA3_MPCVR = 5
    const val MEDIA3_MPCVR_WCG = 6
    val media3HdrToneMapping = intPref("media3_hdr_tone_mapping", MEDIA3_HDR)

    fun media3SdrFallback(mode: Int): Int = when (mode) {
        MEDIA3_SKIV_WCG -> MEDIA3_SKIV
        MEDIA3_SKIV_PIECEWISE_WCG -> MEDIA3_SKIV_PIECEWISE
        MEDIA3_MPCVR_WCG -> MEDIA3_MPCVR
        else -> mode
    }

    val media3PlaybackResume = intPref("media3_playback_resume", MEDIA3_RESUME_AUTO)
    internal val media3SubtitleHistory = stringPref("media3_subtitle_history", "")

    const val MEDIA3_AUDIO_OFF = 0
    const val MEDIA3_AUDIO_DEVICE = 1
    const val MEDIA3_AUDIO_STEREO = 2
    const val MEDIA3_AUDIO_PASSTHROUGH = 3
    const val MEDIA3_AUDIO_DIALOGUE = 4
    const val MEDIA3_AUDIO_NIGHT = 5
    const val MEDIA3_AUDIO_MONO = 6
    const val MEDIA3_AUDIO_USB_DIRECT = 7
    const val MEDIA3_AUDIO_STEREO_CENTER = 8
    const val MEDIA3_AUDIO_STEREO_BOOST = 9

    /** In-app video audio output: original, device layout, stereo, or encoded passthrough. */
    val media3AudioDownmixing = intPref("media3_audio_downmixing", MEDIA3_AUDIO_DEVICE)
    internal val media3PlayerBrightness = intPref("media3_player_brightness", -1)
    internal val media3PlayerVolume = floatPref("media3_player_volume", -1f)
    internal val media3PlayerCrop = boolPref("media3_player_crop", false)
    internal val media3DisplayColor = intPref("media3_display_color", 0)
    const val FRAME_RATE_MATCH_OFF = 0
    const val FRAME_RATE_MATCH_SEAMLESS = 1
    const val FRAME_RATE_MATCH_ALWAYS = 2
    internal val media3FrameRateMatch = intPref("media3_frame_rate_match", FRAME_RATE_MATCH_SEAMLESS)
    internal val media3MediaControl = intPref("media3_media_control", 0)
    internal val media3PlaybackMode = intPref("media3_playback_mode", 0)
    internal val media3RotateMode = intPref("media3_rotate_mode", 0)
    internal val media3VideoLoopMode = intPref("media3_video_end_mode", 3)

    internal fun media3VideoAspectRatio(videoId: Long, clipStart: Long?) = intPref("media3_video_aspect_ratio_${videoId}_${clipStart ?: "full"}", 0)

    internal fun resetReaderGeneral(isDocument: Boolean, isPdfReader: Boolean) = edit { prefs ->
        prefs.remove(if (isDocument) ebookTheme else readerTheme)
        if (isDocument) prefs.remove(ebookShowPictures)
        if (isPdfReader) {
            prefs.remove(pdfFileOpenToast)
            prefs.remove(pdfDirectImage)
            prefs.remove(comicEbookDirectImage)
        }
        prefs.remove(musicShowInReader)
        prefs.remove(readerHdrDisplay)
        prefs.remove(readerHdrToneMapper)
        prefs.remove(readerOppoProxdr)
        prefs.remove(readerAdvancedColor)
        prefs.remove(readerCameraRaw)
        prefs.remove(disableReaderNetworkCache)
        prefs.remove(readerAllowNetworkCacheArchives)
        prefs.remove(readerNetworkCacheCompression)
        prefs.remove(readerAllowNetworkCacheRaw)
        prefs.remove(readerNetworkCacheCompressLossy)
        prefs.remove(readerLibDirectBitmap)
        prefs.remove(readerHardwareBitmap)
        prefs.remove(readerHiResOptimize)
        prefs.remove(readerComicRendering)
        prefs.remove(readerDecodeSize)
        prefs.remove(readerHiResSoftwareDownscale)
        prefs.remove(vectorComposeAhead)
        prefs.remove(readerPhotoGrid)
        prefs.remove(readerGeneratePageThumb)
        prefs.remove(showPageNumber)
        prefs.remove(readerHideTopBar)
        prefs.remove(showReaderSeekbar)
        prefs.remove(readerHideFab)
        prefs.remove(readerDoubleTapAction)
        prefs.remove(readerFastTap)
        prefs.remove(fullscreen)
        prefs.remove(cutoutShort)
        prefs.remove(readerLongTapAction)
        prefs.remove(readerTwoFingerDoubleTap)
        prefs.remove(keepScreenOnMode)
        prefs.remove(readWithVolumeKeysMode)
        prefs.remove(readWithVolumeKeysInverted)
        prefs.remove(readerGallerySortMode)
        prefs.remove(readerGallerySortAscending)
        prefs.remove(readerDecodeScaler)
    }

    internal fun resetMusicSettings() = edit { prefs ->
        prefs.remove(musicDock)
        prefs.remove(musicAutoDock)
        prefs.remove(musicBackground)
        prefs.remove(musicPauseForVideo)
        prefs.remove(musicCrossfade)
        prefs.remove(musicSeamless)
        prefs.remove(musicResumeProgress)
        prefs.remove(musicAfterPlayback)
        prefs.remove(musicHistoryGrid)
        prefs.remove(musicShowFavoriteTracks)
        prefs.remove(musicShowPlaylists)
        prefs.remove(musicShowInReader)
        prefs.remove(musicOpenMode)
        prefs.remove(musicDacStartupVolume)
        prefs.remove(musicDacDefaultVolume)
        prefs.remove(musicDopVolume)
        prefs.remove(musicOutput)
        prefs.remove(musicFallbackOutput)
        val music = HistorySection.Music.bit
        prefs[historyDefaultFilter] = (prefs[historyDefaultFilter] and music.inv()) or (historyDefaultFilter.defaultValue and music)
    }

    internal val musicDock = boolPref("music_dock", false)
    internal val musicShowInReader = boolPref("music_show_in_reader", true)
    internal val musicAutoDock = boolPref("music_auto_dock", true)
    internal val musicBackground = boolPref("music_background", true)
    internal val musicPauseForVideo = boolPref("music_pause_for_video", true)
    internal val musicCrossfade = boolPref("music_crossfade", true)
    internal val musicSeamless = boolPref("music_seamless", true)
    internal val musicResumeProgress = boolPref("music_resume_progress", true)
    internal val musicAfterPlayback = stringPref("music_after_playback", "Stop")
    internal val musicHistoryGrid = boolPref("music_history_grid", true)
    internal val musicShowFavoriteTracks = boolPref("music_show_favorite_tracks", true)
    internal val musicShowPlaylists = boolPref("music_show_playlists", true)
    internal val musicShelf = stringPref("music_shelf", "")
    internal val musicOpenMode = stringPref("music_open_mode", "PlayAlbum")
    val musicDacStartupVolume = boolPref("music_dac_startup_volume", false)
    val musicDacDefaultVolume = intPref("music_dac_default_volume", -10)
    internal fun musicDacVolume(vendorId: Int, productId: Int) = intPref("music_dac_volume_${vendorId}_$productId", musicDacDefaultVolume.value * 256)
    internal val musicSkipHostWarning = boolPref("music_skip_host_warning", false)
    internal val musicSkipNativeWarning = boolPref("music_skip_native_warning", false)
    internal val musicSkipDirectDopWarning = boolPref("music_skip_direct_dop_warning", false)
    internal val musicSkipDopWarning = boolPref("music_skip_dop_warning", false)
    internal val musicDopVolume = boolPref("music_dop_volume", false)
    internal val musicOutput = stringPref("music_output", "System")
    internal val musicFallbackOutput = stringPref("music_fallback_output", "System")

    internal fun saveMusicOutput(preferred: String, fallback: String) = edit { prefs ->
        prefs[musicOutput] = preferred
        prefs[musicFallbackOutput] = fallback
    }
    internal val musicPlayerVisible = boolPref("music_player_visible", false)
    internal val musicQueueCleared = boolPref("music_queue_cleared", false)

    internal fun saveMusicDock(auto: Boolean, dock: Boolean) = edit { prefs ->
        prefs[musicAutoDock] = auto
        prefs[musicDock] = dock
    }

    internal fun saveMusicSession(visible: Boolean, cleared: Boolean) = edit { prefs ->
        prefs[musicPlayerVisible] = visible
        prefs[musicQueueCleared] = cleared
    }

    /**
     * Coil decode size vs shorter screen edge:
     * 0=1.5x, 1=2x, 2=2.5x, 3=3x, 4=original
     * ([eu.kanade.tachiyomi.ui.reader.setting.DecodeSizeType]). Default 1.5x.
     * Ignored while [readerHiResOptimize] is on; that path decodes as original.
     * One-shot full-res: page menu "View original image".
     */
    val readerDecodeSize = intPref("pref_reader_decode_size", 4)

    /**
     * Kernel when the page is drawn smaller than the bitmap. 0 and 2 are the GPU
     * bilinear blit. 1 is nearest. 3–6 are AGSL kernels baked into a layer.
     * Same order as [readerUpscaleFilter]. The old single scaler pref is this key,
     * so a saved Lanczos choice stays on shrink and enlarge defaults to the GPU.
     * API 31–32 keep modes 3–6 on the bilinear blit. RAW and lib-direct formats skip it.
     */
    val readerDownscaleFilter = intPref("pref_reader_image_scaler", 0)

    /**
     * Kernel when the page is drawn larger than the bitmap. Default 0 keeps pinch
     * enlarge on the GPU blit. 1–6 match [readerDownscaleFilter].
     */
    val readerUpscaleFilter = intPref("pref_reader_upscale_filter", 0)

    /**
     * When on, [readerUpscaleFilter] stops at the fitted image and a downscale stops
     * at the source pixels. Pinch past that uses GPU scale. Default on.
     */
    val readerUpscaleLimit = boolPref("pref_reader_upscale_limit", false)

    /**
     * Kernel used once when decode size is 1.5×–3×, and for the 4096 px hi-res
     * cap when [readerHiResSoftwareDownscale] is on. 0 keeps the codec's own
     * subsample. 1–6 decode the full frame in software and resample down.
     * Same order as [readerDownscaleFilter]. Original size and lib-direct pages skip it.
     */
    val readerDecodeScaler = intPref("pref_reader_decode_scaler", 0)

    /**
     * When [readerHiResOptimize] is on, resample the 4096 px preview with
     * [readerDecodeScaler] instead of the codec subsample. Default off.
     */
    val readerHiResSoftwareDownscale = boolPref("pref_reader_hi_res_software_downscale", false)

    /** Use a screen-sized Coil preview under [readerHiResOptimize]. Default off. */
    val readerComicRendering = boolPref("pref_reader_comic_rendering", false)

    /**
     * Coil path only: skip the software intermediate used for QR detection and border crop.
     *
     * On: [allowHardware] decode, so QR and crop stay off. Off: software decode so those
     * run, then [com.hippo.ehviewer.coil.HardwareBitmapInterceptor] still uploads under
     * [hardwareBitmapThreshold]. The bitmap on screen is hardware either way.
     * Gain maps stay software ([Bitmap.copy] strips them). Custom formats (PDF, JXL,
     * JXR, JPEG 2000, PQ-AVIF, platform F16) always upload and do not read this flag.
     * Default on.
     */
    val readerHardwareBitmap = boolPref("pref_reader_hardware_bitmap", true)

    /**
     * Cap the first still decode at 4096 px on the long edge. Pinch-zoom past that
     * decodes the file once more and keeps it until the page leaves the viewport.
     * Zooming back shows the 4096 px bitmap without decoding again.
     */
    val readerHiResOptimize = boolPref("pref_reader_hi_res_optimize", true)

    /**
     * Lib stills (JXL / JXR / PQ-AVIF): decode to Bitmap and skip Ultra HDR JPEG convert.
     * Default off = convert + Coil (deep color reduced; WCG only as encode tags).
     * Advanced-color AVIF always bypasses conversion to preserve source precision.
     * When on: [com.hippo.ehviewer.image.hdr.LibDirectDecode]; with [readerAdvancedColor]
     * preserves P3/BT.2020 + F16 where useful; advanced off rematrixes wide→709.
     * Network/SMB/WebDAV keep original when on. Browse covers still convert to small JPEG.
     * Camera RAW always uses the direct bitmap, whether this is on or off.
     */
    val readerLibDirectBitmap = boolPref("pref_reader_lib_direct_bitmap_v2", true)

    /**
     * Window HDR presentation only: when a composed page has a gain map and the
     * display supports HDR, set [android.view.Window.setColorMode] to
     * [android.content.pm.ActivityInfo.COLOR_MODE_HDR].
     *
     * Does **not** disable convert (JXR/PQ/JXL → Ultra HDR) or gain-map decode —
     * those always run so files open; off = SDR base presentation without window HDR.
     *
     * Camera RAW ignores [readerAdvancedColor] while this is on: the bitmap is
     * deep color, and a HDR panel also gets Android 16 HDR (COLOR_MODE_HDR).
     * A panel that is not HDR keeps the deep-color bitmap and does not request HDR.
     */
    val readerSdrToneMappingEnabled: Boolean
        get() = !readerHdrDisplay.value && readerHdrToneMapper.value != 0

    val readerHdrToneMapper = intPref("reader_hdr_tone_mapper", 0)
    val readerHdrAutoToneCurve = boolPref("reader_hdr_auto_tone_curve", true)
    val readerHdrToneShoulder = intPref("reader_hdr_tone_shoulder_v2", 50)
    val readerHdrToneRange = intPref("reader_hdr_tone_range", 10000)

    val readerHdrDisplay = boolPref("pref_reader_hdr_display", true)

    /**
     * OPPO / OnePlus / realme **ProXDR** HEIC: after platform HEIC decode, attach
     * [android.graphics.Gainmap] from the proprietary trailer (same present path as
     * Ultra HDR / gain-map AVIF — **no** UHDR JPEG convert). Off = SDR base only.
     * Experimental — boost math is reverse-engineered from OEM samples.
     */
    val readerOppoProxdr = boolPref("pref_reader_oppo_proxdr", false)

    /**
     * Reader wide color + high bit depth master (default **on**).
     *
     * When on and the display supports WCG:
     * - Window [ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT] for the reader session
     *   (HDR still wins while HDR pages are composed).
     * - Platform stills: ImageDecoder keeps embedded ICC (sRGB stays sRGB-tagged;
     *   P3 stays P3 — no forced target ColorSpace).
     * - Lib-direct: preserve P3/BT.2020 and extra F16 for SDR-709.
     * - High-depth PNG uses F16 automatically; ordinary 8-bit PNG keeps the system path.
     *   Supported wide-gamut/HDR cICP PNG uses native color management.
     *
     * When off: PNG uses the normal system decoder; other lib paths rematrix wide→709;
     * no WCG window or forced high-depth PNG decode.
     * Camera RAW uses this as deep color only while [readerHdrDisplay] is off.
     * HDR display on ignores this switch and still decodes the deep-color bitmap.
     */
    val readerAdvancedColor = boolPref("pref_reader_advanced_color", true)

    /**
     * Decode camera RAW sensor data in the reader. Off shows the embedded preview,
     * then an 8-bit decode when the file has no embedded image.
     */
    val readerCameraRaw = boolPref("pref_reader_camera_raw", false)

    /**
     * Camera RAW exposure in tenths of an EV (−30..30). 0 is as-shot sensor white.
     * DNG BaselineExposure is included. The sum is applied before the tone curve.
     */
    val readerRawExposure = intPref("pref_reader_raw_exposure", 0)

    /**
     * Camera RAW white balance.
     * 0 camera, 1 auto, 2 daylight, 3 cloudy, 4 shade, 5 tungsten,
     * 6 fluorescent, 7 flash, 8 kelvin.
     */
    val readerRawWhiteBalance = intPref("pref_reader_raw_white_balance", 0)

    /** Camera RAW Kelvin white balance, 2000..12000. Used when [readerRawWhiteBalance] is kelvin. */
    val readerRawKelvin = intPref("pref_reader_raw_kelvin", 5200)

    /**
     * Camera RAW highlight protection in tenths of a stop (0..30).
     * 0 leaves samples above sensor white as they are. Deep color and HDR only.
     */
    val readerRawHighlight = intPref("pref_reader_raw_highlight", 0)

    /** Camera RAW shadows, −100..100. 0 leaves dark areas alone. */
    val readerRawShadows = intPref("pref_reader_raw_shadows", 0)

    /** Camera RAW midtones, −100..100. 0 leaves the middle of the picture alone. */
    val readerRawMidtones = intPref("pref_reader_raw_midtones", 0)

    /** Camera RAW highlights, −100..100. 0 leaves bright areas alone. */
    val readerRawHighlights = intPref("pref_reader_raw_highlights", 0)

    /**
     * SDR camera look (8-bit and deep color): hue, saturation, tone curve,
     * and DNG baseline exposure. Off keeps a linear develop plus the exposure slider.
     * HDR ignores this and uses [readerRawHdrLinear].
     */
    val readerRawCameraLook = boolPref("pref_reader_raw_camera_look", true)
    val readerRawAutoExposure = boolPref("pref_reader_raw_auto_exposure", false)

    /**
     * HDR RAW stays linear Rec.2020 and skips the camera look.
     * Off keeps hue/saturation, the tone curve, and baseline exposure.
     */
    val readerRawHdrLinear = boolPref("pref_reader_raw_hdr_linear", false)

    /**
     * HDR shoulder, 0..100, for camera-look HDR and linear HDR.
     * 0 leaves the developed highlights. 100 lifts the sampled peak toward the HDR target.
     * 50 is halfway there in stops. Only the top two stops below the peak change.
     */
    val readerRawShoulder = intPref("pref_reader_raw_shoulder", 50)

    /** Target for RAW HDR highlight expansion, in nits (1000..10000). */
    val readerRawHdrTargetNits = intPref("pref_reader_raw_hdr_target_nits", 1500)

    /** Restore the RAW image controls to their defaults. Does not turn sensor decode off. */
    fun resetReaderRaw() {
        readerRawWhiteBalance.value = 0
        readerRawKelvin.value = 5200
        readerRawCameraLook.value = true
        readerRawAutoExposure.value = false
        readerRawHdrLinear.value = false
        readerRawShoulder.value = 50
        readerRawHdrTargetNits.value = 1500
        readerRawExposure.value = 0
        readerRawShadows.value = 0
        readerRawMidtones.value = 0
        readerRawHighlights.value = 0
        readerRawHighlight.value = 0
    }
    val fullscreen = boolPref("fullscreen", true)
    val cutoutShort = boolPref("cutout_short", true)
    val readerGallerySortMode = intPref("reader_gallery_sort_mode", 0)
    val readerGallerySortAscending = boolPref("reader_gallery_sort_ascending", true)
    val readerTwoFingerDoubleTap = intPref("reader_two_finger_double_tap", TwoFingerDoubleTapAction.FIRST_PAGE.prefValue)
    val keepScreenOnMode = intPref("reader_keep_screen_on_mode", KeepScreenOnMode.MIN_10.prefValue)
    val readerLongTapAction = boolPref("reader_long_tap", true)
    val pageTransition = intPref("reader_page_transition", 0)

    fun effectivePageTransition(slideshow: Boolean = readingMode.value == ReadingModeType.SLIDESHOW.prefValue): Int = PageTransitionType.resolve(pageTransition.value, slideshowPageTransition.value, slideshow).prefValue
    const val READER_VOLUME_KEYS_OFF = 0
    const val READER_VOLUME_KEYS_TURN_PAGES = 1
    const val READER_VOLUME_KEYS_CHANGE_GALLERIES = 2
    val readWithVolumeKeysMode = intPref("reader_volume_keys_mode", READER_VOLUME_KEYS_OFF)
    val readWithVolumeKeysInverted = boolPref("reader_volume_keys_inverted", false)
    val grayScale = boolPref("pref_grayscale", false)
    val invertedColors = boolPref("pref_inverted_colors", false)
    val readerWebtoonNav = intPref("reader_navigation_mode_webtoon", 0)
    val readerPagerNav = intPref("reader_navigation_mode_pager", 0)
    val readerPagerNavInverted = intPref("reader_tapping_inverted_2", 0)
    val readerWebtoonNavInverted = intPref("reader_tapping_inverted_webtoon_2", 0)
    val webtoonSidePadding = intPref("webtoon_side_padding", 0)
    val navigateToPan = boolPref("navigate_pan", true)
    val slideshowCustomBrightness = boolPref("slideshow_custom_brightness", false)
    val slideshowCustomBrightnessValue = intPref("slideshow_custom_brightness_value", 0)

    // -1 inherits the general reading-mode transition.
    val slideshowPageTransition = intPref("slideshow_page_transition", PageTransitionType.FADE_BLEND.prefValue)

    // -1 inherits general rendering settings; explicit sizes bypass hi-res optimization.
    val slideshowDecodeSizeOverride = intPref("slideshow_decode_size_override", DecodeSizeType.SCALE_2.prefValue)

    private fun slideshowDecodeSize(): DecodeSizeType? {
        if (readingMode.value != ReadingModeType.SLIDESHOW.prefValue) return null
        val override = slideshowDecodeSizeOverride.value
        return DecodeSizeType.entries.find { it.prefValue == override }
    }

    fun effectiveReaderHiResOptimize(): Boolean = readerHiResOptimize.value && slideshowDecodeSize() == null

    fun effectiveReaderDecodeSize(): DecodeSizeType = slideshowDecodeSize() ?: if (readerHiResOptimize.value) {
        DecodeSizeType.ORIGIN
    } else {
        DecodeSizeType.fromPreference(readerDecodeSize.value)
    }

    val slideshowKeepScreenOn = boolPref("slideshow_keep_screen_on_override", true)
    val slideshowShowPageNumber = boolPref("slideshow_show_page_number_override", false)
    val slideshowDisplaySeconds = intPref("slideshow_display_seconds", 5)
    val slideshowPlaybackMode = intPref("slideshow_playback_mode", SlideshowPlaybackMode.REPEAT.prefValue)
    val slideshowDualPages = boolPref("slideshow_dual_pages_enabled", false)
    val slideshowFillScreen = boolPref("slideshow_scale_override", false)
    val slideshowAutoScroll = boolPref("slideshow_auto_scroll", true)
    val slideshowRelativeScrollSpeed = boolPref("slideshow_relative_scroll_speed", true)

    // Rendered screen pixels per second; zero uses the photo display interval.
    val slideshowAutoScrollSpeed = intPref("slideshow_auto_scroll_speed", 0)

    val readerScreenWidgetPosition = intPref("reader_screen_widget_position", 1)
    internal val lastReaderScreenWidgetPosition = intPref("reader_last_screen_widget_position", 1)
    val readerShowClock = boolPref("reader_show_clock", true)
    val readerUseExifDate = boolPref("reader_use_exif_date", true)
    val readerSmallClock = boolPref("reader_small_clock", true)
    val readerShowImageInfo = boolPref("reader_show_image_info", true)
    val readerShowColorSpace = boolPref("reader_show_color_space", true)
    val readerShowExifInfo = boolPref("reader_show_exif_info", true)
    val readerShowLensModel = boolPref("reader_show_lens_model", false)
    val readerUseRawColorStrings = boolPref("reader_use_raw_color_strings", false)
    val readerShowFileName = boolPref("reader_show_file_name", false)
    val readerWidgetAutoAlign = boolPref("reader_widget_auto_align", true)

    // 0=off, 1=top left, 2=top right, 3=bottom left, 4=bottom right, 5=random.
    // Keep the stored position when upgrading from the clock-only widget.
    val slideshowScreenWidgetPosition = intPref("slideshow_clock_position", 5)
    internal val lastSlideshowScreenWidgetPosition = intPref("slideshow_last_screen_widget_position", 5)
    val slideshowShowClock = boolPref("slideshow_show_clock", true)
    val slideshowUseExifDate = boolPref("slideshow_use_exif_date", true)
    val slideshowSmallClock = boolPref("slideshow_small_clock", false)
    val slideshowShowImageInfo = boolPref("slideshow_show_image_info", false)
    val slideshowShowColorSpace = boolPref("slideshow_show_color_space", false)
    val slideshowShowExifInfo = boolPref("slideshow_show_exif_info", false)
    val slideshowShowLensModel = boolPref("slideshow_show_lens_model", false)
    val slideshowUseRawColorStrings = boolPref("slideshow_use_raw_color_strings", false)
    val slideshowShowFileName = boolPref("slideshow_show_file_name", false)
    val slideshowWidgetAutoAlign = boolPref("slideshow_widget_auto_align", false)

    // -1 inherits the general auto-rotate mode; 0=off, 1=CW, 2=CCW.
    val slideshowAutoRotateOverride = intPref("slideshow_auto_rotate_override", -1)

    val imageScaleType = intPref("pref_image_scale_type_key", 1)
    val landscapeZoom = boolPref("landscape_zoom", false)

    /**
     * Landscape dual-page behavior (not a reading mode).
     * - LTR/RTL/Vertical: two pages side-by-side; next advances one spread.
     * - Webtoon/continuous: horizontal continuous strip (no pairing).
     * - Vertical paged / portrait: unchanged.
     */
    val dualPageLandscape = boolPref("pref_dual_page_landscape", true)
    const val WEBTOON_LANDSCAPE_OFF = 0
    const val WEBTOON_LANDSCAPE_HORIZONTAL = 1
    const val WEBTOON_LANDSCAPE_DUAL = 2
    val webtoonLandscapeMode = intPref("pref_webtoon_landscape_mode", WEBTOON_LANDSCAPE_HORIZONTAL)
    val pdfWebtoonLandscapeMode = intPref("pref_pdf_webtoon_landscape_mode", WEBTOON_LANDSCAPE_DUAL)

    /** Horizontal strip scroll and seek-bar direction in webtoon modes. On (default): RTL. */
    val webtoonRtl = boolPref("pref_webtoon_rtl", true)

    const val LANDSCAPE_COVER_AUTO = 0
    const val LANDSCAPE_COVER_ON = 1
    const val LANDSCAPE_COVER_OFF = 2

    /**
     * Dual-page landscape cover.
     * [LANDSCAPE_COVER_AUTO]: solo page 0 only when a persisted decode says it is landscape.
     * [LANDSCAPE_COVER_ON]: always solo page 0.
     * [LANDSCAPE_COVER_OFF]: never solo page 0.
     * The mark is written whenever page 0 is decoded (cover thumb or reader), in every mode.
     */
    val landscapeCover = intPref("pref_landscape_cover_mode", LANDSCAPE_COVER_OFF)

    /**
     * Pager dual (LTR / RTL / vertical): when on, each page occupies half the
     * screen (gutter gap). When off, the pair is height-fitted and centered
     * with no gap between pages.
     */
    val dualPageGap = boolPref("pref_dual_page_gap", false)
    val zoomStart = intPref("pref_zoom_start_key", 1)

    /** Press & hold zoom percentage: 0 = Off, 120..200 = 1.2x..2x. */
    val pressHoldZoom = intPref("pref_press_hold_zoom", 0)
    internal val lastPressHoldZoom = intPref("pref_last_press_hold_zoom", DEFAULT_PRESS_HOLD_ZOOM)

    /** When on, long press toggles zoom on/off; when off, zooms only while held. */
    val pressHoldZoomToggle = boolPref("pref_press_hold_zoom_toggle", false)
    val showNavigationOverlayNewUser = boolPref("reader_navigation_overlay_new_user", true)
    val showNavigationOverlayOnStart = boolPref("reader_navigation_overlay_on_start", false)
    val stripExtraneousAds = boolPref("strip_extraneous_ads", false)

    /**
     * Full-screen flash after paged (gallery) page turns to reduce E-Ink ghosting.
     * Webtoon / continuous vertical are unaffected.
     */
    val eInkRefreshEnabled = boolPref("pref_eink_refresh_enabled", false)

    /** Flash duration in ms (100–1500, typically stepped by 100). */
    val eInkRefreshDuration = intPref("pref_eink_refresh_duration", 100)

    /** Refresh every N page changes (1–10). */
    val eInkRefreshInterval = intPref("pref_eink_refresh_interval", 1)

    /** 0=black, 1=white, 2=white then black. */
    val eInkRefreshStyle = intPref("pref_eink_refresh_style", 0)

    init {
        edit { pref ->
            if ("CN" == Locale.getDefault().country) {
                if (showTagTranslations !in pref) pref[showTagTranslations] = true
            }
            val legacyZoom = boolPref("pref_double_tap_to_zoom", false)
            if (legacyZoom in pref) {
                if (readerDoubleTapAction !in pref && pref[legacyZoom]) pref[readerDoubleTapAction] = DOUBLE_TAP_ZOOM
                pref.remove(legacyZoom)
            }
            val orientation = pref[orientationMode]
            if (OrientationType.entries.none { it.prefValue == orientation }) {
                pref.remove(orientationMode)
            }
        }
    }

    interface Delegate<R> {
        fun changesFlow(): Flow<Unit>
        operator fun getValue(thisRef: Any?, prop: KProperty<*>?): R
        operator fun setValue(thisRef: Any?, prop: KProperty<*>?, value: R)
    }

    private fun intArrayPref(key: String, count: Int) = object : Delegate<IntArray> {
        private val delegates = Array(count) { intPref("${key}_$it", 0) }
        override fun changesFlow(): Flow<Unit> = delegates.asFlow().flatMapMerge { it.changesFlow() }.conflate()
        override fun getValue(thisRef: Any?, prop: KProperty<*>?) = IntArray(delegates.size) { delegates[it].value }
        override fun setValue(thisRef: Any?, prop: KProperty<*>?, value: IntArray) {
            check(value.size == count)
            edit { pref -> value.zip(delegates) { v, d -> pref[d] = v } }
        }
    }

    private fun stringArrayPref(key: String, count: Int, defMetaValue: String) = object : Delegate<Array<String>> {
        private val delegates = Array(count) { stringPref("${key}_$it", "$defMetaValue $it") }
        override fun changesFlow(): Flow<Unit> = delegates.asFlow().flatMapMerge { it.changesFlow() }.conflate()
        override fun getValue(thisRef: Any?, prop: KProperty<*>?) = Array(delegates.size) { delegates[it].value }
        override fun setValue(thisRef: Any?, prop: KProperty<*>?, value: Array<String>) {
            check(value.size == count)
            edit { pref -> value.zip(delegates) { v, d -> pref[d] = v } }
        }
    }
}
