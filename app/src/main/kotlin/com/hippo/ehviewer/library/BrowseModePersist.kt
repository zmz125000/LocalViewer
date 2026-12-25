package com.hippo.ehviewer.library

import com.ehviewer.core.preferences.PrefDelegate
import com.hippo.ehviewer.Settings
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Per-folder browse-mode persist (Media / Photo / Video / Document / Folder).
 *
 * Disk keys reuse [BrowseFavorites] folder identities (`lf:` / `sf:` / `wf:`).
 * Entries in [Settings.persistBrowseModes]: `"key=prefInt"`.
 * RAM overrides are process-lifetime and keyed by the **governing** persist key.
 */
data class BrowseFolderId(
    val kind: Kind,
    val sourceId: Long,
    val relativePath: String,
) {
    enum class Kind { Local, Smb, WebDav }

    val key: String
        get() = when (kind) {
            Kind.Local -> BrowseFavorites.localFolderKey(sourceId, relativePath)
            Kind.Smb -> BrowseFavorites.smbFolderKey(sourceId, relativePath)
            Kind.WebDav -> BrowseFavorites.webDavFolderKey(sourceId, serverHistoryKey(relativePath))
        }

    companion object {
        fun local(rootId: Long, relativePath: String) = BrowseFolderId(Kind.Local, rootId, relativePath)
        fun smb(sourceId: Long, relativePath: String) = BrowseFolderId(Kind.Smb, sourceId, relativePath)
        fun webDav(sourceId: Long, relativePath: String) = BrowseFolderId(Kind.WebDav, sourceId, relativePath)
    }
}

internal data class BrowseModeMatch<T>(
    val governingKey: String,
    val saved: T,
    val effective: T,
    val ownedHere: Boolean,
) {
    val showLock: Boolean get() = ownedHere && effective == saved
}

internal open class FolderModePersist<T : Any>(
    private val savedModes: PrefDelegate<Set<String>>,
    private val fromPref: (Int) -> T?,
    private val toPref: (T) -> Int,
    private val setDefault: (T) -> Unit,
) {
    private val overrides = ConcurrentHashMap<String, T>()
    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision.asStateFlow()

    fun resolve(
        folder: BrowseFolderId,
        /**
         * Ancestor keys to ignore when walking persist inheritance (e.g. SMB RPC virtual
         * share-list root `sf:id:` must not govern real share paths under a server-root source).
         */
        skipAncestorKeys: Set<String> = emptySet(),
    ): BrowseModeMatch<T>? {
        val map = parse(savedModes.value)
        val governing = ancestorKeys(folder).firstOrNull { it in map && it !in skipAncestorKeys }
            ?: return null
        val saved = map.getValue(governing)
        val effective = overrides[governing] ?: saved
        return BrowseModeMatch(
            governingKey = governing,
            saved = saved,
            effective = effective,
            ownedHere = governing == folder.key,
        )
    }

    fun effective(
        folder: BrowseFolderId?,
        skipAncestorKeys: Set<String> = emptySet(),
    ): T? = folder?.let { resolve(it, skipAncestorKeys)?.effective }

    fun tap(
        folder: BrowseFolderId?,
        mode: T,
        skipAncestorKeys: Set<String> = emptySet(),
    ) {
        val match = folder?.let { resolve(it, skipAncestorKeys) }
        if (match == null) {
            setDefault(mode)
            return
        }
        if (mode == match.saved) {
            overrides.remove(match.governingKey)
        } else {
            overrides[match.governingKey] = mode
        }
        bump()
    }

    /** Return true only when this gesture sets a lock. */
    fun longPress(
        folder: BrowseFolderId?,
        mode: T,
        skipAncestorKeys: Set<String> = emptySet(),
    ): Boolean {
        if (folder == null) return false
        val match = resolve(folder, skipAncestorKeys)
        if (match != null && match.showLock && match.saved == mode) {
            remove(folder)
            return false
        }
        set(folder, mode)
        return true
    }

    fun set(folder: BrowseFolderId, mode: T) {
        val key = folder.key
        val prefix = "$key="
        val next = savedModes.value
            .filterNot { it.startsWith(prefix) }
            .toSet() + "$key=${toPref(mode)}"
        savedModes.value = next
        overrides.remove(key)
        bump()
    }

    fun remove(folder: BrowseFolderId) {
        val key = folder.key
        val prefix = "$key="
        val next = savedModes.value.filterNot { it.startsWith(prefix) }.toSet()
        if (next.size != savedModes.value.size) {
            savedModes.value = next
        }
        overrides.remove(key)
        bump()
    }

    fun clear() {
        if (savedModes.value.isNotEmpty()) {
            savedModes.value = emptySet()
        }
        overrides.clear()
        bump()
    }

    private fun ancestorKeys(folder: BrowseFolderId): List<String> {
        val rel = BrowseFavorites.normalizeRel(folder.relativePath)
        val parts = if (rel.isEmpty()) emptyList() else rel.split('/')
        return (parts.size downTo 0).map { n ->
            folder.copy(relativePath = parts.take(n).joinToString("/")).key
        }
    }

    private fun parse(raw: Set<String>): Map<String, T> {
        if (raw.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, T>(raw.size)
        for (line in raw) {
            val eq = line.lastIndexOf('=')
            if (eq <= 0) continue
            val pref = line.substring(eq + 1).toIntOrNull() ?: continue
            out[line.substring(0, eq)] = fromPref(pref) ?: continue
        }
        return out
    }

    private fun bump() {
        _revision.update { it + 1 }
    }
}

internal object BrowseModePersist : FolderModePersist<BrowseContentMode>(
    savedModes = Settings.persistBrowseModes,
    fromPref = BrowseContentMode::fromPref,
    toPref = BrowseContentMode::prefValue,
    setDefault = { Settings.browseContentMode.value = it.prefValue },
) {
    fun clearAll() {
        BrowseVirtualGalleryPersist.clearAll()
        BrowseHiddenFilesPersist.clearAll()
        BrowseSquareGridPersist.clearAll()
        BrowseLayoutPersist.clear()
        BrowseSortPersist.clear()
        Settings.persistLastOpened.value = emptySet()
        clear()
    }
}

internal object BrowseLayoutPersist : FolderModePersist<Int>(
    savedModes = Settings.persistBrowseLayouts,
    fromPref = { it.takeIf { mode -> mode == 0 || mode == 1 } },
    toPref = { it },
    setDefault = { Settings.listMode.value = it },
)

// Signed field numbers preserve direction, including ascending/descending Name.
internal object BrowseSortPersist : FolderModePersist<Int>(
    savedModes = Settings.persistBrowseSorts,
    fromPref = { it.takeIf { field -> kotlin.math.abs(field) in 1..6 } },
    toPref = { it },
    setDefault = { order ->
        val field = kotlin.math.abs(order)
        if (field > 3) {
            Settings.musicTagSort.value = if (order > 0) field - 3 else 3 - field
        } else {
            Settings.musicTagSort.value = 0
            Settings.browseSortMode.value = field - 1
            Settings.browseSortAscending.value = order > 0
        }
    },
)
