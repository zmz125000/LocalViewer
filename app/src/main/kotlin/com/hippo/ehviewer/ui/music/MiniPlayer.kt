package com.hippo.ehviewer.ui.music

import android.os.Build
import android.text.format.DateUtils
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.media3.common.Player
import com.hippo.ehviewer.R
import com.hippo.ehviewer.ui.main.GalleryGridDefaults
import kotlinx.coroutines.delay

@Composable
internal fun BindMusicScroll(visible: Boolean) {
    val player = LocalMusicPlayer.current
    val layout = GalleryGridDefaults.listLayout()
    val hide = !visible && (layout.columns == 1 || !layout.capReaderSheet)
    LifecycleResumeEffect(hide) {
        player.hiddenByScroll = hide
        onPauseOrDispose { player.hiddenByScroll = false }
    }
}

@Composable
internal fun MiniPlayer(player: MusicPlayer, modifier: Modifier) {
    val queue = player.queue
    val track = queue.getOrNull(player.index) ?: return
    val expanded = player.expanded
    val coverSize by animateDpAsState(if (expanded) 60.dp else 44.dp)
    var options by remember { mutableStateOf(false) }
    val engine = player.engine
    val tags = key(track) { rememberTags(track) }
    var position by remember(engine) { mutableStateOf(0L) }
    var duration by remember(engine) { mutableStateOf(0L) }
    var playing by remember(engine) { mutableStateOf(false) }
    var seek by remember(engine) { mutableStateOf<Float?>(null) }
    var format by remember(engine) { mutableStateOf("") }
    LaunchedEffect(engine, tags.rate) {
        if (engine == null) return@LaunchedEffect
        while (true) {
            position = engine.currentPosition
            duration = engine.duration.coerceAtLeast(0)
            playing = engine.playWhenReady && engine.playbackState != Player.STATE_ENDED
            val audio = engine.audioFormat
            format = listOfNotNull(
                track.name.substringAfterLast('.').uppercase(),
                (audio?.sampleRate ?: tags.rate)?.takeIf { it > 0 }?.let { "$it Hz" },
                audio?.channelCount?.takeIf { it > 0 }?.let { "$it ch" },
                audio?.bitrate?.takeIf { it > 0 }?.let { "${it / 1000} kbps" },
            ).joinToString(" · ")
            delay(300)
        }
    }
    val density = LocalDensity.current
    ElevatedCard(
        modifier.onSizeChanged { if (!player.docked) player.height = with(density) { it.height.toDp() } }.padding(8.dp).widthIn(max = 348.dp),
        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 3.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f).clickable { player.expanded = !expanded },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MusicArt(tags.art, Modifier.size(coverSize).clip(MaterialTheme.shapes.small), track.cover)
                    Column(Modifier.padding(start = 8.dp)) {
                        Text(tags.title ?: track.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                        Text(
                            player.failure ?: listOfNotNull(tags.artist, tags.album).joinToString(" · ").ifBlank { track.name },
                            maxLines = if (player.failure == null) 1 else 3,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        AnimatedVisibility(visible = expanded) {
                            Text(listOfNotNull(format, tags.year).joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                IconButton(enabled = !player.configuring, onClick = {
                    if (engine == null || player.failure != null) {
                        player.select(player.index)
                    } else if (playing) {
                        engine.pause()
                    } else {
                        if (engine.playbackState == Player.STATE_ENDED) engine.seekTo(0)
                        engine.play()
                    }
                }) {
                    Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, stringResource(R.string.music_toggle))
                }
                IconButton(onClick = player::close) { Icon(Icons.Default.Close, stringResource(R.string.music_close)) }
            }
            AnimatedVisibility(visible = expanded, modifier = Modifier.weight(1f, fill = false)) {
                Column {
                    Slider(
                        modifier = Modifier.height(30.dp),
                        thumb = { Box(Modifier.size(12.dp).background(MaterialTheme.colorScheme.primary, CircleShape)) },
                        track = { SliderDefaults.Track(it, modifier = Modifier.height(4.dp), thumbTrackGapSize = 0.dp, drawStopIndicator = null) },
                        value = seek ?: position.toFloat().coerceIn(0f, duration.toFloat()),
                        valueRange = 0f..duration.coerceAtLeast(1).toFloat(),
                        enabled = duration > 0,
                        onValueChange = { seek = it },
                        onValueChangeFinished = {
                            seek?.let { engine?.seekTo(it.toLong()) }
                            seek = null
                        },
                    )
                    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                        Text(DateUtils.formatElapsedTime((seek?.toLong() ?: position) / 1000), style = MaterialTheme.typography.bodySmall)
                        Text(DateUtils.formatElapsedTime(duration / 1000), style = MaterialTheme.typography.bodySmall)
                    }
                    BoxWithConstraints(Modifier.fillMaxWidth().heightIn(max = 120.dp)) {
                        val state = rememberLazyListState(initialFirstVisibleItemIndex = player.index)
                        val padding = ((maxHeight - 40.dp) / 2).coerceAtLeast(0.dp)
                        LaunchedEffect(player.index, queue) { state.animateScrollToItem(player.index) }
                        LazyColumn(state = state, contentPadding = PaddingValues(vertical = padding)) {
                            itemsIndexed(queue) { i, song ->
                                val info = rememberTags(song)
                                val current = player.index == i
                                Row(
                                    Modifier.fillMaxWidth().height(40.dp).clip(MaterialTheme.shapes.small)
                                        .background(if (current) MaterialTheme.colorScheme.primaryContainer else androidx.compose.ui.graphics.Color.Transparent)
                                        .clickable { player.select(i) }.padding(horizontal = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        "${i + 1}.  " + listOfNotNull(info.title ?: song.name, info.artist).joinToString(" · "),
                                        color = if (current) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                IconButton(onClick = { player.expanded = !expanded }) { Icon(Icons.AutoMirrored.Filled.QueueMusic, stringResource(R.string.music_queue)) }
                IconButton(onClick = { player.select(player.index - 1) }, enabled = player.index > 0) {
                    Icon(Icons.Default.SkipPrevious, stringResource(R.string.music_previous))
                }
                Text("${player.index + 1} / ${queue.size}", style = MaterialTheme.typography.labelMedium)
                IconButton(onClick = { player.select(player.index + 1) }, enabled = player.index < queue.lastIndex) {
                    Icon(Icons.Default.SkipNext, stringResource(R.string.music_next))
                }
                IconButton(onClick = { options = true }) {
                    Icon(Icons.Default.Tune, stringResource(R.string.music_output))
                    DropdownMenu(expanded = options, onDismissRequest = { options = false }) {
                        MusicOutput.entries.forEach { value ->
                            DropdownMenuItem(
                                text = { Text(stringResource(value.label)) },
                                enabled = value != player.output && (value != MusicOutput.UsbDirect || Build.VERSION.SDK_INT >= 34),
                                onClick = {
                                    options = false
                                    player.changeOutput(value)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
