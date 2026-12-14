package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.ui.main.BrowseCover
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MusicFolderTest {
    @Test
    fun albumGridSeparatesPerformerAndSkipsMissingYear() {
        val tags = MusicTags(album = "Band - Record", albumArtist = "Band", artist = "Guest", year = "2009-08-01")
        assertEquals("Record (2009)" to "Band", tags.albumGridCaption("Folder"))
        assertEquals("Folder" to "", MusicTags().albumGridCaption("Folder"))
        assertEquals("Record (2009)" to "Band", tags.copy(album = "Record · Band").albumGridCaption("Folder"))
        val cue = cueTracks("REM DATE 1998\nTITLE Album\nPERFORMER Artist\nFILE disc.wav WAVE\nTRACK 01 AUDIO\nINDEX 01 00:00:00").single()
        assertEquals("Album (1998)" to "Artist", tags.albumGridCaption("disc", cue))
    }

    private fun track(name: String) = MusicTrack(name, BrowseCover.Smb(1, "album/$name"), 0, 0)
    private val song = track("single.flac")
    private val playlist = track("list.m3u")
    private val folder = MusicFolder(
        mapOf(1 to song, 2 to track("a.flac"), 3 to track("b.flac"), 4 to playlist),
        listOf(listOf(1), listOf(2, 3)),
        enabled = true,
        grouped = true,
        scanOnPlay = false,
    )

    @Test
    fun standaloneSongKeepsSingleAlbumQueueWhilePlaylistCanResolveSiblings() {
        assertEquals(listOf(song), folder.queueFor(song))
        assertEquals(folder.queue, folder.queueFor(playlist))
    }

    @Test
    fun playlistRowsResolveOnlyTheirActualFolderFile() {
        val row = song.copy(entry = PlaylistEntry(song.name), playlist = playlist)
        assertEquals(1, folder.fileFor(row))
        assertNull(folder.fileFor(row.copy(source = BrowseCover.Smb(1, "other/single.flac"))))
        assertNull(folder.fileFor(row.copy(source = playlist.source, streamUrl = "https://example.com/song")))
    }

    @Test
    fun singleFileRipUsesAlbumSectionAndKeepsCuePositions() {
        val cue = track("rip.cue")
        val entries = cueTracks(
            """
            TITLE "Record"
            FILE "single.wav" WAVE
              TRACK 01 AUDIO
                INDEX 01 00:00:00
              TRACK 02 AUDIO
                INDEX 01 03:00:00
            """.trimIndent(),
        )
        assertEquals(true, singleFileCue(entries))
        val album = cue.resolvePlaylist(listOf(song), entries)
        assertEquals("Record", album.title)
        assertEquals(listOf(song.source, song.source), album.tracks.map { it.source })
        assertEquals(180_000_000L, album.tracks.last().entry?.startUs)
        val files = MusicFolder(
            mapOf(1 to song, 2 to cue, 3 to track("mixed.cue"), 4 to track("list.m3u8")),
            listOf(listOf(1)),
            enabled = true,
            grouped = false,
            scanOnPlay = false,
            cueSheets = mapOf(2 to album),
        )
        assertEquals(listOf(2), files.musicFiles)
        assertEquals(listOf(4), files.playlists)
        assertEquals(emptyList<MusicTrack>(), files.queue)
        assertEquals(listOf(song), files.queueFor(cue))
        assertEquals(1, files.fileFor(album.tracks.first()))
        assertEquals(emptyList<List<Int>>(), files.albums)
    }

    @Test
    fun promotedRipDoesNotHideTheSameFilenameInAnotherAlbum() {
        val cue = track("single.cue")
        val other = song.copy(source = BrowseCover.Smb(1, "other/single.flac"))
        val files = MusicFolder(
            mapOf(1 to song, 2 to cue, 3 to other),
            listOf(listOf(1), listOf(3)),
            enabled = true,
            grouped = true,
            scanOnPlay = false,
            promoted = mapOf(1 to "album", 2 to "album", 3 to "other"),
            cueSheets = mapOf(2 to cue.resolvePlaylist(listOf(song), listOf(PlaylistEntry(song.name)))),
        )
        assertEquals(listOf(2, 3), files.musicFiles)
        assertEquals(listOf(listOf(3)), files.albums)
        assertEquals(listOf(other), files.queue)
        assertEquals(listOf(song), files.queueFor(cue))
    }

    @Test
    fun missingCueSourcesAreHiddenWithoutProbingSiblingFiles() = runBlocking {
        val cue = track("rip.cue")
        val entries = listOf(PlaylistEntry("single.wav"), PlaylistEntry("missing.flac"))
        assertNull(cue.resolveCueSheet(listOf(song), entries) { error("Sibling probe") })
        val converted = cue.resolveCueSheet(listOf(song), entries.take(1)) { error("Sibling probe") }
        assertEquals(song.source, converted?.tracks?.single()?.source)
        val valid = cue.resolveCueSheet(listOf(song, track("missing.flac")), entries) { error("Sibling probe") }
        assertEquals(false, valid?.isSingleFileCue)
        val files = MusicFolder(mapOf(1 to cue), emptyList(), true, false, false, cueSheets = mapOf(1 to requireNotNull(valid)))
        assertEquals(listOf(1), files.playlists)
    }

    @Test
    fun cueChecksEachNestedFileOnce() = runBlocking {
        val cue = track("rip.cue")
        val entries = listOf(PlaylistEntry("sub/audio.flac"), PlaylistEntry("sub/audio.flac", startUs = 500))
        val probes = mutableListOf<BrowseCover>()
        val album = cue.resolveCueSheet(emptyList(), entries) { probes.add(it) }
        assertEquals(2, album?.tracks?.size)
        assertEquals(listOf(BrowseCover.Smb(1, "album/sub/audio.flac")), probes)
        assertNull(cue.resolveCueSheet(emptyList(), entries) { false })
    }

    @Test
    fun mixedAndEmptyCuesAreNotSingleFileAlbums() {
        val entries = cueTracks(
            """
            FILE "one.flac" WAVE
              TRACK 01 AUDIO
                INDEX 01 00:00:00
            FILE "two.flac" WAVE
              TRACK 02 AUDIO
                INDEX 01 00:00:00
            """.trimIndent(),
        )
        assertEquals(2, entries.size)
        assertEquals(false, singleFileCue(entries))
        assertEquals(false, singleFileCue(emptyList()))
    }
}
