package com.hippo.ehviewer.ui.screen

import com.hippo.ehviewer.library.BrowseEntryRemote
import org.junit.Assert.assertEquals
import org.junit.Test

class MediaServerSortTest {
    @Test
    fun directionIsRememberedPerField() {
        assertEquals(-6, preferredFolderSort(6, emptySet()))
        assertEquals(-2, preferredFolderSort(2, emptySet()))
        val saved = listOf(-1, 2, -3, -4, 5, -6, 6).fold(emptySet<String>(), ::updatedSortDirections)
        assertEquals(listOf(-1, 2, -3, -4, 5, 6), (1..6).map { preferredFolderSort(it, saved) })
        assertEquals(0, FolderOrder(-6).tag)
        assertEquals(BrowseSortMode.Added, FolderOrder(-6).mode)
    }

    @Test
    fun addedIgnoresReleaseDateAndKeepsMissingDatesLast() {
        val rows = listOf(
            BrowseEntryRemote.RegularFile("Missing"),
            BrowseEntryRemote.RegularFile("New", lastModifiedMs = 1, addedAtMs = 900),
            BrowseEntryRemote.RegularFile("Old", lastModifiedMs = 2, addedAtMs = 100),
        )
        fun order(up: Boolean) = rows.sortedForBrowseFolderUi(BrowseSortMode.Added, up, { it.name }, { it.lastModifiedMs }).map { it.name }
        assertEquals(listOf("New", "Old", "Missing"), order(false))
        assertEquals(listOf("Old", "New", "Missing"), order(true))
    }
}
