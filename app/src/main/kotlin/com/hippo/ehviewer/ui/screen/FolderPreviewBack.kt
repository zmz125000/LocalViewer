package com.hippo.ehviewer.ui.screen

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect

/** Share the current listing's Back action with the toolbar outside the listing. */
internal class FolderPreviewBack {
    private var collapse: (() -> Unit)? = null

    fun handle(): Boolean {
        val action = collapse ?: return false
        action()
        return true
    }

    @Composable
    fun Bind(
        enabled: Boolean,
        recentExpanded: Boolean,
        setRecentExpanded: (Boolean) -> Unit,
        watching: LibraryStrip? = null,
        added: LibraryStrip? = null,
    ) {
        val action = folderPreviewBackAction(enabled, recentExpanded, setRecentExpanded, watching, added)
        SideEffect { collapse = action }
        DisposableEffect(this) { onDispose { collapse = null } }
        BackHandler(enabled = action != null) { action?.invoke() }
    }
}

internal fun folderPreviewBackAction(
    enabled: Boolean,
    recentExpanded: Boolean,
    setRecentExpanded: (Boolean) -> Unit,
    watching: LibraryStrip?,
    added: LibraryStrip?,
): (() -> Unit)? = when {
    !enabled -> null
    added?.canCollapse == true -> added::collapse
    watching?.canCollapse == true -> watching::collapse
    recentExpanded -> ({ setRecentExpanded(false) })
    else -> null
}
