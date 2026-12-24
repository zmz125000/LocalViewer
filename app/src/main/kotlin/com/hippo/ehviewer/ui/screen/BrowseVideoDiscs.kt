package com.hippo.ehviewer.ui.screen

import android.widget.Toast
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.hippo.ehviewer.R
import com.hippo.ehviewer.library.BrowseContentMode
import com.hippo.ehviewer.library.BrowseEntry
import com.hippo.ehviewer.library.BrowseEntryRemote
import com.hippo.ehviewer.library.BrowseVisibility
import com.hippo.ehviewer.library.LocalFolderListing
import com.hippo.ehviewer.library.NetworkFolderIndexCache
import com.hippo.ehviewer.library.NetworkFolderIndexCache.MusicFolderKey
import com.hippo.ehviewer.library.isVideoFileName
import com.hippo.ehviewer.smb.SmbGateway
import com.hippo.ehviewer.smb.smbZipProbeParallelism
import com.hippo.ehviewer.ui.OpenFileExternally
import com.hippo.ehviewer.ui.main.BrowseCover
import com.hippo.ehviewer.ui.main.BrowseDirectoryRow
import com.hippo.ehviewer.ui.main.BrowseFileRow
import com.hippo.ehviewer.ui.main.BrowseOverflowActions
import com.hippo.ehviewer.ui.main.BrowseOverflowKind
import com.hippo.ehviewer.ui.main.BrowseVideoGridItem
import com.hippo.ehviewer.ui.main.BrowseVideoRow
import com.hippo.ehviewer.ui.main.folderThumbDisplayCover
import com.hippo.ehviewer.ui.main.folderVideoThumbSource
import com.hippo.ehviewer.ui.main.hiddenBadge
import com.hippo.ehviewer.ui.music.MusicAlbum
import com.hippo.ehviewer.ui.music.MusicCoverBadge
import com.hippo.ehviewer.ui.music.MusicScanProgress
import com.hippo.ehviewer.ui.music.ProbePriority
import com.hippo.ehviewer.ui.music.loadPlaylist
import com.hippo.ehviewer.ui.music.readTags
import com.hippo.ehviewer.ui.player.DiscBrowser
import com.hippo.ehviewer.ui.player.DiscEntry
import com.hippo.ehviewer.ui.player.DiscLookup
import com.hippo.ehviewer.ui.player.IndexedDisc
import com.hippo.ehviewer.ui.player.InternalVideoSource
import com.hippo.ehviewer.ui.player.VideoDisc
import com.hippo.ehviewer.ui.player.discTrack
import com.hippo.ehviewer.ui.player.isSacdImage
import com.hippo.ehviewer.ui.player.lastPlayedProgram
import com.hippo.ehviewer.ui.player.resolve
import com.hippo.ehviewer.webdav.WebDavGateway
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun BrowseVisibility.pathInFolder(): String? = when (this) {
    is BrowseEntry.Directory -> relativeName
    is BrowseEntry.RegularFile -> relativeName
    is BrowseEntry.VideoFile -> relativeName
    is BrowseEntryRemote.Directory -> relativeName
    is BrowseEntryRemote.RegularFile -> fileName
    is BrowseEntryRemote.VideoFile -> fileName
    else -> null
}

internal fun BrowseVisibility.inDisc(names: Set<String>): Boolean {
    val path = when (this) {
        is BrowseEntry.FolderGallery -> relativeName
        is BrowseEntryRemote.FolderGallery -> relativeName
        else -> pathInFolder() ?: return false
    }
    return path in names || path.substringBefore('/') in names
}

internal data class ScannedDiscs(
    val videos: List<VideoDisc> = emptyList(),
    val sacds: Set<String> = emptySet(),
    val ready: Boolean = true,
    val pendingIsos: Set<String> = emptySet(),
) {
    fun asFile(name: String, mode: BrowseContentMode, videoNames: Set<String>): Boolean {
        if (!name.endsWith(".iso", true)) return false
        if (mode == BrowseContentMode.Music || mode == BrowseContentMode.Folder) return true
        return name !in pendingIsos && name !in videoNames
    }

    fun allowMusic(entry: BrowseVisibility): Boolean {
        val path = entry.pathInFolder() ?: return true
        return !path.endsWith(".iso", true) || path in sacds || path in pendingIsos
    }
}

