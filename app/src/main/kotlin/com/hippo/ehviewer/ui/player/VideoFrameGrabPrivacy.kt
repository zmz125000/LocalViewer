package com.hippo.ehviewer.ui.player

import com.hippo.ehviewer.library.BrowseFolderId
import com.hippo.ehviewer.library.BrowseHiddenRegistry
import com.hippo.ehviewer.library.BrowseManualHidePersist
import com.hippo.ehviewer.library.HistoryHideMode
import com.hippo.ehviewer.library.HistoryHidePersist
import com.hippo.ehviewer.library.LocalLibrary
import com.hippo.ehviewer.library.NOMEDIA_NAME
import com.hippo.ehviewer.library.ZipPaths
import com.hippo.ehviewer.library.folderForAbsolutePath
import java.io.File

/** Apply the same path tags used by folder browsing, including tags on ancestors. Call on IO. */
internal suspend fun InternalVideoSource.isHiddenForFrameGrab(): Boolean = when (this) {
    is InternalVideoSource.Local -> isLocalVideoHidden(path)
    is InternalVideoSource.Smb -> BrowseFolderId.smb(sourceId, remotePath).isHiddenVideoPath()
    is InternalVideoSource.WebDav -> BrowseFolderId.webDav(sourceId, remotePath).isHiddenVideoPath()
}

private fun BrowseFolderId.isHiddenVideoPath(): Boolean = BrowseManualHidePersist.hasDotHiddenSegment(relativePath) ||
    BrowseManualHidePersist.isPathHidden(this) ||
    BrowseHiddenRegistry.isPathHidden(this) ||
    HistoryHidePersist.effective(this) != HistoryHideMode.Off

private suspend fun isLocalVideoHidden(path: String): Boolean {
    val zip = ZipPaths.parse(path)
    val physicalPath = zip?.first ?: path
    val browsePath = if (zip != null) "$physicalPath/${zip.second}" else path
    if (BrowseManualHidePersist.hasDotHiddenSegment(browsePath)) return true

    val roots = LocalLibrary.listRoots().mapNotNull { root ->
        LocalLibrary.rootPath(root)?.let { root.id to it.toString() }
    }
    // A hidden mark can belong to any root that contains the video, including an outer root.
    if (roots.any { root -> folderForAbsolutePath(browsePath, listOf(root))?.isHiddenVideoPath() == true }) return true

    return physicalPath.startsWith('/') &&
        generateSequence(File(physicalPath).parentFile) { it.parentFile }.any { File(it, NOMEDIA_NAME).isFile }
}
