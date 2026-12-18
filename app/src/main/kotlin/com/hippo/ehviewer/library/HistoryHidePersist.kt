package com.hippo.ehviewer.library

import com.ehviewer.core.database.model.GalleryEntity
import com.ehviewer.core.model.GalleryInfo
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Per-folder history hide, stored like browse-mode locks on [BrowseFolderId] keys.
 *
 * Strictest saved ancestor wins (`Off < Hide < NoRecord`); children cannot weaken or
 * override a parent's hide / no-record mark.
 * A folder covers itself, descendants (`folder/…`), and zip-as-dir rows (`folder|…`).
 *
 * - [HistoryHideMode.Hide]: still written, so folder Recent keeps working; History screen omits the tree.
 * - [HistoryHideMode.NoRecord]: History screen omits the tree and new writes are skipped. Existing rows stay.
 */
enum class HistoryHideMode(val pref: Int) {
    Off(0),
    Hide(1),
    NoRecord(2),
    ;

    companion object {
        fun fromPref(value: Int): HistoryHideMode = when (value) {
            Hide.pref -> Hide
            NoRecord.pref -> NoRecord
            else -> Off
        }
    }
}

object HistoryHidePersist {
    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision.asStateFlow()

    fun effective(folder: BrowseFolderId): HistoryHideMode = historyHideMode(folder, Settings.historyHideFolders.value)

    /** Tap: off ↔ hide (still recorded). Leaves a No record lock by turning the folder off. */
    fun tap(folder: BrowseFolderId) {
        val next = if (effective(folder) == HistoryHideMode.Off) HistoryHideMode.Hide else HistoryHideMode.Off
        set(folder, next)
    }

    /**
     * Long-press: lock means do not record. Pressing again while locked returns to hide
     * (still recorded), same on/lock shape as the folder Last opened row.
     */
    fun longPress(folder: BrowseFolderId) {
        val next = if (effective(folder) == HistoryHideMode.NoRecord) {
            HistoryHideMode.Hide
        } else {
            HistoryHideMode.NoRecord
        }
        set(folder, next)
    }

    fun set(folder: BrowseFolderId, mode: HistoryHideMode) {
        if (mode == HistoryHideMode.Off || mode.pref <= parentMode(folder).pref) {
            remove(folder)
            return
        }
        write(folder, mode)
    }

    suspend fun blocksWrite(info: GalleryInfo): Boolean {
        val stored = Settings.historyHideFolders.value
        if (stored.isEmpty()) return false
        val folder = resolveFolder(info) ?: return false
        return historyHideMode(folder, stored) == HistoryHideMode.NoRecord
    }

    /** History rows the History screen would omit for [stored]. */
    suspend fun rowsHiddenOnScreen(rows: List<GalleryEntity>, stored: Set<String>): List<GalleryEntity> = withIOContext {
        if (stored.isEmpty() || rows.isEmpty()) return@withIOContext emptyList()
        val lookup = hideLookup(rows)
        rows.filter { hidesFromHistoryScreen(it, stored, lookup.places, lookup.roots) }
    }

    /**
     * Drop hidden-folder and (optionally) manually hidden rows in a single lookup pass
     * before the History screen publishes the list.
     * When both sets are empty, returns [rows] without loading library places.
     */
    suspend fun withoutHiddenFolders(
        rows: List<GalleryEntity>,
        stored: Set<String>,
        manualHidden: Set<String> = emptySet(),
    ): List<GalleryEntity> = withIOContext {
        if (stored.isEmpty() && manualHidden.isEmpty()) return@withIOContext rows
        val lookup = hideLookup(rows)
        rows.filterNot { row ->
            val folder = folderOfHistory(row, lookup.places[row.gid], lookup.roots) ?: return@filterNot false
            (stored.isNotEmpty() && historyHideMode(folder, stored) != HistoryHideMode.Off) ||
                (manualHidden.isNotEmpty() && isManualHiddenHistoryRow(row, folder, manualHidden))
        }
    }

    /** History rows currently covered by manual-hide marks (cleared on switch to Show). */
    internal suspend fun rowsHiddenByManualMarks(
        rows: List<GalleryEntity>,
        manualHidden: Set<String>,
    ): List<GalleryEntity> = withIOContext {
        if (rows.isEmpty() || manualHidden.isEmpty()) return@withIOContext emptyList()
        val lookup = hideLookup(rows)
        rows.filter { row ->
            val folder = folderOfHistory(row, lookup.places[row.gid], lookup.roots) ?: return@filter false
            isManualHiddenHistoryRow(row, folder, manualHidden)
        }
    }

