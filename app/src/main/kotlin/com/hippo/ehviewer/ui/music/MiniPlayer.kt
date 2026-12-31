package com.hippo.ehviewer.ui.music

import android.media.MediaRouter2
import android.os.Build
import android.os.SystemClock
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ShapeDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.Player
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.asMutableState
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.ui.confirmMenuReset
import com.hippo.ehviewer.ui.main.ChoiceSubmenu
import com.hippo.ehviewer.ui.main.GalleryGridDefaults
import com.hippo.ehviewer.ui.reader.KeepScreenOnMode
import com.hippo.ehviewer.ui.reader.displayLabel
import com.hippo.ehviewer.ui.screen.HistorySection
import com.hippo.ehviewer.ui.screen.historyWebDavSourceId
import com.hippo.ehviewer.ui.screen.phonePanelWidth
import com.hippo.ehviewer.util.LocalNetworkPermission
import com.hippo.ehviewer.webdav.SERVER_REFRESH_INTERVAL_MS
import com.hippo.ehviewer.webdav.SERVER_REFRESH_WINDOW_MS
import com.hippo.ehviewer.webdav.WebDavRepository
import com.hippo.ehviewer.webdav.isPlex
import com.hippo.ehviewer.webdav.refreshPlexAlbumHistory
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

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
internal fun phonePlayerMargin(): androidx.compose.ui.unit.Dp {
    if (GalleryGridDefaults.listLayout().columns != 1) return 0.dp
    val width = LocalConfiguration.current.screenWidthDp.dp
    return (width - phonePanelWidth(width)) / 2
}

