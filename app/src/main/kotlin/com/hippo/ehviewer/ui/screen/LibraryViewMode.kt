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
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ehviewer.core.database.model.LOCAL_GALLERY_KIND_ARCHIVE
import com.ehviewer.core.database.model.LOCAL_GALLERY_KIND_FOLDER
import com.ehviewer.core.database.model.LOCAL_GALLERY_KIND_IMAGE_FILE
import com.ehviewer.core.database.model.LOCAL_GALLERY_KIND_VIDEO_FILE
import com.ehviewer.core.database.model.LOCAL_GALLERY_KIND_VIDEO_FOLDER
import com.ehviewer.core.database.model.LocalGalleryEntity
import com.ehviewer.core.database.model.isLibraryGalleryKind
import com.ehviewer.core.i18n.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.asMutableState
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.library.BrowseSquareGridPersist
import com.hippo.ehviewer.library.ZipPaths
import com.hippo.ehviewer.library.isMedia3UnsupportedVideoFileName
import com.hippo.ehviewer.library.libraryBrowseRelative
import com.hippo.ehviewer.library.naturalCompare
import com.hippo.ehviewer.library.stableGalleryId
import com.hippo.ehviewer.ui.main.ChoiceSubmenu
import com.hippo.ehviewer.ui.main.SquareGridMode
import com.hippo.ehviewer.ui.theme.ThemeSelectorRequest

/** Library gallery secondary sort ([Settings.librarySortMode]). */
enum class LibrarySortMode(val prefValue: Int) {
    Name(0),
    Date(1),
    ;

    companion object {
        fun fromPref(value: Int): LibrarySortMode = when (value) {
            Date.prefValue -> Date
            else -> Name // includes legacy exclusive Last-open (=2)
        }
    }
}

internal enum class ArtistAction(val label: Int) {
    Artist(com.hippo.ehviewer.R.string.music_sort_artist),
    Play(R.string.browse_play),
    Shuffle(com.hippo.ehviewer.R.string.music_shuffle),
}

internal enum class ArtistOpenActions(val tap: ArtistAction, val hold: ArtistAction) {
    ArtistPlay(ArtistAction.Artist, ArtistAction.Play),
    ArtistShuffle(ArtistAction.Artist, ArtistAction.Shuffle),
    PlayArtist(ArtistAction.Play, ArtistAction.Artist),
    PlayShuffle(ArtistAction.Play, ArtistAction.Shuffle),
    ShuffleArtist(ArtistAction.Shuffle, ArtistAction.Artist),
    ShufflePlay(ArtistAction.Shuffle, ArtistAction.Play),
    ;

    companion object {
        fun fromPref(value: Int) = entries.getOrNull(value) ?: ArtistPlay
    }
}

@Composable
internal fun ArtistOpenActionsMenu() {
    var artistActions by Settings.libraryArtistOpenActions.asMutableState()
    ChoiceSubmenu(
        title = stringResource(com.hippo.ehviewer.R.string.library_artist_open_actions),
        selected = ArtistOpenActions.fromPref(artistActions),
        choices = ArtistOpenActions.entries,
        label = { "${stringResource(it.tap.label)} / ${stringResource(it.hold.label)}" },
        onSelect = { artistActions = it.ordinal },
    )
}

internal enum class LibraryQuickButtons(val pref: Int, val label: Int) {
    Off(0, R.string.settings_square_grid_off),
    Loops(1, R.string.library_photo_all),
    On(2, R.string.settings_square_grid_on),
    ;

    companion object {
        fun fromPref(value: Int) = entries.firstOrNull { it.pref == value } ?: On
    }
}

internal enum class LibraryStartupMode(val pref: Int, val label: Int) {
    Photo(0, com.hippo.ehviewer.R.string.library_startup_photo),
    Music(1, com.hippo.ehviewer.R.string.music_title),
    LastUsed(2, com.hippo.ehviewer.R.string.library_last_used),
    ;

    fun opensMusic(lastMusic: Boolean) = this == Music || (this == LastUsed && lastMusic)

    companion object {
        fun fromPref(value: Int) = entries.firstOrNull { it.pref == value } ?: Photo
    }
}

