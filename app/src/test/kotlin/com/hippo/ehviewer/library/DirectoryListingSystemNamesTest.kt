package com.hippo.ehviewer.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectoryListingSystemNamesTest {
    @Test
    fun keepsDollarPrefixedFilesAndDirectories() {
        val visible = listOf(
            RemoteChild("\$Books", true),
            RemoteChild("\$Movie.mkv", false),
            RemoteChild("\$Recycle.Bin.zip", false),
            RemoteChild("\$Extend edits", true),
        )
        val listing = visible + RemoteChild("\$Recycle.Bin", true)
        assertEquals(visible, listing.withoutProtectedSystemNames())
    }

    @Test
    fun recognizesWindowsSystemNamesRegardlessOfCase() {
        for (name in listOf("\$Recycle.Bin", "\$Extend", "\$Windows.~BT", "\$Windows.~WS", "\$WinREAgent", "\$GetCurrent", "\$SysReset")) {
            assertTrue(name, isProtectedSystemName(name))
        }
    }
}
