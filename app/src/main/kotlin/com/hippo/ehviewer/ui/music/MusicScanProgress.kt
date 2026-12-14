package com.hippo.ehviewer.ui.music

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hippo.ehviewer.R
import com.hippo.ehviewer.ui.theme.snackbarContainerColor
import com.hippo.ehviewer.ui.theme.snackbarDismissContentColor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

internal class MusicScanProgress(val total: Int) {
    val completed = MutableStateFlow(0)

    fun advance(count: Int = 1) = completed.update { (it + count).coerceAtMost(total) }

    fun show() {
        current = this
    }

    fun hide() {
        if (current === this) current = null
    }

    companion object {
        var current by mutableStateOf<MusicScanProgress?>(null)
            private set
    }
}

@Composable
internal fun MusicScanSnackbar() {
    val scan = MusicScanProgress.current ?: return
    val done by scan.completed.collectAsState()
    val color = snackbarDismissContentColor()
    Snackbar(
        modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp),
        containerColor = snackbarContainerColor(),
        contentColor = color,
    ) {
        Column {
            Text(stringResource(R.string.music_reading_tags, done, scan.total))
            LinearProgressIndicator(
                progress = { done.toFloat() / scan.total },
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                color = color,
                trackColor = color.copy(alpha = 0.2f),
            )
        }
    }
}
