package eu.kanade.tachiyomi.ui.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.BottomAppBarDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.ehviewer.core.ui.util.LocalWindowSizeClass
import com.ehviewer.core.ui.util.isExpanded
import com.hippo.ehviewer.EhApplication
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.ui.music.MiniPlayer

private val animationSpec = tween<IntOffset>(200)

@Composable
internal fun Modifier.collapseReaderPlayerOnOutsideInput(chromeVisible: Boolean): Modifier {
    if (!chromeVisible) return this
    val player = (LocalContext.current.applicationContext as EhApplication).musicPlayer
    if (!player.visible || !Settings.musicShowInReader.collectAsState().value || !player.expanded) return this
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    return onGloballyPositioned { coordinates = it }.pointerInput(player) {
        // The page hides chrome on down. Observe before children handle it, without
        // consuming the gesture or waiting for an up that may never reach the bars.
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type != PointerEventType.Press && event.type != PointerEventType.Scroll) continue
                val root = coordinates?.takeIf { it.isAttached } ?: continue
                val position = event.changes.firstOrNull()?.position ?: continue
                if (root.localToRoot(position) !in player.bounds) player.expanded = false
            }
        }
    }
}

@Composable
fun BoxScope.ReaderAppBars(
    visible: Boolean,
    onNavigateUp: () -> Unit,
    /** When false, title/top bar stays hidden even if chrome [visible] is true. */
    showTopBar: Boolean = true,
    title: String,
    isRtl: Boolean,
    showSeekBar: Boolean,
    currentPage: Int,
    totalPages: Int,
    onSliderValueChange: (Int) -> Unit,
    onClickSettings: (() -> Unit)? = null,
    onClickPhotoGrid: (() -> Unit)? = null,
    showScaleFitCycle: Boolean = false,
    showLandscapeCover: Boolean = false,
    onClickContents: (() -> Unit)? = null,
) {
    // Dark already reads as translucent grey; light used near-opaque white (0.95).
    // Match the glass look so the page shows through in both themes.
    val backgroundColor = BottomAppBarDefaults.containerColor.copy(
        alpha = if (isSystemInDarkTheme()) 0.72f else 0.55f,
    )

    // Same gate as settings color-filter tab (`appbarVisible = false`): only the top bar.
    AnimatedVisibility(
        visible = visible && showTopBar,
        modifier = Modifier.windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility.only(WindowInsetsSides.Horizontal)).align(Alignment.TopStart),
        enter = slideInVertically(initialOffsetY = { -it }, animationSpec = animationSpec),
        exit = slideOutVertically(targetOffsetY = { -it }, animationSpec = animationSpec),
    ) {
        TopAppBar(
            title = { Text(text = title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = backgroundColor),
            navigationIcon = {
                IconButton(onClick = onNavigateUp, shapes = IconButtonDefaults.shapes()) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = null,
                    )
                }
            },
        )
    }

    AnimatedVisibility(
        visible = visible,
        modifier = Modifier.windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility.only(WindowInsetsSides.Horizontal)).align(Alignment.BottomStart),
        enter = slideInVertically(initialOffsetY = { it }, animationSpec = animationSpec),
        exit = slideOutVertically(targetOffsetY = { it }, animationSpec = animationSpec),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // PDF runs in its own activity. Both readers share the application player.
            val player = (LocalContext.current.applicationContext as EhApplication).musicPlayer
            if (player.visible && Settings.musicShowInReader.collectAsState().value) {
                val inset = if (LocalWindowSizeClass.current.isExpanded) 24.dp else 16.dp
                MiniPlayer(
                    player,
                    Modifier.weight(1f, fill = false).align(Alignment.CenterHorizontally)
                        .padding(horizontal = inset).widthIn(max = 420.dp),
                    readerBackground = backgroundColor,
                )
            }
            if (showSeekBar && totalPages > 1) {
                ChapterNavigator(
                    isRtl = isRtl,
                    currentPage = currentPage,
                    totalPages = totalPages,
                    onSliderValueChange = onSliderValueChange,
                    containerColor = backgroundColor,
                )
            }
            if (onClickSettings != null) {
                BottomReaderBar(
                    onClickSettings = onClickSettings,
                    containerColor = backgroundColor,
                    onClickPhotoGrid = onClickPhotoGrid,
                    showScaleFitCycle = showScaleFitCycle,
                    showLandscapeCover = showLandscapeCover,
                    onClickContents = onClickContents,
                )
            }
        }
    }
}