    /** Remove every folder mark. History rows are left in place. */
    fun clearAll() {
        if (Settings.historyHideFolders.value.isEmpty()) return
        Settings.historyHideFolders.value = emptySet()
        bump()
    }

    internal suspend fun resolveFolder(info: GalleryInfo): BrowseFolderId? {
        val parsed = LocalHistory.parse(info)
        val library = if (parsed is LocalHistoryTarget.LibraryGallery) {
            LocalLibrary.loadGallery(info.gid)?.let { BrowseFolderId.local(it.rootId, it.relativePath) }
        } else {
            null
        }
        val roots = if (parsed is LocalHistoryTarget.LocalArchive || parsed is LocalHistoryTarget.LocalFile) {
            LocalLibrary.listRoots().mapNotNull { root ->
                val path = LocalLibrary.rootPath(root)?.toString() ?: return@mapNotNull null
                root.id to path
            }
        } else {
            emptyList()
        }
        return folderOfHistory(info, library, roots)
    }

    private fun parentMode(folder: BrowseFolderId): HistoryHideMode {
        val parent = parentFolder(folder) ?: return HistoryHideMode.Off
        return historyHideMode(parent, Settings.historyHideFolders.value)
    }

    private fun write(folder: BrowseFolderId, mode: HistoryHideMode) {
        val key = folder.key
        val prefix = "$key="
        val next = Settings.historyHideFolders.value
            .filterNot { it.startsWith(prefix) }
            .toSet() + "$key=${mode.pref}"
        Settings.historyHideFolders.value = next
        bump()
    }

    private fun remove(folder: BrowseFolderId) {
        val prefix = "${folder.key}="
        val cur = Settings.historyHideFolders.value
        val next = cur.filterNot { it.startsWith(prefix) }.toSet()
        if (next.size != cur.size) {
            Settings.historyHideFolders.value = next
            bump()
        }
    }

    private fun bump() {
        _revision.update { it + 1 }
    }

    private suspend fun hideLookup(rows: List<GalleryInfo>): HideLookup {
        val ids = rows.filter { it.token == LOCAL_GALLERY_TOKEN }.map { it.gid }.distinct()
        val places = if (ids.isNotEmpty()) {
            ids.chunked(500).flatMap { LocalLibrary.loadGalleriesByIds(it) }.associate { gallery ->
                gallery.id to BrowseFolderId.local(gallery.rootId, gallery.relativePath)
            }
        } else {
            emptyMap()
        }
        val needsRoots = rows.any { info ->
            when (LocalHistory.parse(info)) {
                is LocalHistoryTarget.LocalArchive, is LocalHistoryTarget.LocalFile -> true
                else -> false
            }
        }
        val roots = if (!needsRoots) {
            emptyList()
        } else {
            LocalLibrary.listRoots().mapNotNull { root ->
                val path = LocalLibrary.rootPath(root)?.toString() ?: return@mapNotNull null
                root.id to path
            }
        }
        return HideLookup(places, roots)
    }

    private data class HideLookup(
        val places: Map<Long, BrowseFolderId>,
        val roots: List<Pair<Long, String>>,
    )
}

fun historyHideMode(folder: BrowseFolderId, stored: Set<String>): HistoryHideMode {
    if (stored.isEmpty()) return HistoryHideMode.Off
    return historyHideMode(folder, parseHistoryHide(stored))
}

internal fun historyHideMode(folder: BrowseFolderId, map: Map<String, HistoryHideMode>): HistoryHideMode {
    if (map.isEmpty()) return HistoryHideMode.Off
    var strictest = HistoryHideMode.Off
    for (key in coveringKeys(folder)) {
        val mode = map[key] ?: continue
        if (mode.pref > strictest.pref) {
            strictest = mode
            if (strictest == HistoryHideMode.NoRecord) break
        }
    }
    return strictest
}

fun hidesFromHistoryScreen(
    info: GalleryInfo,
    stored: Set<String>,
    libraryPlaces: Map<Long, BrowseFolderId>,
    localRoots: List<Pair<Long, String>>,
): Boolean {
    if (stored.isEmpty()) return false
    val folder = folderOfHistory(info, libraryPlaces[info.gid], localRoots) ?: return false
    return historyHideMode(folder, stored) != HistoryHideMode.Off
}

