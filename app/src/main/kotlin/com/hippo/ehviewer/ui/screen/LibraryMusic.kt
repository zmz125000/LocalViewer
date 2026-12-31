package com.hippo.ehviewer.ui.screen

import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Loop
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.ehviewer.core.database.model.GalleryEntity
import com.ehviewer.core.database.model.LIBRARY_ROOT_ACCESS_MEDIA_ARCHIVE
import com.ehviewer.core.database.model.LibraryRootEntity
import com.ehviewer.core.ui.component.FastScrollLazyVerticalGrid
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.asMutableState
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.library.BrowseChild
import com.hippo.ehviewer.library.BrowseFolderId
import com.hippo.ehviewer.library.BrowseManualHidePersist
import com.hippo.ehviewer.library.DEVICE_MUSIC_PATH
import com.hippo.ehviewer.library.DEVICE_MUSIC_URI
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.LocalHistoryTarget
import com.hippo.ehviewer.library.LocalLibrary
import com.hippo.ehviewer.library.MediaStoreFs
import com.hippo.ehviewer.library.MediaStoreVolumePath
import com.hippo.ehviewer.library.MediaStoreWatch
import com.hippo.ehviewer.library.NetworkFolderIndexCache.MusicFolderKey
import com.hippo.ehviewer.library.PromotedMusic
import com.hippo.ehviewer.library.externalStorageVolumeId
import com.hippo.ehviewer.library.isMediaStoreRootUri
import com.hippo.ehviewer.library.isPrimaryExternalDocument
import com.hippo.ehviewer.library.listBrowseChildrenRaw
import com.hippo.ehviewer.library.naturalCompare
import com.hippo.ehviewer.library.safTreeDocumentId
import com.hippo.ehviewer.ui.main.BrowseCover
import com.hippo.ehviewer.ui.main.BrowseDirectoryGridItem
import com.hippo.ehviewer.ui.main.BrowseFolderGalleryRow
import com.hippo.ehviewer.ui.main.BrowseSectionHeader
import com.hippo.ehviewer.ui.main.GalleryGridDefaults
import com.hippo.ehviewer.ui.main.browseRecentPreviewLimit
import com.hippo.ehviewer.ui.main.hiddenBadge
import com.hippo.ehviewer.ui.music.LocalMusicPlayer
import com.hippo.ehviewer.ui.music.MusicAlbum
import com.hippo.ehviewer.ui.music.MusicAlbumList
import com.hippo.ehviewer.ui.music.MusicCell
import com.hippo.ehviewer.ui.music.MusicFolder
import com.hippo.ehviewer.ui.music.MusicScanProgress
import com.hippo.ehviewer.ui.music.MusicSortTags
import com.hippo.ehviewer.ui.music.MusicTags
import com.hippo.ehviewer.ui.music.MusicTrack
import com.hippo.ehviewer.ui.music.isMusic
import com.hippo.ehviewer.ui.music.isPlaylist
import com.hippo.ehviewer.ui.music.musicCover
import com.hippo.ehviewer.ui.music.readTags
import com.hippo.ehviewer.ui.music.rememberMusicFolder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.Path
import okio.Path.Companion.toPath
import splitties.init.appCtx

internal enum class LibraryMusicSort(val pref: Int, val label: Int) {
    Name(0, com.ehviewer.core.i18n.R.string.library_sort_name),
    Album(4, R.string.music_sort_album),
    Artist(1, R.string.music_sort_artist),
    Year(2, R.string.music_sort_year),
    Date(3, com.ehviewer.core.i18n.R.string.library_sort_date),
    ;

    companion object {
        fun resolve(pref: Int, grouped: Boolean) = entries.firstOrNull { it.pref == pref && (!grouped || it != Album) } ?: Name
    }
}

internal data class LibraryAlbumKey(
    val name: String,
    val artist: String,
    val year: String?,
    val modified: Long,
    val album: String = "",
    val disc: Int? = null,
    val number: Int? = null,
) {
    val artistId = artist.trim().lowercase()
    private val tags = MusicSortTags(artistId, year, album, disc = disc, number = number)

    fun compare(other: LibraryAlbumKey, sort: LibraryMusicSort): Int {
        val primary = when (sort) {
            LibraryMusicSort.Name -> 0
            LibraryMusicSort.Album -> naturalCompare(album, other.album)
            LibraryMusicSort.Artist -> tags.compare(other.tags, 1)
            LibraryMusicSort.Year -> tags.compare(other.tags, 2)
            LibraryMusicSort.Date -> other.modified.compareTo(modified)
        }
        return if (primary != 0) primary else naturalCompare(name, other.name)
    }
}

internal data class LibraryMusicRow(
    val key: LibraryAlbumKey,
    val files: List<LibrarySong>,
    val segment: MusicTrack? = null,
    val segments: List<MusicTrack>? = null,
) {
    val id = files.first().file.path.toString() + (segment?.entry?.let { "#track:${it.ordinal}" } ?: "")
}

private fun LibraryMusicRow.openTime(opened: Map<String, Long>, byDate: Boolean): Long {
    val last = files.maxOf { opened[it.file.path.toString()] ?: 0L }
    return if (byDate) maxOf(last, key.modified) else last
}

