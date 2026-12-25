package com.hippo.ehviewer.ui.screen

import android.content.Context
import com.ehviewer.core.i18n.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.library.BrowseFolderId
import com.hippo.ehviewer.library.BrowseHiddenRegistry
import com.hippo.ehviewer.library.BrowseManualHidePersist
import com.hippo.ehviewer.library.BrowseVisibility
import com.hippo.ehviewer.library.ExplorerWindows
import com.hippo.ehviewer.library.HistoryHideMode
import com.hippo.ehviewer.library.SavedExplorerPaths
import com.hippo.ehviewer.library.historyHideMode
import com.hippo.ehviewer.ui.showBriefToast

internal suspend fun Context.saveExplorerPath(kind: ExplorerWindows.Kind, sourceId: Long, path: String, name: String, pressedFolder: BrowseVisibility?) {
    if (pressedFolder != null) {
        val folder = when (kind) {
            ExplorerWindows.Kind.Local -> BrowseFolderId.local(sourceId, path)
            ExplorerWindows.Kind.Smb -> BrowseFolderId.smb(sourceId, path)
            ExplorerWindows.Kind.WebDav -> BrowseFolderId.webDav(sourceId, path)
        }
        if (pressedFolder.isHidden ||
            BrowseManualHidePersist.hasDotHiddenSegment(path) ||
            BrowseManualHidePersist.isPathHidden(folder) ||
            BrowseHiddenRegistry.isPathHidden(folder) ||
            historyHideMode(folder, Settings.historyHideFolders.value) != HistoryHideMode.Off
        ) {
            showBriefToast(getString(R.string.browse_hidden_path_blocked))
            return
        }
    }
    val key = SavedExplorerPaths.encode(kind, sourceId, path)
    val message = if (pressedFolder != null && SavedExplorerPaths.isSaved(kind, sourceId, path)) {
        SavedExplorerPaths.forget(key)
        R.string.browse_removed_from_saved_path
    } else {
        SavedExplorerPaths.remember(kind, sourceId, path)
        R.string.browse_added_to_saved_path
    }
    showBriefToast(getString(message, name.substringAfterLast('/')))
}
