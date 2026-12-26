package com.hippo.ehviewer.webdav

import com.ehviewer.core.database.model.WebDavSourceEntity
import com.hippo.ehviewer.library.serverDisplayPath
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SeriesCollectionsTest {
    @Test
    fun plexUsesShowTagsAndPreservesDuplicateTitlesAndSeasonListing() = runBlocking {
        val source = WebDavSourceEntity(baseUrl = linkedPlexUrl("test"), displayName = "Test", addedAt = 0)
        val catalog = RemoteCatalog { _, _, url ->
            val body = when (url.encodedPath) {
                "/library/sections" -> """<Directory key="2" title="TV" type="show"/>"""
                "/library/sections/2/all" ->
                    """
                    <Directory type="show" title="A" ratingKey="1" key="/library/metadata/1/children">
                        <Collection tag="Saga" id="23"/>
                    </Directory>
                    <Directory type="show" title="A" ratingKey="2" key="/library/metadata/2/children" thumb="/poster">
                        <Collection tag="Saga" id="23"/>
                    </Directory>
                    <Directory type="show" title="Unrelated" ratingKey="3" key="/library/metadata/3/children"/>
                """
                "/library/metadata/2/children" -> """<Directory type="season" title="Season 01" key="/library/metadata/5/children"/>"""
                else -> error(url.toString())
            }
            parsePlex(url, "<MediaContainer>$body</MediaContainer>".encodeToByteArray())
        }
        val group = catalog.seriesCollections(source, "", "TV/A").single()
        assertEquals("Saga", group.name)
        val link = group.shows.single()
        assertEquals("A (2)", link.entry.relativeName.serverDisplayPath())
        assertEquals(POSTER, link.entry.coverFileName)
        assertEquals("Season 01", catalog.list(source, "", "TV/${link.entry.relativeName}", false).single().name)
    }

    @Test
    fun plexFallsBackToMetadataAndSectionFilter() = runBlocking {
        val source = WebDavSourceEntity(baseUrl = linkedPlexUrl("test"), displayName = "Test", addedAt = 0)
        val catalog = RemoteCatalog { _, _, url ->
            val a = """<Directory type="show" title="A" ratingKey="1" key="/library/metadata/1/children"/>"""
            val b = """<Directory type="show" title="B" ratingKey="2" key="/library/metadata/2/children"/>"""
            val body = when (url.encodedPath) {
                "/library/sections" -> """<Directory key="2" title="TV" type="show"/>"""
                "/library/sections/2/all" -> if (url.queryParameter("collection") == null) {
                    a + b
                } else {
                    assertEquals("23", url.queryParameter("collection"))
                    assertEquals("2", url.queryParameter("type"))
                    a + b
                }
                "/library/metadata/1" ->
                    """<Directory type="show" ratingKey="1" key="/library/metadata/1/children">
                    <Collection tag="Saga" filter="collection=23"/></Directory>"""
                else -> error(url.toString())
            }
            parsePlex(url, "<MediaContainer>$body</MediaContainer>".encodeToByteArray())
        }
        assertEquals("B", catalog.seriesCollections(source, "", "TV/A").single().shows.single().entry.name)
    }

    @Test
    fun finBoxSetsAreSharedAcrossShowsAndExcludeMoviesAndUnrelatedShows() = runBlocking {
        for (type in listOf(MediaServer.Jellyfin, MediaServer.Emby)) {
            val source = WebDavSourceEntity(baseUrl = "https://test.example/proxy/${type.marker}", pathPrefix = "user", displayName = "Test", addedAt = 0)
            var reads = 0
            val catalog = RemoteCatalog { src, _, url ->
                assertTrue(url.encodedPath.startsWith("/proxy/Users/user/"))
                linkedMapOf<String, CatalogItem>().apply {
                    fun add(id: String, kind: String = "Series") {
                        appendFin(src, Json.parseToJsonElement("""{"Id":"$id","Name":"$id","Type":"$kind"}""").jsonObject)
                    }
                    when {
                        url.encodedPath.endsWith("/Views") -> {
                            add("TV", "UserView")
                            appendFin(src, Json.parseToJsonElement("""{"Id":"Other","Name":"Other","Type":"UserView","CollectionType":"tvshows"}""").jsonObject)
                        }
                        url.queryParameter("ParentId") == "Other" -> add("D")
                        url.queryParameter("ParentId") == "TV" -> {
                            add("A")
                            add("B")
                            add("C")
                        }
                        url.queryParameter("IncludeItemTypes") == "BoxSet" -> {
                            assertEquals("true", url.queryParameter("Recursive"))
                            assertEquals(type == MediaServer.Emby, url.queryParameter("ListItemIds") != null)
                            add("Saga", "BoxSet")
                        }
                        url.queryParameter("ParentId") == "Saga" -> {
                            reads++
                            assertEquals("Series", url.queryParameter("IncludeItemTypes"))
                            add("A")
                            add("B")
                            add("D")
                            add("Film", "Movie")
                        }
                        else -> error(url.toString())
                    }
                }
            }
            assertEquals(listOf("TV/B", "Other/D"), catalog.seriesCollections(source, "", "TV/A").single().shows.map { it.path.serverDisplayPath() })
            assertEquals(listOf("TV/A", "Other/D"), catalog.seriesCollections(source, "", "TV/B").single().shows.map { it.path.serverDisplayPath() })
            assertTrue(catalog.seriesCollections(source, "", "TV/C").isEmpty())
            assertEquals(1, reads)
            catalog.invalidate(source)
            assertEquals("Saga", catalog.seriesCollections(source, "", "TV/A").single().name)
            assertEquals(2, reads)
        }
    }
}