// Keep the chosen tag order for ties. A history row points to the last played file in the album.
internal fun List<LibraryMusicRow>.pinOpened(opened: Map<String, Long>, byDate: Boolean): List<LibraryMusicRow> {
    if (opened.isEmpty()) return this
    return map { it to it.openTime(opened, byDate) }.sortedByDescending { it.second }.map { it.first }
}

internal data class LibrarySong(val file: BrowseChild, val folder: MusicFolderKey, val label: String, val cover: String?, val tags: MusicTags? = null)

// Match physical tracks across overlapping grants. Prefer SAF for sidecar artwork and CUEs.
internal fun musicRootPrefix(tree: String): String? {
    if (tree == DEVICE_MUSIC_URI) return ""
    if (!tree.startsWith("content://com.android.externalstorage.documents/tree/")) return null
    val id = safTreeDocumentId(tree) ?: return null
    val volume = externalStorageVolumeId(id)
    if (volume == null && !isPrimaryExternalDocument(id)) return null
    return MediaStoreVolumePath.parent(volume, id.substringAfter(':'))
}

internal suspend fun librarySongs(roots: List<LibraryRootEntity>, hidden: Boolean, manual: Set<String>, incomplete: () -> Unit): List<LibrarySong> {
    val songs = linkedMapOf<String, LibrarySong>()
    for (root in roots.sortedBy { it.treeUri == DEVICE_MUSIC_URI }) {
        val prefix = musicRootPrefix(root.treeUri)
        fun visible(relative: String) = hidden || !BrowseManualHidePersist.isPathHidden(BrowseFolderId.local(root.id, relative), manual)
        fun add(dir: String, files: List<BrowseChild>) {
            val cover = musicCover(files.associateBy { it.name })?.name
            val folder = MusicFolderKey("local", root.id, dir)
            val label = dir.substringAfterLast('/').ifEmpty { root.displayName }
            for (file in files) {
                if (isMusic(file.name) || isPlaylist(file.name)) {
                    val key = if (prefix == null) file.path.toString() else listOf(prefix, dir, file.name).filter(String::isNotEmpty).joinToString("/")
                    songs.putIfAbsent(key, LibrarySong(file, folder, label, cover))
                }
            }
        }
        try {
            if (root.treeUri == DEVICE_MUSIC_URI) {
                val files = MediaStoreFs.deviceMusic().groupBy { it.path.parent.toString().removePrefix(DEVICE_MUSIC_PATH).trim('/') }
                for ((dir, entries) in files) {
                    currentCoroutineContext().ensureActive()
                    add(
                        dir,
                        entries.mapNotNull {
                            val relative = "$dir/${it.name}".trimStart('/')
                            if (!visible(relative) || (!hidden && BrowseManualHidePersist.hasDotHiddenSegment(relative))) return@mapNotNull null
                            BrowseChild(it.name, false, it.path, it.size, it.lastModifiedMs)
                        },
                    )
                }
            } else if (!isMediaStoreRootUri(root.treeUri)) {
                // Read the granted tree even when its image/video listing uses MediaStore.
                val start = LocalLibrary.rootPath(root.copy(accessMode = LIBRARY_ROOT_ACCESS_MEDIA_ARCHIVE))
                if (start == null) {
                    incomplete()
                    continue
                }
                val pending = ArrayDeque<Pair<Path, String>>()
                val visited = hashSetOf<Path>()
                pending.add(start to "")
                while (pending.isNotEmpty()) {
                    currentCoroutineContext().ensureActive()
                    val (path, dir) = pending.removeFirst()
                    if (!visited.add(path)) continue
                    val children = try {
                        path.listBrowseChildrenRaw(overlayMediaStore = false, lightSafMeta = true)
                    } catch (e: SecurityException) {
                        incomplete()
                        logcat("LibraryMusic", e)
                        continue
                    }
                    if (!hidden && children.any { it.name.equals(".nomedia", true) }) continue
                    add(
                        dir,
                        children.filter {
                            val relative = "$dir/${it.name}".trimStart('/')
                            if ((!hidden && it.hidden) || !visible(relative)) return@filter false
                            if (it.isDirectory) pending.add(it.path to relative)
                            !it.isDirectory
                        },
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            incomplete()
            logcat("LibraryMusic", e)
        }
    }
    return songs.values.sortedWith { a, b ->
        naturalCompare(a.label, b.label).takeIf { it != 0 } ?: naturalCompare(a.file.name, b.file.name)
    }
}

internal data class MusicCatalogKey(
    val sources: List<LibraryRootEntity>,
    val hidden: Boolean,
    val manual: Set<String>,
    val charset: Int,
    val live: Boolean,
)

internal class MusicCatalog(val key: MusicCatalogKey) {
    var snapshot by mutableStateOf<MusicSnapshot?>(null)
    var progress by mutableStateOf<MusicScanProgress?>(null)
}

internal class MusicSnapshot(val files: List<LibrarySong>) {
    val folders = mutableMapOf<Boolean, MusicFolder<LibrarySong>>()
}

// One process-wide listing. Only the file scan and observer outlive LibraryScreen.
internal object MusicLibrarySession {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    var current by mutableStateOf<MusicCatalog?>(null)
        private set

    private var refresh = false

    fun invalidate() {
        refresh = true
        current = null
        job?.cancel()
        job = null
    }

    fun rescanAfterImport(roots: List<LibraryRootEntity>) {
        invalidate()
        val key = MusicCatalogKey(
            roots.musicSources(),
            Settings.scanHiddenFiles.value,
            Settings.browseManualHiddenItems.value,
            Settings.ebookCharset.value,
            Settings.libraryLiveUpdate.value && MediaStoreWatch.pausedVolumes.value.isEmpty(),
        )
        load(MusicCatalog(key))
    }

    fun load(catalog: MusicCatalog) {
        if (current?.key == catalog.key) return
        val force = refresh
        job?.cancel()
        current = catalog
        val key = catalog.key
        job = scope.launch {
            if (key.live && key.sources.isNotEmpty()) launch { watch(catalog) }
            try {
                withContext(Dispatchers.IO) {
                    loadMusicIndex(key, force, { catalog.progress = it }) { files ->
                        if (catalog.snapshot?.files != files) catalog.snapshot = MusicSnapshot(files)
                    }
                }
                refresh = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat("LibraryMusic", e)
                if (catalog.snapshot == null) catalog.snapshot = MusicSnapshot(emptyList())
            } finally {
                catalog.progress = null
            }
        }
    }

    private suspend fun watch(catalog: MusicCatalog) {
        val resolver = appCtx.contentResolver
        val handler = Handler(Looper.getMainLooper())
        // A delayed notification from an old grant must not evict its replacement.
        val changed = Runnable { if (current === catalog) invalidate() }
        val observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) {
                handler.removeCallbacks(changed)
                handler.postDelayed(changed, 800L)
            }
        }
        val uris = catalog.key.sources.mapNotNull { root ->
            Uri.parse(root.treeUri).takeIf { it.scheme == "content" }
        } + MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        try {
            for (uri in uris) {
                runCatching { resolver.registerContentObserver(uri, true, observer) }
                    .onFailure { logcat("LibraryMusic", it) }
            }
            combine(Settings.libraryLiveUpdate.valueFlow(), MediaStoreWatch.pausedVolumes) { live, paused ->
                live && paused.isEmpty()
            }.first { !it }
            changed.run()
        } finally {
            handler.removeCallbacks(changed)
            resolver.unregisterContentObserver(observer)
        }
    }
}

private fun List<LibraryRootEntity>.musicSources() = filter {
    it.isLibraryRole && (it.treeUri == DEVICE_MUSIC_URI || !isMediaStoreRootUri(it.treeUri))
}

@Composable
internal fun rememberMusicCatalog(
    visible: Boolean,
    roots: List<LibraryRootEntity>,
    rootsLoaded: Boolean,
    hidden: Boolean,
    manual: Set<String>,
): MusicCatalog {
    val sources = remember(roots) { roots.musicSources() }
    val charset by Settings.ebookCharset.collectAsState()
    val live by Settings.libraryLiveUpdate.collectAsState()
    val paused by MediaStoreWatch.pausedVolumes.collectAsState()
    val key = remember(sources, hidden, manual, charset, live, paused) {
        MusicCatalogKey(sources, hidden, manual, charset, live && paused.isEmpty())
    }
    val current = MusicLibrarySession.current
    val catalog = remember(key, current) { current?.takeIf { it.key == key } ?: MusicCatalog(key) }
    // A newly mounted Library briefly has no roots while the database emits its first snapshot.
    if (rootsLoaded && catalog !== current && (visible || current != null)) {
        LaunchedEffect(catalog, visible) {
            if (visible) MusicLibrarySession.load(catalog) else MusicLibrarySession.invalidate()
        }
    }
    return catalog
}

@Composable
internal fun LibraryMusic(
    catalog: MusicCatalog,
    grid: Boolean,
    padding: PaddingValues,
    query: String,
    modifier: Modifier,
    onAdd: (() -> Unit)?,
    artistId: String?,
    setArtist: (String?) -> Unit,
    libraryState: LazyGridState,
    onAlbumChange: () -> Unit,
    musicHistory: List<GalleryEntity>?,
    historyTimeByGid: Map<Long, Long>?,
    openRecentFolder: (GalleryEntity) -> Unit,
    tabs: List<LibraryTab>?,
    selectedExtra: String? = null,
    onSelectExtra: ((String?) -> Unit)? = null,
    onRemovePinnedTab: ((String) -> Unit)? = null,
    mediaPreview: (LazyGridScope.() -> Unit)?,
    favoritesPreview: (LazyGridScope.() -> Unit)?,
    collapsePreview: (() -> Unit)?,
) {
    val progress = catalog.progress
    if (progress != null) {
        LaunchedEffect(progress) {
            delay(500)
            val scans = listOf(progress)
            MusicScanProgress.current = scans
            try {
                awaitCancellation()
            } finally {
                if (MusicScanProgress.current === scans) MusicScanProgress.current = null
            }
        }
    }
    var groupByAlbum by Settings.libraryGroupByAlbum.asMutableState()
    var byArtist by Settings.libraryMusicByArtist.asMutableState()
    val lastOpened by Settings.libraryMusicRecentOpen.collectAsState()
    val showRecent by Settings.libraryMusicShowRecent.collectAsState()
    val needsHistory = lastOpened || (showRecent && artistId == null)
    if ((needsHistory && musicHistory == null) || (lastOpened && historyTimeByGid == null)) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    val history = musicHistory.orEmpty()
    val recent = remember(showRecent, history, query, artistId) {
        if (showRecent && artistId == null) libraryRecentHistory(history, query) else emptyList()
    }
    val opened = remember(lastOpened, history, historyTimeByGid) {
        if (!lastOpened || historyTimeByGid == null) {
            emptyMap()
        } else {
            buildMap {
                for (info in history) {
                    val path = (LocalHistory.parse(info) as? LocalHistoryTarget.LocalFile)?.path ?: continue
                    val time = historyTimeByGid[info.gid] ?: continue
                    put(path, maxOf(get(path) ?: 0L, time))
                }
            }
        }
    }
    BackHandler(enabled = artistId == null && collapsePreview != null) { collapsePreview?.invoke() }
    LibraryMusicContent(
        catalog, grid, padding, query, modifier, groupByAlbum, byArtist || artistId != null, artistId, libraryState,
        onAlbumChange = onAlbumChange,
        recent = recent,
        openRecentFolder = openRecentFolder,
        tabs = tabs,
        selectedExtra = selectedExtra,
        onSelectExtra = onSelectExtra,
        onRemovePinnedTab = onRemovePinnedTab,
        mediaPreview = if (artistId == null) mediaPreview else null,
        favoritesPreview = if (artistId == null) favoritesPreview else null,
        opened = opened,
        onHeaderClick = { if (artistId != null) setArtist(null) else byArtist = !byArtist },
        onToggleGrouping = { groupByAlbum = !groupByAlbum },
        onOpenArtist = setArtist,
        onAdd = onAdd,
    )
}

internal class LibraryMusicIndex(
    val music: MusicFolder<LibrarySong>,
    val entries: List<LibraryMusicRow>,
    val artists: List<Pair<String, String>>,
    val scanning: Boolean,
) {
    // Standalone playlists can repeat library tracks and are opened separately.
    fun play(player: com.hippo.ehviewer.ui.music.MusicPlayer, shuffle: Boolean, visible: List<LibraryMusicRow> = entries) {
        val tracks = buildList {
            for (row in visible) {
                val segment = row.segment
                if (segment != null) {
                    add(segment)
                    continue
                }
                for (file in row.files) {
                    val disc = music.cueAlbums[file] ?: music.sortTags[file]?.embedded
                    if (disc != null) addAll(disc.tracks) else add(music.tracks.getValue(file))
                }
            }
        }
        if (tracks.isNotEmpty()) player.playFromBrowser(if (shuffle) tracks.shuffled() else tracks, 0)
    }

    val covers by lazy {
        entries.groupBy { it.key.artistId }.mapValues { (_, rows) ->
            rows.distinctBy { it.files.first().folder to it.key.album }.map { row ->
                val file = row.files.first()
                row.segment ?: music.cueAlbums[file]?.tracks?.firstOrNull() ?: music.tracks.getValue(file)
            }
        }
    }
}

@Composable
internal fun rememberLibraryMusicIndex(catalog: MusicCatalog, groupByAlbum: Boolean): LibraryMusicIndex {
    var scanning by remember { mutableStateOf(false) }
    val snapshot = catalog.snapshot
    val files = snapshot?.files
    val cached = remember(snapshot, groupByAlbum) { snapshot?.folders?.get(groupByAlbum) }
    val pending = cached ?: rememberMusicFolder(
        onScanning = { scanning = it },
        folderKey = null,
        files = files.orEmpty(),
        group = groupByAlbum,
        fileListing = false,
        musicMode = false,
        collectAlbumTags = true,
        promotion = { PromotedMusic("${it.folder.sourceId}/${it.folder.dir}", it.cover) },
        covers = emptyList(),
        enabled = true,
        name = { it.file.name },
        source = { BrowseCover.Local(it.file.path) },
        size = { it.file.size },
        modified = { it.file.lastModifiedMs },
        fileFolder = { it.folder },
        indexedTags = { it.tags },
    )
    // A new batch needs grouping before it can replace the already sorted grid.
    var previous by remember(catalog, groupByAlbum) { mutableStateOf<MusicFolder<LibrarySong>?>(null) }
    if (snapshot != null && !pending.awaitingInitialSort) {
        SideEffect {
            previous = pending
            if (cached == null) snapshot.folders[groupByAlbum] = pending
        }
    }
    val music = if (pending.awaitingInitialSort) previous ?: pending else pending
    val sortPref by Settings.libraryMusicSort.collectAsState()
    val sort = LibraryMusicSort.resolve(sortPref, groupByAlbum)
    val unknown = stringResource(com.ehviewer.core.i18n.R.string.unknown_artists)
    val entries = remember(music, sort, groupByAlbum) {
        if (music.awaitingInitialSort) return@remember emptyList<LibraryMusicRow>()
        music.rows.flatMap { row ->
            val first = row.first()
            val tags = music.sortTags[first]
            val albumName = tags?.album?.takeIf { it.isNotBlank() } ?: first.label
            val modified = row.maxOf { it.file.lastModifiedMs }
            val parts = if (groupByAlbum) null else music.cueAlbums[first] ?: tags?.embedded
            if (parts != null) {
                parts.tracks.map { track ->
                    val entry = track.entry
                    val key = LibraryAlbumKey(
                        entry?.title ?: track.name,
                        entry?.albumArtist ?: tags?.artist?.ifBlank { null } ?: entry?.artist.orEmpty(),
                        entry?.year ?: tags?.year,
                        modified,
                        entry?.album?.takeIf { it.isNotBlank() } ?: albumName,
                        tags?.disc,
                        entry?.trackNumber ?: entry?.ordinal?.plus(1),
                    )
                    LibraryMusicRow(key, row, track, parts.tracks)
                }
            } else {
                val name = if (groupByAlbum) albumName else tags?.title ?: first.file.name
                val key = LibraryAlbumKey(name, tags?.artist.orEmpty(), tags?.year, modified, albumName, tags?.disc, tags?.number)
                listOf(LibraryMusicRow(key, row))
            }
        }.sortedWith { a, b -> a.key.compare(b.key, sort) }
    }
    val artists = remember(entries, unknown, sort) {
        val names = entries.associate { it.key.artistId to it.key.artist.ifBlank { unknown } }.toList()
        if (sort == LibraryMusicSort.Name) names.sortedWith { a, b -> naturalCompare(a.second, b.second) } else names
    }
    return remember(music, entries, artists, scanning) { LibraryMusicIndex(music, entries, artists, scanning) }
}

@Composable
private fun LibraryMusicContent(
    catalog: MusicCatalog,
    grid: Boolean,
    padding: PaddingValues,
    query: String,
    modifier: Modifier,
    groupByAlbum: Boolean,
    byArtist: Boolean,
    artistId: String?,
    libraryState: LazyGridState,
    onAlbumChange: () -> Unit,
    recent: List<GalleryEntity>,
    openRecentFolder: (GalleryEntity) -> Unit,
    tabs: List<LibraryTab>?,
    selectedExtra: String?,
    onSelectExtra: ((String?) -> Unit)?,
    onRemovePinnedTab: ((String) -> Unit)?,
    mediaPreview: (LazyGridScope.() -> Unit)?,
    favoritesPreview: (LazyGridScope.() -> Unit)?,
    opened: Map<String, Long>,
    onHeaderClick: () -> Unit,
    onToggleGrouping: () -> Unit,
    onOpenArtist: (String) -> Unit,
    onAdd: (() -> Unit)?,
) {
    val snapshot = catalog.snapshot
    val files = snapshot?.files
    val index = rememberLibraryMusicIndex(catalog, groupByAlbum)
    val music = index.music
    val sortPref by Settings.libraryMusicSort.collectAsState()
    val byDate = LibraryMusicSort.resolve(sortPref, groupByAlbum) == LibraryMusicSort.Date
    val entries = remember(index, opened, byDate) { index.entries.pinOpened(opened, byDate) }
    val artists = remember(index, entries, opened, byDate) {
        if (opened.isEmpty()) {
            index.artists
        } else {
            val latest = mutableMapOf<String, Long>()
            for (row in entries) {
                val artist = row.key.artistId
                latest[artist] = maxOf(latest[artist] ?: 0L, row.openTime(opened, byDate))
            }
            index.artists.sortedByDescending { latest[it.first] ?: 0L }
        }
    }
    val scanning = index.scanning
    val unknown = stringResource(com.ehviewer.core.i18n.R.string.unknown_artists)
    var album by remember(catalog, groupByAlbum) { mutableStateOf<MusicAlbum?>(null) }
    val animateItems by Settings.animateItems.collectAsState()
    LaunchedEffect(album) { onAlbumChange() }
    val artistState = androidx.compose.runtime.key(artistId) { rememberLazyGridState() }
    album?.let {
        BackHandler { album = null }
        MusicAlbumList(it, rememberLazyGridState(), modifier.padding(padding), music, { false }, { null })
        return
    }
    val recentExpanded by Settings.libraryMusicRecentExpanded.collectAsState()
    val libraryRecentStrip by Settings.libraryRecentStrip.collectAsState()
    val recentStrip = rememberLibraryStrip(
        "music-recent",
        recentExpanded,
        recent.size,
        browseRecentPreviewLimit(grid, GalleryGridDefaults.columnCount(), GalleryGridDefaults.listColumnCount()),
    )
    BackHandler(enabled = recentStrip.canCollapse) { recentStrip.collapse() }
    val hidden = rememberHiddenHistoryIndicators(recent)
    val showPages by Settings.showGalleryPages.collectAsState()
    val showProgress by Settings.showReadingProgress.collectAsState()
    val visibleArtists = remember(artists, query) { artists.filter { it.second.contains(query, true) } }
    val artistIndex = byArtist && artistId == null
    val state = if (artistId == null) libraryState else artistState
    val visible = remember(entries, music, query, artistId, artistIndex, visibleArtists) {
        if (artistIndex) {
            val byId = entries.groupBy { it.key.artistId }
            return@remember visibleArtists.flatMap { byId.getValue(it.first) }
        }
        entries.filter { row ->
            (artistId == null || artistId == row.key.artistId) && (
                query.isBlank() || row.key.name.contains(query, true) || row.key.artist.contains(query, true) ||
                    music.sortTags[row.files.first()]?.album?.contains(query, true) == true ||
                    row.files.any { it.label.contains(query, true) || it.file.name.contains(query, true) }
                )
        }
    }
    val player = LocalMusicPlayer.current
    val canPlay = visible.isNotEmpty() && !scanning
    val rows = remember(visible, music, query, byArtist, groupByAlbum, opened, byDate) {
        if (music.awaitingInitialSort || byArtist || !groupByAlbum || music.playlists.isEmpty()) return@remember visible
        val playlists = music.playlists.filter {
            query.isBlank() || it.file.name.contains(query, true) || it.label.contains(query, true)
        }.map { LibraryMusicRow(LibraryAlbumKey(it.file.name, "", null, it.file.lastModifiedMs), listOf(it)) }
        (visible + playlists).pinOpened(opened, byDate)
    }
    val header = when {
        artistIndex -> stringResource(R.string.music_artists)
        artistId != null -> artists.firstOrNull { it.first == artistId }?.second ?: unknown
        else -> stringResource(R.string.music_title)
    }
    val addSource = onAdd?.takeIf { query.isBlank() && artistId == null }
    var localSelectedExtra by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    val activeExtra = if (onSelectExtra != null) selectedExtra else localSelectedExtra
    val setExtra: (String?) -> Unit = onSelectExtra ?: { localSelectedExtra = it }
    val preview = if (recentStrip.empty) tabs?.firstOrNull { it.strip != null } else null
    val extras = tabs.orEmpty().filter { it != preview }
    val hasPinnedTab = extras.any { it.pinnedKey != null }
    val hideLocalModes = catalog.key.sources.isEmpty() && hasPinnedTab
    val selected = extras.firstOrNull { it.id == activeExtra }
        ?: if (hideLocalModes) extras.firstOrNull { it.pinnedKey != null } ?: extras.firstOrNull() else null
    val musicTab = when {
        artistIndex -> R.string.music_artists
        groupByAlbum -> R.string.music_view_albums
        else -> R.string.music_view_tracks
    }
    val centerAddSource = recent.isEmpty() && mediaPreview == null && favoritesPreview == null && !hasPinnedTab
    val spacing = if (grid) GalleryGridDefaults.spacedBy() else Arrangement.spacedBy(0.dp)
    val inset = if (grid) 0.dp else GalleryGridDefaults.margin()
    var lastMusicTabTapAt by remember { mutableStateOf(0L) }
    var lastMusicTabTapRes by remember { mutableStateOf(0) }
    Box(modifier.fillMaxSize()) {
        FastScrollLazyVerticalGrid(
            columns = if (grid) GalleryGridDefaults.columns() else GalleryGridDefaults.listColumns(),
            modifier = Modifier.fillMaxSize(),
            state = state,
            contentPadding = if (grid) GalleryGridDefaults.contentPadding(padding) else padding,
            verticalArrangement = spacing,
            horizontalArrangement = spacing,
        ) {
            if (tabs == null) recentStrip.header(this, com.ehviewer.core.i18n.R.string.browse_recent, Modifier.padding(horizontal = inset))
            val swipeExpand = Modifier.recentSwipeDownToExpand(tabs != null && recentStrip.canToggle && !recentStrip.canCollapse, recentStrip::toggle)
            if (libraryRecentStrip && !recentStrip.canCollapse && recentStrip.visibleCount > 0) {
                libraryRecentHorizontalStrip(
                    items = recent,
                    grid = grid,
                    animateItems = animateItems,
                    hidden = hidden,
                    showPages = showPages,
                    showProgress = showProgress,
                    swipeExpand = swipeExpand,
                    hasHeader = tabs == null,
                    open = { info -> player.loadAlbum(info, preview = true) },
                    folder = { info -> openRecentFolder(info) },
                )
            } else {
                items(recentStrip.visibleCount, key = { "recent-${recent[it].gid}" }) { position ->
                    val info = recent[position]
                    LibraryRecentItem(
                        info,
                        grid,
                        (if (animateItems) Modifier.animateItem() else Modifier).then(swipeExpand).hiddenBadge(info.gid in hidden, grid),
                        showPages,
                        showProgress,
                        open = { player.loadAlbum(info, preview = true) },
                        folder = { openRecentFolder(info) },
                    )
                }
            }
            if (tabs != null) {
                preview?.let { it.content(this, it.strip?.visibleCount ?: 0) }
                val modes = listOf(R.string.music_view_albums, R.string.music_artists, R.string.music_view_tracks)
                val modeChoices = if (hideLocalModes) emptyList() else modes.map { LibraryFilterChoice.builtin(it) }
                val extraChoices = extras.map { it.toFilterChoice() }
                val activeChoice = selected?.toFilterChoice() ?: LibraryFilterChoice.builtin(musicTab)
                libraryFilterRow(
                    choices = modeChoices + extraChoices,
                    active = activeChoice,
                    preview = preview?.strip ?: recentStrip,
                    grid = grid,
                    select = { choice ->
                        val res = choice.labelRes
                        if (res != null && res in modes) {
                            if (activeChoice == choice) {
                                val now = android.os.SystemClock.elapsedRealtime()
                                if (lastMusicTabTapRes == res && now - lastMusicTabTapAt <= 400L) {
                                    lastMusicTabTapAt = 0L
                                    if (canPlay) index.play(player, true, visible)
                                } else {
                                    lastMusicTabTapRes = res
                                    lastMusicTabTapAt = now
                                }
                            } else {
                                lastMusicTabTapAt = 0L
                                setExtra(null)
                                Settings.libraryMusicByArtist.value = res == R.string.music_artists
                                if (res != R.string.music_artists) Settings.libraryGroupByAlbum.value = res == R.string.music_view_albums
                            }
                        } else if (activeChoice == choice) {
                            lastMusicTabTapAt = 0L
                            selected?.onReselect?.invoke()
                        } else {
                            lastMusicTabTapAt = 0L
                            setExtra(choice.id)
                        }
                    },
                    onLongClick = onRemovePinnedTab?.let { remove ->
                        { choice ->
                            choice.pinnedKey?.let { key ->
                                if (activeExtra == choice.id) setExtra(null)
                                remove(key)
                            }
                        }
                    },
                    trailing = if (extras.isEmpty()) {
                        {
                            TabRowIconButton(
                                onClick = { index.play(player, false, visible) },
                                enabled = canPlay,
                            ) {
                                Icon(
                                    Icons.Rounded.PlayArrow,
                                    stringResource(com.ehviewer.core.i18n.R.string.browse_play),
                                    Modifier.size(20.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (canPlay) 1f else 0.38f),
                                )
                            }
                            TabRowIconButton(
                                onClick = { index.play(player, true, visible) },
                                enabled = canPlay,
                            ) {
                                Icon(
                                    Icons.Default.Shuffle,
                                    stringResource(R.string.music_shuffle),
                                    Modifier.size(20.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (canPlay) 1f else 0.38f),
                                )
                            }
                        }
                    } else {
                        null
                    },
                )
                if (selected != null) {
                    selected.content(this, selected.strip?.count ?: 0)
                    return@FastScrollLazyVerticalGrid
                }
            } else {
                favoritesPreview?.invoke(this)
                mediaPreview?.invoke(this)
                item(key = "music-hdr", span = { GridItemSpan(maxLineSpan) }) {
                    val headerModifier = if (animateItems) Modifier.animateItem() else Modifier
                    LibraryHeader(
                        header,
                        onHeaderClick,
                        onToggleGrouping,
                        headerModifier.padding(horizontal = inset),
                        grouped = groupByAlbum,
                        play = { index.play(player, it, visible) },
                        playable = visible.isNotEmpty() && !scanning,
                        alwaysShowPlayback = true,
                    )
                }
            }
            if (addSource != null && !centerAddSource) {
                item(key = "add-music-source", span = { GridItemSpan(maxLineSpan) }) {
                    Box(Modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
                        LibraryAddSourceButton(addSource)
                    }
                }
            }
            if ((files == null || scanning) && addSource == null) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Box(contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                }
            }
            if (artistIndex) {
                items(visibleArtists, key = { "artist:${it.first}" }) { (id, name) ->
                    Box(if (animateItems) Modifier.animateItem() else Modifier) {
                        LibraryArtistCell(index, id, name, grid, entries) { onOpenArtist(id) }
                    }
                }
                return@FastScrollLazyVerticalGrid
            }
            items(rows, key = { "music:$groupByAlbum:${it.id}" }) { row ->
                Box(if (animateItems) Modifier.animateItem() else Modifier) {
                    LibraryMusicCell(music, row, grid, groupByAlbum) { album = it }
                }
            }
        }
        if (addSource != null && centerAddSource) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                LibraryAddSourceButton(addSource)
            }
        }
    }
}

