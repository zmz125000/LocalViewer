package com.hippo.ehviewer.ui.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FolderPreviewBackTest {
    @Test
    fun backCollapsesOneVisibleSectionAtATime() {
        val expanded = mutableSetOf("recent", "watching", "added")
        fun strip(key: String) = LibraryStrip(key, 5, 2, false, {}, key in expanded, { if (!it) expanded.remove(key) })
        fun action(enabled: Boolean = true) = folderPreviewBackAction(
            enabled,
            "recent" in expanded,
            { if (!it) expanded.remove("recent") },
            strip("watching"),
            strip("added"),
        )
        assertNull(action(false))
        requireNotNull(action()).invoke()
        assertEquals(setOf("recent", "watching"), expanded)
        requireNotNull(action()).invoke()
        assertEquals(setOf("recent"), expanded)
        requireNotNull(action()).invoke()
        assertNull(action())
    }

    @Test
    fun shortOrHiddenSectionsDoNotInterceptBack() {
        val short = LibraryStrip("watching", 2, 2, false, {}, true, {})
        val hidden = LibraryStrip("added", 6, 2, true, {}, true, {})
        assertNull(folderPreviewBackAction(true, false, {}, short, hidden))
    }
}
