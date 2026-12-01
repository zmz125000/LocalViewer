package com.hippo.ehviewer.library

import com.ehviewer.core.database.model.GalleryEntity
import com.ehviewer.core.model.GalleryInfo
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Per-item manual hide in folder view (local, SMB, WebDAV).
 *
 * Stored separately from filesystem [BrowseEntry.hidden] / [BrowseEntryRemote.hidden]
 * so live listings and rescans never overwrite user marks, while folder-view filtering
 * and library scanning treat both flags identically.
 */
object BrowseManualHidePersist {
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun itemKey(folder: BrowseFolderId, childRelativePath: String): String {
        val child = normalizeChildRel(childRelativePath)
        if (child.isEmpty()) return "${folder.key}/."
        val joined = joinRel(folder.relativePath, child)
        return BrowseFolderId(folder.kind, folder.sourceId, joined).key
    }

    fun isDirectlyHidden(
        folder: BrowseFolderId,
        childRelativePath: String,
        stored: Set<String> = Settings.browseManualHiddenItems.value,
    ): Boolean = itemKey(folder, childRelativePath) in stored

    /**
     * True when this item itself is manually hidden, or (for promoted multi-segment rows
     * such as `S/leaf`) an intermediate subfolder under [folder] is manually hidden.
     */
    fun isHiddenUnderFolder(
        folder: BrowseFolderId,
        childRelativePath: String,
        stored: Set<String>,
    ): Boolean {
        if (stored.isEmpty()) return false
        val child = normalizeChildRel(childRelativePath)
        if (child.isEmpty()) return "${folder.key}/." in stored
        if (itemKey(folder, child) in stored) return true
        var slash = child.indexOf('/')
        while (slash > 0) {
            if (itemKey(folder, child.substring(0, slash)) in stored) return true
            slash = child.indexOf('/', slash + 1)
        }
        return false
    }

    /**
     * True when [target] or any ancestor folder under the same root/source is manually hidden.
     * Used by library scan / live MediaStore updates when [Settings.scanHiddenFiles] is off.
     */
    fun isPathHidden(
        target: BrowseFolderId,
        stored: Set<String> = Settings.browseManualHiddenItems.value,
    ): Boolean {
        if (stored.isEmpty()) return false
        val full = normalizeChildRel(target.relativePath.substringBefore('|'))
        if (full.isEmpty()) return target.key in stored
        val parts = full.split('/')
        for (n in parts.size downTo 0) {
            val rel = parts.take(n).joinToString("/")
            if (target.copy(relativePath = rel).key in stored) return true
        }
        return false
    }

    fun toggle(key: String) {
        val cur = Settings.browseManualHiddenItems.value
        if (key in cur) {
            Settings.browseManualHiddenItems.value = cur - key
        } else {
            Settings.browseManualHiddenItems.value = cur + key
            ioScope.launch {
                deleteHistoryForKey(key)
            }
        }
    }

    /** Check whether one history row is currently manually hidden (call lazily when its menu opens). */
    suspend fun isHistoryItemHidden(info: GalleryInfo): Boolean {
        val stored = Settings.browseManualHiddenItems.value
        if (stored.isEmpty()) return false
        val folder = runCatching { HistoryHidePersist.resolveFolder(info) }.getOrNull() ?: return false
        return folder.key in stored
    }

    /**
     * Toggle manual hide for a history item:
     * - If currently hidden, unhide it (leaving the history row in place).
     * - If not hidden, mark it manually hidden (when its path resolves) and delete its history.
     */
    fun toggleHistoryItem(info: GalleryEntity) {
        ioScope.launch {
            val folder = runCatching { HistoryHidePersist.resolveFolder(info) }.getOrNull()
            val key = folder?.key
            val cur = Settings.browseManualHiddenItems.value
            if (key != null && key in cur) {
                Settings.browseManualHiddenItems.value = cur - key
                return@launch
            }
            if (key != null) {
                Settings.browseManualHiddenItems.value = cur + key
                deleteHistoryForKey(key)
            }
            runCatching { EhDB.deleteHistoryInfo(info) }
        }
    }

    suspend fun deleteHistoryForKey(key: String) {
        val rows = runCatching { EhDB.historyListFlow.first() }.getOrDefault(emptyList())
        if (rows.isEmpty()) return
        val targets = HistoryHidePersist.rowsMatchingManualHideKey(rows, key)
        targets.forEach { runCatching { EhDB.deleteHistoryInfo(it) } }
    }

    fun clearAll() {
        if (Settings.browseManualHiddenItems.value.isNotEmpty()) {
            Settings.browseManualHiddenItems.value = emptySet()
        }
    }

    private fun normalizeChildRel(path: String): String = path.replace('\\', '/').trim('/').let { if (it == ".") "" else it }

    private fun joinRel(parent: String, child: String): String {
        val p = parent.replace('\\', '/').trim('/').let { if (it == ".") "" else it }
        return if (p.isEmpty()) child else "$p/$child"
    }
}

fun List<BrowseEntry>.withManualHidden(
    folder: BrowseFolderId?,
    stored: Set<String>,
): List<BrowseEntry> {
    if (folder == null || stored.isEmpty() || isEmpty()) return this
    return map { entry ->
        val childRel = when (entry) {
            is BrowseEntry.Directory -> entry.relativeName
            is BrowseEntry.FolderGallery -> entry.relativeName
            is BrowseEntry.ArchiveGallery -> entry.name
            is BrowseEntry.VideoFile -> entry.relativeName
            is BrowseEntry.RegularFile -> entry.name
        }
        val manual = BrowseManualHidePersist.isHiddenUnderFolder(folder, childRel, stored)
        if (manual == entry.manualHidden) {
            entry
        } else {
            when (entry) {
                is BrowseEntry.Directory -> entry.copy(manualHidden = manual)
                is BrowseEntry.FolderGallery -> entry.copy(manualHidden = manual)
                is BrowseEntry.ArchiveGallery -> entry.copy(manualHidden = manual)
                is BrowseEntry.VideoFile -> entry.copy(manualHidden = manual)
                is BrowseEntry.RegularFile -> entry.copy(manualHidden = manual)
            }
        }
    }
}

@JvmName("withRemoteManualHidden")
fun List<BrowseEntryRemote>.withManualHidden(
    folder: BrowseFolderId,
    stored: Set<String>,
): List<BrowseEntryRemote> {
    if (stored.isEmpty() || isEmpty()) return this
    return map { entry ->
        val childRel = when (entry) {
            is BrowseEntryRemote.Directory -> entry.relativeName
            is BrowseEntryRemote.FolderGallery -> entry.relativeName
            is BrowseEntryRemote.ArchiveGallery -> joinRemoteArchivePath("", entry.parentRelativeName, entry.fileName)
            is BrowseEntryRemote.VideoFile -> entry.fileName
            is BrowseEntryRemote.RegularFile -> entry.fileName
        }
        val manual = BrowseManualHidePersist.isHiddenUnderFolder(folder, childRel, stored)
        if (manual == entry.manualHidden) {
            entry
        } else {
            when (entry) {
                is BrowseEntryRemote.Directory -> entry.copy(manualHidden = manual)
                is BrowseEntryRemote.FolderGallery -> entry.copy(manualHidden = manual)
                is BrowseEntryRemote.ArchiveGallery -> entry.copy(manualHidden = manual)
                is BrowseEntryRemote.VideoFile -> entry.copy(manualHidden = manual)
                is BrowseEntryRemote.RegularFile -> entry.copy(manualHidden = manual)
            }
        }
    }
}