@Composable
private fun rememberArtistCover(albums: List<MusicTrack>): BrowseCover? {
    val cover by produceState<BrowseCover?>(null, albums) {
        value = null
        for (track in albums) {
            val tags = track.copy(entry = null, playlist = null).readTags()
            val artwork = tags.art?.let { BrowseCover.Local(it.toPath()) } ?: track.cover
            if (artwork != null) {
                value = artwork
                break
            }
        }
    }
    return cover
}

@Composable
internal fun LibraryArtistCell(
    index: LibraryMusicIndex,
    id: String,
    name: String,
    grid: Boolean,
    entries: List<LibraryMusicRow> = index.entries,
    open: () -> Unit,
) {
    val cover = rememberArtistCover(index.covers.getValue(id))
    val player = LocalMusicPlayer.current
    val actions by Settings.libraryArtistOpenActions.collectAsState { ArtistOpenActions.fromPref(it) }
    fun perform(action: ArtistAction) {
        when (action) {
            ArtistAction.Artist -> open()
            ArtistAction.Play, ArtistAction.Shuffle -> index.play(player, action == ArtistAction.Shuffle, entries.filter { it.key.artistId == id })
        }
    }
    val tap = { perform(actions.tap) }
    val hold = { perform(actions.hold) }
    if (grid) {
        BrowseDirectoryGridItem(name, onClick = tap, onLongClick = hold, cover = cover, showFolderThumb = true)
    } else {
        BrowseFolderGalleryRow(
            name,
            pageCount = 0,
            onClick = tap,
            onLongClick = hold,
            cover = cover,
            showPages = false,
            typeLabel = stringResource(R.string.music_sort_artist),
        )
    }
}

