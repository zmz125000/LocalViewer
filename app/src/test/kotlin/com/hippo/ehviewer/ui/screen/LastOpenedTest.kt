package com.hippo.ehviewer.ui.screen

import com.hippo.ehviewer.library.BrowseEntryRemote
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.LocalHistoryTarget
import com.hippo.ehviewer.library.MediaLibrary
import com.hippo.ehviewer.library.PlexKind
import com.hippo.ehviewer.library.ServerLocation
import com.hippo.ehviewer.ui.main.BrowseFolderSection
import com.hippo.ehviewer.webdav.CatalogItem
import com.hippo.ehviewer.webdav.plexCatalogOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LastOpenedTest {
    @Test
    fun explicitGlobalChoiceTakesPriorityOverPreviousToggle() {
        assertEquals(LastOpenedMode.Off, lastOpenedMode(0, true))
        assertEquals(LastOpenedMode.Recents, lastOpenedMode(1, false))
        assertEquals(LastOpenedMode.Top, lastOpenedMode(2, false))
        assertEquals(LastOpenedMode.Recents, lastOpenedMode(-1, true))
        assertEquals(LastOpenedMode.Off, lastOpenedMode(-1, false))
    }

    @Test
    fun topSortIsStableWithinEachSectionAndDoesNotDuplicateRecents() {
        val files = listOf(5L, 4L, 3L, 2L, 1L) + (8L..13L)
        val dirs = listOf(7L, 6L)
        val history = mapOf(1L to 20L, 4L to 10L, 2L to 10L, 6L to 30L)
        fun recency(mode: LastOpenedMode, showRecentWithTop: Boolean = false) = browseRecency(mode, files + dirs, history, { listOf(it) }, { it.toString() }, showRecentWithTop)
        val top = recency(LastOpenedMode.Top)
        assertTrue(top.recent.isEmpty())
        assertEquals(listOf(1L, 4L, 2L, 5L, 3L) + (8L..13L), top.order(files))
        assertEquals(files.take(10), top.order(files.take(10)))
        assertEquals(dirs, top.order(dirs))
        assertEquals(files, recency(LastOpenedMode.Recents).order(files))
        assertEquals(files, recency(LastOpenedMode.Off).order(files))
        val music = recency(LastOpenedMode.Top, showRecentWithTop = true)
        assertEquals(listOf(6L, 1L, 2L, 4L), music.recent)
        assertEquals(top.order(files), music.order(files))
        assertTrue(recency(LastOpenedMode.Off, showRecentWithTop = true).recent.isEmpty())
    }

    @Test
    fun serverRowsKeepLibraryRootsAndSeasonsInDirectories() {
        val show = CatalogItem("TV", plexCatalogOrigin, true, plexKind = PlexKind.Show)
        fun section(item: CatalogItem) = (item.entry() as BrowseEntryRemote.Directory).folderSection
        assertEquals(BrowseFolderSection.Directories, section(show.copy(library = MediaLibrary.TV)))
        assertEquals(BrowseFolderSection.Directories, section(show.copy(plexKind = PlexKind.Season)))
        assertEquals(BrowseFolderSection.Series, section(show))
        val artist = show.copy(musicFolder = true, plexKind = null)
        assertEquals(BrowseFolderSection.Artists, section(artist))
        val album = artist.copy(musicAlbum = true, location = ServerLocation("p", "12"))
        assertEquals(BrowseFolderSection.Albums, section(album))
        val path = ServerLocation("p", "33", album = "12").segment("Song.flac")
        val info = LocalHistory.musicAlbumInfo(LocalHistoryTarget.WebDavFile(7, "Music/@tracks/$path"), "Title", "album")
        assertTrue(info.gid in remoteBrowseHistoryGids(album.entry(), 7, "Artist", false))
    }
}
