package com.hippo.ehviewer.library

import com.ehviewer.core.database.model.GalleryEntity
import com.ehviewer.core.database.model.LOCAL_GALLERY_KIND_ARCHIVE
import com.ehviewer.core.database.model.LOCAL_GALLERY_KIND_FOLDER
import com.ehviewer.core.database.model.LocalGalleryEntity
import com.ehviewer.core.model.GalleryInfo
import com.hippo.ehviewer.Settings
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Process-lifetime cache of filesystem/protocol-hidden item keys seen during folder browsing
 * (`.nomedia`, dot names, SMB `FILE_ATTRIBUTE_HIDDEN`, WebDAV `ishidden`).
 *
 * Lets [EhDB.putHistoryInfo] tag hidden remote/local items without extra network or disk stats.
 */
object BrowseHiddenRegistry {
    private val hiddenKeys = ConcurrentHashMap.newKeySet<String>()

    fun note(folder: BrowseFolderId, childRelativePath: String, hidden: Boolean) {
        val key = BrowseManualHidePersist.itemKey(folder, childRelativePath)
        if (hidden) {
            hiddenKeys.add(key)
        } else {
            hiddenKeys.remove(key)
        }
    }

    fun isPathHidden(target: BrowseFolderId): Boolean {
        if (hiddenKeys.isEmpty()) return false
        return BrowseManualHidePersist.isPathHidden(target, hiddenKeys)
    }