@Composable
internal fun LibraryMusicCell(
    music: MusicFolder<LibrarySong>,
    row: LibraryMusicRow,
    grid: Boolean,
    groupByAlbum: Boolean,
    openAlbum: (MusicAlbum) -> Unit,
) {
    val file = row.files.first()
    val track = row.segment ?: music.tracks.getValue(file)
    val grouped = groupByAlbum && file !in music.discAlbums && !isPlaylist(track.name)
    val queue = row.segments ?: if (grouped) row.files.map(music.tracks::getValue) else music.queueFor(track)
    MusicCell(
        track, queue, grid,
        showTrackNumber = groupByAlbum,
        browser = music,
        open = if (grouped) openAlbum else null,
        openPlaylist = openAlbum,
        scanOnPlay = music.scanOnPlay,
        albumFallback = file.label,
        cue = if (groupByAlbum) music.cueAlbums[file] else null,
        playlistTitle = music.playlistTitle(file),
    )
}

@Composable
internal fun LibraryHeader(
    title: String,
    onClick: () -> Unit,
    onGrouping: () -> Unit,
    modifier: Modifier = Modifier,
    grouped: Boolean,
    videos: Boolean = false,
    play: ((Boolean) -> Unit)? = null,
    playable: Boolean = false,
    alwaysShowPlayback: Boolean = false,
    onLongClick: () -> Unit = onGrouping,
) {
    val quickButtons by Settings.libraryQuickButtons.collectAsState { LibraryQuickButtons.fromPref(it) }
    val showLoop = quickButtons != LibraryQuickButtons.Off
    val playback = play?.takeIf { alwaysShowPlayback || quickButtons == LibraryQuickButtons.On }
    val width = 36.dp
    val actions = (if (playback != null) 2 else 0) + (if (showLoop) 1 else 0)
    Box(modifier) {
        BrowseSectionHeader(title, Modifier.padding(end = width * actions), onClick, onLongClick)
        Row(Modifier.matchParentSize().padding(end = 8.dp), horizontalArrangement = Arrangement.End) {
            val button = Modifier.width(width).fillMaxHeight()
            val icon = Modifier.size(20.dp)
            if (showLoop) {
                @Composable
                fun quickButton(action: () -> Unit, content: @Composable () -> Unit) {
                    Box(
                        button.clickable(interactionSource = null, indication = null, role = Role.Button, onClick = action),
                        contentAlignment = Alignment.Center,
                    ) { content() }
                }
                quickButton(onGrouping) {
                    val label = when {
                        play != null -> R.string.music_group_by_album
                        videos -> com.ehviewer.core.i18n.R.string.library_video_all
                        else -> com.ehviewer.core.i18n.R.string.library_photo_all
                    }
                    Icon(
                        Icons.Default.Loop,
                        stringResource(label),
                        icon,
                        tint = if (grouped) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (playback != null) MusicPlaybackButtons(button, playable, playback)
        }
    }
}

@Composable
internal fun TabRowIconButton(
    onClick: () -> Unit,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .width(32.dp)
            .height(36.dp)
            .clickable(
                interactionSource = null,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.CenterEnd,
    ) {
        content()
    }
}

@Composable
internal fun MusicPlaybackButtons(button: Modifier, enabled: Boolean, play: (Boolean) -> Unit) {
    IconButton(onClick = { play(false) }, modifier = button, enabled = enabled) {
        Icon(Icons.Rounded.PlayArrow, stringResource(com.ehviewer.core.i18n.R.string.browse_play))
    }
    IconButton(onClick = { play(true) }, modifier = button, enabled = enabled) {
        Icon(Icons.Default.Shuffle, stringResource(R.string.music_shuffle), Modifier.size(20.dp))
    }
}

internal data class LibraryFilterChoice(
    val id: String,
    val labelRes: Int? = null,
    val labelText: String? = null,
    val icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    val pinnedKey: String? = null,
) {
    companion object {
        fun builtin(labelRes: Int) = LibraryFilterChoice(id = "res:$labelRes", labelRes = labelRes)
    }
}

internal class LibraryTab(
    val id: String,
    val labelRes: Int? = null,
    val labelText: String? = null,
    val icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    val strip: LibraryStrip? = null,
    val pinnedKey: String? = null,
    val onReselect: (() -> Unit)? = null,
    val content: LazyGridScope.(Int) -> Unit,
) {
    constructor(label: Int, strip: LibraryStrip, content: LazyGridScope.(Int) -> Unit) :
        this(id = "res:$label", labelRes = label, strip = strip, content = content)

    fun toFilterChoice() = LibraryFilterChoice(
        id = id,
        labelRes = labelRes,
        labelText = labelText,
        icon = icon,
        pinnedKey = pinnedKey,
    )
}

internal fun LazyGridScope.libraryFilterRow(
    choices: List<LibraryFilterChoice>,
    active: LibraryFilterChoice,
    preview: LibraryStrip,
    select: (LibraryFilterChoice) -> Unit,
    grid: Boolean = true,
    onLongClick: ((LibraryFilterChoice) -> Unit)? = null,
    menu: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val onToggle = if (preview.canToggle) preview::toggle else null
    item(key = "library-tabs", span = { GridItemSpan(maxLineSpan) }) {
        val animateItems by Settings.animateItems.collectAsState()
        val listInset = if (grid) 0.dp else GalleryGridDefaults.margin()
        val listBottomGap = if (grid) 0.dp else GalleryGridDefaults.gutter()
        val toggleMod = if (onToggle != null) {
            Modifier.clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onToggle)
        } else {
            Modifier
        }
        Box(
            (if (animateItems) Modifier.animateItem() else Modifier)
                .fillMaxWidth()
                .padding(start = listInset, end = listInset, bottom = listBottomGap)
                .then(toggleMod),
        ) {
            BrowseFilterButtons(
                choices = choices,
                active = active,
                text = { choice -> choice.labelText ?: stringResource(choice.labelRes!!) },
                select = select,
                icon = { it.icon },
                maxTextWidth = { if (it.pinnedKey != null) 80.dp else null },
                onLongClick = onLongClick,
                onBackgroundClick = onToggle,
                trailing = trailing,
            )
            menu?.invoke()
        }
    }
}