fun folderOfHistory(
    info: GalleryInfo,
    libraryPlace: BrowseFolderId?,
    localRoots: List<Pair<Long, String>>,
): BrowseFolderId? = when (val target = LocalHistory.parse(info)) {
    is LocalHistoryTarget.LocalBrowseFolder -> BrowseFolderId.local(target.rootId, target.relativePath)
    is LocalHistoryTarget.LocalFolderGallery -> BrowseFolderId.local(target.rootId, target.relativePath)
    is LocalHistoryTarget.LocalArchive -> folderForAbsolutePath(target.path, localRoots)
    is LocalHistoryTarget.LocalFile -> folderForAbsolutePath(target.path, localRoots)
    is LocalHistoryTarget.SmbBrowseFolder -> BrowseFolderId.smb(target.sourceId, target.relativePath)
    is LocalHistoryTarget.SmbFolderGallery -> BrowseFolderId.smb(target.sourceId, target.remoteDir)
    is LocalHistoryTarget.SmbStreamArchive -> BrowseFolderId.smb(target.sourceId, target.remotePath)
    is LocalHistoryTarget.SmbFile -> BrowseFolderId.smb(target.sourceId, target.remotePath)
    is LocalHistoryTarget.WebDavBrowseFolder -> BrowseFolderId.webDav(target.sourceId, target.relativePath)
    is LocalHistoryTarget.WebDavFolderGallery -> BrowseFolderId.webDav(target.sourceId, target.remoteDir)
    is LocalHistoryTarget.WebDavStreamArchive -> BrowseFolderId.webDav(target.sourceId, target.remotePath)
    is LocalHistoryTarget.WebDavFile -> BrowseFolderId.webDav(target.sourceId, target.remotePath)
    is LocalHistoryTarget.LibraryGallery -> libraryPlace
    is LocalHistoryTarget.Orphan -> null
}

/** Longest library-root prefix wins. [roots] are `(rootId, absolute path)`. */
fun folderForAbsolutePath(path: String, roots: List<Pair<Long, String>>): BrowseFolderId? {
    val norm = path.replace('\\', '/').trimEnd('/')
    if (norm.isEmpty()) return null
    val hit = roots.map { (id, raw) -> id to raw.replace('\\', '/').trimEnd('/') }
        .filter { (_, root) -> root.isNotEmpty() && (norm == root || norm.startsWith("$root/")) }
        .maxByOrNull { it.second.length }
        ?: return null
    val rel = norm.removePrefix(hit.second).trim('/')
    return BrowseFolderId.local(hit.first, rel)
}

fun isManualHiddenHistoryRow(
    info: GalleryInfo,
    folder: BrowseFolderId,
    manualHidden: Set<String>,
): Boolean {
    if (manualHidden.isEmpty()) return false
    if (BrowseManualHidePersist.isPathHidden(folder, manualHidden)) return true
    return when (LocalHistory.parse(info)) {
        is LocalHistoryTarget.LocalFolderGallery,
        is LocalHistoryTarget.SmbFolderGallery,
        is LocalHistoryTarget.WebDavFolderGallery,
        is LocalHistoryTarget.LibraryGallery,
        -> "${folder.key}/." in manualHidden
        else -> false
    }
}

private fun parentFolder(folder: BrowseFolderId): BrowseFolderId? {
    val rel = BrowseFavorites.normalizeRel(folder.relativePath.substringBefore('|'))
    if (rel.isEmpty()) return null
    val parent = if ('/' in rel) rel.substringBeforeLast('/') else ""
    return folder.copy(relativePath = parent)
}

private fun coveringKeys(folder: BrowseFolderId): List<String> {
    val full = BrowseFavorites.normalizeRel(folder.relativePath)
    val base = BrowseFavorites.normalizeRel(full.substringBefore('|'))
    val parts = if (base.isEmpty()) emptyList() else base.split('/')
    return (parts.size downTo 0).map { n ->
        folder.copy(relativePath = parts.take(n).joinToString("/")).key
    }
}

internal fun parseHistoryHide(raw: Set<String>): Map<String, HistoryHideMode> {
    if (raw.isEmpty()) return emptyMap()
    val out = LinkedHashMap<String, HistoryHideMode>(raw.size)
    for (line in raw) {
        val eq = line.lastIndexOf('=')
        if (eq <= 0) continue
        val pref = line.substring(eq + 1).toIntOrNull() ?: continue
        out[line.substring(0, eq)] = HistoryHideMode.fromPref(pref)
    }
    return out
}
