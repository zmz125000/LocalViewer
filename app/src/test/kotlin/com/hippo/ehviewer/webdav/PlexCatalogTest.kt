package com.hippo.ehviewer.webdav

import com.ehviewer.core.database.model.WebDavSourceEntity
import com.hippo.ehviewer.library.BrowseEntryRemote
import com.hippo.ehviewer.library.CatalogCaption
import com.hippo.ehviewer.library.DirPresence
import com.hippo.ehviewer.library.PlexKind
import com.hippo.ehviewer.library.PlexMetadata
import com.hippo.ehviewer.library.ServerItemRelations
import com.hippo.ehviewer.library.serverDisplayPath
import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlexCatalogTest {
    private val server = "http://localhost:32400"
    private val source = WebDavSourceEntity(baseUrl = linkedPlexUrl("server-id"), displayName = "Test", addedAt = 0)

    @Test
    fun rootFeedUpdatesLibraryEpisodeAndItsParentsWithoutReplacingTheirPaths() {
        val episode = BrowseEntryRemote.VideoFile(
            "Episode",
            fileName = "~lv1~p~42~0~~Old name.mkv",
            plexMetadata = PlexMetadata(synopsis = "Episode summary", lastViewedAtMs = 50, videoCodec = "hevc"),
        )
        fun folder(id: String, name: String) = BrowseEntryRemote.Directory(
            name,
            relativeName = "~lv1~p~$id~0~~$name",
            hasVideo = true,
            hasGallery = false,
            presence = DirPresence.Navigable,
        )
        val show = folder("6", "Show")
        val season = folder("7", "Season")
        val fresh = BrowseEntryRemote.VideoFile(
            "New name",
            fileName = "@continue-watching/~lv1~p~42~0~~New name.mkv",
            plexMetadata = PlexMetadata(videoTitle = "New title", lastViewedAtMs = 200, viewOffsetMs = 80, audioCodec = "opus"),
            caption = CatalogCaption("New name", "", movie = true, relations = ServerItemRelations(showId = "6", seasonId = "7")),
        )

        val rows = listOf(episode, show, season).withServerFeedMetadata(listOf(listOf(fresh)))
        val updated = rows.first() as BrowseEntryRemote.VideoFile
        assertEquals(episode.fileName, updated.fileName)
        assertEquals(PlexMetadata(synopsis = "Episode summary", videoTitle = "New title", lastViewedAtMs = 200, viewOffsetMs = 80, videoCodec = "hevc", audioCodec = "opus"), updated.plexMetadata)
        assertEquals(listOf(200L, 200L), rows.filterIsInstance<BrowseEntryRemote.Directory>().map { it.plexMetadata?.lastViewedAtMs })
    }

    @Test
    fun playableContinueRowWithNoTimestampFetchesMetadataAndKeepsHubProgress() = runBlocking {
        val hub = """<MediaContainer><Video ratingKey="42" title="Film" viewOffset="5000">
            <Media><Part key="/library/parts/40/film.mkv"/></Media></Video></MediaContainer>"""
        val item = plexContinuePage(plexContinueWatchingUrl, hub.encodeToByteArray()) { details ->
            assertEquals("/library/metadata/42", details.encodedPath)
            """<MediaContainer><Video ratingKey="42" title="Film" summary="Film synopsis" lastViewedAt="100" viewOffset="4000">
                <Media videoCodec="hevc"><Part key="/library/parts/40/film.mkv"/></Media>
                </Video></MediaContainer>""".encodeToByteArray()
        }.values.single()
        assertEquals(100_000L, item.plexMetadata?.lastViewedAtMs)
        assertEquals(5_000L, item.plexMetadata?.viewOffsetMs)
        assertEquals("Film synopsis", item.plexMetadata?.synopsis)
        assertEquals("Film", item.plexMetadata?.videoTitle)
        assertEquals("HEVC", item.plexMetadata?.videoCodec)
    }

    @Test
    fun missingMetadataDoesNotHidePlayableContinueRows() = runBlocking {
        val xml = """<MediaContainer><Video ratingKey="7"/>
            <Video ratingKey="42" title="Film"><Media><Part key="/film.mkv"/></Media></Video></MediaContainer>"""
        val items = plexContinuePage(plexContinueWatchingUrl, xml.encodeToByteArray()) { throw IOException("404") }
        assertEquals(42L, items.values.single().plexRatingKey)
    }

    @Test
    fun continueWatchingResolvesSparseHubInPlaybackOrder() = runBlocking {
        val hub = """<MediaContainer>
            <Hub hubIdentifier="home.ondeck"><Video ratingKey="99"/></Hub>
            <Hub key="/hubs/home/continueWatching" title="繼續觀看">
                <Video key="/library/metadata/42" viewOffset="5678"/>
                <Video ratingKey="7"/>
            </Hub></MediaContainer>"""
        val catalog = RemoteCatalog { _, _, url ->
            plexContinuePage(url, hub.encodeToByteArray()) { details ->
                assertEquals("/library/metadata/42,7", details.encodedPath)
                """<MediaContainer>
                    <Video ratingKey="7" title="Second"><Media><Part key="/second.mkv"/></Media></Video>
                    <Video ratingKey="42" title="First"><Media/><Media><Part key="/first.mkv"/></Media></Video>
                </MediaContainer>""".encodeToByteArray()
            }
        }
        val rows = catalog.rootVideos(source, "", null)
        assertEquals(listOf("First.mkv", "Second.mkv"), rows.map { it.name })
        assertEquals(5678L, rows.first().plexMetadata?.viewOffsetMs)
        assertEquals("https://plex.tv/first.mkv", catalog.readUrl(source, "", rows.first().fileName))
    }

    @Test
    fun continueWatchingAcceptsInlineAndUnnamedHubWithoutExtraRequests() = runBlocking {
        val video = """<Video ratingKey="42" title="Film"><Media><Part key="/film.mkv"/></Media></Video>"""
        for (body in listOf(
            video,
            "<Hub>$video</Hub>",
            """<Hub hubIdentifier="home.continueWatching">$video</Hub>""",
            """<Hub hubIdentifier="other" key="/hubs/continueWatching/items">$video</Hub>""",
        )) {
            val xml = "<MediaContainer>$body</MediaContainer>".encodeToByteArray()
            val items = plexContinuePage(plexContinueWatchingUrl, xml) { error("Unexpected metadata request") }
            assertEquals(42L, items.values.single().plexRatingKey)
        }
    }

    @Test
    fun resumableOnDeckRowsTakePriorityForBrowseAndHistory() = runBlocking {
        val catalogUrl = "https://server.example/proxy".toHttpUrl()
        val requests = mutableListOf<String>()
        val catalog = RemoteCatalog { _, _, url ->
            fetchPlexContinueWatching(url) { request ->
                requests += request.encodedPath
                val body = when (request.encodedPath) {
                    "/hubs/continueWatching" ->
                        """<Hub key="/hubs/continueWatching/items" hubIdentifier="other" size="0"/>"""
                    "/library/onDeck" ->
                        """
                        <Video ratingKey="2" type="movie" title="Unstarted">
                            <Media><Part key="/proxy/unstarted.mkv"/></Media>
                        </Video>
                        <Video ratingKey="7" type="movie" title="Resumable" lastViewedAt="1750000000" viewOffset="12345">
                            <Media><Part key="/proxy/resumable.mkv"/></Media>
                        </Video>
                    """
                    else -> error(request.encodedPath)
                }
                catalogUrl.newBuilder().encodedPath("/proxy${request.encodedPath}").build() to
                    "<MediaContainer>$body</MediaContainer>".encodeToByteArray()
            }
        }
        val row = catalog.rootVideos(source, "", null).single()
        assertEquals("Resumable.mkv", row.name)
        assertEquals("https://plex.tv/resumable.mkv", catalog.readUrl(source, "", row.fileName))
        val history = catalog.historyVideos(source, "").single()
        assertEquals(row.fileName, history.fileName)
        assertEquals(12345L, history.plexMetadata?.viewOffsetMs)
        assertEquals(1750000000000L, history.plexMetadata?.lastViewedAtMs)
        assertEquals(listOf("/library/onDeck", "/library/onDeck"), requests)
    }

    @Test
    fun populatedContinueHubIsUsedWhenOnDeckFails() = runBlocking {
        val requests = mutableListOf<String>()
        val items = fetchPlexContinueWatching(plexContinueWatchingUrl) { request ->
            requests += request.encodedPath
            if (request.encodedPath == "/library/onDeck") throw IOException("Unavailable")
            assertEquals("/hubs/continueWatching", request.encodedPath)
            request to """
                <MediaContainer><Hub key="/hubs/continueWatching/items" hubIdentifier="other">
                    <Video ratingKey="1" type="episode" title="Next"><Media><Part key="/next.mkv"/></Media></Video>
                </Hub></MediaContainer>
            """.trimIndent().encodeToByteArray()
        }
        assertEquals(1L, items.values.single().plexRatingKey)
        assertEquals(listOf("/library/onDeck", "/hubs/continueWatching"), requests)
    }

    @Test
    fun historyMetadataFillsMissingLibrariesWithoutLosingResumePosition() = runBlocking {
        val items = parsePlex(
            plexContinueWatchingUrl,
            """<MediaContainer><Video ratingKey="4" type="movie" title="Resume" viewOffset="12345">
                <Media><Part key="/library/parts/40/movie.mkv"/></Media></Video></MediaContainer>""".encodeToByteArray(),
        )
        val row = fillPlexHistoryLibraryIds(items) { url ->
            assertEquals("/library/metadata/4", url.encodedPath)
            """<MediaContainer><Video ratingKey="4" librarySectionID="9"/></MediaContainer>""".encodeToByteArray()
        }.values.single()
        assertEquals("9", row.plexMetadata?.libraryId)
        assertEquals(12345L, row.plexMetadata?.viewOffsetMs)
    }

    @Test
    fun externalSubtitlesResolveFromPlaybackMetadataForTheSelectedPart() = runBlocking {
        val catalog = RemoteCatalog { _, _, url ->
            val body = when (url.encodedPath) {
                "/library/sections" -> """<Directory key="2" title="Films" type="movie"/>"""
                "/library/sections/2/all" ->
                    """
                    <Video type="movie" title="Movie" ratingKey="42"><Media container="mkv">
                        <Part key="/first.mkv"/><Part key="/second.mkv"/>
                    </Media></Video>
                """
                "/library/metadata/42" ->
                    """
                    <Video type="movie" title="Movie" ratingKey="42"><Media container="mkv">
                        <Part key="/first.mkv"><Stream streamType="3" codec="srt" key="/stream/1"/></Part>
                        <Part key="/second.mkv">
                            <Stream streamType="3" codec="srt"/>
                            <Stream streamType="3" codec="srt" key="https://other.example/sub.srt"/>
                            <Stream streamType="3" codec="subrip" key="/stream/2" languageTag="en-US" title="English SDH"/>
                        </Part>
                    </Media></Video>
                """
                else -> error(url.toString())
            }
            parsePlex(url, "<MediaContainer>$body</MediaContainer>".encodeToByteArray())
        }
        val path = "Films/Movie (2).mkv"
        val subtitle = catalog.plexSubtitles(source, "", path).single()
        assertEquals("en-US", subtitle.language)
        assertEquals("srt", subtitle.extension)
        assertEquals("English SDH", subtitle.title)
        assertEquals("https://plex.tv/stream/2", catalog.readUrl(source, "", "$path/${PLEX_SUBTITLE_PREFIX}0"))
    }

    @Test
    fun coldHistoryResolvesMovieAndPoster() = runBlocking {
        val catalog = RemoteCatalog { _, _, url ->
            val body = when (url.encodedPath) {
                "/library/sections" -> """<Directory key="2" title="Films" type="movie"/><Directory key="3" title="Music" type="artist"/>"""
                "/library/sections/2/all" -> """<Video type="movie" title="Movie" year="1997" thumb="/poster"><Media container="mkv"><Part size="123" key="/library/parts/4/file.mkv"/></Media></Video>"""
                else -> error(url.toString())
            }
            parsePlex(url, "<MediaContainer>$body</MediaContainer>".encodeToByteArray())
        }
        val path = "Films/Movie (1997).mkv"
        assertEquals("https://plex.tv/library/parts/4/file.mkv", catalog.readUrl(source, "", path))
        assertEquals("https://plex.tv/poster", catalog.readUrl(source, "", "$path/$POSTER"))
        assertEquals(listOf("Films", "Music"), catalog.list(source, "", "", false).map { it.name })
        val movie = catalog.list(source, "", "Films", false).single().entry() as BrowseEntryRemote.VideoFile
        assertEquals(PlexKind.Movie, movie.plexKind)
        assertEquals("1997", movie.caption?.details)
        assertEquals(123L, movie.size)
    }

    @Test
    fun continueWatchingResumesAndKeepsHistoryPathsAfterHubRefresh() = runBlocking {
        val calls = mutableListOf<String>()
        var inHub = true
        val video = """
            <Video type="movie" title="Movie" ratingKey="42" addedAt="1730000000" viewOffset="23456" thumb="/poster">
                <Media container="mkv" videoResolution="1080" videoCodec="h264" audioCodec="aac">
                    <Part file="D:\Movies\Actual.mkv" key="/library/parts/1/file.mkv" size="321" duration="123456"/>
                </Media>
            </Video>
        """.trimIndent()
        val catalog = RemoteCatalog { _, _, url ->
            calls += url.encodedPath
            val body = when (url.encodedPath) {
                "/library/sections" -> """<Directory key="2" title="Films" type="movie"/>"""
                "/hubs/continueWatching" -> """<Hub hubIdentifier="home.continue">${if (inHub) video else ""}</Hub><Hub hubIdentifier="home.ondeck">$video</Hub>"""
                "/library/metadata/42" -> video.replace("Movie", "Renamed")
                in (100..155).map { "/library/metadata/$it" } -> ""
                else -> error(url.toString())
            }
            parsePlex(url, "<MediaContainer>$body</MediaContainer>".encodeToByteArray())
        }
        assertEquals("Films", catalog.list(source, "", "", false).single().name)
        assertEquals(listOf("/library/sections"), calls)
        val entry = catalog.rootVideos(source, "", null).single()
        val path = entry.fileName
        assertEquals("$PLEX_CONTINUE_WATCHING/Movie.mkv", path.serverDisplayPath())
        assertEquals("42", com.hippo.ehviewer.library.ServerLocation.parse(entry.fileName)?.id)
        val metadata = requireNotNull(entry.plexMetadata)
        assertEquals(1730000000000L, metadata.addedAtMs)
        assertEquals("Actual.mkv", metadata.serverFileName)
        assertEquals(123456L, metadata.durationMs)
        assertEquals("1080p", metadata.resolution)
        assertEquals("H264", metadata.videoCodec)
        assertEquals("AAC", metadata.audioCodec)
        assertEquals(23456, catalog.plexResumePosition(source, "", path))
        assertEquals("https://plex.tv/library/parts/1/file.mkv", catalog.readUrl(source, "", path))
        val feeds = listOf<String?>(null)
        assertEquals(entry, catalog.cachedRootEntries(source, feeds)[null]?.single())
        assertTrue(catalog.cachedRootEntries(source.copy(id = 55), feeds).isEmpty())
        // Unrelated metadata requests evict the ordinary catalog entry.
        for (id in 100..155) {
            runCatching { catalog.item(source, "", "$PLEX_CONTINUE_WATCHING/$id-0/Other.mkv") }
        }
        assertEquals(entry, catalog.cachedRootEntries(source, feeds)[null]?.single())
        inHub = false
        assertTrue(catalog.rootVideos(source, "", null).isEmpty())
        assertEquals(emptyList<BrowseEntryRemote.VideoFile>(), catalog.cachedRootEntries(source, feeds)[null])
        assertEquals("https://plex.tv/library/parts/1/file.mkv", catalog.readUrl(source, "", path))
        assertEquals("https://plex.tv/poster", catalog.readUrl(source, "", "$path/$POSTER"))
        assertEquals("/library/metadata/42", calls.last())
        catalog.invalidate(source)
        assertTrue(catalog.cachedRootEntries(source, feeds).isEmpty())
    }

    @Test
    fun seriesLoadsAllEpisodesAndPreservesSeasonPaths() = runBlocking {
        val calls = mutableListOf<String>()
        val catalog = RemoteCatalog { _, _, url ->
            calls += url.encodedPath
            val body = when (url.encodedPath) {
                "/library/sections" -> """<Directory key="2" title="TV" type="show"/>"""
                "/library/sections/2/all" -> """<Directory key="/library/metadata/10/children" title="Show" type="show" ratingKey="10"/>"""
                "/library/metadata/10/children" ->
                    """
                    <Directory key="/library/metadata/11/children" title="Season 1" type="season"/>
                    <Directory key="/library/metadata/12/children" title="Season 2" type="season"/>
                """
                "/library/metadata/10/allLeaves" ->
                    """
                    <Video type="episode" title="First" grandparentTitle="Show" parentIndex="1" index="1" parentRatingKey="11" originallyAvailableAt="2021-05-01" updatedAt="1700000000">
                        <Media container="mp4"><Part key="/part/1"/></Media>
                    </Video>
                    <Video type="episode" title="Second" summary="Episode synopsis" ratingKey="122" grandparentTitle="Show" parentIndex="2" index="1" parentRatingKey="12">
                        <Media container="mp4"><Part key="/part/2" size="1234"/></Media>
                    </Video>
                """
                else -> error(url.toString())
            }
            parsePlex(url, "<MediaContainer>$body</MediaContainer>".encodeToByteArray())
        }
        val episodes = requireNotNull(catalog.seriesEpisodes(source, "", "TV/Show"))
        assertEquals(listOf("Season 1/Show - S01E01 First.mp4", "Season 2/Show - S02E01 Second.mp4"), episodes.map { it.fileName.serverDisplayPath() })
        val release = java.time.LocalDate.of(2021, 5, 1).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        assertEquals(release, episodes.first().lastModifiedMs)
        assertEquals(0L, episodes.last().lastModifiedMs)
        assertEquals("Episode synopsis", episodes.last().plexMetadata?.synopsis)
        val listingCalls = calls.size
        assertEquals("https://plex.tv/part/2", catalog.readUrl(source, "", "TV/Show/${episodes.last().fileName}"))
        val playback = requireNotNull(catalog.playbackMetadata(source.id, "TV/Show/${episodes.last().fileName}"))
        assertEquals("Show - Second", playback.details.videoTitle)
        assertEquals("Episode synopsis", playback.details.synopsis)
        assertEquals(listingCalls, calls.size)
        assertEquals(1, playback.episodeNumber)
        assertEquals(1234L, playback.size)
        assertEquals(4, calls.size)
    }

    @Test
    fun filtersUsePlexTypesInsteadOfNames() {
        val xml = """<MediaContainer>
            <Directory title="One" key="/1" type="show"/>
            <Directory title="Two" key="/2" type="season"/>
            <Directory title="Three" key="/3" type="collection"/>
            <Video title="Four" type="clip"><Media><Part key="/4.mp4"/></Media></Video>
        </MediaContainer>"""
        val rows = parsePlex(server.toHttpUrl(), xml.encodeToByteArray()).values.map { it.entry() }
        assertEquals(listOf(PlexKind.Show, PlexKind.Season, PlexKind.Collection, PlexKind.Video), rows.map { it.plexKind })
    }

    @Test
    fun progressPagesContinuePastOneHundredAndStopAtUnplayedItems() {
        val items = linkedMapOf<String, CatalogItem>()
        fun page(start: Int, played: Long): Int? {
            val xml = buildString {
                append("""<MediaContainer offset="$start" size="100" totalSize="1000">""")
                for (id in start + 1..start + 100) {
                    append("""<Video title="Episode $id" ratingKey="$id" lastViewedAt="$played"><Media><Part key="/$id.mp4"/></Media></Video>""")
                }
                append("</MediaContainer>")
            }
            return items.appendPlexPage(server.toHttpUrl(), xml.encodeToByteArray(), start, progressOnly = true)
        }
        assertEquals(100, page(0, 2))
        assertEquals(200, page(100, 1))
        assertEquals(null, page(200, 0))
        assertEquals(200, items.size)
    }

    @Test
    fun onlyMissingArtworkMetadataQualifiesForPlexMarker() {
        val xml = """
            <MediaContainer>
                <Video ratingKey="1" title="Missing"><Media><Part key="/one.mp4"/></Media></Video>
                <Video ratingKey="2" title="Invalid" thumb="https://other.example/art"><Media><Part key="/two.mp4"/></Media></Video>
                <Video ratingKey="3" title="Present" thumb="/art"><Media><Part key="/three.mp4"/></Media></Video>
            </MediaContainer>
        """
        val rows = parsePlex(server.toHttpUrl(), xml.encodeToByteArray()).values.toList()
        assertEquals(listOf(true, false, false), rows.map { it.plexPosterAbsent })
    }

    @Test
    fun containerPagesRetainDuplicateTitles() {
        val items = linkedMapOf<String, CatalogItem>()
        fun page(offset: Int) = items.appendPlexPage(server.toHttpUrl(), """<MediaContainer size="1" totalSize="2" offset="$offset"><Directory title="Test" key="/dir/$offset"/></MediaContainer>""".encodeToByteArray(), offset)
        assertEquals(1, page(0))
        assertEquals(null, page(1))
        assertEquals(listOf("Test", "Test (2)"), items.keys.toList())
    }

    @Test
    fun episodesAndUnsafeLinks() {
        val body = """<MediaContainer>
            <Video type="episode" title="First" grandparentTitle="Show" parentIndex="1" index="2">
                <Media container="mp4"><Part key="/part/1"/></Media>
            </Video>
            <Video title="Rejected"><Media><Part key="https://other.example/file.mp4"/></Media></Video>
            <Directory title="Rejected" key="//other.example/children"/>
        </MediaContainer>"""
        val row = parsePlex(server.toHttpUrl(), body.encodeToByteArray()).values.single()
        assertEquals(PlexKind.Episode, row.entry().plexKind)
        assertEquals("S01E02 First", row.caption?.title)
        assertEquals("Show", row.caption?.details)
        assertTrue(row.name.endsWith(".mp4"))
    }

    @Test
    fun authorAndNumberFromAtom() {
        val body = """<feed><entry><title>Chapter</title><author><name>Author</name></author><series>Series</series><number>4</number>
            <link rel="http://opds-spec.org/acquisition" href="/file.epub"/>
        </entry></feed>"""
        val caption = parseOpds(server.toHttpUrl(), body.encodeToByteArray()).values.single().entry().caption
        assertEquals("Author · Series · #4", caption?.details)
    }

    @Test
    fun homeProfilesRespectPinProtection() {
        val profiles = parseHomeUsers("""<MediaContainer><User id="1" title="Owner" protected="1"/><User id="2" title="Guest" protected="0"/></MediaContainer>""")
        assertEquals(listOf("Owner", "Guest"), profiles.map { it.name })
        assertEquals(listOf(true, false), profiles.map { it.locked })
    }

    @Test
    fun discoveryKeepsDirectAddressesForOneServer() {
        val choices = parseServers(
            """[
              {"provides":"player"},
              {"provides":"server","clientIdentifier":"server-id","name":"Home","accessToken":"server-key","connections":[
                {"uri":"http://localhost:32400","local":true},{"uri":"https://example.org:32400"},{"uri":"http://user@localhost"},{"uri":"https://relay.example","relay":true}
              ]}
            ]""",
        )
        val server = choices.single()
        assertEquals("server-id", server.id)
        assertEquals("server-key", server.token)
        assertEquals(listOf("https://example.org:32400/"), server.addresses.map { it.url.toString() })
        assertEquals(listOf(false), server.addresses.map { it.local })
        assertEquals(server.id, linkedPlexUrl(server.id).linkedPlexId())
    }

    @Test
    fun rejectsHttpOnlyServer() {
        assertTrue(parseServers("""[{"provides":"server","clientIdentifier":"id","name":"Home","accessToken":"key","connections":[{"uri":"http://192.168.1.8:32400","local":true}]}]""").isEmpty())
    }

    @Test
    fun discoveryUsesOnlyCloudCertificateDomainAndPrivateSender() {
        val reply = "HTTP/1.0 200 OK\r\nResource-Identifier: abc\r\nPort: 32400\r\nHost: bad.example\r\n"
        val sender = java.net.InetAddress.getByName("192.168.1.8")
        val hint = requireNotNull(parseGdm(reply, sender))
        val address = PlexAddress("https://1-2-3-4.cert.plex.direct:443/".toHttpUrl(), false)
        val server = PlexServer("abc", "Home", "secret", listOf(address))
        val url = requireNotNull(server.localUrl(hint))
        assertEquals("https://192-168-1-8.cert.plex.direct:32400/", url.toString())
        assertEquals(listOf(sender), PlexDns.lookup(url.host))
        assertEquals(null, server.localUrl(hint.copy(id = "other")))
        assertEquals(null, parseGdm(reply.replace("32400", "65536"), sender))
        assertEquals(null, parseGdm(reply, java.net.InetAddress.getLoopbackAddress()))
    }

    @Test
    fun newlyAddedQueriesEachSectionAndPreservesPlaybackId() = runBlocking {
        val catalog = RemoteCatalog { _, _, url ->
            val body = when (url.encodedPath) {
                "/library/sections" -> """<Directory key="2" title="Films" type="movie"/><Directory key="3" title="TV" type="show"/>"""
                else -> {
                    assertEquals("addedAt:desc", url.queryParameter("sort"))
                    val id = url.pathSegments[2]
                    assertEquals("/library/sections/$id/all", url.encodedPath)
                    assertEquals(if (id == "3") "4" else null, url.queryParameter("type"))
                    """<Video title="Same" ratingKey="$id" addedAt="123"><Media container="mkv"><Part key="/$id.mkv"/></Media></Video>"""
                }
            }
            parsePlex(url, "<MediaContainer>$body</MediaContainer>".encodeToByteArray())
        }
        val libraries = catalog.list(source, "", "", false)
        assertEquals(2, libraries.size)
        for (library in libraries) {
            val video = catalog.rootVideos(source, "", library.address).single()
            assertEquals(123000L, video.plexMetadata?.addedAtMs)
            assertEquals(video, catalog.cachedRootEntries(source, listOf(library.address))[library.address]?.single())
            assertEquals("https://plex.tv/${library.location?.id}.mkv", catalog.readUrl(source, "", video.fileName))
        }
    }
}
