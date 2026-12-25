package com.hippo.ehviewer.webdav

import com.ehviewer.core.database.model.WebDavSourceEntity
import com.hippo.ehviewer.library.BrowseEntryRemote
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.LocalHistoryTarget
import com.hippo.ehviewer.library.ServerLocation
import com.hippo.ehviewer.library.serverDisplayPath
import com.hippo.ehviewer.ui.music.progressKey
import com.hippo.ehviewer.ui.music.serverAlbumTracks
import com.hippo.ehviewer.ui.player.InternalVideoSource
import com.hippo.ehviewer.ui.player.progressGid
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerIdentityTest {
    private val plex = WebDavSourceEntity(id = 3, baseUrl = linkedPlexUrl("test"), displayName = "Home", addedAt = 0)

    @Test
    fun renamedEpisodeResolvesByIdAndCannotOpenReplacement() = runBlocking {
        var id = 17
        val catalog = OpdsCatalog { _, _, url ->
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
            val catalog = OpdsCatalog { _, _, url ->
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
