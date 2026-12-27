package com.hippo.ehviewer.library

import com.hippo.ehviewer.ui.OpenFileExternally
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ReaderGallerySortTest {
    @Test
    fun leadingSymbolsSortBeforeNumbersAndLetters() {
        val names = listOf("A", "★S10", "C", "#B", "★S2", "B", "!A", "2")
        assertEquals(
            listOf("!A", "#B", "★S2", "★S10", "2", "A", "B", "C"),
            names.sortedWith { a, b -> naturalCompare(a, b) },
        )
    }

    private data class Entry(val name: String, val mtime: Long)

    private val listing = listOf(
        Entry("ch10", 300L),
        Entry("ch2", 100L),
        Entry("ch1", 200L),
    )

    @Test
    fun nameSortOrdersNaturallyAscAndDesc() {
        val asc = sortGallerySiblings(
            items = listing,
            mode = ReaderGallerySortMode.NAME,
            ascending = true,
            nameOf = { it.name },
            dateOf = { it.mtime },
            randomSeed = 1L,
            hasFolderListing = true,
        )
        assertEquals(listOf("ch1", "ch2", "ch10"), asc.map { it.name })

        val desc = sortGallerySiblings(
            items = listing,
            mode = ReaderGallerySortMode.NAME,
            ascending = false,
            nameOf = { it.name },
            dateOf = { it.mtime },
            randomSeed = 1L,
            hasFolderListing = true,
        )
        assertEquals(listOf("ch10", "ch2", "ch1"), desc.map { it.name })
    }

    @Test
    fun dateSortOrdersByTimestampAscAndDesc() {
        val desc = sortGallerySiblings(
            items = listing,
            mode = ReaderGallerySortMode.DATE,
            ascending = false,
            nameOf = { it.name },
            dateOf = { it.mtime },
            randomSeed = 1L,
            hasFolderListing = true,
        )
        assertEquals(listOf("ch10", "ch1", "ch2"), desc.map { it.name })

        val asc = sortGallerySiblings(
            items = listing,
            mode = ReaderGallerySortMode.DATE,
            ascending = true,
            nameOf = { it.name },
            dateOf = { it.mtime },
            randomSeed = 1L,
            hasFolderListing = true,
        )
        assertEquals(listOf("ch2", "ch1", "ch10"), asc.map { it.name })
    }

    @Test
    fun folderListingPreservesOrderAndFallsBackToNameWhenUnavailable() {
        val preserved = sortGallerySiblings(
            items = listing,
            mode = ReaderGallerySortMode.FOLDER_LISTING,
            ascending = true,
            nameOf = { it.name },
            dateOf = { it.mtime },
            randomSeed = 1L,
            hasFolderListing = true,
        )
        assertEquals(listOf("ch10", "ch2", "ch1"), preserved.map { it.name })

        val fallback = sortGallerySiblings(
            items = listing,
            mode = ReaderGallerySortMode.FOLDER_LISTING,
            ascending = false,
            nameOf = { it.name },
            dateOf = { it.mtime },
            randomSeed = 1L,
            hasFolderListing = false,
        )
        assertEquals(listOf("ch1", "ch2", "ch10"), fallback.map { it.name })
    }

    @Test
    fun randomSortIsStableForSameSeed() {
        val larger = (1..20).map { Entry("g$it", it.toLong()) }
        val first = sortGallerySiblings(larger, ReaderGallerySortMode.RANDOM, true, { it.name }, { it.mtime }, 42L, true)
        val second = sortGallerySiblings(larger, ReaderGallerySortMode.RANDOM, true, { it.name }, { it.mtime }, 42L, true)
        val different = sortGallerySiblings(larger, ReaderGallerySortMode.RANDOM, true, { it.name }, { it.mtime }, 99L, true)
        assertEquals(first, second)
        assertNotEquals(first, different)
        assertEquals(larger.toSet(), first.toSet())
    }

    @Test
    fun m3u8PlaylistRespectsIncludePreviousToggle() {
        val videos = listOf("a.mp4", "b.mp4", "c.mp4", "d.mp4")
        assertEquals(
            listOf("c.mp4", "a.mp4", "b.mp4", "d.mp4"),
            OpenFileExternally.orderM3u8PlaylistNames(videos, "c.mp4", includePrevious = true),
        )
        assertEquals(
            listOf("c.mp4", "d.mp4"),
            OpenFileExternally.orderM3u8PlaylistNames(videos, "c.mp4", includePrevious = false),
        )
    }
}
