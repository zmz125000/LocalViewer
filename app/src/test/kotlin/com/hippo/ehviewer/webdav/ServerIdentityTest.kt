package com.hippo.ehviewer.webdav

import com.ehviewer.core.database.model.WebDavSourceEntity
import com.hippo.ehviewer.library.BrowseEntryRemote
import com.hippo.ehviewer.library.ExplorerWindows
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.LocalHistoryTarget
import com.hippo.ehviewer.library.SavedExplorerPaths
import com.hippo.ehviewer.library.ServerLocation
import com.hippo.ehviewer.library.serverDisplayPath
import com.hippo.ehviewer.library.serverHistoryKey
import com.hippo.ehviewer.library.serverLibraryIndexPath
import com.hippo.ehviewer.library.stableGalleryId
import com.hippo.ehviewer.ui.music.progressKey
import com.hippo.ehviewer.ui.music.serverAlbumTracks
import com.hippo.ehviewer.ui.player.InternalVideoSource
import com.hippo.ehviewer.ui.player.progressGid
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerIdentityTest {
    private val plex = WebDavSourceEntity(id = 3, baseUrl = linkedPlexUrl("test"), displayName = "Home", addedAt = 0)

    @Test
    fun serverItemsExposeRelatedFolderIds() {
        val xml = """
            <MediaContainer>
                <Video type="episode" ratingKey="4" title="Episode" grandparentRatingKey="2" parentRatingKey="3">
                    <Media><Part key="/episode.mkv"/></Media>
                </Video>
                <Directory type="album" ratingKey="7" title="Record" parentRatingKey="6" key="/library/metadata/7/children"/>
                <Track ratingKey="8" title="Song" parentRatingKey="7" grandparentRatingKey="6">
                    <Media container="flac"><Part key="/song.flac"/></Media>
                </Track>
            </MediaContainer>
        """.trimIndent()
        val rows = parsePlex(plexCatalogOrigin, xml.encodeToByteArray()).values.map { it.entry() }
        val episode = rows.filterIsInstance<BrowseEntryRemote.VideoFile>().single().caption?.relations
        assertEquals("2", episode?.showId)
        assertEquals("3", episode?.seasonId)
        val album = rows.filterIsInstance<BrowseEntryRemote.Directory>().single().caption?.relations
        assertEquals(listOf("6"), album?.artistIds)
        val track = rows.filterIsInstance<BrowseEntryRemote.RegularFile>().single().caption?.relations
        assertEquals("7", track?.albumId)
        assertEquals(listOf("6"), track?.artistIds)
    }

    @Test
    fun renamedEpisodeResolvesByIdAndCannotOpenReplacement() = runBlocking {
        var id = 17
        val catalog = RemoteCatalog { _, _, url ->
            assertEquals("/library/metadata/17", url.encodedPath)
            val xml = """<MediaContainer><Video ratingKey="$id" type="episode" title="New"><Media container="mkv">
                <Part key="/new.mkv"/></Media></Video></MediaContainer>"""
            parsePlex(url, xml.encodeToByteArray())
        }
        val old = ServerLocation("p", "17").segment("Old.mkv")
        val saved = InternalVideoSource.WebDav(3, "Removed/Season/$old")
        val current = catalog.item(plex, "", saved.remotePath)
        val hub = InternalVideoSource.WebDav(3, "$PLEX_CONTINUE_WATCHING/${current.address}")
        assertEquals("Old.mkv", saved.displayName)
        assertEquals("https://plex.tv/new.mkv", catalog.readUrl(plex, "", saved.remotePath))
        assertEquals(saved.progressGid(), hub.progressGid())
        assertEquals(saved.identity, hub.identity)
        assertNotEquals(saved.progressGid(), saved.copy(sourceId = 4).progressGid())
        assertNotEquals(saved.progressGid(), saved.copy(remotePath = ServerLocation("p", "17", 1).segment("Old.mkv")).progressGid())
        id = 18
        catalog.invalidate(plex)
        assertTrue(runCatching { catalog.item(plex, "", saved.remotePath) }.isFailure)
    }

    @Test
    fun playbackResolvesPartsAndSubtitlesByIdAfterServerReordersThem() = runBlocking {
        fun stream(id: Int) = """<Stream id="$id" streamType="3" codec="ass" key="/library/streams/$id"/>"""
        fun part(id: Int, subtitles: String = "") = """<Part id="$id" key="/library/parts/$id/file.mkv">$subtitles</Part>"""
        fun video(parts: String) = """<MediaContainer><Video ratingKey="17" title="Film"><Media container="mkv">$parts</Media></Video></MediaContainer>"""
        val initial = parsePlex(plexCatalogOrigin, video(part(100, stream(200) + stream(201)) + part(101)).encodeToByteArray())
        val original = initial.values.first()
        val saved = "Movies/${original.address}"
        val selector = original.plexSubtitles!!.first().selector(0)
        var body = video(part(101) + part(100, stream(201) + stream(200)))
        val catalog = RemoteCatalog { _, _, url ->
            assertEquals("/library/metadata/17", url.encodedPath)
            parsePlex(url, body.encodeToByteArray())
        }
        val after = catalog.item(plex, "", saved)
        assertEquals(original.location?.identity, after.location?.identity)
        assertEquals(1, after.plexPartIndex)
        assertEquals(17L, after.plexRatingKey)
        assertEquals("https://plex.tv/library/parts/100/file.mkv", catalog.readUrl(plex, "", saved))
        assertEquals("https://plex.tv/library/streams/200", catalog.readUrl(plex, "", "$saved/$PLEX_SUBTITLE_PREFIX$selector"))

        body = video(part(101) + part(100, stream(201)))
        catalog.invalidate(plex)
        assertTrue(runCatching { catalog.readUrl(plex, "", "$saved/$PLEX_SUBTITLE_PREFIX$selector") }.isFailure)
    }

    @Test
    fun bookmarksAlbumCacheAndPhotoGalleryUseServerIdentityAcrossPaths() {
        val id = ServerLocation("p", "14")
        val old = "Library/Artist/${id.segment("Old")}"
        val moved = "Other/@albums/${id.segment("New")}"
        val kind = ExplorerWindows.Kind.WebDav
        val saved = listOf(SavedExplorerPaths.encode(kind, 3, old))
        assertTrue(SavedExplorerPaths.isSaved(kind, 3, moved, saved))
        assertFalse(SavedExplorerPaths.isSaved(kind, 4, moved, saved))
        assertFalse(SavedExplorerPaths.isSaved(kind, 3, moved.replace("~14~", "~15~"), saved))
        assertEquals(serverHistoryKey(old), serverHistoryKey(moved))
        assertEquals(stableGalleryId(3, "webdav:$old"), stableGalleryId(3, "webdav:$moved"))
        assertNotEquals(stableGalleryId(3, "webdav:Library/Old"), stableGalleryId(3, "webdav:Library/New"))

        val library = ServerLocation("pl", "3")
        val albums = SavedExplorerPaths.encode(kind, 3, "${library.segment("Music")}/@albums")
        assertTrue(SavedExplorerPaths.isSaved(kind, 3, "${library.segment("Renamed")}/@albums", listOf(albums)))
        assertFalse(SavedExplorerPaths.isSaved(kind, 3, "${library.segment("Renamed")}/@tracks", listOf(albums)))
    }

    @Test
    fun browseHistoryIdentifiesEachLibraryAcrossItsMusicViews() {
        for (service in listOf("pl", "j", "e")) {
            val one = ServerLocation(service, "3").segment("Music")
            val two = ServerLocation(service, "4").segment("Music")
            val base = stableGalleryId(3, "webdav-browse:$one")
            assertEquals(base, stableGalleryId(3, "webdav-browse:$one/@albums"))
            assertEquals(base, stableGalleryId(3, "webdav-browse:$one/@tracks"))
            assertNotEquals(base, stableGalleryId(3, "webdav-browse:$two/@albums"))
        }
    }

    @Test
    fun folderIndexSeparatesLibrariesAndTheirVideoViewsAcrossRenames() {
        val first = ServerLocation("pl", "3")
        val second = ServerLocation("pl", "4")
        val old = first.segment("Shows")
        val renamed = first.segment("Renamed")
        assertEquals(serverLibraryIndexPath(old), serverLibraryIndexPath(renamed))
        assertEquals(serverLibraryIndexPath("$old/@episodes"), serverLibraryIndexPath("$renamed/@episodes"))
        assertNotEquals(serverLibraryIndexPath(old), serverLibraryIndexPath("$old/@episodes"))
        assertNotEquals(serverLibraryIndexPath("$old/@episodes"), serverLibraryIndexPath("${second.segment("Shows")}/@episodes"))
        assertEquals("ordinary/folder", serverLibraryIndexPath("ordinary/folder"))
    }

    @Test
    fun sourceIdentityChangesOnlyWhenServerOrAccountChanges() {
        val account = plex.copy(pathPrefix = "1", username = "User")
        assertFalse(changedCatalogBinding(account, account.copy(username = "New name", displayName = "Upstairs")))
        assertTrue(changedCatalogBinding(account, account.copy(pathPrefix = "2")))
        assertTrue(changedCatalogBinding(account, account.copy(baseUrl = linkedPlexUrl("another-server"))))
        val fin = plex.copy(baseUrl = "https://home.example/${MediaServer.Jellyfin.marker}", pathPrefix = "abc")
        assertTrue(changedCatalogBinding(fin, fin.copy(pathPrefix = "def")))
        assertTrue(changedCatalogBinding(fin, fin.copy(baseUrl = "https://other.example/${MediaServer.Jellyfin.marker}")))
    }

    @Test
    fun catalogPasswordEditsKeepTheSourceAndAccountEditsCreateANewSource() {
        for (suffix in listOf(OPDS_MARKER, MediaServer.Navidrome.marker)) {
            val source = plex.copy(baseUrl = "https://home.example/$suffix", pathPrefix = "", username = "reader")
            assertFalse(changedCatalogBinding(source, source.copy(displayName = "Upstairs")))
            assertTrue(changedCatalogBinding(source, source.copy(username = "guest")))
            assertTrue(changedCatalogBinding(source, source.copy(baseUrl = "https://other.example/$suffix")))
        }
    }

    @Test
    fun albumAndTrackIdsSurviveViewAndTitleChanges() {
        val xml = """<MediaContainer><Track title="Old" ratingKey="55" parentRatingKey="9">
            <Media container="flac"><Part key="/song"/></Media></Track></MediaContainer>"""
        val song = parsePlex(plexCatalogOrigin, xml.encodeToByteArray()).values.single()
        val first = serverAlbumTracks(3, "Artist/Album", null, listOf(song)).single()
        val second = serverAlbumTracks(3, "Music/@tracks", null, listOf(song.copy(name = "New.flac"))).single()
        assertEquals(first.progressKey, second.progressKey)
        fun info(path: String) = LocalHistory.musicAlbumInfo(LocalHistoryTarget.WebDavFile(3, path), "Album", path)
        val original = info("Artist/Album/${song.address}")
        val renamed = info("Music/@tracks/${song.copy(name = "New.flac").address}")
        assertEquals(original.gid, renamed.gid)
        assertEquals("Old.flac", LocalHistory.fileNameOfHistory(original))
        assertNotEquals(original.gid, info(ServerLocation("p", "55", album = "10").segment("Old.flac")).gid)
    }

    @Test
    fun finSavedShowAndTrackKeepTheirIdsAfterRename() = runBlocking {
        for (service in listOf(MediaServer.Jellyfin, MediaServer.Emby)) {
            val src = plex.copy(baseUrl = "https://home.example/prefix/${service.marker}", pathPrefix = "viewer")
            val items = linkedMapOf<String, CatalogItem>()
            fun add(id: String, type: String) {
                items.appendFin(src, Json.parseToJsonElement("""{"Name":"Same","Id":"$id","Type":"$type","AlbumId":"A","Container":"flac"}""").jsonObject)
            }
            add("abc", "Series")
            add("def", "Series")
            add("track", "Audio")
            val dirs = items.values.map { it.entry() }.filterIsInstance<BrowseEntryRemote.Directory>()
            assertEquals("Same", dirs.first().name)
            assertNotEquals(dirs.first().relativeName, dirs.last().relativeName)
            assertEquals("Same", dirs.first().relativeName.serverDisplayPath())
            val catalog = RemoteCatalog { _, _, url ->
                val id = url.pathSegments.last()
                assertEquals("/prefix/Users/viewer/Items/$id", url.encodedPath)
                mapOf("New" to items.values.single { it.serverItemId == id }.copy(name = "New"))
            }
            assertEquals("abc", catalog.item(src, "", "TV/${dirs.first().relativeName}").serverItemId)
            val song = catalog.item(src, "", "Library/@tracks/${items.values.last().address}")
            assertEquals("track", song.serverItemId)
            assertEquals("A", song.location?.album)
            assertEquals("track", finProgress(song, "session", 3, false)["ItemId"].toString().trim('"'))
        }
    }
}