@Composable
internal fun <T : BrowseVisibility> rememberVideoDiscs(
    entries: List<T>,
    folder: MusicFolderKey?,
    mode: BrowseContentMode,
    enabled: Boolean,
    showHidden: Boolean,
    cacheOnly: Boolean = false,
    onScanning: (Boolean) -> Unit,
    source: (T) -> InternalVideoSource,
): ScannedDiscs {
    if (!enabled || mode == BrowseContentMode.Folder || mode == BrowseContentMode.Galleries || mode == BrowseContentMode.Document) return ScannedDiscs()
    val candidates = remember(entries, showHidden, mode) {
        entries.filter {
            val name = it.pathInFolder() ?: return@filter false
            if (!showHidden && it.isHidden) return@filter false
            when (it) {
                is BrowseEntry.Directory ->
                    (mode == BrowseContentMode.Video || mode == BrowseContentMode.Auto) &&
                        (name.equals("BDMV", true) || name.equals("VIDEO_TS", true) || it.isDvdFolder)
                is BrowseEntryRemote.Directory ->
                    (mode == BrowseContentMode.Video || mode == BrowseContentMode.Auto) &&
                        (name.equals("BDMV", true) || name.equals("VIDEO_TS", true) || it.isDvdFolder)
                else -> name.endsWith(".iso", true)
            }
        }
    }
    if (candidates.isEmpty()) return ScannedDiscs()
    val roots = remember(candidates, folder) { candidates.map(source) }
    var discs by remember(roots, candidates, folder, mode) {
        val isos = candidates.mapNotNullTo(mutableSetOf()) { it.pathInFolder()?.takeIf { path -> path.endsWith(".iso", true) } }
        mutableStateOf(ScannedDiscs(ready = mode != BrowseContentMode.Video, pendingIsos = isos))
    }
    LaunchedEffect(roots, candidates, folder, mode, cacheOnly) {
        val parallelism = when (roots.first()) {
            is InternalVideoSource.Local -> LocalFolderListing.PEEK_PARALLELISM
            is InternalVideoSource.Smb -> smbZipProbeParallelism(SmbGateway.maxConcurrentOpsPerHost())
            is InternalVideoSource.WebDav -> WebDavGateway.peekConcurrency()
        }
        val progress = MusicScanProgress(100, R.string.video_scanning_discs)
        val scans = listOf(progress)
        val indicator = launch {
            delay(120)
            onScanning(true)
            delay(380)
            MusicScanProgress.current = scans
        }
        try {
            val pending = candidates.indices.associateBy { requireNotNull(candidates[it].pathInFolder()) }.toMutableMap()
            fun lookupFor(path: String, index: Int) = when (val entry = candidates[index]) {
                is BrowseEntry -> DiscLookup(folder, path, entry.size, entry.lastModifiedMs)
                is BrowseEntryRemote -> DiscLookup(folder, path, entry.size, entry.lastModifiedMs)
                else -> error("Unexpected disc entry")
            }
            fun video(index: Int, lookup: DiscLookup, result: IndexedDisc): VideoDisc {
                val disc = result.video ?: VideoDisc(roots[index], emptyList(), emptyMap())
                return disc.copy(hidden = candidates[index].isHidden, name = lookup.path, lookup = lookup)
            }
            // Show cached Auto sections immediately while workers classify the remaining images.
            if (mode == BrowseContentMode.Auto && folder != null) {
                discs = withContext(Dispatchers.IO) {
                    val videos = mutableListOf<VideoDisc>()
                    val sacds = mutableSetOf<String>()
                    val iterator = pending.iterator()
                    while (iterator.hasNext()) {
                        ensureActive()
                        val (path, index) = iterator.next()
                        val lookup = lookupFor(path, index)
                        val cached = lookup.cached(roots[index])
                        when {
                            cached == null -> {
                                if (!path.endsWith(".iso", true)) continue
                                val music = NetworkFolderIndexCache.musicTags(folder, path) ?: continue
                                if (music.size != lookup.size || music.modified != lookup.modified || music.tags.cue.isNullOrEmpty()) continue
                                sacds.add(path)
                            }
                            cached.sacd -> sacds.add(path)
                            !cached.other -> videos.add(video(index, lookup, cached))
                        }
                        iterator.remove()
                    }
                    ScannedDiscs(videos, sacds, pendingIsos = pending.keys.filterTo(mutableSetOf()) { it.endsWith(".iso", true) })
                }
            }
            // Publish Video as one listing so fallback mode and scroll restoration
            // never run against a partially classified set of discs.
            val videoBatch = arrayOfNulls<VideoDisc>(roots.size)
            val unresolved = mutableSetOf<String>()
            val completed = AtomicInteger((roots.size - pending.size) * 100)
            suspend fun classify(path: String) {
                val index = pending[path] ?: return
                val root = roots[index]
                val lookup = lookupFor(path, index)
                var reported = 0
                fun report(percent: Int) {
                    if (percent <= reported) return
                    val total = completed.addAndGet(percent - reported) / roots.size
                    reported = percent
                    progress.completed.update { maxOf(it, total) }
                }
                // The directory peek already confirmed VOB files. Resolve titles only on open.
                val dvd = when (val entry = candidates[index]) {
                    is BrowseEntry.Directory -> entry.isDvdFolder
                    is BrowseEntryRemote.Directory -> entry.isDvdFolder
                    else -> false
                }
                if (dvd && !path.equals("BDMV", true)) {
                    val disc = VideoDisc(root, emptyList(), emptyMap(), candidates[index].isHidden, path, lookup = lookup)
                    if (mode == BrowseContentMode.Auto) {
                        discs = discs.copy(videos = discs.videos + disc, pendingIsos = discs.pendingIsos - path)
                    } else {
                        videoBatch[index] = disc
                    }
                    report(100)
                    return
                }
                val result = withContext(Dispatchers.IO) {
                    var done = 0
                    try {
                        if (cacheOnly) {
                            lookup.cached(root)
                        } else {
                            lookup.read(root, false) { count ->
                                ensureActive()
                                report((++done * 100 / count).coerceAtMost(99))
                            }
                        }
                    } catch (_: Exception) {
                        ensureActive()
                        null
                    }
                }
                currentCoroutineContext().ensureActive()
                if (mode == BrowseContentMode.Video) {
                    if (result == null && path.endsWith(".iso", true)) unresolved.add(path)
                    if (result != null && !result.sacd && !result.other) videoBatch[index] = video(index, lookup, result)
                } else if (result?.sacd == true) {
                    if (mode == BrowseContentMode.Music || mode == BrowseContentMode.Auto) {
                        val parent = path.substringBeforeLast('/', "")
                        val key = if (parent.isEmpty()) folder else folder?.copy(dir = listOf(folder.dir, parent).filter(String::isNotEmpty).joinToString("/"))
                        root.discTrack().copy(size = lookup.size, modified = lookup.modified, folderKey = key).readTags(ProbePriority.Grouping)
                    }
                    currentCoroutineContext().ensureActive()
                    discs = discs.copy(sacds = discs.sacds + path, pendingIsos = discs.pendingIsos - path)
                } else if (result != null) {
                    val videos = if (!result.other && mode != BrowseContentMode.Music) discs.videos + video(index, lookup, result) else discs.videos
                    discs = discs.copy(videos = videos, pendingIsos = discs.pendingIsos - path)
                }
                report(100)
            }
            // Workers claim paths on Main. Only the blocking reads switch to IO.
            val paths = pending.keys.iterator()
            coroutineScope {
                repeat(minOf(parallelism, pending.size)) {
                    launch {
                        while (paths.hasNext()) classify(paths.next())
                    }
                }
            }
            if (mode == BrowseContentMode.Video) discs = ScannedDiscs(videos = videoBatch.filterNotNull(), pendingIsos = unresolved)
        } finally {
            indicator.cancel()
            onScanning(false)
            if (MusicScanProgress.current === scans) MusicScanProgress.current = null
        }
    }
    return discs
}

