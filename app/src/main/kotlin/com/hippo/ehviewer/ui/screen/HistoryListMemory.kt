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

    private val scroll = mutableMapOf<Pair<Int, HistorySection>, HistoryScrollPosition>()

    // Shared across filters, independently of the per-section file positions.
    private val headers = mutableMapOf<Pair<Int, HistoryListingMode>, HistoryHeaderPosition>()

    fun saveHeader(listMode: Int, mode: HistoryListingMode, position: HistoryHeaderPosition) {
        synchronized(gate) { headers[listMode to mode] = position }
    }

    fun header(listMode: Int, mode: HistoryListingMode) = synchronized(gate) {
        headers[listMode to mode] ?: HistoryHeaderPosition()
    }

    fun saveScroll(listMode: Int, section: HistorySection, position: HistoryScrollPosition?) {
        synchronized(gate) {
            val key = listMode to section
            if (position == null) scroll.remove(key) else scroll[key] = position
        }
    }

    fun scroll(listMode: Int, section: HistorySection) = synchronized(gate) { scroll[listMode to section] }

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

    fun resetForTest() {
        synchronized(gate) {
            sourceRef = emptyList<GalleryInfo>()
            prepared = emptyMap()
            scroll.clear()
            headers.clear()
        }
    }
}

internal data class HistoryHeaderPosition(
    val searchOffset: Int = 0,
    val folderOffset: Int = 0,
    val expanded: Boolean = false,
    val folderIndex: Int = 0,
    val folderScroll: Int = 0,
    val filterScroll: Int = 0,
    val section: HistorySection = HistorySection.All,
)

// File grid coordinates exclude the independently scrolling header.
internal data class HistoryScrollPosition(val index: Int, val offset: Int, val limit: Int)

internal data class HistoryListKey(
    val keyword: String,
    val section: HistorySection,
    val listingMode: HistoryListingMode,
    val defaultMask: Int = HistorySection.defaultMask,
    val catalogs: Map<Long, HistorySection> = emptyMap(),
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
    val categories = HistorySection.entries.associateWith { ArrayList<T>() }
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
        if (key.catalogs.isNotEmpty() && info.token.startsWith("webdav_")) {
            val id = info.uploader?.substringBefore('\u0000')?.toLongOrNull()
            if (id != null) key.catalogs[id]?.let { categories.getValue(it).add(info) }
        }
        if (key.listingMode == HistoryListingMode.Omni) continue
        val type = historyFileType(info, key.listingMode)
        categories.getValue(type).add(info)
        if (type.bit and key.defaultMask != 0) defaults.add(info)
    }
    return HistorySection.entries.associateWith { section ->
        val shown = when {
            section == HistorySection.Opds || section == HistorySection.Plex -> categories.getValue(section)
            key.listingMode == HistoryListingMode.Omni || section == HistorySection.All -> files
            section == HistorySection.Media -> defaults
            else -> categories.getValue(section)
        }
        HistoryListBuild(source, key.copy(section = section), directories, files, shown)
    }
}
