package com.hippo.ehviewer.webdav

import com.ehviewer.core.database.model.WebDavSourceEntity
import com.hippo.ehviewer.library.BrowseEntryRemote
import com.hippo.ehviewer.library.FolderSearch
import com.hippo.ehviewer.library.PlexKind
import com.hippo.ehviewer.library.serverDisplayPath
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaServerTest {
    private fun source(type: MediaServer) = WebDavSourceEntity(
        baseUrl = "https://media.example/proxy/${type.marker}",
        pathPrefix = "viewer",
        displayName = "Home",
        addedAt = 0,
    )

    private val episode = Json.parseToJsonElement(
        """{"Id":"ab12","Name":"Pilot","PremiereDate":"2022-03-04T00:00:00Z","Type":"Episode","SeriesName":"Series","SeasonId":"s2",
            "ParentIndexNumber":2,"IndexNumber":3,"ImageTags":{"Primary":"tag"},"RunTimeTicks":900000000,
            "UserData":{"PlaybackPositionTicks":420000000},"MediaSources":[{"Id":"src","Path":"/library/Archive/Real.Pilot.mkv","Container":"mkv","Size":12345,
            "MediaStreams":[{"Type":"Video","Codec":"hevc","Height":1080},{"Type":"Audio","Codec":"aac"},
            {"Type":"Subtitle","IsExternal":true,"Codec":"srt","Index":2}]}]}""",
    ).jsonObject

    @Test
    fun directPlayAndResumeUseSameServerAndStableIds() = runBlocking {
        for (type in listOf(MediaServer.Jellyfin, MediaServer.Emby)) {
            val src = source(type)
            assertTrue(src.isMediaServer && src.isCatalog && !src.isPlex)
            assertEquals(src.baseUrl, WebDavClient.normalizeBaseUrl(src.baseUrl))
            val catalog = RemoteCatalog { server, _, url ->
                assertEquals("media.example", url.host)
                assertTrue(url.encodedPath.startsWith("/proxy/Users/viewer/"))
                linkedMapOf<String, CatalogItem>().apply { appendFin(server, episode) }
            }
            val file = catalog.list(src, "secret", PLEX_CONTINUE_WATCHING, true).single()
            assertEquals("ab12-0/S02E03 Pilot.mkv", file.fileName)
            assertEquals(PlexKind.Episode, file.plexKind)
            assertEquals("2022-03-04", file.plexMetadata?.releaseDate)
            val child = catalog.children(src, "secret", PLEX_CONTINUE_WATCHING).single()
            assertTrue(FolderSearch.matchesChild(child, "real.*"))
            assertTrue(FolderSearch.matchesChild(child, "archive/real"))
            val hit = FolderSearch.hitFromChild(file.fileName, child, false) as BrowseEntryRemote.VideoFile
            assertEquals(PlexKind.Episode, hit.plexKind)
            assertEquals(file.plexMetadata, hit.plexMetadata)
            assertEquals(file.fileName, hit.fileName)
            assertEquals("HEVC", file.plexMetadata?.videoCodec)
            assertEquals(90000L, file.plexMetadata?.durationMs)
            assertEquals(12345L, file.size)
            val path = "$PLEX_CONTINUE_WATCHING/${file.fileName}"
            catalog.invalidate(src)
            assertEquals(42000, catalog.plexResumePosition(src, "secret", path))
            assertEquals("https://media.example/proxy/Videos/ab12/stream?Static=true&MediaSourceId=src", catalog.readUrl(src, "secret", path))
            assertEquals("/proxy/Videos/ab12/src/Subtitles/2/Stream.srt", catalog.plexSubtitles(src, "secret", path).single().url.encodedPath)
            assertTrue(catalog.readUrl(src, "secret", "$path/$POSTER").contains("/Items/ab12/Images/Primary"))
            val body = finProgress(file, "session", 42000L, true)
            assertEquals("420000000", body["PositionTicks"].toString())
            assertEquals("true", body["IsPaused"].toString())
        }
    }

    @Test
    fun plexTimelineUsesMillisecondsAndNoUrlCredentials() {
        val url = plexTimeline(123, 42000, 90000, "paused")
        assertEquals("/:/timeline", url.encodedPath)
        assertEquals("/library/metadata/123", url.queryParameter("key"))
        assertEquals("42000", url.queryParameter("time"))
        assertEquals("paused", url.queryParameter("state"))
        assertEquals(null, url.queryParameter("X-Plex-Token"))
    }

    @Test
    fun rejectsUnsafeEndpointsAndItemIds() {
        for (url in listOf("ftp://example.org", "https://a:b@example.org", "https://example.org/?token=a", "https://example.org/#frag")) {
            assertTrue(runCatching { finBase(url) }.isFailure)
        }
        val entries = linkedMapOf<String, CatalogItem>()
        entries.appendFin(source(MediaServer.Emby), Json.parseToJsonElement("""{"Id":"../evil","Type":"Movie"}""").jsonObject)
        assertTrue(entries.isEmpty())
    }

    @Test
    fun syncRequiresExplicitConsentAndBothHistorySettings() {
        for (flags in 0..7) {
            assertEquals(flags == 7, allowMediaSync(flags and 1 != 0, flags and 2 != 0, flags and 4 != 0))
        }
    }

    @Test
    fun seasonAndEpisodeViewsShareTheSamePath() = runBlocking {
        val src = source(MediaServer.Jellyfin)
        val catalog = RemoteCatalog { server, _, url ->
            val data = when (url.queryParameter("ParentId")) {
                null -> """{"Id":"series","Name":"Shows","Type":"CollectionFolder"}"""
                "series" -> """{"Id":"show","Name":"Series","Type":"Series","MediaSources":null}"""
                "show" -> if (url.queryParameter("Recursive") == "true") {
                    episode.toString()
                } else {
                    """{"Id":"s2","Name":"Season 2","Type":"Season"}"""
                }
                else -> error("Unexpected endpoint")
            }
            linkedMapOf<String, CatalogItem>().apply { appendFin(server, Json.parseToJsonElement(data).jsonObject) }
        }
        val entries = requireNotNull(catalog.seriesEpisodes(src, "secret", "Shows/Series"))
        assertEquals("Season 2/S02E03 Pilot.mkv", entries.single().fileName.serverDisplayPath())
        assertEquals("S02E03 Pilot.mkv", catalog.list(src, "secret", "Shows/Series/" + entries.single().fileName.substringBeforeLast('/'), false).single().name)
    }

    @Test
    fun explicitMediaHttpStaysWithTheSavedOrigin() = runBlocking {
        val url = "http://192.168.1.8:8096/media/"
        assertEquals("https", finBase("192.168.1.8:8096/media/").scheme)
        val root = finBase(url)
        val saved = source(MediaServer.Jellyfin).copy(baseUrl = url + MediaServer.Jellyfin.marker)
        assertEquals(root, saved.finRoot)
        assertEquals("http", saved.finItems("123").scheme)
        assertEquals(root, saved.copy(baseUrl = url + MediaServer.Emby.marker).finRoot)
        assertTrue(runCatching { finBase("http://user:pw@host/") }.isFailure)
        assertTrue(runCatching { finRequest(root, root.resolve("http://other.example/")!!, "secret") }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun editorDefaultsOnlyMissingHttpPorts() {
        assertEquals("http://host:8096/media/", finBase("http://host/media", defaultHttpPort = 8096).toString())
        assertEquals("http://[::1]:8096/", finBase("http://[::1]", defaultHttpPort = 8096).toString())
        assertEquals(80, finBase("http://host:80", defaultHttpPort = 8096).port)
        assertEquals(8888, finBase("http://[::1]:8888", defaultHttpPort = 8096).port)
        assertEquals(443, finBase("https://host", defaultHttpPort = 8096).port)
    }

    @Test
    fun newlyAddedUsesRecursiveLibraryQueryAndEpisodeIdentity() = runBlocking {
        for (type in listOf(MediaServer.Jellyfin, MediaServer.Emby)) {
            val src = source(type)
            val catalog = RemoteCatalog { server, _, url ->
                val row = if (url.encodedPath.endsWith("/Views")) {
                    Json.parseToJsonElement("""{"Id":"tv","Name":"Shows","Type":"CollectionFolder","CollectionType":"tvshows"}""").jsonObject
                } else {
                    assertEquals("/proxy/Users/viewer/Items", url.encodedPath)
                    assertEquals("tv", url.queryParameter("ParentId"))
                    assertEquals("DateCreated", url.queryParameter("SortBy"))
                    assertEquals("Descending", url.queryParameter("SortOrder"))
                    assertEquals("true", url.queryParameter("Recursive"))
                    episode
                }
                linkedMapOf<String, CatalogItem>().apply { appendFin(server, row) }
            }
            val library = catalog.list(src, "", "", false).single()
            val video = catalog.rootVideos(src, "", library.address).single()
            assertEquals("ab12", catalog.item(src, "", video.fileName).serverItemId)
        }
    }
}
