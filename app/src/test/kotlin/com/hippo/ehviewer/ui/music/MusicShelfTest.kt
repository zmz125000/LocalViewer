package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.BrowseFolderId
import com.hippo.ehviewer.library.LocalHistoryTarget
import com.hippo.ehviewer.ui.main.BrowseCover
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MusicShelfTest {
    @Test
    fun favoritesStayFirstAcrossReloadsAndLanguageChanges() {
        val other = MusicBookmark("custom", "Favorites", songs = emptyList())
        val pinned = listOf(other).withFavorites("Favorites").first()
        val song = SavedSong(MusicLocation(BrowseFolderId.Kind.Smb, 1, "track.flac"), null, null, null)
        val filled = pinned.appendSongs(listOf(song, song))
        val rows = bookmarks(Json.encodeToString(listOf(other, filled))).withFavorites("收藏")
        assertEquals(listOf("收藏", "Favorites"), rows.map { it.name })
        assertEquals(listOf(song), rows.first().songs)
        assertEquals(rows, rows.withFavorites("收藏"))
    }

    @Test
    fun newArchivesFavoritesAndKeepsTheEmptyPinnedRow() {
        val song = SavedSong(MusicLocation(BrowseFolderId.Kind.Smb, 1, "track.flac"), null, null, null)
        val pinned = emptyList<MusicBookmark>().withFavorites("收藏").first().appendSongs(listOf(song))
        val first = listOf(pinned).archiveFavorites(listOf(song)).withFavorites("收藏")
        assertEquals(listOf("收藏", "favorite-01"), first.map { it.name })
        assertEquals(emptyList<SavedSong>(), first.first().songs)
        assertEquals(listOf(song), first.last().songs)
        val next = first.archiveFavorites(listOf(song)).withFavorites("Favorites")
        assertEquals(listOf("Favorites", "favorite-01", "favorite-02"), next.map { it.name })
    }

    @Test
    fun albumNamesUseAlbumArtistAndAvoidDuplicates() {
        val tags = listOf("Artist", "Guest").map { MusicTags(artist = it, albumArtist = "Band", album = "Record") }
        assertEquals("Band - Record", suggestPlaylistName(tags, emptyList()))
        assertEquals("Band - Record-01", suggestPlaylistName(tags, listOf(MusicBookmark("1", "Band - Record"))))
        assertEquals("Artist - Record", suggestPlaylistName(listOf(MusicTags(artist = "Artist", album = "Record")), emptyList()))
    }

    @Test
    fun suggestedNamesCombineUniqueArtistsInOrderAndAvoidUsedPlaylistNames() {
        val existing = listOf(MusicBookmark("1", "playlist-01"), MusicBookmark("2", "Artist", artist = true))
        val tags = listOf(
            MusicTags(album = "Abbey Road", artist = " The Beatles "),
            MusicTags(artist = " ", albumArtist = "Beethoven"),
            MusicTags(artist = "the beatles"),
        )
        assertEquals("The Beatles, Beethoven", suggestPlaylistName(tags, existing))
        assertEquals("Artist", suggestPlaylistName(listOf(MusicTags(artist = "Artist")), existing))
        assertEquals("Playlist-02", suggestPlaylistName(emptyList(), existing))
        assertEquals("Playlist-01", suggestPlaylistName(listOf(MusicTags(artist = "  ")), emptyList()))
    }

    @Test
    fun addingSongsPreservesOrderAndLiveFolderLinks() {
        val file = MusicLocation(BrowseFolderId.Kind.Smb, 4, "Album")
        val first = SavedSong(file.copy(path = "Album/a.flac"), null, null, null)
        val second = SavedSong(file.copy(path = "Album/b.flac"), null, null, null)
        val regular = MusicBookmark("1", "Mix", songs = listOf(first)).appendSongs(listOf(second))
        assertEquals(listOf(first, second), regular.songs)
        val linked = MusicBookmark("2", "Linked", folder = file).appendSongs(listOf(first)).appendSongs(listOf(second))
        val restored = bookmarks(Json.encodeToString(listOf(linked))).single()
        assertEquals(file, restored.folder)
        assertNull(restored.songs)
        assertEquals(listOf(first, second), restored.extras)
    }

    @Test
    fun duplicateChecksUseSourcePathAndTrackStartAcrossAllPlaylistInputs() {
        val file = MusicLocation(BrowseFolderId.Kind.Smb, 5, "Artist/Record.flac")
        val original = SavedSong(file, null, null, null)
        val alternate = original.copy(entry = PlaylistEntry("Record.flac", title = "Renamed", ordinal = 5))
        val next = alternate.copy(entry = PlaylistEntry("Record.flac", startUs = 5000))
        val otherSource = original.copy(file = file.copy(id = 6))
        val added = listOf(alternate, next, next, otherSource)
        val playlist = MusicBookmark("1", "Favorites", songs = listOf(original))
        assertEquals(listOf(original, next, otherSource), playlist.appendSongs(added).songs)
        assertEquals(playlist, playlist.appendSongs(listOf(alternate)))
        val linked = MusicBookmark("2", "Live", folder = file.copy(path = "Artist"))
        assertEquals(listOf(next, otherSource), linked.appendSongs(added, listOf(original.track())).extras)
        val queue = added.map(SavedSong::track)
        assertEquals(listOf(next.track(), otherSource.track()), queue.newPlaylistTracks(listOf(original.track())))
        assertEquals(3, queue.newPlaylistTracks(emptyList()).size)
    }

    @Test
    fun artistShortcutOpensTheSavedDirectoryEvenAfterRenaming() {
        val dir = "Music/Artist"
        fun shortcut(kind: BrowseFolderId.Kind) = MusicBookmark("key", "Alias", MusicLocation(kind, 7, "/root/$dir"), dir, artist = true).folderTarget()
        assertEquals(LocalHistoryTarget.LocalBrowseFolder(7, dir), shortcut(BrowseFolderId.Kind.Local))
        assertEquals(LocalHistoryTarget.SmbBrowseFolder(7, dir), shortcut(BrowseFolderId.Kind.Smb))
        assertEquals(LocalHistoryTarget.WebDavBrowseFolder(7, dir), shortcut(BrowseFolderId.Kind.WebDav))
    }

    @Test
    fun groupingUsesAlbumDiscTrackAndParentForUntaggedFiles() {
        val tags = linkedMapOf(
            "a" to MusicTags(album = "One", disc = 2, number = 1),
            "b" to MusicTags(album = " one ", number = 2),
            "c" to MusicTags(album = "One", number = 1),
            "d" to MusicTags(album = "Two"),
            "e" to MusicTags(),
            "f" to MusicTags(albumArtist = "Various"),
            "g" to MusicTags(),
        )
        val groups = groupMusicTags(tags, mapOf("e" to "X", "f" to "X", "g" to "Y"))
        assertEquals(listOf(listOf("c", "b", "a"), listOf("d"), listOf("e", "f"), listOf("g")), groups)
    }

    @Test
    fun savedQueueKeepsCueBoundariesAndExcludesStreams() {
        val source = BrowseCover.Smb(4, "Artist/Album/test.flac")
        val file = MusicTrack("test.flac", source, 0, 0, entry = PlaylistEntry("test.flac", startUs = 123L, endUs = 456L))
        val saved = MusicBookmark("key", "Mix", songs = listOf(requireNotNull(file.savedSong())))
        assertEquals(file, Json.decodeFromString<MusicBookmark>(Json.encodeToString(saved)).songs!!.single().track())
        assertNull(file.copy(streamUrl = "https://example.com").savedSong())
    }
}
