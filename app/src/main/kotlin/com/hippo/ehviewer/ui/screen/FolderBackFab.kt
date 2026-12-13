package com.hippo.ehviewer.ui.screen

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.ehviewer.core.ui.util.LocalSnackBarFabPadding
import com.hippo.ehviewer.ui.music.LocalMusicPlayer
import com.hippo.ehviewer.ui.music.phonePlayerMargin

@Composable
internal fun FolderBackFab(visible: Boolean, content: @Composable () -> Unit) {
    val height = LocalMusicPlayer.current.pinnedHeight
    // Scaffold already insets the FAB 16 dp from the bottom and end.
    val playerClearance = (height + PlayerGap - 16.dp).coerceAtLeast(0.dp)
    val bottom by animateDpAsState(maxOf(LocalSnackBarFabPadding.current.value, playerClearance))
    val end by animateDpAsState(if (height > 0.dp) (phonePlayerMargin() - 16.dp).coerceAtLeast(0.dp) else 0.dp)
    val clearance = with(LocalDensity.current) { (bottom + 16.dp).roundToPx() }
    AnimatedVisibility(
        modifier = Modifier.padding(bottom = bottom, end = end),
        visible = visible,
        enter = slideInVertically { it + clearance },
        exit = slideOutVertically { it + clearance },
    ) {
        content()
    }
}
