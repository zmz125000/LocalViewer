package com.hippo.ehviewer.webdav

import com.ehviewer.core.database.model.WebDavSourceEntity
import com.hippo.ehviewer.library.BrowseEntryRemote
import com.hippo.ehviewer.library.MediaLibrary
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerLibraryTest {
    private fun source(service: MediaServer) = WebDavSourceEntity(
        displayName = "Test",
        baseUrl = if (service == MediaServer.Plex) linkedPlexUrl("test") else "https://test.example/base/${service.marker}",
        pathPrefix = "user",
        addedAt = 0,
    )

    @Test
    fun rootKindsAndMusicViewsAreSharedAcrossServices() = runBlocking {
        for (service in listOf(MediaServer.Plex, MediaServer.Jellyfin, MediaServer.Emby)) {
            val src = source(service)
            val catalog = OpdsCatalog { _, _, url ->
                if (src.isPlex) {
                    assertEquals("/library/sections", url.encodedPath)
                    val xml = """<MediaContainer>
                        <Directory key="1" title="Films" type="movie"/>
                        <Directory key="2" title="Shows" type="show"/>
                        <Directory key="3" title="Songs" type="artist"/>
                        <Directory key="4" title="Clips" type="movie" agent="com.plexapp.agents.personalmedia"/>
                        <Directory key="5" title="Pictures" type="photo"/>
                    </MediaContainer>"""
                    parsePlex(url, xml.encodeToByteArray())
                } else {
                    assertEquals("/base/Users/user/Views", url.encodedPath)
                    linkedMapOf<String, CatalogItem>().apply {
                        listOf("movies", "tvshows", "music", "homevideos", "photos").forEachIndexed { index, kind ->
                            val name = if (kind == "music") "Songs" else kind
                            appendFin(src, Json.parseToJsonElement("""{"Id":"${index + 1}","Name":"$name","Type":"CollectionFolder","CollectionType":"$kind"}""").jsonObject)
                        }
                    }
                }
            }
            val roots = catalog.list(src, "", "", false).map { it.entry() as BrowseEntryRemote.Directory }
            assertEquals(MediaLibrary.entries, roots.mapNotNull { it.library })
            assertTrue(roots.filter { it.library != null }.none { it.coverFileName != null })
            for (view in ServerMusicView.entries) {
                val parts = view.path("Songs")
                assertEquals(view, ServerMusicView.forPath(parts))
                catalog.invalidate(src)
                val url = catalog.item(src, "", parts.joinToString("/")).url
                if (src.isPlex) {
                    assertEquals("/library/sections/3/all", url.encodedPath)
                    assertEquals(mapOf(ServerMusicView.Albums to "9", ServerMusicView.Tracks to "10")[view], url.queryParameter("type"))
                } else {
                    assertEquals("3", url.queryParameter("ParentId"))
                    if (view == ServerMusicView.Artists) {
                        assertEquals("/base/Artists/AlbumArtists", url.encodedPath)
                        assertEquals("user", url.queryParameter("UserId"))
                    } else {
                        assertEquals("/base/Users/user/Items", url.encodedPath)
                        assertEquals(if (view == ServerMusicView.Albums) "MusicAlbum" else "Audio", url.queryParameter("IncludeItemTypes"))
                        assertEquals("true", url.queryParameter("Recursive"))
                    }
                }
            }
        }
    }

    @Test
    fun photosUseImageEntriesAndServerPaths() {
        val xml = """<MediaContainer><Photo title="Beach"><Media container="jpg"><Part key="/library/parts/5/image.jpg" size="123"/></Media></Photo></MediaContainer>"""
        val photo = parsePlex("https://plex.tv/library/sections/5/all".toHttpUrl(), xml.encodeToByteArray()).getValue("Beach.jpg")
        assertEquals("/library/parts/5/image.jpg", photo.url.encodedPath)
        assertTrue(photo.entry() is BrowseEntryRemote.RegularFile)
        for (service in listOf(MediaServer.Jellyfin, MediaServer.Emby)) {
            val items = linkedMapOf<String, CatalogItem>()
            items.appendFin(source(service), Json.parseToJsonElement("""{"Type":"Photo","Name":"Beach","Id":"7","Path":"/images/Beach.png"}""").jsonObject)
            assertEquals("/base/Items/7/Images/Primary", items.getValue("Beach.png").url.encodedPath)
        }
    }

    @Test
    fun alternateViewsResolveFilesAfterCacheClearAndPreserveOldAlbumPaths() = runBlocking {
        for (service in listOf(MediaServer.Jellyfin, MediaServer.Emby)) {
            val src = source(service)
            val catalog = OpdsCatalog { server, _, url ->
                val json = when {
                    url.encodedPath.endsWith("/Views") -> """{"Id":"1","Name":"Audio","Type":"UserView","CollectionType":"music"}"""
                    url.encodedPath.endsWith("/AlbumArtists") -> """{"Id":"2","Name":"Band","Type":"MusicArtist"}"""
                    url.queryParameter("IncludeItemTypes") == "MusicAlbum" -> """{"Id":"3","Name":"Record","Type":"MusicAlbum"}"""
                    else -> """{"Id":"4","Name":"Song","Type":"Audio","Container":"flac"}"""
                }
                linkedMapOf<String, CatalogItem>().apply { appendFin(server, Json.parseToJsonElement(json).jsonObject, url.queryParameter("ParentId")) }
            }
            val artist = catalog.item(src, "", "Audio/Band")
            assertEquals("1", artist.url.queryParameter("ParentId"))
            assertEquals("2", artist.url.queryParameter("ArtistIds"))
            for (path in listOf("Audio/Band/Record", "Audio/Record", "Audio/@albums/Record", "Audio/@tracks")) {
                catalog.invalidate(src)
                assertEquals("https://test.example/base/Audio/4/stream?Static=true&MediaSourceId=4", catalog.readUrl(src, "", "$path/Song.flac"))
            }
        }
    }
}
