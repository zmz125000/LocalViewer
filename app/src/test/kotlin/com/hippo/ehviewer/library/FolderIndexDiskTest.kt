package com.hippo.ehviewer.library

import com.hippo.ehviewer.ui.player.IndexedDisc
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderIndexDiskTest {
    @Test
    fun previousServerIndexRequiresFreshMetadataAndListings() = withDisk { disk ->
        val previous = FolderIndexDisk(disk.sourceDir, 1)
        assertTrue(previous.writeMeta("server"))
        assertTrue(previous.writeListing("TV", emptyList()))
        val current = FolderIndexDisk(disk.sourceDir, FolderIndexDisk.SERVER_LAYOUT_VERSION)
        assertNull(current.readMeta())
        assertNull(current.readListing("TV"))
    }

    @Test
    fun serverLayoutRejectsBrowseMetadataAndListings() = withDisk { browse ->
        val server = FolderIndexDisk(browse.sourceDir, FolderIndexDisk.SERVER_LAYOUT_VERSION)
        assertTrue(browse.writeMeta("browse"))
        assertTrue(browse.writeListing("", emptyList()))
        assertNull(server.readMeta())
        assertNull(server.readListing(""))

        assertTrue(server.writeMeta("server"))
        assertTrue(server.writeListing("", emptyList()))
        assertEquals(FolderIndexDisk.SERVER_LAYOUT_VERSION, server.readMeta()?.version)
        assertEquals(emptyList<BrowseEntryRemote>(), server.readListing(""))
        assertNull(browse.readMeta())
        assertNull(browse.readListing(""))
    }

    @Test
    fun serverLibraryEpisodeAndTrackMetadataSurviveReload() = withDisk { disk ->
        val rows = listOf(
            BrowseEntryRemote.Directory(
                "TV",
                hasVideo = true,
                hasGallery = false,
                presence = DirPresence.Navigable,
                library = MediaLibrary.TV,
                addedAtMs = 90,
            ),
            BrowseEntryRemote.VideoFile(
                "Episode.mkv",
                plexKind = PlexKind.Episode,
                caption = CatalogCaption("Episode", "Series", movie = true, poster = true, relations = ServerItemRelations(showId = "17", seasonId = "22")),
                plexMetadata = PlexMetadata(synopsis = "Episode synopsis", addedAtMs = 80, viewOffsetMs = 3200),
            ),
            BrowseEntryRemote.RegularFile(
                "Track.flac",
                addedAtMs = 70,
                caption = CatalogCaption("Track", "Band", relations = ServerItemRelations(albumId = "30", artistIds = listOf("40", "50"))),
            ),
        )
        assertTrue(disk.writeListing("", rows))
        assertEquals(rows, FolderIndexDisk(disk.sourceDir).readListing(""))
    }

    @Test
    fun sacdTagsFollowTheRawVideoCandidateStamp() = withDisk { disk ->
        val iso = BrowseEntryRemote.VideoFile("album.ISO", size = 1234, lastModifiedMs = 42)
        val saved = IndexedMusic(iso.size, iso.lastModifiedMs, com.hippo.ehviewer.ui.music.MusicTags(album = "Album"))
        disk.writeMusic("audio", mapOf(iso.name to saved))
        disk.writeListing("audio", listOf(iso))
        val reopened = FolderIndexDisk(disk.sourceDir)
        assertEquals(saved, reopened.readMusic("audio")[iso.name])
        reopened.writeListing("audio", listOf(iso.copy(lastModifiedMs = 43)))
        assertTrue(reopened.readMusic("audio").isEmpty())
    }

    @Test
    fun discCacheSurvivesReloadAndTracksBluRayInputs() = withDisk { disk ->
        val disc = IndexedDisc("disc", 0, 42, false, null)
        val other = IndexedDisc("data", 1200, 11, false, null, other = true)
        disk.writeDisc("Film/BDMV", disc)
        disk.writeDisc("Film/data.iso", other)
        val reopened = FolderIndexDisk(disk.sourceDir)
        reopened.writeListing("Film/BDMV/PLAYLIST", emptyList())
        assertNull(reopened.readDisc("Film/BDMV"))
        reopened.writeDisc("Film/BDMV", disc)
        reopened.writeListing("Film/BDMV/CLIPINF", emptyList())
        assertNull(reopened.readDisc("Film/BDMV"))
        assertEquals(other, reopened.readDisc("Film/data.iso"))
        reopened.writeDisc("Film/BDMV", disc)
        reopened.writeListing("Film/BDMV/STREAM", emptyList())
        assertNull(reopened.readDisc("Film/BDMV"))
    }

    @Test
    fun albumOrderAndParsedPlaylistsSurviveReloadUntilTheListingChanges() = withDisk { disk ->
        val stamps = listOf(MusicStamp("a.flac", 123, 7), MusicStamp("b.flac", 456, 8))
        val order = IndexedGroups(stamps, listOf(listOf(1, 0)))
        val parsed = IndexedMusic(25, 2, com.hippo.ehviewer.ui.music.MusicTags(), listOf(com.hippo.ehviewer.ui.music.PlaylistEntry("a.flac")), 0)
        disk.writeGroups("album", order)
        disk.writeMusic("album", mapOf("a.m3u8" to parsed))
        val reopened = FolderIndexDisk(disk.sourceDir)
        val saved = requireNotNull(reopened.readGroups("album"))
        assertEquals(order, saved)
        assertTrue(saved.matches(stamps))
        assertEquals(listOf(listOf(0, 1)), saved.groupsFor(stamps.reversed(), allowReorder = true))
        assertNull(saved.groupsFor(stamps.reversed(), allowReorder = false))
        assertNull(saved.groupsFor(stamps.map { it.copy(modified = 10) }, allowReorder = true))
        assertFalse(saved.matches(stamps.drop(1)))
        assertFalse(saved.matches(stamps + MusicStamp("c.flac", 55, 9)))
        assertFalse(saved.matches(stamps.map { it.copy(modified = 10) }))
        assertFalse(saved.matches(stamps.map { it.copy(size = 55) }))
        assertFalse(saved.copy(groups = listOf(listOf(1, 1))).matches(stamps))
        assertEquals(parsed, reopened.readMusic("album")["a.m3u8"])
        reopened.removeUnder("album")
        assertNull(reopened.readGroups("album"))
    }

    @Test
    fun musicTagsSurviveReloadAndFollowSlimFileChanges() = withDisk { disk ->
        val files = listOf("one", "two", "three", "four").map {
            BrowseEntryRemote.RegularFile("$it.flac", size = 1200, lastModifiedMs = 42)
        }
        disk.writeListing("album", files)
        val saved = files.associate { it.name to IndexedMusic(it.size, it.lastModifiedMs, com.hippo.ehviewer.ui.music.MusicTags(title = it.name)) }
        disk.writeMusic("album", saved)
        val reopened = FolderIndexDisk(disk.sourceDir)
        assertEquals(saved, reopened.readMusic("album"))
        assertEquals(setOf("album"), reopened.loadAllListings().keys)
        val refreshed = replaceSlimDirectFilesFromLive(
            files,
            listOf(
                RemoteChild("one.flac", false, size = 1200, lastModifiedMs = 42),
                RemoteChild("two.flac", false, size = 1400, lastModifiedMs = 42),
                RemoteChild("three.flac", false, size = 1200, lastModifiedMs = 43),
            ),
            "album",
        )
        reopened.writeListing("album", refreshed)
        assertEquals(setOf("one.flac"), reopened.readMusic("album").keys)
        reopened.removeUnder("album")
        assertTrue(reopened.readMusic("album").isEmpty())
    }

    private val photos = listOf(
        BrowseEntryRemote.Directory(
            name = "Comics",
            hasVideo = false,
            hasGallery = true,
            presence = DirPresence.Navigable,
        ),
        BrowseEntryRemote.RegularFile(name = "readme.txt", fileName = "readme.txt"),
    )
    private val comics = listOf(
        BrowseEntryRemote.FolderGallery(
            name = "Gal",
            relativeName = "",
            pageCount = 2,
            pageCountCapped = false,
            coverFileName = "a.jpg",
            imageFileNames = listOf("a.jpg", "b.jpg"),
        ),
        BrowseEntryRemote.RegularFile(name = "a.jpg", fileName = "a.jpg"),
        BrowseEntryRemote.RegularFile(name = "b.jpg", fileName = "b.jpg"),
    )

    @Test
    fun refreshedPhotosAndEmptyResultsSurviveDiskReload() = withDisk { disk ->
        val refreshed = FolderGalleryIndex.refreshedPhotoGridListing(
            comics,
            "Gal",
            listOf(RemoteChild("new.webp", false, size = 123, lastModifiedMs = 456)),
        )
        assertTrue(disk.writeListing("photos/album", refreshed))
        val saved = disk.readListing("photos/album")!!
        assertEquals(listOf("new.webp"), FolderGalleryIndex.namesFromListing("photos/album", saved, "photos/album"))
        val image = saved.filterIsInstance<BrowseEntryRemote.RegularFile>().single()
        assertEquals(123L, image.size)
        assertEquals(456L, image.lastModifiedMs)
        assertTrue(disk.writeListing("photos/album", FolderGalleryIndex.refreshedPhotoGridListing(saved, "Gal", emptyList())))
        assertEquals(emptyList<BrowseEntryRemote>(), disk.readListing("photos/album"))
        assertTrue(FolderIndexDisk.listingFile(disk.sourceDir, "photos/album").isFile)
    }

    @Test
    fun saveOneFolderDoesNotRewriteSiblingFile() = withDisk { disk ->
        assertTrue(disk.writeMeta("cfg"))
        assertTrue(disk.writeListing("photos", photos))
        val photosFile = FolderIndexDisk.listingFile(disk.sourceDir, "photos")
        val before = photosFile.readText()
        assertTrue(disk.writeListing("photos/comics", comics))
        assertEquals(before, photosFile.readText())
        assertEquals(photos, disk.readListing("photos"))
        assertEquals(comics, disk.readListing("photos/comics"))
        assertFalse(File(disk.sourceDir.parentFile, "${disk.sourceDir.name}.json").exists())
    }

    @Test
    fun rootListingUsesReservedName() = withDisk { disk ->
        assertTrue(disk.writeListing("", photos))
        val root = FolderIndexDisk.listingFile(disk.sourceDir, "")
        assertEquals("@.json", root.name)
        assertTrue(root.isFile)
        assertEquals("%40", FolderIndexDisk.encodeSegment("@"))
        assertNotEquals(root, FolderIndexDisk.listingFile(disk.sourceDir, "@"))
        assertEquals(photos, disk.readListing(""))
    }

    @Test
    fun zipAsDirKeysNestUnderEncodedZipName() = withDisk { disk ->
        val zipRoot = listOf(
            BrowseEntryRemote.Directory(
                name = "Album",
                presence = DirPresence.Navigable,
                hasVideo = false,
                hasGallery = true,
            ),
        )
        val album = listOf(BrowseEntryRemote.RegularFile(name = "01.jpg", fileName = "01.jpg"))
        assertTrue(disk.writeListing("share/pack.zip", zipRoot))
        assertTrue(disk.writeListing("share/pack.zip/Album", album))
        val zipFile = FolderIndexDisk.listingFile(disk.sourceDir, "share/pack.zip")
        val albumFile = FolderIndexDisk.listingFile(disk.sourceDir, "share/pack.zip/Album")
        assertEquals("pack.zip.json", zipFile.name)
        assertTrue(albumFile.path.startsWith(zipFile.parentFile!!.resolve("pack.zip").path))
        assertEquals(zipRoot, disk.readListing("share/pack.zip"))
        assertEquals(album, disk.readListing("share/pack.zip/Album"))
    }

    @Test
    fun removeUnderDeletesNestedListingsOnly() = withDisk { disk ->
        assertTrue(disk.writeListing("share", photos))
        assertTrue(disk.writeListing("share/pack.zip", comics))
        assertTrue(disk.writeListing("share/pack.zip/Album", comics))
        assertTrue(disk.writeListing("other", photos))
        disk.removeUnder("share/pack.zip")
        assertEquals(photos, disk.readListing("share"))
        assertNull(disk.readListing("share/pack.zip"))
        assertNull(disk.readListing("share/pack.zip/Album"))
        assertEquals(photos, disk.readListing("other"))
        disk.removeUnder("")
        assertEquals(photos, disk.readListing("share"))
        assertEquals(photos, disk.readListing("other"))
    }

    @Test
    fun migrateV5BlobSplitsIntoPerFolderFilesAndSkipsExisting() {
        val sourceDir = newTempDir()
        val blob = File(sourceDir.parentFile, "smb_9.json")
        try {
            blob.writeText(v5BlobJson(mapOf("" to photos, "photos" to comics, "photos/deep" to photos)))
            val existing = listOf(BrowseEntryRemote.RegularFile(name = "kept.txt", fileName = "kept.txt"))
            val disk = FolderIndexDisk(sourceDir)
            assertTrue(disk.writeListing("photos", existing))
            assertTrue(FolderIndexDisk.migrateFromV5Blob(blob, sourceDir))
            assertEquals("host|share", disk.readMeta()?.configKey)
            assertEquals(photos, disk.readListing(""))
            assertEquals(existing, disk.readListing("photos"))
            assertEquals(photos, disk.readListing("photos/deep"))
            assertEquals(3, disk.loadAllListings().size)
            assertFalse(FolderIndexDisk.listingFile(sourceDir, "photos").readText().contains("a.jpg"))
        } finally {
            blob.delete()
            sourceDir.deleteRecursively()
        }
    }

    @Test
    fun loadAllListingsFindsEveryWrittenFolder() = withDisk { disk ->
        assertTrue(disk.writeListing("a", photos))
        assertTrue(disk.writeListing("b", comics))
        val other = FolderIndexDisk(disk.sourceDir)
        assertEquals(photos, other.readListing("a"))
        assertEquals(setOf("a", "b"), other.loadAllListings().keys)
    }

    @Test
    fun largeFolderListingRoundTripsWithoutDroppingFiles() = withDisk { disk ->
        val names = (1..2500).map { i -> "page-%04d.jpg".format(i) }
        val listing = FolderGalleryIndex.listingFromImageNames("Huge", names)
        assertTrue(disk.writeListing("photos/huge", listing))
        val read = disk.readListing("photos/huge")
        assertEquals(listing.size, read?.size)
        assertEquals(
            names,
            read?.filterIsInstance<BrowseEntryRemote.FolderGallery>()?.single()?.imageFileNames,
        )
        assertEquals(
            names.size,
            read?.filterIsInstance<BrowseEntryRemote.RegularFile>()?.size,
        )
        val raw = FolderIndexDisk.listingFile(disk.sourceDir, "photos/huge").readText()
        assertFalse(raw.contains("\"kind\":\"file\""))
        assertTrue(raw.contains("\"imageFileNames\""))
    }

    @Test
    fun compactOmitsCurrentDirImageFilesAndKeepsOthers() {
        val listing = comics + BrowseEntryRemote.RegularFile(name = "note.txt", fileName = "note.txt") +
            BrowseEntryRemote.RegularFile(name = "hidden.jpg", fileName = "hidden.jpg", hidden = true) +
            BrowseEntryRemote.FolderGallery(
                name = "@S",
                relativeName = "S/leaf",
                pageCount = 1,
                coverFileName = "c.jpg",
                imageFileNames = listOf("c.jpg"),
            )
        val compact = FolderIndexDisk.compactListingEntries(listing)
        assertTrue(compact.none { it is BrowseEntryRemote.RegularFile && it.name == "a.jpg" })
        assertTrue(compact.any { it is BrowseEntryRemote.RegularFile && it.name == "note.txt" })
        assertTrue(compact.any { it is BrowseEntryRemote.RegularFile && it.name == "hidden.jpg" })
        assertEquals(
            comics,
            FolderIndexDisk.expandListingEntries(
                FolderIndexDisk.compactListingEntries(comics),
            ),
        )
    }

    @Test
    fun legacyDuplicateImageFilesStillLoad() = withDisk { disk ->
        val file = FolderIndexDisk.listingFile(disk.sourceDir, "legacy")
        file.parentFile?.mkdirs()
        file.writeText(
            """
            {"version":${FolderIndexDisk.BROWSE_LAYOUT_VERSION},"dir":"legacy","entries":[
              {"kind":"folder_gallery","name":"Gal","relativeName":"","pageCount":2,
               "coverFileName":"a.jpg","imageFileNames":["a.jpg","b.jpg"]},
              {"kind":"file","name":"a.jpg","fileName":"a.jpg","size":11},
              {"kind":"file","name":"b.jpg","fileName":"b.jpg"}
            ]}
            """.trimIndent(),
        )
        val read = disk.readListing("legacy")!!
        val files = read.filterIsInstance<BrowseEntryRemote.RegularFile>()
        assertEquals(2, files.size)
        assertEquals(11L, files.single { it.name == "a.jpg" }.size)
        assertEquals(
            listOf("a.jpg", "b.jpg"),
            read.filterIsInstance<BrowseEntryRemote.FolderGallery>().single().imageFileNames,
        )
    }

    @Test
    fun longFolderNameStillRoundTripsViaHashSuffix() = withDisk { disk ->
        val name = "n".repeat(300)
        val encoded = FolderIndexDisk.encodeSegment(name)
        assertTrue(encoded.length <= 200)
        assertTrue("~" in encoded)
        assertTrue(disk.writeListing(name, photos))
        assertEquals(photos, disk.readListing(name))
        assertEquals(name, disk.loadAllListings().keys.single())
    }

    @Test
    fun v5EmptyRootKeyParses() {
        val blob = File.createTempFile("legacy", ".json")
        try {
            blob.writeText(
                buildJsonObject {
                    put("version", 5)
                    put("configKey", "k")
                    put(
                        "folders",
                        buildJsonObject {
                            put("", v5Entries(photos))
                        },
                    )
                }.toString(),
            )
            val parsed = FolderIndexDisk.parseV5Blob(blob)!!
            assertEquals(photos, parsed.folders[""])
            assertEquals("k", parsed.configKey)
        } finally {
            blob.delete()
        }
    }

    private fun v5BlobJson(folders: Map<String, List<BrowseEntryRemote>>): String = buildJsonObject {
        put("version", 5)
        put("configKey", "host|share")
        put(
            "folders",
            buildJsonObject {
                for ((dir, entries) in folders) {
                    put(dir, v5Entries(entries))
                }
            },
        )
    }.toString()

    private fun v5Entries(entries: List<BrowseEntryRemote>): JsonArray {
        val objects = FolderIndexDisk.compactListingEntries(entries).map { entry ->
            when (entry) {
                is BrowseEntryRemote.Directory -> JsonObject(
                    buildMap {
                        put("kind", JsonPrimitive("directory"))
                        put("name", JsonPrimitive(entry.name))
                        put("relativeName", JsonPrimitive(entry.relativeName))
                        put("hasVideo", JsonPrimitive(entry.hasVideo))
                        put("hasGallery", JsonPrimitive(entry.hasGallery))
                        put("presence", JsonPrimitive(entry.presence.name))
                    },
                )
                is BrowseEntryRemote.FolderGallery -> JsonObject(
                    buildMap {
                        put("kind", JsonPrimitive("folder_gallery"))
                        put("name", JsonPrimitive(entry.name))
                        put("relativeName", JsonPrimitive(entry.relativeName))
                        put("pageCount", JsonPrimitive(entry.pageCount))
                        put("coverFileName", JsonPrimitive(entry.coverFileName.orEmpty()))
                        put(
                            "imageFileNames",
                            JsonArray(entry.imageFileNames.map { JsonPrimitive(it) }),
                        )
                    },
                )
                is BrowseEntryRemote.RegularFile -> JsonObject(
                    mapOf(
                        "kind" to JsonPrimitive("file"),
                        "name" to JsonPrimitive(entry.name),
                        "fileName" to JsonPrimitive(entry.fileName),
                    ),
                )
                else -> error(entry)
            }
        }
        return JsonArray(objects)
    }

    private fun withDisk(block: (FolderIndexDisk) -> Unit) {
        val dir = newTempDir()
        try {
            block(FolderIndexDisk(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun newTempDir(): File = createTempDirectory("folder-index").toFile()
}