@Composable
internal fun MiniPlayer(player: MusicPlayer, modifier: Modifier, docked: Boolean = false, wide: Boolean = false, readerBackground: Color? = null) {
    val inReader = readerBackground != null
    val layout = GalleryGridDefaults.listLayout()
    val listRows = if (layout.capReaderSheet && layout.columns > 1) 10 else 5
    val listModifier = Modifier.fillMaxWidth().heightIn(max = 40.dp * listRows)
    val openFolder = LocalOpenMusicFolder.current
    if (!player.visible) return
    val panel = com.hippo.ehviewer.ui.screen.LocalExplorerPanel.current
    val expanded = player.expanded
    val hasTrack = player.index in player.queue.indices
    val controls = remember(player) { MutableTransitionState(hasTrack) }
    val details = remember(player) { MutableTransitionState(hasTrack && expanded) }
    controls.targetState = hasTrack
    details.targetState = hasTrack && expanded

    // Stop playback immediately, but keep the outgoing rows mounted until both exits finish.
    var lastQueue by remember(player) { mutableStateOf(emptyList<MusicTrack>()) }
    var lastIndex by remember(player) { mutableStateOf(0) }
    val exiting = !hasTrack && (!controls.isIdle || !details.isIdle)
    val queue = if (exiting) lastQueue else player.queue
    val index = if (exiting) lastIndex else player.index
    val track = queue.getOrNull(index)
    SideEffect {
        lastQueue = queue
        lastIndex = index
    }
    BackHandler(enabled = !player.externalOpen && expanded && !docked) { player.expanded = false }
    var shelf by remember(player) { mutableStateOf(false) }
    LaunchedEffect(expanded) { if (!expanded) shelf = false }
    val musicTap = Modifier.clickable(interactionSource = null, indication = null) {
        if (expanded && shelf) {
            player.expanded = false
        } else {
            player.showAlbums = false
            shelf = true
            player.expanded = true
        }
    }.padding(vertical = 12.dp, horizontal = 6.dp)
    val coverSize by animateDpAsState(if (expanded) 60.dp else 44.dp)
    // Keep each history position when AnimatedContent disposes the inactive tab.
    val historyListState = rememberLazyListState()
    val historyGridState = rememberLazyGridState()
    val historyLimit = remember { MutableStateFlow(MusicHistory.PAGE_SIZE) }
    val storedHistoryPage = if (player.externalOpen) null else remember { MusicHistory.albumPages(historyLimit) }.collectAsState(initial = null).value
    val sources by remember { WebDavRepository.sourcesFlow() }.collectAsState(initial = emptyList())
    val plexSources = remember(sources) { sources.filter { it.isPlex } }
    val plexSourceIds = remember(plexSources) { plexSources.mapTo(hashSetOf()) { it.id } }
    val includePlexHistory by Settings.fetchPlexMusicHistory.collectAsState()
    val syncMusic by Settings.syncPlexMusicHistory.collectAsState()
    val saveHistory by Settings.saveHistory.collectAsState()
    val saveFileHistory by Settings.saveFileHistory.collectAsState()
    val canRefreshPlex = includePlexHistory && syncMusic && saveHistory && saveFileHistory && plexSources.isNotEmpty()
    val historyPage = remember(storedHistoryPage, includePlexHistory, plexSourceIds) {
        storedHistoryPage?.let { page ->
            if (includePlexHistory) page else page.copy(rows = page.rows.filterNot { it.historyWebDavSourceId() in plexSourceIds })
        }
    }
    val albums = historyPage?.rows
    val historyOpen = expanded && !shelf && player.showAlbums && !player.externalOpen
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = LocalContext.current
    LaunchedEffect(historyOpen, canRefreshPlex, plexSources, lifecycle) {
        if (!historyOpen || !canRefreshPlex) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (!LocalNetworkPermission.isGranted(context)) return@repeatOnLifecycle
            withTimeoutOrNull(SERVER_REFRESH_WINDOW_MS) {
                while (isActive) {
                    val started = SystemClock.elapsedRealtime()
                    for (source in plexSources) {
                        try {
                            withIOContext { refreshPlexAlbumHistory(source) }
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            // Local history stays available while a server is offline.
                        }
                    }
                    delay((started + SERVER_REFRESH_INTERVAL_MS - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                }
            }
        }
    }
    val useHistoryGrid by Settings.musicHistoryGrid.collectAsState()
    historyPage?.takeIf { it.hasMore }?.let { page ->
        val count = page.rows.size
        LaunchedEffect(page.limit, count, useHistoryGrid) {
            if (count > 0) {
                snapshotFlow {
                    if (useHistoryGrid) {
                        val layout = historyGridState.layoutInfo
                        layout.totalItemsCount == count && (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) >= count - 20
                    } else {
                        val layout = historyListState.layoutInfo
                        layout.totalItemsCount == count && (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) >= count - 20
                    }
                }.first { it }
            }
            historyLimit.value = page.limit + MusicHistory.PAGE_SIZE
        }
    }
    val hasHistory = !albums.isNullOrEmpty() || canRefreshPlex
    LaunchedEffect(albums?.isEmpty(), historyPage?.hasMore, player.showAlbums, canRefreshPlex) {
        if (!canRefreshPlex && player.showAlbums && historyPage?.hasMore == false && albums?.isEmpty() == true) {
            player.showAlbums = false
            if (player.queue.isEmpty()) player.expanded = false
        }
    }
    var swipeTarget by remember(player) { mutableStateOf<PlayerList?>(null) }
    var swipeLeft by remember(player) { mutableStateOf(false) }
    // Claim list swipes before the card's dock/dismiss gesture, even with no track loaded.
    val listSwipe = Modifier.fillMaxWidth().pointerInput(player, track == null) {
        var distance = 0f
        detectHorizontalDragGestures(
            onDragStart = { distance = 0f },
            onDragEnd = {
                if (kotlin.math.abs(distance) >= 40.dp.toPx()) {
                    val target = when {
                        track == null -> if (shelf) PlayerList.History else PlayerList.Music
                        shelf || player.showAlbums -> PlayerList.Queue
                        else -> PlayerList.History
                    }
                    if (target == PlayerList.History && albums.isNullOrEmpty()) return@detectHorizontalDragGestures
                    swipeLeft = distance < 0
                    swipeTarget = target
                    shelf = target == PlayerList.Music
                    player.showAlbums = target == PlayerList.History
                }
            },
        ) { change, delta ->
            change.consume()
            distance += delta
        }
    }
    val listTransition: AnimatedContentTransitionScope<PlayerList>.() -> androidx.compose.animation.ContentTransform = {
        val left = if (targetState == swipeTarget) swipeLeft else targetState == PlayerList.History
        val direction = if (left) AnimatedContentTransitionScope.SlideDirection.Left else AnimatedContentTransitionScope.SlideDirection.Right
        slideIntoContainer(direction, tween(256)) togetherWith slideOutOfContainer(direction, tween(256))
    }
    val engine = player.engine
    val tags = key(track) { if (track == null) MusicTags() else rememberTags(track, priority = ProbePriority.Playback) }
    var position by remember(engine) { mutableStateOf(0L) }
    var duration by remember(engine) { mutableStateOf(0L) }
    fun wantsPlayback() = !player.pausing && engine?.playWhenReady == true && engine.playbackState != Player.STATE_ENDED && player.failure == null
    var playing by remember(engine) { mutableStateOf(wantsPlayback()) }
    DisposableEffect(engine) {
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                playing = wantsPlayback()
            }
        }
        engine?.addListener(listener)
        onDispose { engine?.removeListener(listener) }
    }
    var seek by remember(engine, track) { mutableStateOf<Float?>(null) }
    val output = player.output
    var format by remember(engine, track, output) { mutableStateOf("") }
    LaunchedEffect(engine, track, tags.rate, output) {
        if (engine == null || track == null) return@LaunchedEffect
        while (true) {
            position = engine.currentPosition
            duration = engine.duration.coerceAtLeast(0)
            val audio = engine.audioFormat
            val extension = track.name.substringAfterLast('.').uppercase()
            val sourceFormat = if (track.entry?.dvdAudio.orEmpty().isNotEmpty() || extension == "AOB") {
                when (audio?.sampleMimeType) {
                    "audio/x-lv-mlp" -> "MLP"
                    "audio/x-lv-pcm_dvd", "audio/x-lv-pcm_dvda", "audio/raw" -> "PCM"
                    "audio/true-hd" -> "TrueHD"
                    "audio/ac3" -> "AC-3"
                    "audio/vnd.dts" -> "DTS"
                    else -> "DVD-Audio"
                }
            } else {
                extension
            }
            format = listOfNotNull(
                sourceFormat,
                output.rateLabel(track, audio?.sampleRate, tags.rate),
                audio?.channelCount?.takeIf { it > 0 }?.let { "$it ch" },
                audio?.bitrate?.takeIf { it > 0 && !output.usesNative(track) && !output.usesDop(track) }?.let { "${it / 1000} kbps" },
            ).joinToString(" · ")
            delay(300)
        }
    }
    val density = LocalDensity.current
    var drag by remember { mutableStateOf(0f) }
    val scope = rememberCoroutineScope()
    val exitDistance = with(density) { (LocalConfiguration.current.screenWidthDp.dp + 24.dp).toPx() }
    var settling by remember { mutableStateOf(false) }
    fun settle(commitSwipe: Boolean) {
        if (settling) return
        settling = true
        val target = when {
            !commitSwipe -> 0f
            drag < 0 -> -exitDistance
            else -> exitDistance
        }
        scope.launch {
            try {
                animate(drag, target, animationSpec = tween(200)) { value, _ -> drag = value }
                if (target < 0f || (player.externalOpen && target > 0f)) player.close()
                if (!player.externalOpen && target > 0f) {
                    player.swipeDock()
                    if (!player.docked) panel.close()
                }
            } finally {
                settling = false
                drag = 0f
            }
        }
    }
    val placement = if (docked || inReader) {
        modifier
    } else {
        val margin = phonePlayerMargin()
        val inset = if (wide) 20.dp else 8.dp
        // FAB clearance includes the bottom inset but excludes space above the card.
        val measured = modifier.padding(top = inset).onSizeChanged { player.height = with(density) { it.height.toDp() } }
        if (margin > 0.dp) {
            measured.fillMaxWidth().padding(start = margin, end = margin, bottom = 24.dp)
        } else {
            measured.padding(start = inset, end = inset, bottom = inset).widthIn(max = 348.dp)
        }
    }
    ElevatedCard(
        placement.absoluteOffset { IntOffset(drag.roundToInt(), 0) }
            .onGloballyPositioned { if (inReader || player.docked == docked || (!docked && player.previewing)) player.bounds = it.boundsInRoot() }
            .semantics {
                dismiss {
                    player.close()
                    true
                }
            }
            .pointerInput(player) {
                if (player.externalOpen) return@pointerInput
                var distance = 0f
                detectVerticalDragGestures(
                    onDragStart = { distance = 0f },
                    onDragEnd = {
                        if (distance < -36.dp.toPx()) {
                            if (player.expanded && shelf && player.queue.isEmpty() && albums.isNullOrEmpty()) return@detectVerticalDragGestures
                            shelf = !player.expanded || !shelf
                            player.showAlbums = !shelf && player.queue.isEmpty()
                            player.expanded = true
                        } else if (distance > 36.dp.toPx()) {
                            player.expanded = false
                        }
                    },
                ) { change, delta ->
                    change.consume()
                    distance += delta
                }
            }
            .pointerInput(player, exitDistance) {
                detectHorizontalDragGestures(
                    onDragCancel = { settle(false) },
                    onDragEnd = { settle(kotlin.math.abs(drag) > size.width * 0.3f) },
                ) { change, delta ->
                    change.consume()
                    if (!settling) drag = if (inReader) (drag + delta).coerceAtMost(0f) else drag + delta
                }
            },
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.elevatedCardColors(containerColor = readerBackground ?: MaterialTheme.colorScheme.surfaceContainerHigh),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = if (inReader) 0.dp else 3.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 4.dp, bottom = 4.dp)) {
            if (track == null) {
                if (player.externalOpen) return@Column
                if (player.loadingAlbum || (expanded && !shelf && player.showAlbums && albums == null)) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                AnimatedVisibility(visible = expanded && (shelf || player.showAlbums), modifier = Modifier.weight(1f, fill = false)) {
                    AnimatedContent(
                        targetState = if (shelf) PlayerList.Music else PlayerList.History,
                        modifier = listSwipe.padding(top = 12.dp),
                        transitionSpec = listTransition,
                        label = "Empty player lists",
                    ) { list ->
                        if (list == PlayerList.Music) {
                            MusicShelf(player, listModifier)
                        } else {
                            albums?.let { rows ->
                                AlbumHistoryList(player, rows, listModifier, historyListState, historyGridState, plexSourceIds)
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    AlbumButton(player, shelf, hasHistory) { shelf = false }
                    Text(stringResource(R.string.music_player), modifier = musicTap, style = MaterialTheme.typography.titleSmall)
                    PlayerSettings(player)
                }
                return@Column
            }
            AnimatedVisibility(visibleState = controls) {
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier.weight(1f).combinedClickable(
                            interactionSource = null,
                            indication = null,
                            onLongClickLabel = stringResource(com.ehviewer.core.i18n.R.string.browse_open_folder),
                            onLongClick = openFolder?.let { opener -> { opener.open(track.folderTarget(), backToUpper = true) } },
                            onClick = {
                                player.showAlbums = false
                                player.expanded = !expanded
                            },
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MusicArt(tags.art, Modifier.padding(start = 2.dp).size(coverSize).clip(MaterialTheme.shapes.small), track.cover)
                        Column(Modifier.padding(start = 8.dp)) {
                            Text(tags.title ?: track.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                            Text(
                                player.failure ?: listOfNotNull(tags.artist, tags.album).joinToString(" · ").ifBlank { track.name },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall,
                            )
                            AnimatedVisibility(visible = expanded) {
                                Text(listOfNotNull(format.takeIf { it.isNotBlank() }, tags.year).joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    Box(
                        Modifier.size(48.dp).clip(CircleShape).combinedClickable(
                            role = androidx.compose.ui.semantics.Role.Button,
                            onLongClickLabel = stringResource(R.string.music_clear_playlist),
                            onLongClick = if (player.externalOpen) null else player::clearPlaylist,
                            onClick = {
                                playing = !playing
                                if (playing) player.resume() else player.pause()
                                if (engine === player.engine) playing = wantsPlayback()
                            },
                        ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, stringResource(R.string.music_toggle))
                    }
                }
            }
            AnimatedVisibility(visibleState = details, modifier = Modifier.weight(1f, fill = false)) {
                Column {
                    val active = MaterialTheme.colorScheme.primary
                    val inactive = MaterialTheme.colorScheme.surfaceVariant
                    val value = seek ?: position.toFloat().coerceIn(0f, duration.toFloat())
                    Slider(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(30.dp),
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
                    if (player.externalOpen) return@Column
                    AnimatedContent(
                        targetState = if (shelf) {
                            PlayerList.Music
                        } else if (player.showAlbums && hasHistory) {
                            PlayerList.History
                        } else {
                            PlayerList.Queue
                        },
                        modifier = listSwipe.padding(top = 8.dp),
                        transitionSpec = listTransition,
                        label = "Music queue and history",
                    ) { list ->
                        if (list == PlayerList.Music) {
                            MusicShelf(player, listModifier)
                        } else if (list == PlayerList.History) {
                            Column {
                                if (player.loadingAlbum) LinearProgressIndicator(Modifier.fillMaxWidth())
                                AlbumHistoryList(player, albums.orEmpty(), listModifier, historyListState, historyGridState, plexSourceIds)
                            }
                        } else {
                            BoxWithConstraints(listModifier) {
                                val centerOffset = with(density) { ((maxHeight - 40.dp) / 2).coerceAtLeast(0.dp).roundToPx() }
                                val state = rememberLazyListState(initialFirstVisibleItemIndex = (index - listRows / 2).coerceAtLeast(0))
                                LaunchedEffect(index, queue, centerOffset) {
                                    state.animateScrollToItem(index, -centerOffset)
                                }
                                val showHearts by Settings.musicShowFavoriteTracks.collectAsState()
                                val favorites = if (showHearts) rememberMusicShelf().first { it.isFavorites } else null
                                val favoriteKeys = remember(favorites) { favorites?.songs.orEmpty().mapTo(hashSetOf()) { it.pathKey } }
                                LazyColumn(state = state) {
                                    itemsIndexed(queue) { i, song ->
                                        val info = rememberTags(song)
                                        val current = index == i
                                        Row(
                                            Modifier.fillMaxWidth().height(40.dp).clip(MaterialTheme.shapes.small)
                                                .background(if (current) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                                                .clickable { player.select(i) }.padding(start = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                "${i + 1}.  " + listOfNotNull(info.title ?: song.name, info.artist).joinToString(" · "),
                                                modifier = Modifier.weight(1f),
                                                color = if (current) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                                                style = MaterialTheme.typography.bodyMedium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            val saved = if (showHearts) remember(song) { song.savedSong() } else null
                                            if (saved != null && favorites != null) {
                                                val favorite = saved.pathKey in favoriteKeys
                                                IconButton({ toggleFavorite(saved, favorites.name) }, MusicListActionSize) {
                                                    Icon(
                                                        if (favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                                        stringResource(
                                                            if (favorite) com.ehviewer.core.i18n.R.string.remove_from_favourites else com.ehviewer.core.i18n.R.string.add_to_favourites,
                                                        ),
                                                        Modifier.size(18.dp),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (player.externalOpen) return@Column
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                AlbumButton(player, shelf, hasHistory) { shelf = false }
                SkipTrackButton(player, forward = false)
                Text("${index + 1} / ${queue.size}", modifier = musicTap, fontSize = 13.sp, style = MaterialTheme.typography.labelLarge)
                SkipTrackButton(player, forward = true)
                PlayerSettings(player)
            }
        }
    }
}

@Composable
private fun SkipTrackButton(player: MusicPlayer, forward: Boolean) {
    val step = if (forward) 1 else -1
    val enabled = player.index + step in player.queue.indices
    Box(
        Modifier.size(48.dp).clip(CircleShape).combinedClickable(
            enabled = enabled,
            role = androidx.compose.ui.semantics.Role.Button,
            onClick = { player.select(player.index + step) },
            onLongClickLabel = stringResource(if (forward) R.string.music_next_album else R.string.music_previous_album),
            onLongClick = { player.skipAlbum(forward) },
        ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            if (forward) Icons.Rounded.SkipNext else Icons.Rounded.SkipPrevious,
            stringResource(if (forward) R.string.music_next else R.string.music_previous),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.38f),
        )
    }
}

@Composable
private fun AlbumButton(player: MusicPlayer, shelf: Boolean, hasHistory: Boolean, closeShelf: () -> Unit) {
    val history = !shelf && player.expanded && player.showAlbums
    IconButton(onClick = {
        if (!hasHistory) return@IconButton
        closeShelf()
        player.showAlbums = !history || player.queue.isEmpty()
        player.expanded = !history || player.queue.isNotEmpty()
    }) {
        Icon(
            Icons.AutoMirrored.Filled.QueueMusic,
            stringResource(if (history && player.queue.isNotEmpty()) R.string.music_queue else R.string.music_albums),
            modifier = Modifier.size(20.dp),
            tint = if (history) MaterialTheme.colorScheme.primary else androidx.compose.material3.LocalContentColor.current,
        )
    }
}

@Composable
internal fun UsbHostWarning(player: MusicPlayer) {
    val output = player.hostWarning ?: return
    val track = player.queue.getOrNull(player.index) ?: return
    var skip by remember(output) { mutableStateOf(false) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { player.answerHostWarning(false) },
        text = {
            Column {
                Text(stringResource(output.usbWarning(track, Settings.musicDopVolume.value)))
                Row(Modifier.clickable { skip = !skip }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.Checkbox(checked = skip, onCheckedChange = null)
                    Text(stringResource(R.string.music_skip_usb_warning), Modifier.padding(start = 8.dp))
                }
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = { player.answerHostWarning(true, skip) }) { Text(stringResource(android.R.string.ok)) }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = { player.answerHostWarning(false) }) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}

private enum class PlayerList { Queue, History, Music }

@Composable
private fun PlayerSettings(player: MusicPlayer) {
    val context = LocalContext.current
    var options by remember { mutableStateOf(false) }
    if (options) {
        DisposableEffect(player) {
            player.settingsOpen = true
            onDispose { player.settingsOpen = false }
        }
    }
    var confirm by remember { mutableStateOf(false) }
    val panel = com.hippo.ehviewer.ui.screen.LocalExplorerPanel.current
    fun toggleDocking(change: () -> Unit) {
        val wasDocked = player.docked
        change()
        if (wasDocked && !player.docked) panel.close()
    }
    if (confirm) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirm = false },
            text = { Text(stringResource(R.string.music_clear_confirm)) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    confirm = false
                    player.clearHistory()
                }) { Text(stringResource(R.string.music_clear)) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { confirm = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
    IconButton(onClick = { options = true }) {
        Icon(Icons.Default.Tune, stringResource(R.string.music_settings), Modifier.size(20.dp))
        DropdownMenu(expanded = options, onDismissRequest = { options = false }) {
            @Composable
            fun option(label: Int, checked: Boolean, enabled: Boolean = true, action: () -> Unit) {
                DropdownMenuItem(
                    text = { Text(stringResource(label)) },
                    trailingIcon = { if (checked) Icon(Icons.Default.Check, null) },
                    enabled = enabled,
                    onClick = {
                        options = false
                        action()
                    },
                )
            }
            val status = player.usbStatus
            if (status.description.isNotEmpty()) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    Text(status.description, style = MaterialTheme.typography.bodySmall)
                    if (status.feedback.isNotEmpty()) Text(status.feedback, style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.music_usb_underruns, status.underruns), style = MaterialTheme.typography.bodySmall)
                    status.volume?.let { volume ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.material3.TextButton(onClick = { volume.adjust(false) }) { Text("−") }
                            Text("DAC %.1f dB".format(volume.current / 256f))
                            androidx.compose.material3.TextButton(onClick = { volume.adjust(true) }) { Text("+") }
                        }
                    }
                }
            }
            var defaultVolume by Settings.musicDacDefaultVolume.asMutableState()
            ChoiceSubmenu(
                title = stringResource(R.string.music_audio_output),
                selected = player.output,
                choices = MusicOutput.entries,
                label = { stringResource(it.label) },
                enabled = { !it.usesDirect || Build.VERSION.SDK_INT >= 34 },
                header = {
                    if (Build.VERSION.SDK_INT >= 34 && !player.output.usesUsb) {
                        SystemOutputDevice { options = false }
                    }
                },
                onSelect = player::changeOutput,
            )
            ChoiceSubmenu(
                title = stringResource(R.string.music_open_mode),
                selected = player.openMode,
                choices = MusicOpenMode.entries,
                label = { stringResource(it.label) },
                onSelect = player::changeOpenMode,
            )
            ChoiceSubmenu(
                title = stringResource(R.string.music_dac_default_volume),
                selected = defaultVolume,
                choices = 0 downTo -40 step 5,
                label = { "$it dB" },
                onSelect = { defaultVolume = it },
            )
            ChoiceSubmenu(
                title = stringResource(R.string.music_after_playback),
                selected = player.afterPlayback,
                choices = AfterPlayback.entries,
                label = { stringResource(it.label) },
                onSelect = player::changeAfterPlayback,
            )
            ChoiceSubmenu(
                title = stringResource(R.string.music_stop_after),
                selected = player.stopAfter,
                choices = KeepScreenOnMode.entries.filterNot { it == KeepScreenOnMode.ON },
                label = { it.displayLabel() },
                onSelect = player::changeStopAfter,
            )
            var startupVolume by Settings.musicDacStartupVolume.asMutableState()
            option(R.string.music_dac_startup_volume, startupVolume) { startupVolume = !startupVolume }
            var dopVolume by Settings.musicDopVolume.asMutableState()
            option(R.string.music_dop_volume, dopVolume) { dopVolume = !dopVolume }
            option(R.string.music_dock, player.docked) { toggleDocking(player::toggleDock) }
            option(R.string.music_auto_dock, player.autoDock) { toggleDocking(player::toggleAutoDock) }
            var fetchPlexHistory by Settings.fetchPlexMusicHistory.asMutableState()
            option(com.ehviewer.core.i18n.R.string.fetch_plex_music_history, fetchPlexHistory) { fetchPlexHistory = !fetchPlexHistory }
            var historyGrid by Settings.musicHistoryGrid.asMutableState()
            option(R.string.music_history_grid, historyGrid) { historyGrid = !historyGrid }
            var historyMask by Settings.historyDefaultFilter.asMutableState()
            val musicBit = HistorySection.Music.bit
            option(
                com.ehviewer.core.i18n.R.string.settings_privacy_hide_music_history,
                checked = historyMask and musicBit == 0,
                enabled = historyMask != musicBit,
            ) { historyMask = historyMask xor musicBit }
            var showHearts by Settings.musicShowFavoriteTracks.asMutableState()
            option(R.string.music_show_favorite_tracks, showHearts) { showHearts = !showHearts }
            var showPlaylists by Settings.musicShowPlaylists.asMutableState()
            option(R.string.music_show_playlists, showPlaylists) { showPlaylists = !showPlaylists }
            var showInReader by Settings.musicShowInReader.asMutableState()
            option(R.string.music_show_in_reader, showInReader) { showInReader = !showInReader }
            option(R.string.music_pause_video, player.pauseForVideo, action = player::toggleVideo)
            option(R.string.music_resume_progress, player.resumeProgress, action = player::toggleResumeProgress)
            option(R.string.music_seamless, player.seamless, action = player::toggleSeamless)
            var crossfade by Settings.musicCrossfade.asMutableState()
            option(R.string.music_crossfade, crossfade) { crossfade = !crossfade }
            option(R.string.music_background, player.background, action = player::toggleBackground)
            player.queue.getOrNull(player.index)?.let { track ->
                option(com.ehviewer.core.i18n.R.string.add_to_favourites, false) { player.addFavorite { listOf(track) } }
            }
            option(R.string.music_clear_playlist, false, player.queue.isNotEmpty() || player.loadingAlbum, player::clearPlaylist)
            option(R.string.music_close, false) { player.close() }
            option(R.string.music_clear, false) { confirm = true }
            option(R.string.reset_menu_settings, false) {
                context.confirmMenuReset { toggleDocking(player::resetSettings) }
            }
        }
    }
}

@androidx.annotation.RequiresApi(34)
@Composable
private fun SystemOutputDevice(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val router = remember(context) { MediaRouter2.getInstance(context) }
    fun routeName() = router.systemController.selectedRoutes.joinToString { it.name }
    var device by remember(router) { mutableStateOf(routeName()) }
    DisposableEffect(router) {
        val callback = object : MediaRouter2.ControllerCallback() {
            override fun onControllerUpdated(controller: MediaRouter2.RoutingController) {
                device = routeName()
            }
        }
        router.registerControllerCallback(context.mainExecutor, callback)
        onDispose { router.unregisterControllerCallback(callback) }
    }
    DropdownMenuItem(
        text = {
            Column {
                Text(stringResource(R.string.music_output_device))
                if (device.isNotBlank()) {
                    Text(device, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        },
        onClick = {
            if (router.showSystemOutputSwitcher()) onDismiss()
        },
    )
}
