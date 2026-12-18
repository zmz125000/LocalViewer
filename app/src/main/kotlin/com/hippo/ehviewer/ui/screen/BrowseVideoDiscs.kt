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

private fun BrowseVisibility.pathInFolder(): String? = when (this) {
    is BrowseEntry.Directory -> relativeName
    is BrowseEntry.RegularFile -> relativeName
    is BrowseEntry.VideoFile -> relativeName
    is BrowseEntryRemote.Directory -> relativeName
    is BrowseEntryRemote.RegularFile -> fileName
    is BrowseEntryRemote.VideoFile -> fileName
    else -> null
}

internal fun BrowseVisibility.inDisc(names: Set<String>) = pathInFolder()?.substringBefore('/') in names

@Composable
internal fun <T : BrowseVisibility> rememberVideoDiscs(
    entries: List<T>,
    enabled: Boolean,
    showHidden: Boolean,
    onScanning: (Boolean) -> Unit,
    source: (T) -> InternalVideoSource,
): List<VideoDisc> {
    if (!enabled) return emptyList()
    val candidates = remember(entries, showHidden) {
        entries.filter {
            val name = it.pathInFolder() ?: return@filter false
            if ('/' in name || (!showHidden && it.isHidden)) return@filter false
            when (it) {
                is BrowseEntry.Directory, is BrowseEntryRemote.Directory -> name.equals("BDMV", true) || name.equals("VIDEO_TS", true)
                else -> name.endsWith(".iso", true)
            }
        }
    }
    if (candidates.isEmpty()) return emptyList()
    val roots = candidates.map(source)
    var discs by remember(roots, candidates) { mutableStateOf(emptyList<VideoDisc>()) }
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
                val disc = withContext(Dispatchers.IO) {
                    var done = 0
                    try {
                        root.scanDisc { count ->
                            ensureActive()
                            progress.completed.value = (index * 100 + done++ * 100 / count) / roots.size
                        }
                    } catch (_: Exception) {
                        ensureActive()
                        null
                    }
                }
                if (disc != null) discs = discs + disc.copy(hidden = candidates[index].isHidden)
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
