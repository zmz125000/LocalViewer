package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.ui.main.BrowseCover
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicFolderTest {
    @Test
    fun sectionPlaybackExpandsDiscsAndUsesDisplayedOrder() = runBlocking {
        val first = track("first.mp3")
        val second = track("second.mp3")
        val rip = track("disc.wav")
        val parts = listOf(0L, 1000000L).map { rip.copy(entry = PlaylistEntry(rip.name, startUs = it)) }
        val folder = MusicFolder(
            mapOf(1 to first, 2 to second, 3 to rip, 4 to track("disc.cue")),
            listOf(listOf(2, 1), listOf(3)),
            enabled = true,
            grouped = true,
            scanOnPlay = false,
            cuePreviews = mapOf(4 to CuePreview(MusicAlbum("Disc", parts))),
        )
        assertEquals(parts + second + first, folder.sectionTracks(playlistsOnly = false))
        assertTrue(folder.sectionTracks(playlistsOnly = true).isEmpty())
    }

    @Test
    fun skipAlbumFindsStartOfAdjacentGroupWithoutWrapping() = runBlocking {
        val queue = listOf("A", "A", "B", "B", "C").mapIndexed { i, album ->
            track("$i.mp3").copy(indexedTags = MusicTags(album = album))
        }
        assertEquals(4, queue.adjacentAlbumStart(2, forward = true))
        assertEquals(0, queue.adjacentAlbumStart(3, forward = false))
        assertEquals(2, queue.adjacentAlbumStart(4, forward = false))
        assertNull(queue.adjacentAlbumStart(1, forward = false))
        assertNull(queue.adjacentAlbumStart(4, forward = true))
    }

    @Test
    fun descendingTagSortKeepsTracksInDiscOrder() {
        val first = MusicSortTags("Band", "2000", "Album", disc = 1, number = 1)
        val tags = listOf(first, first.copy(number = 2), first.copy(disc = 2))
        for (order in listOf(-1, -2)) {
            assertEquals(tags, tags.reversed().sortedWith { a, b -> a.compare(b, order) })
        }
    }

    @Test
    fun playlistSelectionExpandsCueAndKeepsFirstOccurrenceInPickOrder() = runBlocking {
        val first = track("first.mp3")
        val second = track("second.mp3")
        val disc = track("disc.flac")
        val parts = listOf(0L, 1000000L).map { disc.copy(entry = PlaylistEntry(disc.name, startUs = it)) }
        val folder = MusicFolder(
            mapOf(1 to first, 2 to second, 3 to track("disc.cue")),
            listOf(listOf(1, 2)),
            enabled = true,
            grouped = false,
            scanOnPlay = false,
            cuePreviews = mapOf(3 to CuePreview(MusicAlbum("Disc", parts))),
        )
        val sources = listOf(2, 4, 3, 1, 2).mapNotNull(folder::playlistSource)
        assertEquals(listOf(second) + parts + first, sources.playlistTracks())
    }

    @Test
    fun onlyPromotedPlaylistsDisplayTheParentFolder() {
        val files = MusicFolder(
            mapOf(1 to track("playlist.m3u8"), 2 to track("playlist.m3u8"), 3 to track("disc.iso"), 4 to track("song.flac")),
            listOf(listOf(4)),
            enabled = true,
            grouped = true,
            scanOnPlay = false,
            promoted = mapOf(1 to "Artist/Album", 3 to "Album", 4 to "Album"),
        )
        assertEquals("Album - playlist.m3u8", files.playlistTitle(1))
        assertEquals("playlist.m3u8", files.tracks.getValue(1).name)
        assertNull(files.playlistTitle(2))
        assertNull(files.playlistTitle(3))
        assertNull(files.playlistTitle(4))
    }

    @Test
    fun promotedPlaylistSkipsRepeatedLabels() {
        val files = MusicFolder(
            mapOf(1 to track("album.m3u8"), 2 to track("Album - CD1.m3u"), 3 to track("Album.m3u"), 4 to track("Album2.m3u")),
            emptyList(),
            enabled = true,
            grouped = true,
            scanOnPlay = false,
            promoted = mapOf(1 to "Artist/Album", 2 to "Album", 3 to "Artist - Album", 4 to "Album"),
        )
        assertEquals("album.m3u8", files.playlistTitle(1))
        assertEquals("Album - CD1.m3u", files.playlistTitle(2))
        assertEquals("Artist - Album.m3u", files.playlistTitle(3))
        assertEquals("Album - Album2.m3u", files.playlistTitle(4))
    }

    @Test
    fun folderListingKeepsCueSheetsAndBackingFiles() {
        val audio = track("disc.flac")
        val cue = track("disc.cue")
        val files = MusicFolder(
            mapOf(1 to audio, 2 to cue, 3 to track("missing.cue"), 4 to track("list.m3u")),
            listOf(listOf(1)),
            enabled = true,
            grouped = false,
            scanOnPlay = false,
            cuePreviews = mapOf(2 to CuePreview(cue.resolvePlaylist(listOf(audio), listOf(PlaylistEntry(audio.name))))),
            fileListing = true,
        )
        assertTrue(files.cueAlbums.isEmpty())
        assertEquals(listOf(1), files.musicFiles)
        assertEquals(listOf(2, 3, 4), files.playlists)
        assertEquals(listOf(audio), files.queueFor(cue))
    }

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

    @Test
    fun playlistUsesListedFilesAndChecksOutsideReferencesOnce() = runBlocking {
        val entries = listOf("single.flac", "missing.flac", "sub/a.flac", "sub/a.flac", "https://example.com/live").map { PlaylistEntry(it) }
        val probes = mutableListOf<BrowseCover>()
        val album = requireNotNull(playlist.resolveCheckedPlaylist(listOf(song), entries) { probes.add(it) })
        assertEquals(listOf("single.flac", "a.flac", "a.flac", "live"), album.tracks.map { it.name })
        assertEquals(listOf<BrowseCover>(BrowseCover.Smb(1, "album/sub/a.flac")), probes)
        assertNull(playlist.resolveCheckedPlaylist(emptyList(), entries.take(1)) { error("Missing sibling") })
    }

    private val folder = MusicFolder(
        mapOf(1 to song, 2 to track("a.flac"), 3 to track("b.flac"), 4 to playlist),
        listOf(listOf(1), listOf(2, 3)),
        enabled = true,
        grouped = true,
        scanOnPlay = false,
    )

    @Test
    fun yearSortUsesTheCaptionYearAndPrefersCueDates() {
        val tags = MusicTags(year = "1998-01-15")
        assertEquals("1998", tags.albumYear())
        assertEquals("1964", tags.albumYear(PlaylistEntry("a.wav", year = "1964")))
        assertEquals("1998", tags.albumYear(PlaylistEntry("a.wav", year = "0000")))
        assertNull(MusicTags(year = "unknown").albumYear())
    }

    @Test
    fun lastOpenedMovesAlbumsWithoutReorderingTheirTracks() {
        val songs = (1..13).associateWith { track("$it.mp3") }
        val albums = listOf(listOf(1, 2), listOf(3, 4)) + (5..13).map { listOf(it) }
        fun folder(rows: List<List<Int>>) = MusicFolder(
            songs,
            rows,
            enabled = true,
            grouped = true,
            scanOnPlay = false,
            lastOpened = mapOf(4 to 100L, 1 to 50L),
        )
        assertEquals(albums.dropLast(1), folder(albums.dropLast(1)).rows)
        val ordered = listOf(albums[1], albums[0]) + albums.drop(2)
        assertEquals(ordered, folder(albums).rows)
        assertEquals(ordered.flatten().map(songs::getValue), folder(albums).queue)
    }

    @Test
    fun tagSortPreservesTrackOrderAndNextFollowsDisplayedAlbums() = runBlocking {
        val songs = (1..5).associateWith { track("$it.mp3") }
        fun sorted(order: Int) = MusicFolder(
            songs,
            listOf(listOf(1, 2), listOf(4, 3), listOf(5)),
            enabled = true,
            grouped = true,
            scanOnPlay = false,
            sortTags = mapOf(1 to MusicSortTags("Band 10", "1998"), 4 to MusicSortTags("Band 2", "2001")),
            tagOrder = order,
        )
        assertEquals(listOf(listOf(1, 2), listOf(4, 3), listOf(5)), sorted(2).rows)
        assertEquals(listOf(listOf(4, 3), listOf(1, 2), listOf(5)), sorted(-2).rows)
        val ascending = sorted(1)
        assertEquals(listOf(listOf(4, 3), listOf(1, 2), listOf(5)), ascending.rows)
        assertEquals(listOf(listOf(1, 2), listOf(4, 3), listOf(5)), sorted(-1).rows)
        assertEquals(listOf(1, 2).map(songs::getValue), ascending.nextTracks(listOf(4, 3).map(songs::getValue)))
        assertEquals(listOf(songs.getValue(5)), ascending.nextTracks(listOf(1, 2, 4, 3).map(songs::getValue)))
        assertTrue(ascending.nextTracks(listOf(songs.getValue(5))).isEmpty())
        assertTrue(ascending.nextTracks(listOf(track("elsewhere.mp3"))).isEmpty())
    }

    @Test
    fun nextFromCueUsesTheSheetAndSkipsItsBackingFile() = runBlocking {
        val sheet = track("disc.cue")
        val backing = track("disc.flac")
        val next = track("next.mp3")
        val part = backing.copy(playlist = sheet, entry = PlaylistEntry(backing.name))
        val files = MusicFolder(
            mapOf(1 to sheet, 2 to backing, 3 to next),
            listOf(listOf(2), listOf(3)),
            enabled = true,
            grouped = false,
            scanOnPlay = false,
            cuePreviews = mapOf(1 to CuePreview(MusicAlbum("Disc", listOf(part)))),
        )
        assertEquals(listOf(next), files.nextTracks(listOf(part)))
        assertTrue(files.nextTracks(listOf(part, next)).isEmpty())
    }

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
            cuePreviews = mapOf(2 to CuePreview(album)),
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
            cuePreviews = mapOf(2 to CuePreview(cue.resolvePlaylist(listOf(song), listOf(PlaylistEntry(song.name))))),
        )
        assertEquals(listOf(2, 3), files.musicFiles)
        assertEquals(listOf(listOf(3)), files.albums)
        assertEquals(listOf(other), files.queue)
        assertEquals(listOf(song), files.queueFor(cue))
    }

    @Test
    fun multiFileCueSkipsMissingTracksAndResolvesConvertedRips() = runBlocking {
        val cue = track("rip.cue")
        val entries = listOf(PlaylistEntry("single.wav"), PlaylistEntry("missing.flac"))
        val partial = cue.resolveCheckedPlaylist(listOf(song), entries) { error("Sibling probe") }
        assertEquals(song.source, partial?.tracks?.single()?.source)
        assertNull(cue.resolveCheckedPlaylist(emptyList(), entries) { error("Sibling probe") })
        val converted = cue.resolveCheckedPlaylist(listOf(song), entries.take(1)) { error("Sibling probe") }
        assertEquals(song.source, converted?.tracks?.single()?.source)
        val valid = cue.resolveCheckedPlaylist(listOf(song, track("missing.flac")), entries) { error("Sibling probe") }
        assertEquals(2, valid?.tracks?.size)
        val files = MusicFolder(mapOf(1 to cue), emptyList(), true, false, false, cuePreviews = mapOf(1 to requireNotNull(previewCue(entries) { error("Probed multi-file CUE") })))
        assertEquals(listOf(1), files.playlists)
    }

    @Test
    fun onlySingleFileCuesResolveWhileBrowsing() = runBlocking {
        val entries = listOf(PlaylistEntry("one.flac"), PlaylistEntry("two.flac"))
        val cue = track("mix.cue")
        val deferred = requireNotNull(previewCue(entries) { error("Probed multi-file CUE") })
        assertNull(deferred.album)
        val files = MusicFolder(mapOf(1 to cue, 2 to playlist), emptyList(), true, false, false, cuePreviews = mapOf(1 to deferred))
        assertEquals(listOf(1, 2), files.playlists)
        assertTrue(files.cueAlbums.isEmpty())
        assertTrue(files.musicFiles.isEmpty())
        assertNull(previewCue(entries.take(1)) { null })
        val single = listOf(PlaylistEntry(song.name), PlaylistEntry(song.name, startUs = 500))
        assertEquals(2, previewCue(single) { cue.resolvePlaylist(listOf(song), single) }?.album?.tracks?.size)
    }

    @Test
    fun cueChecksEachNestedFileOnce() = runBlocking {
        val cue = track("rip.cue")
        val entries = listOf(PlaylistEntry("sub/audio.flac"), PlaylistEntry("sub/audio.flac", startUs = 500))
        val probes = mutableListOf<BrowseCover>()
        val album = cue.resolveCheckedPlaylist(emptyList(), entries) { probes.add(it) }
        assertEquals(2, album?.tracks?.size)
        assertEquals(listOf(BrowseCover.Smb(1, "album/sub/audio.flac")), probes)
        assertNull(cue.resolveCheckedPlaylist(emptyList(), entries) { false })
    }

    @Test
    fun fileChangeInsideTrackKeepsEacCueInPlaylists() = runBlocking {
        val entries = cueTracks(
            """
            FILE "01.wav" WAVE
              TRACK 01 AUDIO
                INDEX 01 00:00:00
              TRACK 02 AUDIO
                TITLE "Second"
                INDEX 00 03:14:66
            FILE "02.wav" WAVE
                INDEX 01 00:00:00
            """.trimIndent(),
        )
        assertEquals(listOf("01.wav", "02.wav"), entries.map { it.path })
        assertEquals("Second", entries.last().title)
        assertNull(entries.first().endUs)
        val cue = track("album.cue")
        val preview = requireNotNull(previewCue(entries) { error("Unexpected file probe") })
        val folder = MusicFolder(mapOf(1 to cue), emptyList(), true, true, false, cuePreviews = mapOf(1 to preview))
        assertEquals(listOf(1), folder.playlists)
        assertTrue(folder.discAlbums.isEmpty())
        val songs = listOf(track("01.flac"), track("02.flac"))
        val playlist = requireNotNull(cue.resolveCheckedPlaylist(songs, entries) { error("Sibling probe") })
        assertEquals(songs.map { it.source }, playlist.tracks.map { it.source })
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