internal enum class LibraryStartupTab(val pref: Int, val label: Int) {
    Media(0, R.string.browse_mode_media),
    LastUsed(1, com.hippo.ehviewer.R.string.library_last_used),
    ;

    companion object {
        fun fromPref(value: Int) = entries.firstOrNull { it.pref == value } ?: Media
    }
}

/** Library screen section ([Settings.librarySection]). Tap the section header to swap Photos ↔ Videos. */
enum class LibrarySection(val prefValue: Int) {
    Galleries(0),
    Videos(1),
    ;

    companion object {
        fun fromPref(value: Int): LibrarySection = when (value) {
            Videos.prefValue -> Videos
            else -> Galleries
        }
    }
}

/** Swap Photos ↔ Videos. Same action as tapping the library section header. */
fun toggleLibrarySection() {
    Settings.librarySection.value = when (LibrarySection.fromPref(Settings.librarySection.value)) {
        LibrarySection.Galleries -> LibrarySection.Videos.prefValue
        LibrarySection.Videos -> LibrarySection.Galleries.prefValue
    }
}

/** Long-pressing the Library icon mirrors the active section header. */
fun toggleLibraryGrouping(librarySelected: Boolean) {
    if (librarySelected && Settings.libraryLastMusic.value) {
        Settings.libraryGroupByAlbum.value = !Settings.libraryGroupByAlbum.value
        return
    }
    when (LibrarySection.fromPref(Settings.librarySection.value)) {
        LibrarySection.Videos -> toggleLibraryVideoMode()
        LibrarySection.Galleries -> toggleLibraryPhotoMode()
    }
}

/** Video library listing ([Settings.libraryVideoMode]). */
enum class LibraryVideoMode(val prefValue: Int) {
    Folders(0),
    Files(1),
    ;

    companion object {
        fun fromPref(value: Int): LibraryVideoMode = when (value) {
            Files.prefValue -> Files
            else -> Folders
        }
    }
}

/**
 * Library videos use Media3 when the main player switch is on, or when that switch is
 * off and [media3ForLibrary] is on for the all-videos list or a library video folder.
 * When [skipUnsupported] is true, unsupported formats swap primary to external.
 * [longPress] takes the other player.
 */
fun libraryVideoFileUsesMedia3(
    media3: Boolean,
    media3ForLibrary: Boolean,
    videoMode: LibraryVideoMode,
    libraryVideoFolder: Boolean = false,
    longPress: Boolean = false,
    skipUnsupported: Boolean = false,
): Boolean {
    val librarySurface = videoMode == LibraryVideoMode.Files || libraryVideoFolder
    val basePrimary = media3 || (media3ForLibrary && librarySurface)
    val primary = basePrimary && !skipUnsupported
    return if (longPress) !primary else primary
}

/**
 * Local folder-browse videos use Media3 when the main switch is on, or when that
 * switch is off and [media3ForLocalFiles] is on. When [skipUnsupported] is true,
 * unsupported formats swap primary to external. [longPress] takes the other player.
 */
fun localFolderVideoUsesMedia3(
    media3: Boolean,
    media3ForLocalFiles: Boolean,
    longPress: Boolean = false,
    skipUnsupported: Boolean = false,
): Boolean {
    val basePrimary = media3 || media3ForLocalFiles
    val primary = basePrimary && !skipUnsupported
    return if (longPress) !primary else primary
}

fun shouldSkipMedia3UnsupportedVideo(name: String): Boolean = Settings.useMedia3Player.value &&
    Settings.media3SkipUnsupportedFormats.value &&
    isMedia3UnsupportedVideoFileName(name)

/**
 * Network folder-browse videos (SMB / WebDAV) use Media3 when [media3] is on,
 * swapping to external when [skipUnsupported] is true. [longPress] takes the other player.
 */
fun remoteFolderVideoUsesMedia3(
    media3: Boolean,
    longPress: Boolean = false,
    skipUnsupported: Boolean = false,
): Boolean {
    val primary = media3 && !skipUnsupported
    return if (longPress) !primary else primary
}

fun toggleLibraryVideoMode() {
    Settings.libraryVideoMode.value = when (LibraryVideoMode.fromPref(Settings.libraryVideoMode.value)) {
        LibraryVideoMode.Folders -> LibraryVideoMode.Files.prefValue
        LibraryVideoMode.Files -> LibraryVideoMode.Folders.prefValue
    }
}

