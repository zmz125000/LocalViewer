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

internal class MusicScanProgress(val total: Int, val label: Int = R.string.music_reading_tags) {
    val completed = MutableStateFlow(0)

    fun advance(count: Int = 1) = completed.update { (it + count).coerceAtMost(total) }

    companion object {
        var current by mutableStateOf<List<MusicScanProgress>?>(null)
    }
}

@Composable
internal fun MusicScanSnackbar() {
    val scans = MusicScanProgress.current ?: return
    val total = scans.sumOf { it.total }
    if (total == 0) return
    var done = 0
    for (scan in scans) done += scan.completed.collectAsState().value
    val color = snackbarDismissContentColor()
    Snackbar(
        modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp),
        containerColor = snackbarContainerColor(),
        contentColor = color,
    ) {
        Column {
            Text(stringResource(scans.first().label, done, total))
            LinearProgressIndicator(
                progress = { done.toFloat() / total },
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                color = color,
                trackColor = color.copy(alpha = 0.2f),
            )
        }
    }
}
