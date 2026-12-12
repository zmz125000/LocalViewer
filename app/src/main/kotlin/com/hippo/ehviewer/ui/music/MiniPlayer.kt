package com.hippo.ehviewer.ui.music

import android.os.Build
import android.text.format.DateUtils
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Check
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
import androidx.compose.material3.ShapeDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.media3.common.Player
import com.hippo.ehviewer.R
import com.hippo.ehviewer.ui.main.GalleryGridDefaults
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
internal fun MiniPlayer(player: MusicPlayer, modifier: Modifier, docked: Boolean = false) {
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
    var drag by remember { mutableStateOf(0f) }
    val scope = rememberCoroutineScope()
    val exitDistance = with(density) { (LocalConfiguration.current.screenWidthDp.dp + 24.dp).toPx() }
    var settling by remember { mutableStateOf(false) }
    fun settle(dismiss: Boolean) {
        if (settling) return
        settling = true
        val target = when {
            !dismiss -> 0f
            drag < 0 -> -exitDistance
            else -> exitDistance
        }
        scope.launch {
            try {
                animate(drag, target, animationSpec = tween(200)) { value, _ -> drag = value }
                if (dismiss) player.close()
            } finally {
                settling = false
                drag = 0f
            }
        }
    }
    val placement = if (docked) {
        modifier
    } else {
        modifier
            .onSizeChanged { player.height = with(density) { it.height.toDp() } }
            .padding(8.dp).widthIn(max = 348.dp)
    }
    ElevatedCard(
        placement.offset { IntOffset(drag.roundToInt(), 0) }
            .onGloballyPositioned { player.bounds = it.boundsInRoot() }
            .semantics {
                dismiss {
                    player.close()
                    true
                }
            }
            .pointerInput(player, exitDistance) {
                detectHorizontalDragGestures(
                    onDragCancel = { settle(false) },
                    onDragEnd = { settle(kotlin.math.abs(drag) > size.width * 0.3f) },
                ) { change, delta ->
                    change.consume()
                    if (!settling) drag += delta
                }
            },
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 3.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 12.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f).clickable(interactionSource = null, indication = null) { player.expanded = !expanded },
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
            }
            AnimatedVisibility(visible = expanded, modifier = Modifier.weight(1f, fill = false)) {
                Column {
                    val active = MaterialTheme.colorScheme.primary
                    val inactive = MaterialTheme.colorScheme.surfaceVariant
                    val value = seek ?: position.toFloat().coerceIn(0f, duration.toFloat())
                    Slider(
                        modifier = Modifier.fillMaxWidth().height(30.dp),
                        thumb = { Box(Modifier.size(12.dp)) },
                        track = {
                            Box(
                                Modifier.fillMaxWidth().height(12.dp).drawBehind {
                                    val fraction = (value / duration.coerceAtLeast(1)).coerceIn(0f, 1f)
                                    val rtl = layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl
                                    val center = Offset(size.width * (if (rtl) 1f - fraction else fraction), size.height / 2)
                                    drawLine(inactive, Offset(0f, center.y), Offset(size.width, center.y), 4.dp.toPx(), StrokeCap.Round)
                                    drawLine(active, Offset(if (rtl) size.width else 0f, center.y), center, 4.dp.toPx(), StrokeCap.Round)
                                    drawCircle(active, 6.dp.toPx(), center)
                                },
                            )
                        },
                        value = value,
                        valueRange = 0f..duration.coerceAtLeast(1).toFloat(),
                        enabled = duration > 0,
                        onValueChange = { seek = it },
                        onValueChangeFinished = {
                            seek?.let { engine?.seekTo(it.toLong()) }
                            seek = null
                        },
                    )
                    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                        Text(DateUtils.formatElapsedTime((seek?.toLong() ?: position) / 1000), style = MaterialTheme.typography.bodySmall)
                        Text(DateUtils.formatElapsedTime(duration / 1000), style = MaterialTheme.typography.bodySmall)
                    }
                    BoxWithConstraints(Modifier.fillMaxWidth().heightIn(max = 120.dp)) {
                        val centerOffset = with(density) { ((maxHeight - 40.dp) / 2).coerceAtLeast(0.dp).roundToPx() }
                        val state = rememberLazyListState(initialFirstVisibleItemIndex = (player.index - 1).coerceAtLeast(0))
                        LaunchedEffect(player.index, queue, centerOffset) {
                            state.animateScrollToItem(player.index, -centerOffset)
                        }
                        LazyColumn(state = state) {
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
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.music_dock_folders)) },
                            trailingIcon = { Switch(checked = player.dockInFolders, onCheckedChange = null) },
                            onClick = {
                                options = false
                                player.toggleDock()
                            },
                        )
                        MusicOutput.entries.forEach { value ->
                            DropdownMenuItem(
                                text = { Text(stringResource(value.label)) },
                                trailingIcon = { if (value == player.output) Icon(Icons.Default.Check, null) },
                                enabled = value != MusicOutput.UsbDirect || Build.VERSION.SDK_INT >= 34,
                                onClick = {
                                    options = false
                                    if (value != player.output) player.changeOutput(value)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