/** Gallery library listing ([Settings.libraryPhotoMode]). */
enum class LibraryPhotoMode(val prefValue: Int) {
    Folders(0),
    Files(1),
    ;

    companion object {
        fun fromPref(value: Int): LibraryPhotoMode = when (value) {
            Files.prefValue -> Files
            else -> Folders
        }
    }
}

fun toggleLibraryPhotoMode() {
    Settings.libraryPhotoMode.value = when (LibraryPhotoMode.fromPref(Settings.libraryPhotoMode.value)) {
        LibraryPhotoMode.Folders -> LibraryPhotoMode.Files.prefValue
        LibraryPhotoMode.Files -> LibraryPhotoMode.Folders.prefValue
    }
}

/** Zip-as-dir interiors stay as folder galleries when All photos flatten is on. */
fun isZipAsDirLibraryFolder(item: LocalGalleryEntity): Boolean = item.kind == LOCAL_GALLERY_KIND_FOLDER && ZipPaths.parseGallery(item.contentPath) != null

fun filterLibraryItems(
    items: List<LocalGalleryEntity>,
    section: LibrarySection,
    videoMode: LibraryVideoMode,
    photoMode: LibraryPhotoMode,
): List<LocalGalleryEntity> = when (section) {
    LibrarySection.Galleries -> filterLibraryGalleryItems(items, photoMode)
    LibrarySection.Videos -> items.filter { item ->
        when (videoMode) {
            LibraryVideoMode.Folders -> item.kind == LOCAL_GALLERY_KIND_VIDEO_FOLDER
            LibraryVideoMode.Files -> item.kind == LOCAL_GALLERY_KIND_VIDEO_FILE
        }
    }
}

/**
 * All photos off: folder galleries + archives.
 * All photos on: image files + archives + zip-as-dir folders (pdf/zip/rar stay as rows).
 * Before the first scan that writes image-file rows, keep the folder listing.
 */
fun filterLibraryGalleryItems(
    items: List<LocalGalleryEntity>,
    photoMode: LibraryPhotoMode,
): List<LocalGalleryEntity> {
    if (photoMode == LibraryPhotoMode.Folders) {
        return items.filter { isLibraryGalleryKind(it.kind) }
    }
    val imageFiles = items.filter { it.kind == LOCAL_GALLERY_KIND_IMAGE_FILE }
    if (imageFiles.isEmpty()) {
        return items.filter { isLibraryGalleryKind(it.kind) }
    }
    return items.filter { item ->
        when (item.kind) {
            LOCAL_GALLERY_KIND_IMAGE_FILE, LOCAL_GALLERY_KIND_ARCHIVE -> true
            LOCAL_GALLERY_KIND_FOLDER -> isZipAsDirLibraryFolder(item)
            else -> false
        }
    }
}

fun libraryFlattenPhotos(
    items: List<LocalGalleryEntity>,
    section: LibrarySection,
    photoMode: LibraryPhotoMode,
): Boolean = section == LibrarySection.Galleries &&
    photoMode == LibraryPhotoMode.Files &&
    items.any { it.kind == LOCAL_GALLERY_KIND_IMAGE_FILE }

/**
 * Date-sorted flatten pages for the All photos reader. Archives are skipped.
 * [page] is the tapped image's index in that list.
 */
fun allPhotosReaderStart(
    visibleItems: List<LocalGalleryEntity>,
    tapped: LocalGalleryEntity,
): Pair<List<String>, Int> {
    val photos = visibleItems.filter { it.kind == LOCAL_GALLERY_KIND_IMAGE_FILE }
    if (photos.isEmpty()) return listOf(tapped.contentPath) to 0
    val page = photos.indexOfFirst { it.id == tapped.id }
    if (page < 0) return listOf(tapped.contentPath) to 0
    return photos.map { it.contentPath } to page
}

