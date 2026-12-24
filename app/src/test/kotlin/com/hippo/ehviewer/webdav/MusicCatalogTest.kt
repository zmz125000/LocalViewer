package com.hippo.ehviewer.webdav

import com.ehviewer.core.database.model.WebDavSourceEntity
import com.hippo.ehviewer.library.BrowseEntryRemote
import com.hippo.ehviewer.library.FolderSearch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicCatalogTest {
    @Test
    fun plexAlbumUsesOriginalPartAndParentArtwork() = runBlocking {
        val src = WebDavSourceEntity(baseUrl = linkedPlexUrl("test"), displayName = "Test", addedAt = 0)
        val catalog = OpdsCatalog { _, _, url ->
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
    fun finAlbumsUseStaticAudioStreamsUnderServerPrefix() = runBlocking {
        for (type in listOf(MediaServer.Jellyfin, MediaServer.Emby)) {
            val src = WebDavSourceEntity(baseUrl = "https://test.example/base/${type.marker}", pathPrefix = "user", displayName = "Music", addedAt = 0)
            val catalog = OpdsCatalog { server, _, url ->
                val json = when (url.queryParameter("ParentId")) {
                    null -> """{"Type":"CollectionFolder","CollectionType":"music","Name":"Music","Id":"1"}"""
                    "1" -> """{"Type":"MusicAlbum","Name":"Record","Id":"2"}"""
                    "2" ->
                        """{"Type":"Audio","Name":"Song","Id":"3","AlbumId":"2","Album":"Record","Artists":["Band"],
                        "IndexNumber":4,"RunTimeTicks":1230000000,"MediaSources":[{"Id":"source","Size":123,"Container":"mp4"}]}"""
                    else -> error(url.toString())
                }
                linkedMapOf<String, CatalogItem>().apply { appendFin(server, Json.parseToJsonElement(json).jsonObject) }
            }
            val song = catalog.list(src, "", "Music/Record", false).single().entry() as BrowseEntryRemote.RegularFile
            assertEquals("04 Song.m4a", song.name)
            assertEquals("Band", song.caption?.music?.artist)
            assertEquals(123000L, song.caption?.music?.durationMs)
            val path = "Music/Record/${song.name}"
            assertEquals("https://test.example/base/Audio/3/stream?Static=true&MediaSourceId=source", catalog.readUrl(src, "", path))
            assertEquals("https://test.example/base/Items/2/Images/Primary?maxWidth=600", catalog.readUrl(src, "", "$path/$POSTER"))
        }
    }
}
