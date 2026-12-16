package com.hippo.ehviewer.ui.screen

import com.hippo.ehviewer.library.BrowseChild
import com.hippo.ehviewer.library.DEVICE_MUSIC_PATH
import com.hippo.ehviewer.library.DEVICE_MUSIC_URI
import com.hippo.ehviewer.library.MEDIASTORE_ROOT_URI
import com.hippo.ehviewer.library.NetworkFolderIndexCache.MusicFolderKey
import com.hippo.ehviewer.library.mediaStoreTreeUriToPath
import okio.Path.Companion.toPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LibraryMusicTest {
    @Test
    fun artistGesturesOfferEveryDistinctPair() {
        val pairs = ArtistAction.entries.flatMap { tap -> ArtistAction.entries.filter { it != tap }.map { tap to it } }
        assertEquals(pairs, ArtistOpenActions.entries.map { it.tap to it.hold })
        assertEquals(ArtistOpenActions.ArtistPlay, ArtistOpenActions.fromPref(0))
    }

    @Test
    fun lastOpenedUsesAnyAlbumTrackAndPreservesTiesAndDateSort() {
        fun album(name: String, modified: Long): LibraryMusicRow {
            val files = listOf("1.flac", "2.flac").map {
                LibrarySong(BrowseChild(it, false, "/$name/$it".toPath()), MusicFolderKey("local", 1, name), name, null)
            }
            return LibraryMusicRow(LibraryAlbumKey(name, "Artist", null, modified), files)
        }
        val a = album("A", 40)
        val b = album("B", 10)
        val c = album("C", 20)
        val rows = listOf(a, b, c)
        val opened = mapOf("/C/2.flac" to 30L)
        assertEquals(listOf(c, a, b), rows.pinOpened(opened, byDate = false))
        assertEquals(listOf(a, c, b), rows.pinOpened(opened, byDate = true))
        assertEquals(rows, rows.pinOpened(emptyMap(), byDate = false))
        val tracks = rows.flatMap { row ->
            row.files.map { row.copy(key = row.key.copy(album = row.key.name), files = listOf(it)) }
        }
        assertEquals(listOf(tracks.last()) + tracks.dropLast(1), tracks.pinOpened(opened, byDate = false))
    }

    @Test
    fun startupOnlyUsesPreviousViewInLastUsedMode() {
        for (lastMusic in listOf(false, true)) {
            assertEquals(false, LibraryStartupMode.fromPref(0).opensMusic(lastMusic))
            assertEquals(true, LibraryStartupMode.fromPref(1).opensMusic(lastMusic))
            assertEquals(lastMusic, LibraryStartupMode.fromPref(2).opensMusic(lastMusic))
            assertEquals(false, LibraryStartupMode.fromPref(-1).opensMusic(lastMusic))
        }
    }

    @Test
    fun albumSortIsOnlyAvailableForTracks() {
        val album = LibraryMusicSort.Album
        assertEquals(album, LibraryMusicSort.resolve(album.pref, grouped = false))
        assertEquals(LibraryMusicSort.Name, LibraryMusicSort.resolve(album.pref, grouped = true))
        assertEquals(LibraryMusicSort.Artist, LibraryMusicSort.resolve(1, grouped = false))
        val first = LibraryAlbumKey("Z", "Band", null, 1, "Album 2")
        val second = first.copy(name = "A", album = "Album 10")
        assertEquals(listOf(first, second), listOf(second, first).sortedWith { a, b -> a.compare(b, album) })
    }

    @Test
    fun tagSortUsesArtistAlbumDiscAndTrackBeforeTitle() {
        val first = LibraryAlbumKey("Z", "Band", "2000", 1, "Album 2", 1, 1)
        val expected = listOf(
            first,
            first.copy(name = "A", number = 2),
            first.copy(disc = 2),
            first.copy(album = "Album 10"),
            first.copy(artist = "Other", album = "Album 1"),
        )
        for (sort in listOf(LibraryMusicSort.Artist, LibraryMusicSort.Year)) {
            assertEquals(expected, expected.reversed().sortedWith { a, b -> a.compare(b, sort) })
        }
    }

    @Test
    fun artistFoldersIgnoreCaseAndWhitespace() {
        val first = LibraryAlbumKey("First", " Band ", "1990", 2)
        val second = LibraryAlbumKey("Second", "BAND", "2002", 1)
        assertEquals(1, listOf(first, second).groupBy { it.artistId }.size)
        assertEquals("", first.copy(artist = " ").artistId)
    }

    @Test
    fun sortAlbumsByTagsAndPutMissingTagsLast() {
        val first = LibraryAlbumKey("Album 2", "Band 10", "1990", 1)
        val second = LibraryAlbumKey("Album 10", "Band 2", "1980", 2)
        val missing = LibraryAlbumKey("Album 1", "", null, 3)
        fun sorted(mode: LibraryMusicSort) = listOf(first, missing, second).sortedWith { a, b -> a.compare(b, mode) }
        assertEquals(listOf(missing, first, second), sorted(LibraryMusicSort.Name))
        assertEquals(listOf(second, first, missing), sorted(LibraryMusicSort.Artist))
        assertEquals(listOf(second, first, missing), sorted(LibraryMusicSort.Year))
        assertEquals(listOf(missing, second, first), sorted(LibraryMusicSort.Date))
    }

    @Test
    fun deviceMusicAndVisualMediaHaveSeparateRoots() {
        val music = mediaStoreTreeUriToPath(DEVICE_MUSIC_URI)
        assertEquals(DEVICE_MUSIC_PATH, music.toString())
        assertNotEquals(mediaStoreTreeUriToPath(MEDIASTORE_ROOT_URI), music)
        assertEquals("", musicRootPrefix(DEVICE_MUSIC_URI))
        assertNull(musicRootPrefix(MEDIASTORE_ROOT_URI))
    }

    @Test
    fun overlappingMusicTreesUseDeviceRelativePathsOnlyForExternalStorage() {
        val tree = "content://com.android.externalstorage.documents/tree/"
        assertEquals("Music/Artist", musicRootPrefix("${tree}primary%3AMusic%2FArtist"))
        assertEquals("@volume-abcd-1234/Music", musicRootPrefix("${tree}ABCD-1234%3AMusic"))
        assertNull(musicRootPrefix("content://other.documents/tree/primary%3AMusic"))
    }
}