fun libraryItemLastOpenTime(item: LocalGalleryEntity, historyTimeByGid: Map<Long, Long>): Long {
    historyTimeByGid[item.id]?.takeIf { it > 0L }?.let { return it }
    return when (item.kind) {
        LOCAL_GALLERY_KIND_VIDEO_FILE, LOCAL_GALLERY_KIND_IMAGE_FILE ->
            historyTimeByGid[stableGalleryId(0L, "local-file:${item.contentPath}")] ?: 0L
        LOCAL_GALLERY_KIND_VIDEO_FOLDER -> {
            val rel = libraryBrowseRelative(item.relativePath)
            historyTimeByGid[stableGalleryId(item.rootId, "browse:$rel")] ?: 0L
        }
        else -> 0L
    }
}

fun sortLibraryItems(
    items: List<LocalGalleryEntity>,
    sortMode: LibrarySortMode,
    recentOpen: Boolean,
    historyTimeByGid: Map<Long, Long>,
): List<LocalGalleryEntity> {
    if (items.size <= 1) return items
    val byDate = sortMode == LibrarySortMode.Date
    val byRecent = recentOpen
    if (!byDate && !byRecent) {
        return items.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
    }
    // One pass for the history hash. The comparator then only reads that key.
    val keys = LongArray(items.size)
    for (i in items.indices) {
        val item = items[i]
        keys[i] = when {
            byDate && byRecent -> maxOf(libraryItemLastOpenTime(item, historyTimeByGid), item.mtime)
            byDate -> item.mtime
            else -> libraryItemLastOpenTime(item, historyTimeByGid)
        }
    }
    val order = items.indices.toMutableList()
    order.sortWith(
        compareByDescending<Int> { keys[it] }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { items[it].title },
    )
    return order.map { items[it] }
}

/**
 * Library gallery reader and photo-grid open order.
 * Follows [Settings.libraryPhotoSortByDate], not the library list Name/Date sort.
 * All photos stays date-sorted on its own.
 */
fun libraryOpenUsesDateSort(photoSortByDate: Boolean): Boolean = photoSortByDate

/**
 * Photo-grid and loose-image order. Name order unless [dateSort].
 * When no file has a modified time, stay on name order.
 */
fun <T> Iterable<T>.sortedFolderImages(
    dateSort: Boolean,
    nameOf: (T) -> String,
    dateOf: (T) -> Long,
): List<T> {
    val named = sortedWith { a, b -> naturalCompare(nameOf(a), nameOf(b)) }
    if (!dateSort || named.none { dateOf(it) > 0L }) return named
    return named.sortedWith(
        compareByDescending<T> { dateOf(it) }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { nameOf(it) },
    )
}

/** Direct image/video file modified times under [folderRelative] (`""` / `"."` = root). */
fun libraryDirectFileMtimes(
    rows: List<LocalGalleryEntity>,
    rootId: Long,
    folderRelative: String,
): Map<String, Long> {
    val folder = libraryBrowseRelative(folderRelative)
    val out = HashMap<String, Long>()
    for (row in rows) {
        if (row.rootId != rootId) continue
        if (row.kind != LOCAL_GALLERY_KIND_IMAGE_FILE && row.kind != LOCAL_GALLERY_KIND_VIDEO_FILE) continue
        if (row.mtime <= 0L) continue
        val rel = libraryBrowseRelative(row.relativePath)
        val parent = if ('/' in rel) rel.substringBeforeLast('/') else ""
        if (parent != folder) continue
        val name = rel.substringAfterLast('/').ifEmpty { row.title }
        if (name.isEmpty()) continue
        val prev = out[name]
        if (prev == null || row.mtime > prev) out[name] = row.mtime
    }
    return out
}

/**
 * Reader page names for one library folder. Null when Date sort has no modified
 * times, so the caller keeps the name-ordered file list.
 */
fun libraryFolderImageNames(
    rows: List<LocalGalleryEntity>,
    rootId: Long,
    folderRelative: String,
    dateSort: Boolean,
): List<String>? {
    val folder = libraryBrowseRelative(folderRelative)
    val files = rows.filter { row ->
        row.rootId == rootId &&
            row.kind == LOCAL_GALLERY_KIND_IMAGE_FILE &&
            libraryImageParent(row) == folder
    }
    if (files.isEmpty()) return null
    if (dateSort && files.none { it.mtime > 0L }) return null
    val ordered = if (dateSort) {
        files.sortedWith(
            compareByDescending<LocalGalleryEntity> { it.mtime }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title },
        )
    } else {
        files.sortedWith { a, b -> naturalCompare(a.title, b.title) }
    }
    return ordered.map { it.title }
}

