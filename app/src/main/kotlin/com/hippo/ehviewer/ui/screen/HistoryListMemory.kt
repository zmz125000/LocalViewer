package com.hippo.ehviewer.ui.screen

import com.ehviewer.core.model.GalleryInfo
import com.hippo.ehviewer.library.HistoryListingMode
import com.hippo.ehviewer.library.LocalHistory

/**
 * Last History list kept in process RAM.
 *
 * The tab paints this snapshot on the first frame. Keyword, directory, and
 * Media/Documents filtering run off the main thread when the snapshot is stale.
 * The grid only composes visible rows, so a long history is costly in the
 * full-list scan, not in laying out every row.
 */
internal object HistoryListMemory {
    private val gate = Any()
    private var sourceRef: List<*> = emptyList<GalleryInfo>()
    private var prepared: Map<HistorySection, HistoryListBuild<*>> = emptyMap()

    /** List/grid scroll across tab switches (History nav entry is destroyed on leave). */
    private val scroll = mutableMapOf<String, HistoryScrollPosition>()

    fun store(list: List<*>) {
        synchronized(gate) {
            sourceRef = list
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : GalleryInfo> source(): List<T> = synchronized(gate) { sourceRef as List<T> }

    /** Exact snapshot, or the last list for this view while a newer source is prepared. */
    @Suppress("UNCHECKED_CAST")
    fun <T : GalleryInfo> display(source: List<T>, key: HistoryListKey): HistoryListBuild<T>? = synchronized(gate) {
        val hit = prepared[key.section] ?: return null
        if (hit.key != key) return null
        if (hit.source !== source && source.isEmpty()) return null
        hit as HistoryListBuild<T>
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : GalleryInfo> peek(source: List<T>, key: HistoryListKey): HistoryListBuild<T>? = synchronized(gate) {
        val hit = prepared[key.section] ?: return null
        if (hit.source === source && hit.key == key) hit as HistoryListBuild<T> else null
    }

    fun <T : GalleryInfo> prepare(source: List<T>, key: HistoryListKey): HistoryListBuild<T> {
        peek(source, key)?.let { return it }
        val built = buildHistorySections(source, key)
        synchronized(gate) {
            val current = prepared[key.section]
            if (current != null && current.source === source && current.key == key) {
                @Suppress("UNCHECKED_CAST")
                return current as HistoryListBuild<T>
            }
            prepared = built
        }
        return built.getValue(key.section)
    }

    fun saveScroll(listMode: Int, section: HistorySection, index: Int, offset: Int) {
        synchronized(gate) {
            scroll[scrollKey(listMode, section)] =
                HistoryScrollPosition(index, offset.coerceAtLeast(0))
        }
    }

    fun scroll(listMode: Int, section: HistorySection): HistoryScrollPosition? = synchronized(gate) {
        scroll[scrollKey(listMode, section)]
    }

    fun resetForTest() {
        synchronized(gate) {
            sourceRef = emptyList<GalleryInfo>()
            prepared = emptyMap()
            scroll.clear()
        }
    }

    private fun scrollKey(listMode: Int, section: HistorySection) = "$listMode#${section.name}"
}

internal data class HistoryScrollPosition(val index: Int, val offset: Int = 0)

internal data class HistoryListKey(
    val keyword: String,
    val section: HistorySection,
    val listingMode: HistoryListingMode,
    val defaultMask: Int = HistorySection.defaultMask,
)

internal data class HistoryListBuild<T : GalleryInfo>(
    val source: List<T>,
    val key: HistoryListKey,
    val directories: List<T>,
    val files: List<T>,
    val shownFiles: List<T>,
)

internal fun <T : GalleryInfo> buildHistoryList(source: List<T>, key: HistoryListKey): HistoryListBuild<T> = buildHistorySections(source, key).getValue(key.section)

// Keep the directory pins and file references shared across filters for one search.
private fun <T : GalleryInfo> buildHistorySections(source: List<T>, key: HistoryListKey): Map<HistorySection, HistoryListBuild<T>> {
    val directories = ArrayList<T>()
    val files = ArrayList<T>()
    val categories = HistorySection.categories.associateWith { ArrayList<T>() }
    val defaults = ArrayList<T>()
    for (info in source) {
        if (key.keyword.isNotEmpty() &&
            info.title?.contains(key.keyword, ignoreCase = true) != true &&
            info.titleJpn?.contains(key.keyword, ignoreCase = true) != true
        ) {
            continue
        }
        if (LocalHistory.isBrowseDirectory(info)) {
            directories.add(info)
            continue
        }
        files.add(info)
        if (key.listingMode == HistoryListingMode.Omni) continue
        val type = historyFileType(info, key.listingMode)
        categories.getValue(type).add(info)
        if (type.bit and key.defaultMask != 0) defaults.add(info)
    }
    return HistorySection.entries.associateWith { section ->
        val shown = when {
            key.listingMode == HistoryListingMode.Omni || section == HistorySection.All -> files
            section == HistorySection.Media -> defaults
            else -> categories.getValue(section)
        }
        HistoryListBuild(source, key.copy(section = section), directories, files, shown)
    }
}
