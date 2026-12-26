package com.hippo.ehviewer.webdav

import com.ehviewer.core.database.model.WebDavSourceEntity
import com.hippo.ehviewer.library.HistoryThumbKey
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.LocalHistoryTarget
import com.hippo.ehviewer.library.ServerLocation
import com.hippo.ehviewer.ui.player.InternalVideoSource
import com.hippo.ehviewer.ui.player.progressGid
import com.hippo.ehviewer.ui.screen.recentBrowseEntries
import com.hippo.ehviewer.ui.screen.remoteBrowseHistoryGids
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServerHistoryTest {
    @Test
    fun episodeListingUsesSameSeasonAndProgressIdsFromLibraryAndSeason() {
        val xml = """
            <MediaContainer>
              <Video type="episode" title="Pilot" ratingKey="30" parentRatingKey="20" parentTitle="Season 1"
                grandparentRatingKey="10" grandparentTitle="Series" lastViewedAt="1700000000" viewOffset="12400">
                <Media><Part key="/library/parts/50/file.mkv"/></Media>
              </Video>
            </MediaContainer>
        """
        val item = parsePlex(plexCatalogOrigin, xml.encodeToByteArray()).values.single()
        val library = ServerLocation("pl", "1").segment("TV")
        val show = "$library/" + ServerLocation("p", "10").segment("Series")
        val season = "$show/" + ServerLocation("p", "20").segment("Season 1")
        for (dir in listOf(library, show, season)) {
            val row = requireNotNull(listingVideo(dir, item))
            assertEquals("$season/${item.address}", row.fileName)
            assertEquals(12400L, row.plexMetadata?.viewOffsetMs)
            assertEquals(1700000000000L, row.plexMetadata?.lastViewedAtMs)
        }
    }

    @Test
    fun navidromeBookmarkUsesThePlayerAlbumAndTrackIds() {
        val response = Json.parseToJsonElement(
            """
            {"bookmarks":{"bookmark":[{"position":45678,"changed":"2023-11-14T22:13:20Z",
              "entry":{"title":"Song","id":"song-2","album":"Record","albumId":"album-1","suffix":"flac"}}]}}
            """,
        ).jsonObject
        val row = parseNavidromeBookmarks(plexCatalogOrigin, response).single()
        val progress = requireNotNull(albumProgress(5, "albums", row.track, row.title, row.playedAt))
        assertEquals(45678L, progress.position)
        assertEquals(1700000000000L, progress.playedAt)
        assertEquals("n:song-2:0", progress.trackKey)
        val path = "library/" + ServerLocation("n", "different", album = "album-1").segment("Other.flac")
        assertEquals(LocalHistory.musicAlbumInfo(LocalHistoryTarget.WebDavFile(5, path), "Record", "album:Record").gid, progress.info.gid)
    }

    @Test
    fun groupedLibrariesRequestRecentChildrenAndKeepTheTrackOffset() = runBlocking {
        val source = WebDavSourceEntity(3, "Test", linkedPlexUrl("server"), addedAt = 0)
        val imported = mutableMapOf<String, Collection<CatalogItem>>()
        val catalog = RemoteCatalog(onListing = { _, path, items -> imported[path] = items }) { _, _, url ->
            val body = if (url.encodedPath == "/library/sections") {
                """<Directory key="1" type="show" title="TV"/><Directory key="2" type="artist" title="Music"/>"""
            } else {
                assertEquals("lastViewedAt:desc", url.queryParameter("sort"))
                when (url.queryParameter("type")) {
                    "4" -> """<Video type="episode" ratingKey="3" title="Pilot"><Media><Part key="/pilot.mkv"/></Media></Video>"""
                    "10" ->
                        """
                        <Track ratingKey="4" parentRatingKey="5" title="Song" parentTitle="Album" viewOffset="8900">
                          <Media container="flac"><Part key="/song.flac"/></Media>
                        </Track>
                    """
                    else -> error(url.toString())
                }
            }
            parsePlex(url, "<MediaContainer>$body</MediaContainer>".encodeToByteArray())
        }
        val libraries = catalog.list(source, "", "", false)
        libraries.forEach { catalog.recentLibraryProgress(source, "", it.address) }
        assertEquals("3", imported.getValue(libraries.first().address).single().location?.id)
        val music = libraries.last().address + "/@tracks"
        val track = imported.getValue(music).single()
        val row = requireNotNull(albumProgress(source.id, music, track, "Album", 0))
        assertEquals("p:4:0", row.trackKey)
        assertEquals(8900L, row.position)
    }

    @Test
    fun manualHistoryRequestsOneHundredDistinctItemsPerServer() = runBlocking {
        val catalog = RemoteCatalog { _, _, url ->
            assertEquals("/hubs/continueWatching", url.encodedPath)
            assertEquals("100", url.queryParameter("count"))
            val xml = buildString {
                append("<MediaContainer>")
                for (id in listOf(1) + (1..105)) {
                    append("""<Video ratingKey="$id" title="Movie $id" lastViewedAt="1750000000" viewOffset="12345"><Media><Part key="/$id.mkv"/></Media></Video>""")
                }
                append("</MediaContainer>")
            }
            parsePlex(url, xml.encodeToByteArray())
        }
        for (id in 1L..2L) {
            val source = WebDavSourceEntity(id, "Test", linkedPlexUrl("server$id"), addedAt = 0)
            val rows = catalog.historyVideos(source, "")
            assertEquals(100, rows.size)
            assertEquals(rows, catalog.cachedRootEntries(source, listOf(null))[null])
            assertEquals("100", ServerLocation.parse(rows.last().fileName)?.id)
            val first = rows.first()
            assertEquals(1750000000000L, first.plexMetadata?.lastViewedAtMs)
            assertEquals(12345L, first.plexMetadata?.viewOffsetMs)
            val info = LocalHistory.webDavFileInfo(id, first.fileName, first.name, null, true)
            assertEquals(LocalHistoryTarget.WebDavFile(id, first.fileName), LocalHistory.parse(info))
            val original = InternalVideoSource.WebDav(id, "Films/" + ServerLocation("p", "1").segment("Original.mkv"))
            assertEquals(original.progressGid(), info.gid)

            val latest = InternalVideoSource.WebDav(id, "Films/" + ServerLocation("p", "3").segment("Renamed.mkv"))
            val differentSource = InternalVideoSource.WebDav(id + 2, "Films/" + ServerLocation("p", "2").segment("Other.mkv"))
            val history = mapOf(info.gid to 10L, latest.progressGid() to 20L, differentSource.progressGid() to 30L)
            val watching = recentBrowseEntries(rows, history, { remoteBrowseHistoryGids(it, id, "", smb = false) }, { it.name })
            assertEquals(listOf("3", "1"), watching.map { ServerLocation.parse(it.fileName)?.id })
        }
    }

    @Test
    fun plexHistoryKeepsSectionAndParentIds() = runBlocking {
        val catalog = RemoteCatalog { _, _, url ->
            val xml = when (url.encodedPath) {
                "/library/sections" ->
                    """
                    <Directory key="9" title="Shows" type="show"/>
                    <Directory key="10" title="Other Shows" type="show"/>
                """
                "/hubs/continueWatching" ->
                    """
                    <Video ratingKey="87" title="Episode" type="episode" librarySectionID="10" grandparentRatingKey="41"
                        grandparentTitle="Show" parentRatingKey="42" parentTitle="Season 1"><Media><Part key="/87.mkv"/></Media></Video>
                """
                else -> error("Unexpected path ${url.encodedPath}")
            }
            parsePlex(url, "<MediaContainer>$xml</MediaContainer>".encodeToByteArray())
        }
        val source = WebDavSourceEntity(1, "Test", linkedPlexUrl("server"), addedAt = 0)
        val row = catalog.historyVideos(source, "").single()
        assertEquals(listOf("10", "41", "42", "87"), row.fileName.split('/').map { ServerLocation.parse(it)?.id })
    }

    @Test
    fun episodeCanResolveItsSeasonFromAHubPath() = runBlocking {
        val catalog = RemoteCatalog { _, _, url ->
            val xml = when (url.encodedPath) {
                "/library/sections" -> """<Directory key="10" title="Shows" type="show"/>"""
                "/library/metadata/87" ->
                    """
                    <Video ratingKey="87" title="Episode" type="episode" librarySectionID="10" grandparentRatingKey="41"
                        grandparentTitle="Show" parentRatingKey="42" parentTitle="Season 1"><Media><Part key="/87.mkv"/></Media></Video>
                """
                else -> error("Unexpected path ${url.encodedPath}")
            }
            parsePlex(url, "<MediaContainer>$xml</MediaContainer>".encodeToByteArray())
        }
        val source = WebDavSourceEntity(1, "Test", linkedPlexUrl("server"), addedAt = 0)
        val episode = "Continue Watching/${ServerLocation("p", "87").segment("Episode.mkv")}"
        val season = requireNotNull(catalog.seasonPathForEpisode(source, "", episode))
        assertEquals(listOf("10", "41", "42"), season.split('/').map { ServerLocation.parse(it)?.id })
    }

    @Test
    fun finHistoryUsesUserResumeFeedAndConvertsTicks() = runBlocking {
        for (type in listOf(MediaServer.Jellyfin, MediaServer.Emby)) {
            val source = WebDavSourceEntity(9, "Test", "https://server.example/proxy/${type.marker}", pathPrefix = "viewer", addedAt = 0)
            val catalog = RemoteCatalog { server, _, url ->
                assertEquals("/proxy/Users/viewer/Items/Resume", url.encodedPath)
                assertEquals("Video", url.queryParameter("MediaTypes"))
                val json = """{"Id":"ab12","Type":"Movie","Name":"Film","MediaSources":[{"Id":"src","Container":"mkv"}],
                    "UserData":{"PlaybackPositionTicks":420000000,"LastPlayedDate":"2025-01-01T00:00:00Z"}}"""
                linkedMapOf<String, CatalogItem>().apply { appendFin(server, Json.parseToJsonElement(json).jsonObject) }
            }
            val row = catalog.historyVideos(source, "").single()
            assertEquals(42000L, row.plexMetadata?.viewOffsetMs)
            assertEquals(1735689600000L, row.plexMetadata?.lastViewedAtMs)
            assertEquals("ab12", ServerLocation.parse(row.fileName)?.id)
        }
    }

    @Test
    fun postersShareAnItemIdentityAcrossViewsButOrdinaryFilesKeepTheirPaths() {
        val item = ServerLocation("p", "23")
        val path = "Movies/" + item.segment("Name.mp4")
        val other = "Continue Watching/" + item.segment("New.mp4")
        assertEquals(serverPosterIdentity(HistoryThumbKey.plexPosterPath(path)), serverPosterIdentity(HistoryThumbKey.plexPosterPath(other)))
        assertEquals(path, serverPosterIdentity(path))
        assertEquals(InternalVideoSource.WebDav(5, path), HistoryThumbKey.serverPosterTarget(HistoryThumbKey.plexPoster(5, path)))
        assertNull(HistoryThumbKey.serverPosterTarget(HistoryThumbKey.plexPoster(5, "regular/movie.mp4")))
        assertNull(HistoryThumbKey.serverPosterTarget(HistoryThumbKey.webdav(5, path)))
    }
}