private fun libraryImageParent(row: LocalGalleryEntity): String {
    val rel = libraryBrowseRelative(row.relativePath)
    return if ('/' in rel) rel.substringBeforeLast('/') else ""
}

fun mergeOpenMtimes(primary: Map<String, Long>, fallback: Map<String, Long>): Map<String, Long> {
    if (fallback.isEmpty()) return primary
    if (primary.isEmpty()) return fallback
    val out = HashMap<String, Long>(fallback.size + primary.size)
    out.putAll(fallback)
    for ((name, ms) in primary) {
        if (ms > 0L) out[name] = ms
    }
    return out
}

@Composable
fun rememberLibrarySquareGridMode(): SquareGridMode {
    val revision by BrowseSquareGridPersist.revision.collectAsState()
    val saved by Settings.persistSquareGrid.collectAsState()
    val global by Settings.squareGrid.collectAsState()
    return remember(revision, saved, global) {
        BrowseSquareGridPersist.effectiveForLibrary(saved, global)
    }
}

/**
 * Library search-bar view menu (standalone from folder [BrowseViewModeMenu]):
 * - Top: Name / Date list sort + Last opened + Recent + Favorites + Photo sort by date
 *   - Recent / Favorites: tap shows or hides the strip. Long-press sets the start:
 *     lock = full list, tick = one grid row or two list rows.
 *   - Name + Last open: HISTORY pin, then title
 *   - Date + Last open: blend max(last-open, scan mtime), then title
 *   - Photo sort by date: gallery reader and photo-grid order when opened directly from Library.
 *     All photos stays date-sorted either way.
 * - Mid: List / Grid layout
 * - Bottom: Photo grid, All photos, All videos, zip as folder, back to dir, page count,
 *   reading progress, startup scan, live update, theme selector
 *
 * Tap icon → menu. Long-press → toggle list ↔ grid.
 */
