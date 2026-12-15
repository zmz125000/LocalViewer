package com.hippo.ehviewer.library

import com.hippo.ehviewer.Settings
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class BrowseToggleMatch(
    val governingKey: String,
    val saved: Boolean,
    val effective: Boolean,
    val ownedHere: Boolean,
) {
    val showLock: Boolean get() = ownedHere && effective == saved
}

/** Same nearest-ancestor locks and process-lifetime overrides as [BrowseModePersist]. */
sealed class BrowseTogglePersist {
    abstract val locks: com.ehviewer.core.preferences.PrefDelegate<Set<String>>
    abstract val global: com.ehviewer.core.preferences.PrefDelegate<Boolean>

    private val overrides = ConcurrentHashMap<String, Boolean>()
    private val changes = MutableStateFlow(0)
    val revision: StateFlow<Int> = changes.asStateFlow()

    fun resolve(folder: BrowseFolderId, skipAncestorKeys: Set<String> = emptySet()): BrowseToggleMatch? {
        val saved = locks.value.mapNotNull { entry ->
            val eq = entry.lastIndexOf('=')
            val value = entry.substring(eq + 1).toBooleanStrictOrNull()
            if (eq <= 0 || value == null) null else entry.substring(0, eq) to value
        }.toMap()
        val rel = BrowseFavorites.normalizeRel(folder.relativePath)
        val parts = if (rel.isEmpty()) emptyList() else rel.split('/')
        val key = (parts.size downTo 0).asSequence()
            .map { folder.copy(relativePath = parts.take(it).joinToString("/")).key }
            .firstOrNull { it in saved && it !in skipAncestorKeys } ?: return null
        val value = saved.getValue(key)
        return BrowseToggleMatch(key, value, overrides[key] ?: value, key == folder.key)
    }

    fun effective(folder: BrowseFolderId?, skipAncestorKeys: Set<String> = emptySet()): Boolean = folder?.let { resolve(it, skipAncestorKeys)?.effective } ?: global.value

    fun tap(folder: BrowseFolderId?, skipAncestorKeys: Set<String> = emptySet()) {
        val match = folder?.let { resolve(it, skipAncestorKeys) }
        if (match == null) {
            global.value = !global.value
            return
        }
        val next = !match.effective
        if (next == match.saved) overrides.remove(match.governingKey) else overrides[match.governingKey] = next
        changes.update { it + 1 }
    }

    /** A null value removes only this folder's lock. */
    fun setLock(folder: BrowseFolderId, value: Boolean?) {
        val prefix = "${folder.key}="
        val remaining = locks.value.filterNot { it.startsWith(prefix) }.toSet()
        locks.value = if (value == null) {
            remaining
        } else {
            remaining + "$prefix$value"
        }
        overrides.remove(folder.key)
        changes.update { it + 1 }
    }

    fun clearAll() {
        locks.value = emptySet()
        overrides.clear()
        changes.update { it + 1 }
    }
}

object BrowseVirtualGalleryPersist : BrowseTogglePersist() {
    override val locks get() = Settings.persistVirtualGalleries
    override val global get() = Settings.browseShowVirtualGalleries
}

object BrowseHiddenFilesPersist : BrowseTogglePersist() {
    override val locks get() = Settings.persistHiddenFiles
    override val global get() = Settings.browseShowHiddenFiles
}
