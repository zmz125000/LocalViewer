package com.hippo.ehviewer.webdav

import com.ehviewer.core.database.model.WebDavSourceEntity
import com.hippo.ehviewer.library.BrowseEntryRemote
import com.hippo.ehviewer.library.MediaLibrary
import com.hippo.ehviewer.library.ServerLocation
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
            val catalog = RemoteCatalog { _, _, url ->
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
                        listOf("movies", "tvshows", "music", "musicvideos", "homevideos", "books").forEachIndexed { index, kind ->
                            val name = if (kind == "music") "Songs" else kind
                            appendFin(src, Json.parseToJsonElement("""{"Id":"${index + 1}","Name":"$name","Type":"CollectionFolder","CollectionType":"$kind"}""").jsonObject)
                        }
                    }
                }
            }
            val roots = catalog.list(src, "", "", false).map { it.entry() as BrowseEntryRemote.Directory }
            val expectedLibraries = if (src.isPlex) MediaLibrary.entries - MediaLibrary.Book else MediaLibrary.entries
            assertEquals(expectedLibraries, roots.mapNotNull { it.library })
            assertTrue(roots.filter { it.library != null }.none { it.coverFileName != null })
            for (view in src.musicViews()) {
                val parts = view.path("Songs")
                assertEquals(view, ServerMusicView.forPath(parts))
                catalog.invalidate(src)
                val url = catalog.item(src, "", parts.joinToString("/")).url
                if (src.isPlex) {
                    if (view == ServerMusicView.Playlists) {
                        assertEquals("/playlists", url.encodedPath)
                        assertEquals("audio", url.queryParameter("playlistType"))
                    } else {
                        assertEquals("/library/sections/3/all", url.encodedPath)
                        assertEquals(
                            mapOf(ServerMusicView.Albums to "9", ServerMusicView.Genres to "9", ServerMusicView.Tracks to "10")[view],
                            url.queryParameter("type"),
                        )
                    }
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
    fun libraryEpisodesUseServerIdsAndOpenAfterCatalogCacheClears() = runBlocking {
        for (service in listOf(MediaServer.Plex, MediaServer.Jellyfin, MediaServer.Emby)) {
            val src = source(service)
            var recentOnly = false
            val catalog = RemoteCatalog { _, _, url ->
                if (src.isPlex) {
                    val xml = when (url.encodedPath) {
                        "/library/sections" -> """<Directory key="1" title="Shows" type="show"/>"""
                        "/library/sections/1/all" -> {
                            assertEquals("4", url.queryParameter("type"))
                            assertEquals(if (recentOnly) "addedAt:desc" else null, url.queryParameter("sort"))
                            plexEpisode
                        }
                        "/library/metadata/4" -> plexEpisode
                        else -> error("Unexpected path ${url.encodedPath}")
                    }
                    parsePlex(url, "<MediaContainer>$xml</MediaContainer>".encodeToByteArray())
                } else {
                    val json = when (url.encodedPath) {
                        "/base/Users/user/Views" -> """{"Id":"1","Name":"Shows","Type":"UserView","CollectionType":"tvshows"}"""
                        "/base/Users/user/Items" -> {
                            assertEquals("1", url.queryParameter("ParentId"))
                            assertEquals("Episode", url.queryParameter("IncludeItemTypes"))
                            assertEquals("true", url.queryParameter("Recursive"))
                            assertEquals(if (recentOnly) "DateCreated" else "ParentIndexNumber,IndexNumber", url.queryParameter("SortBy"))
                            assertEquals(if (recentOnly) "Descending" else null, url.queryParameter("SortOrder"))
                            finEpisode
                        }
                        "/base/Users/user/Items/4" -> finEpisode
                        else -> error("Unexpected path ${url.encodedPath}")
                    }
                    linkedMapOf<String, CatalogItem>().apply {
                        appendFin(src, Json.parseToJsonElement(json).jsonObject)
                    }
                }
            }
            val library = catalog.list(src, "", "", false).single().address
            val episode = catalog.libraryEpisodes(src, "", library, refresh = false).single()
            assertEquals(listOf("2", "3", "4"), episode.fileName.split('/').map { ServerLocation.parse(it)?.id })
            assertEquals("2024-05-02", episode.plexMetadata?.releaseDate)
            assertEquals(listOf("Drama"), episode.plexMetadata?.genres)
            recentOnly = true
            assertEquals(listOf(episode), catalog.libraryEpisodes(src, "", library, refresh = true, recentOnly = true))
            catalog.invalidate(src)
            val url = catalog.readUrl(src, "", "$library/${episode.fileName}")
            if (src.isPlex) {
                assertEquals("/library/parts/8/file.mp4", url.toHttpUrl().encodedPath)
            } else {
                assertEquals("/base/Videos/4/stream", url.toHttpUrl().encodedPath)
            }
        }
    }

    private val plexEpisode = """
        <Video ratingKey="4" parentRatingKey="3" grandparentRatingKey="2" title="Pilot" type="episode"
            parentTitle="Season 1" grandparentTitle="Show" parentIndex="1" index="1" originallyAvailableAt="2024-05-02">
            <Genre tag="Drama"/>
            <Media container="mp4"><Part id="8" key="/library/parts/8/file.mp4"/></Media>
        </Video>
    """.trimIndent()

    private val finEpisode = """
        {"Id":"4","Name":"Pilot","Type":"Episode","SeriesId":"2","SeasonId":"3","SeriesName":"Show",
        "SeasonName":"Season 1","ParentIndexNumber":1,"IndexNumber":1,"PremiereDate":"2024-05-02T00:00:00Z",
        "Container":"mp4","Genres":["Drama"]}
    """.trimIndent()

    @Test
    fun photosUseImageEntriesAndServerPaths() {
        val xml = """<MediaContainer><Photo title="Beach"><Media container="jpg"><Part key="/library/parts/5/image.jpg" size="123"/></Media></Photo></MediaContainer>"""
        val photo = parsePlex("https://plex.tv/library/sections/5/all".toHttpUrl(), xml.encodeToByteArray()).getValue("Beach.jpg")
        assertEquals("/library/parts/5/image.jpg", photo.url.encodedPath)
        assertTrue(photo.entry() is BrowseEntryRemote.RegularFile)
        for (service in listOf(MediaServer.Jellyfin, MediaServer.Emby)) {
            val src = source(service)
            val items = linkedMapOf<String, CatalogItem>()
            items.appendFin(
                src,
                Json.parseToJsonElement(
                    """{"Type":"Photo","Name":"Beach","Id":"7","Path":"/images/Beach.png","ImageTags":{"Primary":"tag1"},"DateCreated":"2024-06-20T07:02:45Z"}""",
                ).jsonObject,
            )
            items.appendFin(
                src,
                Json.parseToJsonElement("""{"Type":"PhotoAlbum","Name":"Camera","Id":"8","IsFolder":true}""").jsonObject,
            )
            items.appendFin(
                src,
                Json.parseToJsonElement("""{"Type":"Folder","Name":"DCIM","Id":"9","IsFolder":true}""").jsonObject,
            )
            items.appendFin(
                src,
                Json.parseToJsonElement(
                    """{"Type":"Book","Name":"Algorithms","Id":"10","Path":"M:\\Books\\Algorithms.pdf","DateCreated":"2026-09-25T08:46:49Z"}""",
                ).jsonObject,
            )
            val finPhoto = items.getValue("Beach.png")
            val expectedPhotoPath = if (service == MediaServer.Emby) "/base/Items/7/File" else "/base/Items/7/Images/Primary"
            assertEquals(expectedPhotoPath, finPhoto.url.encodedPath)
            assertEquals("/base/Items/7/Images/Primary", finPhoto.poster?.encodedPath)
            assertEquals("600", finPhoto.poster?.queryParameter("maxWidth"))
            assertTrue(finPhoto.modified > 0L)
            val album = items.getValue("Camera")
            assertTrue(album.folder)
            assertEquals(null, album.plexKind)
            val folder = items.getValue("DCIM")
            assertTrue(folder.folder)
            assertEquals(null, folder.plexKind)
            val book = items.getValue("Algorithms.pdf")
            assertEquals("/base/Items/10/File", book.url.encodedPath)
            assertTrue(book.entry() is BrowseEntryRemote.ArchiveGallery)
            assertEquals(book.address, (book.entry() as BrowseEntryRemote.ArchiveGallery).fileName)
        }
    }

    @Test
    fun alternateViewsResolveFilesAfterCacheClearAndPreserveOldAlbumPaths() = runBlocking {
        for (service in listOf(MediaServer.Jellyfin, MediaServer.Emby)) {
            val src = source(service)
            val catalog = RemoteCatalog { server, _, url ->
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
