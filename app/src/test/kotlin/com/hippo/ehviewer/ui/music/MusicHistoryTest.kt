package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.LocalHistoryTarget
import com.hippo.ehviewer.ui.main.BrowseCover
import com.hippo.ehviewer.ui.screen.historyTransferName
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class MusicHistoryTest {
    @Test
    fun historyReopensTheWholeAlbumAcrossInterleavedFilenames() = runBlocking {
        for (source in listOf<(String) -> BrowseCover>(
            { BrowseCover.Local("/Music/$it".toPath()) },
            { BrowseCover.Smb(1, "Music/$it") },
            { BrowseCover.WebDav(2, "Music/$it") },
        )) {
            val files = (1..5).map { MusicTrack("$it.flac", source("$it.flac"), 0, 0) }
            val info = LocalHistory.musicAlbumInfo(files[2].folderTarget(), "Album", "album:Album\u0000Band")
            val reads = mutableListOf<String>()
            val album = MusicHistory.reopenAlbum(info, files) {
                reads += it.name
                when (it.name) {
                    "2.flac", "4.flac" -> MusicTags(album = "Other")
                    "1.flac" -> MusicTags(album = " album ", albumArtist = "band", disc = 2)
                    else -> MusicTags(album = "Album", albumArtist = "Band", number = if (it.name == "5.flac") 1 else 2)
                }
            }
            assertEquals(listOf("5.flac", "3.flac", "1.flac"), album.map { it.name })
            assertEquals(files.map { it.name }, reads.sorted())
        }
    }

    @Test
    fun folderTargetUsesTheAlbumSourceWithoutReadingTags() {
        val track = MusicTrack("01.flac", BrowseCover.Local("/Music/Album/01.flac".toPath()), 0, 0)
        assertEquals(LocalHistoryTarget.LocalFile("/Music/Album/01.flac"), track.folderTarget())
        val remote = track.copy(source = BrowseCover.WebDav(3, "Album/01.flac"))
        assertEquals(LocalHistoryTarget.WebDavFile(3, "Album/01.flac"), remote.folderTarget())
        val playlist = MusicTrack("My list.m3u", BrowseCover.Smb(2, "Lists/My list.m3u"), 0, 0)
        assertEquals(LocalHistoryTarget.SmbFile(2, "Lists/My list.m3u"), remote.copy(playlist = playlist).folderTarget())
    }

    @Test
    fun playlistHistoryUsesFullFilenameEvenWithAlbumTags() = runBlocking {
        for (name in listOf("playlist.m3u8", "my list.m3u")) {
            val file = MusicTrack(name, BrowseCover.Smb(2, "Music/$name"), 0, 0)
            val song = file.copy(
                name = "01.flac",
                streamUrl = "https://example.org/01.flac",
                entry = PlaylistEntry("01.flac", album = "Album"),
                playlist = file,
            )
            val info = song.albumInfo()
            assertEquals(name, info.title)
            assertEquals(name, musicHistoryTitle(name, "Old title"))
            assertEquals(name, LocalHistory.fileNameOfHistory(info))
        }
    }

    @Test
    fun cueHistoryUsesAlbumPerformerAndRetainsFileIdentity() = runBlocking {
        val file = MusicTrack("CDImage.ape.cue", BrowseCover.Smb(2, "Music/CDImage.ape.cue"), 0, 0)
        val entry = cueTracks(
            """
            PERFORMER "Album Artist"
            TITLE "Album"
            FILE "CDImage.ape" WAVE
            TRACK 01 AUDIO
            PERFORMER "Guest"
            INDEX 01 00:00:00
            """.trimIndent(),
        ).single()
        val info = file.copy(entry = entry, playlist = file, streamUrl = "https://example.org/audio").albumInfo()
        assertEquals("Album · Album Artist (cue)", info.title)
        assertEquals(info.title, musicHistoryTitle(LocalHistory.fileNameOfHistory(info), info.title))
        assertEquals(file.name, LocalHistory.fileNameOfHistory(info))
        assertEquals(file.name, historyTransferName(info))
        assertEquals(LocalHistory.musicAlbumInfo(file.folderTarget(), file.name, "playlist:${file.name}").gid, info.gid)
    }

    @Test
    fun historyKeepsMixedFolderArtworkPreferenceAlongsideCueBadge() = runBlocking {
        val cue = MusicTrack("Album.cue", BrowseCover.Smb(2, "Music/Album.cue"), 0, 0, multiFileCue = true)
        val song = MusicTrack("01.flac", BrowseCover.Smb(2, "Music/01.flac"), 0, 0)
        val info = song.copy(playlist = cue, streamUrl = "https://example.org/audio", preferEmbedded = true).albumInfo()
        assertEquals(false, info.musicDiscBadge())
        assertEquals(true, MusicHistory.prefersEmbedded(info, listOf(song, song.copy(name = "02.flac"))))
        assertEquals(false, MusicHistory.prefersEmbedded(info, listOf(song)))
    }

    @Test
    fun albumTitlesPreferAlbumArtistAndOmitMissingParts() {
        val tags = MusicTags(album = "Album", artist = "Singer", albumArtist = "Band")
        assertEquals("Album · Band", tags.albumTitle("Folder"))
        assertEquals("Album · Singer", tags.copy(albumArtist = null).albumTitle("Folder"))
        assertEquals("Album", MusicTags(album = "Album").albumTitle("Folder"))
    }

    @Test
    fun groupsTracksByAlbumWithinSourceAndFolder() {
        val first = LocalHistoryTarget.SmbFile(2, "Music/01.flac")
        fun album(file: LocalHistoryTarget, key: String = "album:Best") = LocalHistory.musicAlbumInfo(file, "Best", key)
        val record = album(first)
        assertEquals(first, LocalHistory.parse(record))
        assertEquals(record.gid, album(first.copy(remotePath = "Music/02.flac")).gid)
        assertNotEquals(record.gid, album(first.copy(remotePath = "Other/01.flac")).gid)
        assertNotEquals(record.gid, album(first.copy(sourceId = 3)).gid)
        assertNotEquals(record.gid, album(LocalHistoryTarget.WebDavFile(2, first.remotePath)).gid)
        assertNotEquals(record.gid, album(first, "playlist:Best.cue").gid)
        assertNotEquals(record.gid, album(first, "album:Other").gid)
    }

    @Test
    fun historyContinuationSkipsQueuedFilesPlaylistsAndPreviouslyVisitedRows() {
        fun track(name: String) = MusicTrack(name, BrowseCover.Smb(7, "Music/$name"), 0, 0)
        val song = track("01.flac")
        val playlist = track("album.cue")
        val queued = listOf(song, track("image.ape").copy(playlist = playlist))
        val rows = listOf(song, track("B.flac"), playlist, track("C.flac"), track("D.flac")).map {
            LocalHistory.musicAlbumInfo(it.folderTarget(), it.name, it.name)
        }
        val pending = rows.dropLast(1).map { it.gid }.toSet()
        assertEquals(listOf("B.flac", "C.flac"), historyCandidates(rows, queued, pending).map { it.title })
    }

    @Test
    fun folderQueueIncludesAllAlbumsAndExcludesPlaylists() {
        val files = listOf("01.flac", "image.cue", "songs.m3u", "02.ape", "03.mp3")
        val tracks = files.associateWith { MusicTrack(it, BrowseCover.Smb(7, it), 0, 0) }
        val folder = MusicFolder(tracks, listOf(listOf("01.flac", "02.ape"), listOf("03.mp3")), true, true, false)
        assertEquals(listOf("01.flac", "02.ape", "03.mp3"), folder.queue.map { it.name })
    }
}