@Composable
fun LibraryViewModeMenu(onAddMediaSource: () -> Unit, modifier: Modifier = Modifier, showMusic: Boolean = false) {
    val music = com.hippo.ehviewer.ui.music.LocalMusicPlayer.current
    val panel = LocalExplorerPanel.current
    var expanded by remember { mutableStateOf(false) }
    val listMode by Settings.listMode.collectAsState()
    var sortModePref by Settings.librarySortMode.asMutableState()
    val sortMode = LibrarySortMode.fromPref(sortModePref)
    var musicSort by Settings.libraryMusicSort.asMutableState()
    var groupByAlbum by Settings.libraryGroupByAlbum.asMutableState()
    var startup by Settings.libraryStartupMode.asMutableState()
    var startupTab by Settings.libraryStartupTab.asMutableState()
    var quickButtons by Settings.libraryQuickButtons.asMutableState()
    var switchToMusic by Settings.librarySwitchToMusic.asMutableState()
    var mediaPreview by Settings.libraryShowMedia.asMutableState()
    var mediaExpanded by Settings.libraryMediaExpanded.asMutableState()
    var videoPreview by Settings.libraryShowVideo.asMutableState()
    var videoExpanded by Settings.libraryVideoExpanded.asMutableState()
    var photoPreview by Settings.libraryShowPhoto.asMutableState()
    var photoExpanded by Settings.libraryPhotoExpanded.asMutableState()
    var musicPreview by Settings.libraryShowMusic.asMutableState()
    var artistsPreview by Settings.libraryShowArtists.asMutableState()
    var musicExpanded by Settings.libraryMusicExpanded.asMutableState()
    var artistsExpanded by Settings.libraryArtistsExpanded.asMutableState()
    var libraryRecentOpen by if (showMusic) Settings.libraryMusicRecentOpen.asMutableState() else Settings.libraryRecentOpen.asMutableState()
    var libraryShowRecent by if (showMusic) Settings.libraryMusicShowRecent.asMutableState() else Settings.libraryShowRecent.asMutableState()
    var libraryRecentExpanded by if (showMusic) Settings.libraryMusicRecentExpanded.asMutableState() else Settings.libraryRecentExpanded.asMutableState()
    var libraryShowFavorites by if (showMusic) Settings.libraryMusicShowFavorites.asMutableState() else Settings.libraryShowFavorites.asMutableState()
    var libraryFavoritesExpanded by if (showMusic) Settings.libraryMusicFavoritesExpanded.asMutableState() else Settings.libraryFavoritesExpanded.asMutableState()
    var photoSortByDate by Settings.libraryPhotoSortByDate.asMutableState()
    var videoModePref by Settings.libraryVideoMode.asMutableState()
    val videoMode = LibraryVideoMode.fromPref(videoModePref)
    var photoModePref by Settings.libraryPhotoMode.asMutableState()
    val photoMode = LibraryPhotoMode.fromPref(photoModePref)
    val useGrid = listMode == 1
    var photoGridMode by Settings.libraryPhotoGridMode.asMutableState()
    val squareGridRevision by BrowseSquareGridPersist.revision.collectAsState()
    val squareGridSaved by Settings.persistSquareGrid.collectAsState()
    val squareGridPref by Settings.squareGrid.collectAsState()
    val squareGridLocked = remember(squareGridRevision, squareGridSaved) {
        BrowseSquareGridPersist.isLibraryLocked(squareGridSaved)
    }
    val squareGridMode = remember(squareGridLocked, squareGridPref) {
        if (squareGridLocked) SquareGridMode.Off else SquareGridMode.fromPref(squareGridPref)
    }
    var browseZipAsDir by Settings.browseZipAsDir.asMutableState()
    var alwaysExitToDir by Settings.alwaysExitToDir.asMutableState()
    var showGalleryPages by Settings.showGalleryPages.asMutableState()
    var showReadingProgress by Settings.showReadingProgress.asMutableState()
    var libraryStartupScan by Settings.libraryStartupScan.asMutableState()
    var libraryTabs by Settings.libraryTabs.asMutableState()
    var musicTabs by Settings.musicTabs.asMutableState()
    var libraryRecentStrip by Settings.libraryRecentStrip.asMutableState()
    var libraryLiveUpdate by Settings.libraryLiveUpdate.asMutableState()
    val haptic = LocalHapticFeedback.current

    Box(modifier) {
        Box(
            modifier = Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .combinedClickable(
                    onClick = { expanded = true },
                    onLongClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        Settings.listMode.value = if (listMode == 0) 1 else 0
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            val icon = if (useGrid) Icons.Default.GridView else Icons.AutoMirrored.Filled.ViewList
            Icon(
                imageVector = icon,
                contentDescription = stringResource(R.string.library_view_mode),
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            if (showMusic) {
                val selectedSort = LibraryMusicSort.resolve(musicSort, groupByAlbum)
                for (mode in LibraryMusicSort.entries) {
                    if (groupByAlbum && mode == LibraryMusicSort.Album) continue
                    LibraryMenuSelectItem(
                        label = stringResource(mode.label),
                        selected = selectedSort == mode,
                        onClick = {
                            musicSort = mode.pref
                            expanded = false
                        },
                    )
                }
            } else {
                LibraryMenuSelectItem(
                    label = stringResource(R.string.library_sort_name),
                    selected = sortMode == LibrarySortMode.Name,
                    onClick = {
                        sortModePref = LibrarySortMode.Name.prefValue
                        expanded = false
                    },
                )
                LibraryMenuSelectItem(
                    label = stringResource(R.string.library_sort_date),
                    selected = sortMode == LibrarySortMode.Date,
                    onClick = {
                        sortModePref = LibrarySortMode.Date.prefValue
                        expanded = false
                    },
                )
            }
            LibraryMenuToggleItem(
                label = stringResource(R.string.library_sort_last_open),
                checked = libraryRecentOpen,
                onClick = { libraryRecentOpen = !libraryRecentOpen },
            )
            // Tap shows or hides the strip and does not change the lock.
            // Long-press: lock = start expanded, tick = preview rows.
            LibraryPreviewOption(
                stringResource(R.string.browse_recent),
                libraryShowRecent,
                libraryRecentExpanded,
                { libraryShowRecent = it },
                { libraryRecentExpanded = it },
            )
            LibraryPreviewOption(
                stringResource(R.string.browse_favorites),
                libraryShowFavorites,
                libraryFavoritesExpanded,
                { libraryShowFavorites = it },
                { libraryFavoritesExpanded = it },
            )
            if (showMusic) {
                LibraryPreviewOption(
                    stringResource(com.hippo.ehviewer.R.string.library_startup_photo),
                    photoPreview,
                    photoExpanded,
                    { photoPreview = it },
                    { photoExpanded = it },
                )
                LibraryPreviewOption(
                    stringResource(R.string.browse_video),
                    videoPreview,
                    videoExpanded,
                    { videoPreview = it },
                    { videoExpanded = it },
                )
            } else {
                LibraryPreviewOption(
                    stringResource(R.string.browse_mode_media),
                    mediaPreview,
                    mediaExpanded,
                    { mediaPreview = it },
                    { mediaExpanded = it },
                )
                LibraryPreviewOption(
                    stringResource(com.hippo.ehviewer.R.string.music_title),
                    musicPreview,
                    musicExpanded,
                    { musicPreview = it },
                    { musicExpanded = it },
                )
                LibraryPreviewOption(
                    stringResource(com.hippo.ehviewer.R.string.music_artists),
                    artistsPreview,
                    artistsExpanded,
                    { artistsPreview = it },
                    { artistsExpanded = it },
                )
            }
            if (showMusic) {
                LibraryMenuToggleItem(
                    label = stringResource(com.hippo.ehviewer.R.string.music_group_by_album),
                    checked = groupByAlbum,
                    onClick = { groupByAlbum = !groupByAlbum },
                )
            } else {
                LibraryMenuToggleItem(
                    label = stringResource(R.string.library_photo_sort_by_date),
                    checked = photoSortByDate,
                    onClick = { photoSortByDate = !photoSortByDate },
                )
            }
            HorizontalDivider()
            LibraryMenuSelectItem(
                label = stringResource(R.string.browse_layout_list),
                selected = !useGrid,
                onClick = {
                    Settings.listMode.value = 0
                    expanded = false
                },
            )
            LibraryMenuSelectItem(
                label = stringResource(R.string.browse_layout_grid),
                selected = useGrid,
                onClick = {
                    Settings.listMode.value = 1
                    expanded = false
                },
            )
            HorizontalDivider()
            ChoiceSubmenu(
                title = stringResource(com.hippo.ehviewer.R.string.library_startup_mode),
                selected = LibraryStartupMode.fromPref(startup),
                choices = LibraryStartupMode.entries,
                label = { stringResource(it.label) },
                onSelect = { startup = it.pref },
            )
            ChoiceSubmenu(
                title = stringResource(com.hippo.ehviewer.R.string.library_startup_tab),
                selected = LibraryStartupTab.fromPref(startupTab),
                choices = LibraryStartupTab.entries,
                label = { stringResource(it.label) },
                onSelect = { startupTab = it.pref },
            )
            ChoiceSubmenu(
                title = stringResource(com.hippo.ehviewer.R.string.library_quick_buttons),
                selected = LibraryQuickButtons.fromPref(quickButtons),
                choices = LibraryQuickButtons.entries,
                label = { stringResource(it.label) },
                onSelect = { quickButtons = it.pref },
            )
            ArtistOpenActionsMenu()
            ChoiceSubmenu(
                title = stringResource(com.hippo.ehviewer.R.string.library_switch),
                selected = switchToMusic,
                choices = listOf(false, true),
                label = {
                    stringResource(
                        if (it) com.hippo.ehviewer.R.string.library_switch_photo_music else com.hippo.ehviewer.R.string.library_switch_photo_video,
                    )
                },
                onSelect = { switchToMusic = it },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.add_media_source)) },
                onClick = {
                    expanded = false
                    onAddMediaSource()
                },
            )
            LibraryMenuToggleItem(
                label = stringResource(R.string.browse_menu_photo_grid),
                checked = photoGridMode,
                onClick = { photoGridMode = !photoGridMode },
            )
            LibraryMenuMarkItem(
                label = stringResource(R.string.browse_book_cover),
                mark = when {
                    squareGridLocked -> LibraryMenuMark.Lock
                    squareGridMode != SquareGridMode.All -> LibraryMenuMark.Tick
                    else -> LibraryMenuMark.None
                },
                onClick = { BrowseSquareGridPersist.toggleLibraryLock() },
                onLongClick = { BrowseSquareGridPersist.toggleGlobal() },
            )
            LibraryMenuToggleItem(
                label = stringResource(R.string.library_tabs),
                checked = libraryTabs,
                onClick = { libraryTabs = !libraryTabs },
            )
            LibraryMenuToggleItem(
                label = stringResource(R.string.music_tabs),
                checked = musicTabs,
                onClick = { musicTabs = !musicTabs },
            )
            LibraryMenuToggleItem(
                label = stringResource(R.string.library_recent_strip),
                checked = libraryRecentStrip,
                onClick = { libraryRecentStrip = !libraryRecentStrip },
            )
            LibraryMenuToggleItem(
                label = stringResource(R.string.library_photo_all),
                checked = photoMode == LibraryPhotoMode.Files,
                onClick = {
                    photoModePref = if (photoMode == LibraryPhotoMode.Files) {
                        LibraryPhotoMode.Folders.prefValue
                    } else {
                        LibraryPhotoMode.Files.prefValue
                    }
                },
            )
            LibraryMenuToggleItem(
                label = stringResource(R.string.library_video_all),
                checked = videoMode == LibraryVideoMode.Files,
                onClick = {
                    videoModePref = if (videoMode == LibraryVideoMode.Files) {
                        LibraryVideoMode.Folders.prefValue
                    } else {
                        LibraryVideoMode.Files.prefValue
                    }
                },
            )
            LibraryMenuToggleItem(
                label = stringResource(R.string.browse_menu_page_count),
                checked = showGalleryPages,
                onClick = { showGalleryPages = !showGalleryPages },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.theme_selector)) },
                onClick = {
                    expanded = false
                    ThemeSelectorRequest.open = true
                },
            )
            LibraryMenuToggleItem(
                label = stringResource(R.string.browse_menu_reading_progress),
                checked = showReadingProgress,
                onClick = { showReadingProgress = !showReadingProgress },
            )
            DropdownMenuItem(
                text = { Text(stringResource(com.hippo.ehviewer.R.string.music_player)) },
                onClick = {
                    expanded = false
                    music.show()
                    if (music.docked) panel.open()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.theme_selector)) },
                onClick = {
                    expanded = false
                    ThemeSelectorRequest.open = true
                },
            )
            LibraryMenuToggleItem(
                label = stringResource(R.string.settings_library_live_update),
                checked = libraryLiveUpdate,
                onClick = { libraryLiveUpdate = !libraryLiveUpdate },
            )
            LibraryMenuToggleItem(
                label = stringResource(R.string.settings_library_startup_scan),
                checked = libraryStartupScan,
                onClick = { libraryStartupScan = !libraryStartupScan },
            )
        }
    }
}

