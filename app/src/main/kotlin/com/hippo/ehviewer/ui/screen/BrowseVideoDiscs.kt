package com.hippo.ehviewer.ui.screen

import android.widget.Toast
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.hippo.ehviewer.R
import com.hippo.ehviewer.library.BrowseContentMode
import com.hippo.ehviewer.library.BrowseEntry
import com.hippo.ehviewer.library.BrowseEntryRemote
import com.hippo.ehviewer.library.BrowseVisibility
import com.hippo.ehviewer.ui.OpenFileExternally
import com.hippo.ehviewer.ui.main.BrowseVideoGridItem
import com.hippo.ehviewer.ui.main.BrowseVideoRow
import com.hippo.ehviewer.ui.main.hiddenBadge
import com.hippo.ehviewer.ui.music.MusicScanProgress
import com.hippo.ehviewer.ui.player.DiscProgram
import com.hippo.ehviewer.ui.player.InternalVideoSource
import com.hippo.ehviewer.ui.player.VideoDisc
import com.hippo.ehviewer.ui.player.scanDisc
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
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

internal fun BrowseVisibility.inDisc(names: Set<String>) = pathInFolder()?.let { it in names || it.substringBefore('/') in names } == true

internal data class ScannedDiscs(val videos: List<VideoDisc> = emptyList(), val sacds: Set<String> = emptySet()) {
    fun allowMusic(entry: BrowseVisibility): Boolean {
        val path = entry.pathInFolder() ?: return true
        return !path.endsWith(".iso", true) || path in sacds
    }
}

@Composable
internal fun <T : BrowseVisibility> rememberVideoDiscs(
    entries: List<T>,
    mode: BrowseContentMode,
    enabled: Boolean,
    showHidden: Boolean,
    onScanning: (Boolean) -> Unit,
    source: (T) -> InternalVideoSource,
): ScannedDiscs {
    if (!enabled || mode == BrowseContentMode.Galleries || mode == BrowseContentMode.Document) return ScannedDiscs()
    val candidates = remember(entries, showHidden, mode) {
        entries.filter {
            val name = it.pathInFolder() ?: return@filter false
            if (!showHidden && it.isHidden) return@filter false
            when (it) {
                is BrowseEntry.Directory, is BrowseEntryRemote.Directory -> mode == BrowseContentMode.Video && (name.equals("BDMV", true) || name.equals("VIDEO_TS", true))
                else -> name.endsWith(".iso", true)
            }
        }
    }
    if (candidates.isEmpty()) return ScannedDiscs()
    val roots = candidates.map(source)
    var discs by remember(roots, candidates) { mutableStateOf(ScannedDiscs()) }
    LaunchedEffect(roots, candidates) {
        val progress = MusicScanProgress(100, R.string.video_scanning_discs)
        val scans = listOf(progress)
        val indicator = launch {
            delay(120)
            onScanning(true)
            delay(380)
            MusicScanProgress.current = scans
        }
        try {
            for ((index, root) in roots.withIndex()) {
                var sacd = false
                val disc = withContext(Dispatchers.IO) {
                    var done = 0
                    try {
                        root.scanDisc(onSacd = { sacd = true }) { count ->
                            ensureActive()
                            progress.completed.value = (index * 100 + done++ * 100 / count) / roots.size
                        }
                    } catch (_: Exception) {
                        ensureActive()
                        null
                    }
                }
                val path = requireNotNull(candidates[index].pathInFolder())
                if (sacd) discs = discs.copy(sacds = discs.sacds + path)
                if (disc != null) discs = discs.copy(videos = discs.videos + disc.copy(hidden = candidates[index].isHidden, name = path))
                progress.completed.value = (index + 1) * 100 / roots.size
            }
        } finally {
            indicator.cancel()
            onScanning(false)
            if (MusicScanProgress.current === scans) MusicScanProgress.current = null
        }
    }
    return discs
}

@Composable
private fun VideoDisc.play(program: DiscProgram): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return {
        scope.launch {
            val video = source(program)
            try {
                OpenFileExternally.launchInternalVideo(context, video, emptyList(), video.displayName, video.mimeType, playlist(program))
                OpenFileExternally.scheduleRecordVideoPlaybackHistory(video)
            } catch (_: Exception) {
                ensureActive()
                Toast.makeText(context, R.string.video_disc_error, Toast.LENGTH_SHORT).show()
            }
        }
    }
}

@Composable
internal fun DiscCell(disc: VideoDisc, grid: Boolean, open: (VideoDisc) -> Unit) {
    val play = disc.play(disc.feature)
    val modifier = Modifier.hiddenBadge(disc.hidden, grid)
    if (grid) {
        BrowseVideoGridItem(disc.name, play, modifier, onLongClick = { open(disc) })
    } else {
        BrowseVideoRow(disc.name, play, modifier, onLongClick = { open(disc) })
    }
}

@Composable
internal fun DiscProgramList(disc: VideoDisc, modifier: Modifier) {
    LazyColumn(modifier) {
        items(disc.programs, key = { it.name }) { program ->
            BrowseVideoRow(program.label, disc.play(program), fileName = program.name)
        }
    }
}