@Composable
private fun VideoDisc.play(external: Boolean = false, copyUrl: Boolean = false): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return {
        scope.launch {
            try {
                val loaded = resolve()
                val selected = loaded.lastPlayedProgram()
                val video = loaded.root
                val bundle = !video.displayName.endsWith(".iso", true)
                val playlist = loaded.playlist(selected, folderBundle = bundle)
                if (external) {
                    OpenFileExternally.externalDisc(context, video, playlist, copyUrl)
                    return@launch
                }
                OpenFileExternally.launchInternalVideo(context, video, emptyList(), video.displayName, video.mimeType, playlist)
                OpenFileExternally.scheduleRecordVideoPlaybackHistory(video, bundle)
            } catch (_: Exception) {
                ensureActive()
                Toast.makeText(context, R.string.video_disc_error, Toast.LENGTH_SHORT).show()
            }
        }
    }
}

internal data class DiscCover(val cover: BrowseCover?, val allowRemoteFetch: Boolean = true, val retryKey: Any? = null)

@Composable
internal fun DiscCell(
    disc: VideoDisc,
    grid: Boolean,
    open: (VideoDisc) -> Unit,
    overflow: BrowseOverflowActions?,
    artwork: DiscCover?,
    modifier: Modifier = Modifier,
) {
    val play = disc.play()
    val browse = { open(disc) }
    val actions = overflow?.copy(
        kind = BrowseOverflowKind.Video,
        onPlay = play,
        onPlayDisc = play,
        onExternalPlayer = disc.play(external = true),
        onCopyUrl = disc.play(external = true, copyUrl = true),
    )
    val cellModifier = modifier.hiddenBadge(disc.hidden, grid)
    val iso = disc.name.endsWith(".iso", true)
    val cover = artwork?.cover.folderThumbDisplayCover()
    val video = cover?.folderVideoThumbSource()
    val image = cover.takeIf { video == null }
    if (grid) {
        BrowseVideoGridItem(
            disc.name,
            play,
            cellModifier,
            onLongClick = browse,
            overflow = actions,
            thumbnailSource = video,
            folderCover = image,
            allowRemoteFetch = artwork?.allowRemoteFetch ?: true,
            thumbRetryKey = artwork?.retryKey,
        ) {
            MusicCoverBadge(disc = iso)
        }
    } else {
        val title = when {
            iso -> disc.name.dropLast(4)
            disc.name.equals("BDMV", true) -> "Blu-ray"
            disc.name.equals("VIDEO_TS", true) -> "DVD"
            else -> disc.name.substringAfterLast('/')
        }
        BrowseVideoRow(
            title,
            play,
            cellModifier,
            onLongClick = browse,
            overflow = actions,
            thumbnailSource = video,
            folderCover = image,
            allowRemoteFetch = artwork?.allowRemoteFetch ?: true,
            thumbRetryKey = artwork?.retryKey,
            fileName = disc.name,
            showFileName = true,
            typeLabel = if (iso) "ISO" else stringResource(com.ehviewer.core.i18n.R.string.folder),
            sizeBytes = disc.lookup?.size ?: 0L,
            lastModifiedMs = disc.lookup?.modified ?: 0L,
        )
    }
}