@Composable
private fun LibraryPreviewOption(
    label: String,
    visible: Boolean,
    expanded: Boolean,
    setVisible: (Boolean) -> Unit,
    setExpanded: (Boolean) -> Unit,
) {
    LockableMenuItem(
        label = label,
        checked = visible,
        locked = expanded,
        onClick = { setVisible(!visible) },
        onToggleLock = {
            setExpanded(!visible || !expanded)
            setVisible(true)
        },
    )
}

@Composable
private fun LibraryMenuSelectItem(
    label: String,
    selected: Boolean,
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
            if (selected) Icon(Icons.Default.Check, contentDescription = null)
        }
    }
}

private enum class LibraryMenuMark { None, Tick, Lock }

@Composable
private fun LibraryMenuMarkItem(
    label: String,
    mark: LibraryMenuMark,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .sizeIn(minWidth = 112.dp, minHeight = 48.dp)
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongClick()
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
        Box(
            modifier = Modifier.size(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            when (mark) {
                LibraryMenuMark.None -> Unit
                LibraryMenuMark.Tick -> Icon(Icons.Default.Check, contentDescription = null)
                LibraryMenuMark.Lock -> Icon(Icons.Default.Lock, contentDescription = null)
            }
        }
    }
}

@Composable
private fun LibraryMenuToggleItem(
    label: String,
    checked: Boolean,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        text = { Text(label) },
        onClick = onClick,
        trailingIcon = {
            Box(
                modifier = Modifier.size(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) Icon(Icons.Default.Check, contentDescription = null)
            }
        },
    )
}
