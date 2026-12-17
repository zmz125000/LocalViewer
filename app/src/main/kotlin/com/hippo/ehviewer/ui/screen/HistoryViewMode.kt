package com.hippo.ehviewer.ui.screen

import com.ehviewer.core.database.model.GalleryEntity
import com.ehviewer.core.model.GalleryInfo
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.library.HISTORY_FILE_CATEGORY_MUSIC
import com.hippo.ehviewer.library.HistoryHidePersist
import com.hippo.ehviewer.library.HistoryListingMode
import com.hippo.ehviewer.library.LocalHistory

/** History file/gallery filter ([Settings.historySection]). Directory pins are not filtered. */
enum class HistorySection(val prefValue: Int, val label: Int) {
    Media(0, R.string.history_filter_default),
    Gallery(3, R.string.history_filter_gallery),
    Video(4, R.string.history_filter_video),
    Music(5, R.string.history_filter_music),
    Documents(1, R.string.history_filter_ebook),
    File(6, R.string.history_filter_file),
    All(2, R.string.history_filter_all),
    ;

    val bit get() = 1 shl prefValue

    companion object {
        val categories = entries.filter { it != Media && it != All }
        val defaultMask = Gallery.bit or Video.bit or Music.bit or File.bit
        val allMask = categories.fold(0) { mask, section -> mask or section.bit }

        fun fromPref(value: Int): HistorySection = entries.firstOrNull { it.prefValue == value } ?: Media
    }
}

/** Swap Media ↔ Documents. No-op when [HistoryListingMode.Omni] shows all files together. */
fun toggleHistorySection() {
    if (HistoryListingMode.fromPref(Settings.historyListingMode.value) == HistoryListingMode.Omni) return
    Settings.historySection.value = when (HistorySection.fromPref(Settings.historySection.value)) {
        HistorySection.Documents -> HistorySection.Media.prefValue
        else -> HistorySection.Documents.prefValue
    }
}

/** Library Recent strip cap. The lazy list only needs the newest page of rows. */
const val LIBRARY_RECENT_LIMIT = 50

/**
 * Library Recent strip. Browse-directory pins stay out (those are folder records).
 * [rows] is already newest-first. A non-blank [query] matches title or Japanese title.
 * [hidden] drops the same rows the History screen hides. Stops at [limit] so a long
 * history does not build the rest of the list.
 */
fun <T : GalleryInfo> libraryRecentHistory(
    rows: List<T>,
    query: String = "",
    limit: Int = LIBRARY_RECENT_LIMIT,
    hidden: (T) -> Boolean = { false },
): List<T> {
    if (rows.isEmpty() || limit <= 0) return emptyList()
    val q = query.trim()
    val out = ArrayList<T>(minOf(limit, rows.size))
    for (info in rows) {
        if (LocalHistory.isBrowseDirectory(info) || hidden(info)) continue
        if (q.isNotEmpty() &&
            info.title?.contains(q, ignoreCase = true) != true &&
            info.titleJpn?.contains(q, ignoreCase = true) != true
        ) {
            continue
        }
        out += info
        if (out.size == limit) break
    }
    return out
}

/**
 * Newest library recents after the History hide-folder filter, capped at [limit].
 * An empty [stored] set skips the place lookup. Otherwise hide checks run in
 * small chunks and stop once [limit] visible rows are collected.
 */
suspend fun visibleLibraryRecents(
    rows: List<GalleryEntity>,
    query: String,
    stored: Set<String>,
    manualHidden: Set<String> = emptySet(),
    limit: Int = LIBRARY_RECENT_LIMIT,
): List<GalleryEntity> {
    if (stored.isEmpty() && manualHidden.isEmpty()) return libraryRecentHistory(rows, query, limit)
    val matched = libraryRecentHistory(rows, query, limit = Int.MAX_VALUE)
    if (matched.isEmpty() || limit <= 0) return emptyList()
    val out = ArrayList<GalleryEntity>(minOf(limit, matched.size))
    var start = 0
    while (start < matched.size && out.size < limit) {
        val end = minOf(start + LIBRARY_RECENT_HIDE_CHUNK, matched.size)
        val shown = HistoryHidePersist.withoutHiddenFolders(matched.subList(start, end), stored, manualHidden)
        for (row in shown) {
            out += row
            if (out.size == limit) break
        }
        start = end
    }
    return out
}

private const val LIBRARY_RECENT_HIDE_CHUNK = 64

fun <T : GalleryInfo> filterHistoryFileItems(
    items: List<T>,
    section: HistorySection,
    allTypes: Boolean = false,
    listingMode: HistoryListingMode = HistoryListingMode.Pdf,
    defaultMask: Int = HistorySection.defaultMask,
): List<T> {
    if (allTypes || section == HistorySection.All || listingMode == HistoryListingMode.Omni) return items
    val mask = if (section == HistorySection.Media) defaultMask else section.bit
    if (mask == HistorySection.allMask) return items
    return items.filter { historyFileType(it, listingMode).bit and mask != 0 }
}

private fun historyFileType(info: GalleryInfo, mode: HistoryListingMode): HistorySection = when {
    info.category == HISTORY_FILE_CATEGORY_MUSIC -> HistorySection.Music
    LocalHistory.isHistoryVideo(info) -> HistorySection.Video
    LocalHistory.matchesHistorySection(info, documents = true, listingMode = mode) -> HistorySection.Documents
    LocalHistory.isGallery(info) || LocalHistory.isHistoryGalleryEbook(info) -> HistorySection.Gallery
    else -> HistorySection.File
}
