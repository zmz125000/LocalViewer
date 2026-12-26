package com.hippo.ehviewer.ui.main

import org.junit.Assert.assertEquals
import org.junit.Test

class BrowseItemKeysTest {
    @Test
    fun keepsBothSmbRowsWithTheSameMangledName() {
        val alias = "a-/_SAF2A!P.zip"
        val rows = listOf(alias, "a-/Other.zip", alias)
        val keys = browseItemKeys(rows) { it }

        assertEquals(rows.size, keys.distinct().size)
        assertEquals(rows.take(2), keys.take(2))
        assertEquals(keys, browseItemKeys(rows) { it })
    }
}
