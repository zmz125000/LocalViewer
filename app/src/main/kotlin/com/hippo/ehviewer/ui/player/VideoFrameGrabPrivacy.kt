package com.hippo.ehviewer.ui.player

import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.library.BrowseFolderId
import com.hippo.ehviewer.library.BrowseHiddenRegistry
import com.hippo.ehviewer.library.BrowseManualHidePersist
import com.hippo.ehviewer.library.HistoryHideMode
import com.hippo.ehviewer.library.LocalLibrary
import com.hippo.ehviewer.library.NOMEDIA_NAME
import com.hippo.ehviewer.library.ZipPaths
import com.hippo.ehviewer.library.folderForAbsolutePath
import com.hippo.ehviewer.library.historyHideMode
import com.hippo.ehviewer.library.parseHistoryHide
import java.io.File

internal suspend fun InternalVideoSource.isHiddenForFrameGrab(): Boolean = VideoPathPrivacy().hidden(this)

/** Cache local roots and directory checks only for the lifetime of one menu request. */
internal class VideoPathPrivacy {
    private val manual = Settings.browseManualHiddenItems.value
    private val history = parseHistoryHide(Settings.historyHideFolders.value)

    private fun BrowseFolderId.isHiddenVideoPath(): Boolean = BrowseManualHidePersist.hasDotHiddenSegment(relativePath) ||
        BrowseManualHidePersist.isPathHidden(this, manual) ||
        BrowseHiddenRegistry.isPathHidden(this) ||
        historyHideMode(this, history) != HistoryHideMode.Off

    private var localRoots: List<Pair<Long, String>>? = null
    private val noMedia = mutableMapOf<File, Boolean>()

    suspend fun hidden(source: InternalVideoSource, directory: Boolean = false): Boolean = when (source) {
        is InternalVideoSource.Local -> isLocalVideoHidden(source.path, directory)
        is InternalVideoSource.Smb -> BrowseFolderId.smb(source.sourceId, source.remotePath).isHiddenVideoPath()
        is InternalVideoSource.WebDav -> BrowseFolderId.webDav(source.sourceId, source.remotePath).isHiddenVideoPath()
    }

    private suspend fun isLocalVideoHidden(path: String, directory: Boolean): Boolean {
        val zip = ZipPaths.parse(path)
        val physicalPath = zip?.first ?: path
        val browsePath = if (zip != null) "$physicalPath/${zip.second}" else path
        if (BrowseManualHidePersist.hasDotHiddenSegment(browsePath)) return true

        val roots = localRoots ?: LocalLibrary.listRoots().mapNotNull { root ->
            LocalLibrary.rootPath(root)?.let { root.id to it.toString() }
        }.also { localRoots = it }
        // A hidden mark can belong to any root that contains the video, including an outer root.
        if (roots.any { root -> folderForAbsolutePath(browsePath, listOf(root))?.isHiddenVideoPath() == true }) return true

        return physicalPath.startsWith('/') &&
            generateSequence(if (directory) File(physicalPath) else File(physicalPath).parentFile) { it.parentFile }.any { dir ->
                noMedia.getOrPut(dir) { File(dir, NOMEDIA_NAME).isFile }
            }
    }
}
