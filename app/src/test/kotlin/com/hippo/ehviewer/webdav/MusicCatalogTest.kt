package com.hippo.ehviewer.webdav

import com.ehviewer.core.database.model.WebDavSourceEntity
import com.hippo.ehviewer.library.BrowseEntryRemote
import com.hippo.ehviewer.library.CatalogCaption
import com.hippo.ehviewer.library.CatalogMusic
import com.hippo.ehviewer.library.FolderSearch
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.LocalHistoryTarget
import com.hippo.ehviewer.library.MediaLibrary
import com.hippo.ehviewer.library.ServerLocation
import com.hippo.ehviewer.library.serverDisplayPath
import com.hippo.ehviewer.ui.main.BrowseCover
import com.hippo.ehviewer.ui.music.MusicHistory
import com.hippo.ehviewer.ui.music.progressKey
import com.hippo.ehviewer.ui.music.serverAlbumTracks
import com.hippo.ehviewer.ui.music.serverGenreQueue
import com.hippo.ehviewer.ui.music.serverMusicQueue
import com.hippo.ehviewer.ui.music.serverPlaylistQueue
import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetSocketAddress
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicCatalogTest {
    @Test
    fun serverArtworkSharesAlbumCacheKeyAndKeepsDistinctTrackArt() = runBlocking {
        val providers = listOf(
            Triple(linkedPlexUrl("test"), "p", "https://plex.tv/library/metadata/12/thumb/123"),
            Triple("https://test.example/base/#jellyfin", "j", "https://test.example/base/Items/12/Images/Primary?maxWidth=600"),
            Triple("https://test.example/base/#emby", "e", "https://test.example/base/Items/12/Images/Primary?maxWidth=600"),
            Triple("https://test.example/base/#navidrome", "n", "https://test.example/base/rest/getCoverArt.view?id=12&size=600"),
        )
        val catalog = RemoteCatalog { _, _, _ -> error("Artwork should resolve without a catalog request") }
        for ((base, service, url) in providers) {
            val source = WebDavSourceEntity(baseUrl = base, pathPrefix = "user", displayName = "Music", addedAt = 0)
            val poster = url.toHttpUrl()
            val album = CatalogItem(
                "Record",
                poster,
                folder = true,
                poster = poster,
                musicFolder = true,
                musicAlbum = true,
                location = ServerLocation.create(service, "12"),
            )
            val track = album.copy(
                name = "Song.flac",
                folder = false,
                musicFolder = false,
                musicAlbum = false,
                location = ServerLocation.create(service, "13", album = "12"),
                caption = CatalogCaption(
                    "Song",
                    "Band",
                    music = CatalogMusic("Band", "Record", "Band", null, null, "", 0L, ""),
                ),
            )
            val artwork = requireNotNull(album.entry().caption?.artworkPath)
            assertEquals(artwork, track.entry().caption?.artworkPath)
            assertEquals("poster:$service:12", serverPosterIdentity(artwork))
            val resolved = catalog.readUrl(source, "", artwork)
            assertEquals(url, resolved)
            val ownPoster = url.replace("12/", "13/").replace("id=12", "id=13").toHttpUrl()
            assertEquals("poster:$service:13", serverPosterIdentity(requireNotNull(track.copy(poster = ownPoster).musicArtworkPath)))
        }
    }

    @Test
    fun musicHeadersShareViewsAndGroupTracksByAlbumId() = runBlocking {
        val src = WebDavSourceEntity(id = 7, baseUrl = linkedPlexUrl("test"), displayName = "Test", addedAt = 0)
        fun song(id: Int, album: Int, number: Int) = """<Track ratingKey="$id" parentRatingKey="$album" title="Song$id" index="$number" parentTitle="Same">
            <Media container="flac"><Part key="/$id.flac"/></Media></Track>"""
        val catalog = RemoteCatalog { _, _, url ->
            val body = when (url.encodedPath) {
                "/library/sections" -> """<Directory key="4" title="Music" type="artist"/>"""
                "/library/sections/4/all" -> {
                    assertEquals("10", url.queryParameter("type"))
                    song(1, 11, 2) + song(2, 12, 1) + song(3, 11, 1)
                }
                else -> error(url.toString())
            }
            parsePlex(url, "<MediaContainer>$body</MediaContainer>".encodeToByteArray())
        }
        val library = catalog.list(src, "", "", false).single().address
        ServerMusicView.entries.forEach { assertEquals(it, ServerMusicView.forPath(it.path(library))) }
        suspend fun titles(group: Boolean, albums: List<String>? = null) = serverMusicQueue(src, library, albums, group, catalog, "").map { it.indexedTags?.title }
        assertEquals(listOf("Song1", "Song2", "Song3"), titles(false))
        assertEquals(listOf("Song3", "Song1", "Song2"), titles(true))
        assertEquals(listOf("Song2"), titles(true, listOf("$library/@albums/~lv1~p~12~0~~Same")))
    }

    @Test
    fun plexAlbumUsesOriginalPartAndParentArtwork() = runBlocking {
        val src = WebDavSourceEntity(baseUrl = linkedPlexUrl("test"), displayName = "Test", addedAt = 0)
        val catalog = RemoteCatalog { _, _, url ->
            val body = when (url.encodedPath) {
                "/library/sections" -> """<Directory key="4" title="Music" type="artist"/>"""
                "/library/sections/4/all" -> """<Directory key="/artist" title="Band" type="artist"/>"""
                "/artist" -> """<Directory key="/album" title="Record" type="album"/>"""
                "/album" ->
                    """<Track title="Song" index="3" parentIndex="1" grandparentTitle="Band" parentTitle="Record"
                    duration="123000" parentThumb="/cover"><Media container="flac">
                    <Part key="/library/parts/7/file.flac" file="/music/original.flac" size="98765"/></Media></Track>"""
                else -> error(url.toString())
            }
            parsePlex(url, "<MediaContainer>$body</MediaContainer>".encodeToByteArray())
        }
        val dir = "Music/Band/Record"
        assertEquals(false, catalog.list(src, "", "Music", false).single().entry().caption?.musicAlbum)
        assertEquals(true, catalog.list(src, "", "Music/Band", false).single().entry().caption?.musicAlbum)
        val song = catalog.list(src, "", dir, false).single().entry() as BrowseEntryRemote.RegularFile
        assertEquals("1-03 Song.flac", song.name)
        assertEquals(98765L, song.size)
        assertEquals(123000L, song.caption?.music?.durationMs)
        val path = "$dir/${song.name}"
        assertEquals("https://plex.tv/library/parts/7/file.flac", catalog.readUrl(src, "", path))
        assertEquals("https://plex.tv/cover", catalog.readUrl(src, "", "$path/$POSTER"))
        assertTrue(FolderSearch.matchesChild(catalog.children(src, "", dir).single(), "original"))
    }

    @Test
    fun plexHistoryRebuildsAlbumFromColdCatalog() = runBlocking {
        val src = WebDavSourceEntity(id = 8, baseUrl = linkedPlexUrl("test"), displayName = "Test", addedAt = 0)
        val dir = "Music/Band/Record"
        val target = LocalHistoryTarget.WebDavFile(src.id, "$dir/02 Last.flac")
        val history = LocalHistory.musicAlbumInfo(target, "Record · Band", "album:Record\u0000Band")
        val catalog = RemoteCatalog { _, _, url ->
            val body = when (url.encodedPath) {
                "/library/sections" -> """<Directory key="4" title="Music" type="artist"/>"""
                "/library/sections/4/all" -> """<Directory key="/artist" title="Band" type="artist"/>"""
                "/artist" -> """<Directory key="/album" title="Record" type="album" thumb="/art"/>"""
                "/album" ->
                    """<Track title="Last" index="2" grandparentTitle="Band" parentTitle="Record">
                    <Media container="flac"><Part key="/two.flac"/></Media></Track>
                    <Track title="First" index="1" originalTitle="Guest" parentTitle="Record">
                    <Media container="flac"><Part key="/one.flac"/></Media></Track>"""
                else -> error(url.toString())
            }
            parsePlex(url, "<MediaContainer>$body</MediaContainer>".encodeToByteArray())
        }
        val tracks = MusicHistory.reopenServerAlbum(history, src, "", dir, catalog)
        assertEquals(listOf("01 First.flac", "02 Last.flac"), tracks.map { it.name })
        assertEquals("Guest", tracks.first().indexedTags?.artist)
        assertEquals(BrowseCover.WebDav(src.id, "$dir/$POSTER"), tracks.first().cover)
        assertEquals(BrowseCover.WebDav(src.id, target.remotePath), tracks.last().source)
        assertEquals("https://plex.tv/two.flac", catalog.readUrl(src, "", target.remotePath))
    }

    @Test
    fun finAlbumsUseStaticAudioStreamsUnderServerPrefix() = runBlocking {
        for (type in listOf(MediaServer.Jellyfin, MediaServer.Emby)) {
            val src = WebDavSourceEntity(baseUrl = "https://test.example/base/${type.marker}", pathPrefix = "user", displayName = "Music", addedAt = 0)
            val catalog = RemoteCatalog { server, _, url ->
                val json = when (url.queryParameter("ParentId")) {
                    null -> """{"Type":"CollectionFolder","CollectionType":"music","Name":"Music","Id":"1"}"""
                    "1" -> """{"Type":"MusicAlbum","Name":"Record","Id":"2","AlbumArtist":"Band","ChildCount":1}"""
                    "2" ->
                        """{"Type":"Audio","Name":"Song","Id":"3","AlbumId":"2","Album":"Record","Artists":["Band"],
                        "IndexNumber":4,"RunTimeTicks":1230000000,"MediaSources":[{"Id":"source","Size":123,"Container":"mp4"}]}"""
                    else -> error(url.toString())
                }
                linkedMapOf<String, CatalogItem>().apply { appendFin(server, Json.parseToJsonElement(json).jsonObject) }
            }
            val album = catalog.list(src, "", "Music", false).single().entry().caption
            assertEquals(true, album?.musicAlbum)
            assertEquals("Band", album?.details)
            assertEquals(1, album?.trackCount)
            val song = catalog.list(src, "", "Music/Record", false).single().entry() as BrowseEntryRemote.RegularFile
            assertEquals("04 Song.m4a", song.name)
            assertEquals("Band", song.caption?.music?.artist)
            assertEquals(123000L, song.caption?.music?.durationMs)
            val path = "Music/Record/${song.name}"
            catalog.invalidate(src)
            val history = LocalHistory.musicAlbumInfo(LocalHistoryTarget.WebDavFile(src.id, path), "Record", "album:Record")
            val restored = MusicHistory.reopenServerAlbum(history, src, "", "Music/Record", catalog).single()
            assertEquals(path, (restored.source as BrowseCover.WebDav).remoteRelativeFile.serverDisplayPath())
            assertEquals("Band", restored.indexedTags?.artist)
            assertEquals("https://test.example/base/Audio/3/stream?Static=true&MediaSourceId=source", catalog.readUrl(src, "", path))
            assertEquals("https://test.example/base/Items/2/Images/Primary?maxWidth=600", catalog.readUrl(src, "", "$path/$POSTER"))
        }
    }

    @Test
    fun navidromeRootFeedsCacheOrderedAlbumsSeparatelyById() = runBlocking {
        val source = WebDavSourceEntity(id = 7, baseUrl = "https://test.example/music/#navidrome", displayName = "Music", addedAt = 0)
        val catalog = RemoteCatalog { _, _, url ->
            assertEquals("100", url.queryParameter("size"))
            val rows = when (url.queryParameter("type")) {
                "recent" -> """{"id":"2","name":"Record","coverArt":"art2"},{"id":"1","name":"Record"}"""
                "newest" -> """{"id":"1","name":"Record"},{"id":"2","name":"Record","coverArt":"art2"}"""
                else -> error("Unexpected album feed")
            }
            parseNavidrome(url, Json.parseToJsonElement("""{"albumList2":{"album":[$rows]}}""").jsonObject)
        }
        val recent = catalog.rootAlbums(source, "", NavidromeAlbumFeed.Recent)
        val newest = catalog.rootAlbums(source, "", NavidromeAlbumFeed.Newest)
        assertEquals(recent.map { ServerLocation.parse(it.relativeName)?.id }.reversed(), newest.map { ServerLocation.parse(it.relativeName)?.id })
        assertEquals(listOf("2", "1"), recent.map { ServerLocation.parse(it.relativeName)?.id })
        assertEquals(mapOf("recent" to recent, "newest" to newest), catalog.cachedRootEntries(source, listOf("recent", "newest")))
        val cover = catalog.readUrl(source, "", "$NAVIDROME_ALBUMS_BY_ID/${recent.first().relativeName}/$POSTER").toHttpUrl()
        assertEquals("/music/rest/getCoverArt.view", cover.encodedPath)
        assertEquals("2", cover.queryParameter("id"))
    }

    @Test
    fun navidromeBrowsesArtistsAndStreamsOriginalTracks() = runBlocking {
        val src = WebDavSourceEntity(baseUrl = "https://test.example/music/#navidrome", displayName = "Music", addedAt = 0)
        var albumRequests = 0
        val catalog = RemoteCatalog { _, _, url ->
            requireNavidromeEndpoint(src.finRoot, url)
            if (url.encodedPath.endsWith("getAlbum.view")) albumRequests++
            if (url.pathSegments.last() in setOf("getArtists.view", "getAlbumList2.view", "search3.view")) {
                assertEquals("12", url.queryParameter("musicFolderId"))
            }
            val json = when (url.encodedPath) {
                "/music/rest/getMusicFolders.view" -> """{"musicFolders":{"musicFolder":[{"id":12,"name":"My Music"}]}}"""
                "/music/rest/getArtists.view" -> """{"artists":{"index":[{"artist":[{"id":"a","name":"Band"}]}]}}"""
                "/music/rest/getArtist.view" -> """{"artist":{"album":[{"id":"b","name":"Record"}]}}"""
                "/music/rest/getAlbumList2.view" -> """{"albumList2":{"album":[{"id":"b","name":"Record","artistId":"a","artist":"Band"}]}}"""
                "/music/rest/search3.view" -> """{"searchResult3":{"song":[{"id":"c","title":"Song","albumId":"b","artistId":"a","suffix":"flac"}]}}"""
                "/music/rest/getSong.view" -> """{"song":{"id":"c","title":"Song","albumId":"b","artistId":"a","suffix":"flac"}}"""
                "/music/rest/getAlbum.view" ->
                    """{"album":{"artist":"Band","artistId":"a","name":"Record","coverArt":"art","song":[{"id":"c","title":"Song","track":2,
                    "path":"original.flac","duration":123,"size":98765}]}}"""
                else -> error("Unexpected endpoint")
            }
            parseNavidrome(url, Json.parseToJsonElement(json).jsonObject)
        }
        val library = catalog.list(src, "", "", false).single()
        assertEquals(MediaLibrary.Music, library.library)
        val albumsDir = ServerMusicView.Albums.path(library.address).joinToString("/")
        val tracksDir = ServerMusicView.Tracks.path(library.address).joinToString("/")
        val libraryAlbum = catalog.list(src, "", albumsDir, false).single()
        val libraryTrack = catalog.list(src, "", tracksDir, false).single()
        assertEquals("b", libraryAlbum.location?.id)
        assertEquals(listOf("a"), libraryAlbum.relations?.artistIds)
        assertEquals("b", libraryTrack.caption?.relations?.albumId)
        val queues = listOf(false, true).map { byAlbum ->
            serverMusicQueue(src, library.address, listOf("$albumsDir/${libraryAlbum.address}"), byAlbum, catalog, "")
        }
        assertEquals(queues[0].single().source, queues[1].single().source)
        catalog.invalidate(src)
        assertEquals("https://test.example/music/rest/stream.view?id=c&format=raw", catalog.readUrl(src, "", "$tracksDir/${libraryTrack.address}"))
        val artist = catalog.list(src, "", library.address, false).single()
        assertEquals("Band", artist.name)
        val artistPath = "${library.address}/${requireNotNull(artist.location).segment("Previous Artist Name")}"
        val album = catalog.list(src, "", artistPath, false).single()
        assertEquals(true, album.entry().caption?.musicAlbum)
        assertEquals(listOf("a"), album.relations?.artistIds)
        val albumPath = "$artistPath/${album.address}"
        val song = catalog.list(src, "", albumPath, false).single()
        assertEquals("02 Song.flac", song.name)
        val tracks = serverAlbumTracks(7, albumPath, null, listOf(song))
        assertEquals(BrowseCover.WebDav(7, "$albumPath/${song.address}"), tracks.single().source)
        assertEquals("b", song.location?.album)
        assertEquals(listOf("a"), song.caption?.relations?.artistIds)
        assertEquals(2, tracks.single().indexedTags?.number)
        val caption = requireNotNull(song.caption)
        val tags = requireNotNull(caption.music)
        val nextDisc = song.copy(name = "Disc 2", caption = caption.copy(music = tags.copy(disc = 2, number = 1)))
        val first = song.copy(name = "First", caption = caption.copy(music = tags.copy(disc = 1, number = 1)))
        val ordered = serverAlbumTracks(7, albumPath, null, listOf(nextDisc, song, first))
        assertEquals(listOf("First", song.name, "Disc 2"), ordered.map { it.name })
        assertEquals(123000L, tags.durationMs)
        assertEquals(98765L, song.size)
        val path = "$albumPath/${song.address}"
        assertEquals("https://test.example/music/rest/stream.view?id=c&format=raw", catalog.readUrl(src, "", path))
        assertEquals("https://test.example/music/rest/getCoverArt.view?id=art&size=600", catalog.readUrl(src, "", "$path/$POSTER"))
        assertTrue(FolderSearch.matchesChild(catalog.children(src, "", albumPath).single(), "original"))
        assertEquals(1, albumRequests)
        catalog.list(src, "", artistPath, true)
        catalog.list(src, "", albumPath, false)
        assertEquals(2, albumRequests)
        catalog.invalidate(src)
        val history = LocalHistory.musicAlbumInfo(
            LocalHistoryTarget.WebDavFile(src.id, "$tracksDir/${libraryTrack.address}"),
            "Record",
            "album:Record",
        )
        assertEquals(LocalHistory.musicAlbumInfo(LocalHistoryTarget.WebDavFile(src.id, path), "Record", "album:Record").gid, history.gid)
        val restored = MusicHistory.reopenServerAlbum(history, src, "", tracksDir, catalog).single()
        assertEquals(BrowseCover.WebDav(src.id, "$albumsDir/${libraryAlbum.address}/${song.address}"), restored.source)
        assertEquals(2, restored.indexedTags?.number)
        assertEquals(3, albumRequests)
    }

    @Test
    fun navidromeLimitsCredentialsToServerAndUsesFreshTokens() {
        val root = finBase("test.example/music")
        for (url in listOf("https://elsewhere.example/music/rest/stream.view", "/rest/stream.view")) {
            assertTrue(runCatching { requireNavidromeEndpoint(root, root.resolve(url)!!) }.isFailure)
        }
        val first = navidromeAuth("user", "secret")
        val second = navidromeAuth("user", "secret")
        assertTrue("secret" !in first.values)
        assertTrue(first["t"] != second["t"])
    }

    @Test
    fun genresAndPlaylistsUseCachedCatalogListings() = runBlocking {
        val source = WebDavSourceEntity(baseUrl = linkedPlexUrl("test"), displayName = "Test", addedAt = 0)
        var albumCalls = 0
        var playlistCalls = 0
        val catalog = RemoteCatalog { _, _, url ->
            val xml = when (url.encodedPath) {
                "/library/sections" -> """<Directory key="4" title="Music" type="artist"/>"""
                "/library/sections/4/all" -> {
                    if (url.queryParameter("type") == "10") {
                        """<Track title="Record track" ratingKey="10" parentRatingKey="7"><Media container="flac"><Part key="/record.flac"/></Media></Track>"""
                    } else {
                        albumCalls++
                        """
                            <Directory key="/library/metadata/7/children" ratingKey="7" title="Record" type="album">
                                <Genre tag="Jazz"/><Genre tag="Pop"/>
                            </Directory>
                        """
                    }
                }
                "/playlists" -> {
                    playlistCalls++
                    """<Playlist title="Mix" playlistType="audio" ratingKey="8" key="/playlists/8/items"/>"""
                }
                "/playlists/8/items" ->
                    """<Track title="Song" ratingKey="9"><Media container="flac"><Part key="/library/parts/10/file.flac"/></Media></Track>"""
                else -> error(url.toString())
            }
            parsePlex(url, "<MediaContainer>$xml</MediaContainer>".encodeToByteArray())
        }
        val library = catalog.list(source, "", "", false).single().address
        val genres = ServerMusicView.Genres.path(library).joinToString("/")
        val playlists = ServerMusicView.Playlists.path(library).joinToString("/")
        val genreRows = catalog.list(source, "", genres, false)
        val genre = genreRows.first()
        val queue = serverGenreQueue(source, library, genreRows.map { "$genres/${it.address}" }, catalog, "")
        assertEquals(listOf("p:10:0"), queue.map { it.progressKey })
        assertEquals("Jazz", genre.name)
        assertEquals("Record", catalog.list(source, "", "$genres/${genre.address}", false).single().name)
        assertEquals(1, albumCalls)
        val playlist = catalog.list(source, "", playlists, false).single()
        assertEquals("Mix", playlist.name)
        assertEquals("9", catalog.list(source, "", "$playlists/${playlist.address}", false).single().location?.id)
        val playlistQueue = serverPlaylistQueue(source, listOf("$playlists/${playlist.address}"), catalog, "")
        assertEquals(listOf("p:9:0"), playlistQueue.map { it.progressKey })
        assertEquals(1, playlistCalls)
    }

    @Test
    fun navidromePlaylistEntriesKeepServerOrderAndAlbumIds() {
        val url = "https://music.example/rest/getPlaylist.view?id=playlist".toHttpUrl()
        val response = Json.parseToJsonElement(
            """
            {"playlist":{"entry":[
              {"id":"second","title":"Second","suffix":"flac","track":2,"albumId":"record"},
              {"id":"first","title":"First","suffix":"flac","track":1,"albumId":"record"}
            ]}}
            """,
        ).jsonObject
        val tracks = parseNavidrome(url, response).values.toList()
        assertEquals(listOf("second", "first"), tracks.map { it.location?.id })
        assertEquals(listOf("record", "record"), tracks.map { it.location?.album })
        assertEquals(listOf("second", "first"), tracks.map { it.url.queryParameter("id") })
    }

    @Test
    fun navidromeReportsPlaybackByTrackId() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val root = "http://127.0.0.1:${server.address.port}/music/"
        val source = WebDavSourceEntity(baseUrl = "$root#navidrome", displayName = "Test", username = "test", addedAt = 0)
        val requests = java.util.concurrent.ConcurrentLinkedQueue<List<String?>>()
        server.createContext("/music/rest/reportPlayback.view") { exchange ->
            val url = root.toHttpUrl().resolve(exchange.requestURI.toString())!!
            requests.add(listOf("u", "mediaId", "mediaType", "positionMs", "state").map(url::queryParameter))
            val bytes = """{"subsonic-response":{"status":"ok"}}""".encodeToByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            MediaAccess.test(source) { reportNavidromePlayback(source, "secret", "song-id", 1234, "stopped") }
            assertEquals(listOf("test", "song-id", "song", "1234", "stopped"), requests.single())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun navidromeChecksLoginResponseEvenOnHttpSuccess() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val root = "http://127.0.0.1:${server.address.port}/music/".toHttpUrl()
        server.createContext("/music/rest/ping.view") { exchange ->
            val url = root.resolve(exchange.requestURI.toString())!!
            val expected = MessageDigest.getInstance("MD5").digest(("secret" + url.queryParameter("s")).toByteArray()).toHexString()
            val status = if (url.queryParameter("u") == "A&B" && url.queryParameter("t") == expected) "ok" else "failed"
            val bytes = """{"subsonic-response":{"status":"$status"}}""".encodeToByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val source = WebDavSourceEntity(baseUrl = "$root#navidrome", displayName = "Test", username = "A&B", addedAt = 0)
            val key = WebDavGateway.sourceConfigKey(source)
            MediaAccess.test(source) { WebDavClient.refreshConnectionSignal(source, "secret") }
            assertTrue(key in WebDavClient.connectedSources.value)
            MediaAccess.test(source) { WebDavClient.refreshConnectionSignal(source, "wrong") }
            assertTrue(key !in WebDavClient.connectedSources.value)
            assertTrue(runCatching { pingNavidrome(root, "A&B", "wrong") }.exceptionOrNull() is IOException)
        } finally {
            server.stop(0)
        }
    }
}