    fun isSyntheticHidden(folder: BrowseFolderId): Boolean = "${folder.key}/." in hiddenKeys
}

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
     * True when [target] or any ancestor folder under the same root/source is in [stored].
     * Used by library scan / live MediaStore updates when [Settings.scanHiddenFiles] is off,
     * and by history hidden-flag tagging.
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

    /** True when any path segment is dot-prefixed (e.g. `.secret/file.jpg`). */
    fun hasDotHiddenSegment(path: String): Boolean {
        val clean = path.substringBefore('|').replace('\\', '/')
        return clean.split('/').any { seg -> seg.isNotEmpty() && seg != "." && isDotHiddenName(seg) }
    }

    /**
     * True when [info] refers to a hidden item (filesystem/protocol hidden attribute or
     * manual hide flag). Called on IO when writing history in [EhDB.putHistoryInfo].
     */
    suspend fun isHistoryItemHiddenOnWrite(info: GalleryInfo): Boolean {
        val parsed = LocalHistory.parse(info)
        val isFolderGallery = when (parsed) {
            is LocalHistoryTarget.LocalFolderGallery,
            is LocalHistoryTarget.SmbFolderGallery,
            is LocalHistoryTarget.WebDavFolderGallery,
            is LocalHistoryTarget.LibraryGallery,
            -> true
            else -> false
        }
        val stored = Settings.browseManualHiddenItems.value
        val folder = runCatching { HistoryHidePersist.resolveFolder(info) }.getOrNull()
        if (folder != null) {
            if (isPathHidden(folder, stored)) return true
            if (isFolderGallery && "${folder.key}/." in stored) return true
            if (hasDotHiddenSegment(folder.relativePath)) return true
            if (BrowseHiddenRegistry.isPathHidden(folder)) return true
            if (isFolderGallery && BrowseHiddenRegistry.isSyntheticHidden(folder)) return true
        }
        // Fallback for local paths opened outside folder view (e.g. Library / external path):
        // check dot segments and physical `.nomedia` markers.
        val localPath = when (parsed) {
            is LocalHistoryTarget.LocalArchive -> parsed.path
            is LocalHistoryTarget.LocalFile -> parsed.path
            is LocalHistoryTarget.LibraryGallery ->
                runCatching { LocalLibrary.loadGallery(info.gid)?.contentPath }.getOrNull()
            else -> null
        }
        if (localPath != null) {
            if (hasDotHiddenSegment(localPath)) return true
            if (localPath.startsWith('/')) {
                val file = File(localPath.substringBefore('|'))
                val dir = if (file.isDirectory) file else file.parentFile
                if (dir != null && File(dir, NOMEDIA_NAME).isFile) return true
            }
        }
        return false
    }

    fun toggle(key: String) {
        val cur = Settings.browseManualHiddenItems.value
        Settings.browseManualHiddenItems.value = if (key in cur) cur - key else cur + key
    }

    /** Check whether one history row is currently manually hidden (call lazily when its menu opens). */
    suspend fun isHistoryItemHidden(info: GalleryInfo): Boolean {
        val stored = Settings.browseManualHiddenItems.value
        if (stored.isEmpty()) return false
        val folder = runCatching { HistoryHidePersist.resolveFolder(info) }.getOrNull() ?: return false
        return folder.key in stored
    }

    /** Toggle manual hide for a history item without deleting its history row. */
    fun toggleHistoryItem(info: GalleryEntity) {
        ioScope.launch {
            val folder = runCatching { HistoryHidePersist.resolveFolder(info) }.getOrNull() ?: return@launch
            toggle(folder.key)
        }
    }

    fun localGalleryHideKey(gallery: LocalGalleryEntity): String {
        val rawRel = when (gallery.kind) {
            LOCAL_GALLERY_KIND_ARCHIVE ->
                ZipAsDirListing.parseZipGalleryRelative(gallery.relativePath)?.first ?: gallery.relativePath
            else -> gallery.relativePath
        }
        val rel = BrowseFavorites.normalizeRel(rawRel)
        val folder = BrowseFolderId.local(gallery.rootId, rel)
        return if (gallery.kind == LOCAL_GALLERY_KIND_FOLDER && rel.isEmpty()) {
            "${folder.key}/."
        } else {
            folder.key
        }
    }

    fun isLocalGalleryHidden(
        gallery: LocalGalleryEntity,
        stored: Set<String> = Settings.browseManualHiddenItems.value,
    ): Boolean {
        if (stored.isEmpty()) return false
        val key = localGalleryHideKey(gallery)
        if (key in stored) return true
        val rawRel = when (gallery.kind) {
            LOCAL_GALLERY_KIND_ARCHIVE ->
                ZipAsDirListing.parseZipGalleryRelative(gallery.relativePath)?.first ?: gallery.relativePath
            else -> gallery.relativePath
        }
        val rel = BrowseFavorites.normalizeRel(rawRel)
        return isPathHidden(BrowseFolderId.local(gallery.rootId, rel), stored)
    }

    fun toggleLocalGallery(gallery: LocalGalleryEntity) = toggle(localGalleryHideKey(gallery))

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
    if (folder == null || isEmpty()) return this
    for (entry in this) {
        val childRel = when (entry) {
            is BrowseEntry.Directory -> entry.relativeName
            is BrowseEntry.FolderGallery -> entry.relativeName
            is BrowseEntry.ArchiveGallery -> entry.name
            is BrowseEntry.VideoFile -> entry.relativeName
            is BrowseEntry.RegularFile -> entry.relativeName
        }
        BrowseHiddenRegistry.note(folder, childRel, entry.hidden)
    }
    if (stored.isEmpty()) return this
    return map { entry ->
        val childRel = when (entry) {
            is BrowseEntry.Directory -> entry.relativeName
            is BrowseEntry.FolderGallery -> entry.relativeName
            is BrowseEntry.ArchiveGallery -> entry.name
            is BrowseEntry.VideoFile -> entry.relativeName
            is BrowseEntry.RegularFile -> entry.relativeName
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
    if (isEmpty()) return this
    for (entry in this) {
        val childRel = when (entry) {
            is BrowseEntryRemote.Directory -> entry.relativeName
            is BrowseEntryRemote.FolderGallery -> entry.relativeName
            is BrowseEntryRemote.ArchiveGallery -> joinRemoteArchivePath("", entry.parentRelativeName, entry.fileName)
            is BrowseEntryRemote.VideoFile -> entry.fileName
            is BrowseEntryRemote.RegularFile -> entry.fileName
        }
        BrowseHiddenRegistry.note(folder, childRel, entry.hidden)
    }
    if (stored.isEmpty()) return this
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
