package com.hippo.ehviewer.ui.screen

import com.ehviewer.core.database.model.LibraryRootEntity
import com.hippo.ehviewer.library.BrowseChild
import com.hippo.ehviewer.library.NetworkFolderIndexCache.MusicFolderKey
import com.hippo.ehviewer.ui.music.MusicTags
import com.hippo.ehviewer.ui.music.PlaylistEntry
import com.hippo.ehviewer.ui.music.groupMusicTags
import okio.Path.Companion.toPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryTrackIndexTest {
    private val file = BrowseChild("song.flac", false, "content://provider/tree/Music/song.flac".toPath(), 123, 456)
    private val tags = MusicTags("Song", "Singer", "Album", "Band", 2, 1, "2025", 44100, "art.jpg", false, durationMs = 190000)
    private val song = LibrarySong(file, MusicFolderKey("local", 1, "Music"), "Music", "cover.jpg", tags)

    @Test
    fun storedTagsPreserveAlbumOrderAndArtist() {
        val restored = song.toEntity("key").toSong("root")
        assertEquals(song, restored)
        val first = tags.copy(artist = "Guest", number = 1)
        assertEquals(listOf(listOf(1, 2)), groupMusicTags(mapOf(2 to requireNotNull(restored.tags), 1 to first)))
    }

    @Test
    fun discSegmentsRoundTrip() {
        val cue = listOf(PlaylistEntry("rip.flac", "Part 2", startUs = 100000, ordinal = 1, albumArtist = "Band"))
        val disc = song.copy(tags = tags.copy(cue = cue))
        assertEquals(disc, disc.toEntity("key").toSong("root"))
    }

    @Test
    fun changedFilesRequireFreshMetadata() {
        val row = song.toEntity("key")
        assertTrue(row.matches(song))
        assertFalse(row.matches(song.copy(file = file.copy(size = 456))))
        assertFalse(row.matches(song.copy(file = file.copy(lastModifiedMs = 457))))
        assertFalse(row.matches(song.copy(cover = null)))
        assertFalse(row.copy(modified = 0).matches(song.copy(file = file.copy(lastModifiedMs = 0))))
    }

    @Test
    fun visibilityAndSourceChangesInvalidateSnapshot() {
        val root = LibraryRootEntity(1, "content://provider/tree/Music", "Music", 1)
        val key = MusicCatalogKey(listOf(root), false, setOf("a", "b"), 0, true)
        assertEquals(key.signature(), key.copy(manual = setOf("b", "a")).signature())
        assertNotEquals(key.signature(), key.copy(hidden = true).signature())
        assertNotEquals(key.signature(), key.copy(manual = setOf("a")).signature())
        assertNotEquals(key.signature(), key.copy(sources = emptyList()).signature())
        assertNotEquals(key.signature(), key.copy(charset = 1).signature())
    }
}