@Composable
internal fun DiscFileList(browser: DiscBrowser, modifier: Modifier, navigate: (DiscBrowser) -> Unit, album: (MusicAlbum) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var rows by remember(browser) { mutableStateOf<List<DiscEntry>?>(null) }
    var opening by remember(browser) { mutableStateOf(false) }
    LaunchedEffect(browser) {
        rows = try {
            withContext(Dispatchers.IO) { browser.list().sortedWith(compareByDescending<DiscEntry> { it.directory }.thenBy { it.name.lowercase() }) }
        } catch (_: Exception) {
            ensureActive()
            val tracks = withContext(Dispatchers.IO) {
                if (browser.path.isNotEmpty() || !browser.name.endsWith(".iso", true)) return@withContext null
                val track = browser.disc.root.discTrack()
                runCatching { if (track.open(readahead = false).use { it.isSacdImage() }) track.loadPlaylist(emptyList()) else null }.getOrNull()
            }
            if (tracks != null) {
                album(tracks)
                return@LaunchedEffect
            }
            Toast.makeText(context, R.string.video_disc_error, Toast.LENGTH_SHORT).show()
            emptyList()
        }
    }
    androidx.compose.runtime.key(browser) {
        LazyColumn(modifier) {
            if (rows == null || opening) item { LinearProgressIndicator() }
            items(rows.orEmpty()) { entry ->
                val file = browser.child(entry.name)
                val click: () -> Unit = {
                    if (entry.directory) {
                        if (!opening) navigate(file)
                    } else if (!opening) {
                        opening = true
                        scope.launch {
                            try {
                                val (source, playlist) = withContext(Dispatchers.IO) { file.playback() }
                                OpenFileExternally.launchInternalVideo(context, source, emptyList(), source.displayName, source.mimeType, playlist)
                                OpenFileExternally.scheduleRecordVideoPlaybackHistory(source)
                            } catch (_: Exception) {
                                ensureActive()
                                Toast.makeText(context, R.string.video_disc_error, Toast.LENGTH_SHORT).show()
                            } finally {
                                opening = false
                            }
                        }
                    }
                }
                when {
                    entry.directory -> BrowseDirectoryRow(entry.name, click, sizeBytes = entry.size, lastModifiedMs = entry.lastModifiedMs)
                    isVideoFileName(entry.name) -> BrowseVideoRow(entry.name, click, sizeBytes = entry.size, lastModifiedMs = entry.lastModifiedMs)
                    else -> BrowseFileRow(entry.name, {}, sizeBytes = entry.size, lastModifiedMs = entry.lastModifiedMs)
                }
            }
        }
    }
}
