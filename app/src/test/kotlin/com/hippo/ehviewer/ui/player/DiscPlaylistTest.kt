package com.hippo.ehviewer.ui.player

import com.hippo.ehviewer.library.ArchiveByteSource
import com.hippo.ehviewer.library.FileArchiveByteSource
import com.hippo.ehviewer.library.FolderIndexDisk
import com.hippo.ehviewer.provider.ExternalHttpStreamServer
import com.hippo.ehviewer.ui.music.dvdAudioFiles
import com.hippo.ehviewer.ui.music.dvdAudioTags
import com.hippo.ehviewer.ui.music.hasDvdAudio
import com.hippo.ehviewer.ui.music.isMusic
import java.io.File
import java.nio.ByteBuffer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class DiscPlaylistTest {
    @Test
    fun discHttpRangesUseIndependentReadersAndOnlySelectedTitleBytes() {
        val file = File.createTempFile("disc", ".iso")
        try {
            file.writeText("0123456789")
            val parts = listOf(DiscPart("a", DiscExtent(6, 2)), DiscPart("b", DiscExtent(1, 3)))
            val title = DiscTitle("feature.vob", 1000, parts)
            val playlist = DiscPlaylist(listOf(title.copy(parts = parts.take(1)), title), 1) { FileArchiveByteSource(file) }
            fun body() = ExternalHttpStreamServer.ArchiveBody(playlist.openTitle(playlist.initialIndex))
            body().use { first ->
                assertEquals(5L, first.size)
                val bytes = ByteArray(5)
                assertEquals(2, first.readAt(0, bytes, 0, 5))
                body().use { second -> assertEquals(3, second.readAt(2, bytes, 2, 3)) }
                assertEquals("67123", String(bytes))
                assertEquals(0, first.readAt(5, bytes, 0, 1))
                assertEquals(1, first.readAt(1, bytes, 0, 1))
                assertEquals('7'.code.toByte(), bytes[0])
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun chaptersUseTheJoinedTimelineAndMenusDoNotOutrankTheFeature() {
        fun program(count: Int, name: String): DiscProgram {
            val data = ByteBuffer.allocate(600)
            data.put("MPLS0200".toByteArray()).putInt(40).putInt(500).putShort(46, count.toShort())
            repeat(count) {
                val pos = 50 + 34 * it
                data.position(pos)
                data.putShort(32).put("00001M2TS".toByteArray()).putInt(pos + 14, 45000).putInt(pos + 18, 9045000)
            }
            data.putShort(504, 2).put(507, 1).putInt(510, 45000).put(521, 1).putShort(522, 1).putInt(524, 90000)
            return bluRayProgram(name, data.array()) { DiscTitle(it, 0, listOf(DiscPart(it, DiscExtent(0, 1024)))) }
        }
        val loop = program(12, "menu.mpls")
        val feature = program(2, "feature.mpls")
        val short = program(1, "short.mpls")
        val streams = bluRayStreams(mapOf("small.m2ts" to listOf(DiscExtent(0, 1024)), "large.m2ts" to listOf(DiscExtent(0, 100L shl 20))))
        val programs = listOf(loop, short, feature) + streams
        assertEquals(listOf(0L, 201000L), feature.title.chapters.map { it.startMs })
        assertEquals(listOf("feature.mpls", "large.m2ts"), programs.playerPrograms().map { it.name })
        assertEquals(feature, VideoDisc(InternalVideoSource.Local("test.iso"), programs, emptyMap()).feature)
        assertEquals(true, short in programs.playerPrograms(short))
    }

    @Test
    fun readsAudioAndPgsLanguagesByTransportPid() {
        val clip = ByteBuffer.allocate(64)
        clip.put("HDMV0200".toByteArray()).putInt(12, 20)
        clip.position(20)
        clip.putInt(25).put(0).put(1).putInt(0).putShort(256).put(2).put(0)
        clip.putShort(0x1203).put(4).put(0x90.toByte()).put("jpn".toByteArray())
        clip.putShort(0x1101).put(5).put(0x86.toByte()).put(0x61).put("eng".toByteArray())
        assertEquals(mapOf(0x1101 to "eng", 0x1203 to "jpn"), parseClipLanguages(clip.array()))
        assertEquals(emptyMap<Int, String>(), parseClipLanguages(clip.array().copyOf(48)))
    }

    @Test
    fun readsChainedBluRayStreamWithoutPlaylist() {
        val image = ByteBuffer.allocate(600 * 2048).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        fun sector(n: Int) = image.slice(n * 2048, 2048).order(image.order())
        sector(256).putShort(2).putInt(16, 6144).putInt(20, 257)
        sector(257).putShort(5).putInt(188, 300)
        sector(258).putShort(6).putInt(212, 2048).putInt(268, 2).putShort(256, 1)
            .put(441, 6).put(451, "*UDF Metadata Partition".toByteArray()).putInt(486, 1)
        sector(259).putShort(8)
        sector(301).putShort(266).putLong(56, 20480).putInt(212, 8).putInt(216, 20480).putInt(220, 10)
        sector(310).putShort(256).putInt(404, 1).putShort(408, 1)
        fun directory(block: Int, name: String) {
            sector(block).putShort(266).putLong(56, 2048).putInt(212, 8).putInt(216, 2048).putInt(220, block - 309)
            sector(block + 1).putShort(257).put(18, if (name.endsWith("M2TS")) 0 else 2)
                .put(19, (name.length + 1).toByte()).putInt(24, block - 308).putShort(28, 1).put(38, 8).put(39, name.toByteArray())
        }
        directory(311, "BDMV")
        directory(313, "STREAM")
        directory(315, "00001.M2TS")
        sector(317).putShort(266).putShort(34, 1).putLong(56, 4096).putInt(212, 32)
            .putInt(216, 2048).putInt(220, 40).putInt(232, 2048 or (3 shl 30)).putInt(236, 50)
        sector(350).putShort(258).putInt(20, 16).putInt(24, 2048).putInt(28, 60)
        val file = File.createTempFile("bdmv", ".iso")
        try {
            file.writeBytes(image.array())
            assertEquals(true, FileArchiveByteSource(file).use { DiscImage(it).hasVideoRoot() })
            FileArchiveByteSource(file).use {
                assertEquals(listOf(DiscEntry("BDMV", true)), DiscImage(it).list(""))
                assertEquals(listOf(DiscEntry("00001.M2TS", false)), DiscImage(it).list("BDMV/STREAM"))
                assertEquals(listOf(340L, 360L), DiscImage(it).file("BDMV/STREAM/00001.M2TS").map { part -> part.offset / 2048 })
            }
            val title = FileArchiveByteSource(file).use { readDiscImage(it).single() }
            assertEquals("00001.M2TS", title.name)
            assertEquals(listOf(340L, 360L), title.parts.map { it.range.offset / 2048 })
        } finally {
            file.delete()
        }
    }

    @Test
    fun sacdDoesNotEnterVideoScanner() = runBlocking {
        val file = File.createTempFile("sacd", ".iso")
        try {
            file.writeBytes(ByteArray(510 * 2048) + "SACDMTOC".toByteArray())
            var recognized = false
            val disc = InternalVideoSource.Local(file.path).scanDisc(onSacd = { recognized = true }) {}
            assertEquals(null, disc)
            assertEquals(true, recognized)
        } finally {
            file.delete()
        }
    }

    @Test
    fun dvdFolderDefersTitleScanUntilPlayback() = runBlocking {
        val parent = kotlin.io.path.createTempDirectory().toFile()
        try {
            val root = parent.resolve("VIDEO_TS").apply { mkdirs() }
            val source = InternalVideoSource.Local(root.path)
            val lookup = DiscLookup(null, root.name, 0, 0)
            root.resolve("VTS_01_0.IFO").writeText("bad")
            assertEquals(null, lookup.read(source, false) { error("Unexpected title scan") })
            root.resolve("VTS_01_1.VOB").writeBytes(ByteArray(2048))
            val listed = requireNotNull(lookup.read(source, false) { error("Unexpected title scan") })
            assertEquals(null, listed.video)
            val disc = VideoDisc(source, emptyList(), emptyMap(), lookup = lookup)
            assertEquals(2, DiscBrowser(disc).list().size)
            assertEquals("VTS_01_1.VOB", disc.resolve().feature.name)
        } finally {
            parent.deleteRecursively()
        }
    }

    @Test
    fun folderScanUsesEachRealStreamOnceLargestFirst() = runBlocking {
        val parent = kotlin.io.path.createTempDirectory().toFile()
        try {
            val root = parent.resolve("BDMV")
            val lists = root.resolve("PLAYLIST").apply { mkdirs() }
            root.resolve("STREAM").apply { mkdirs() }.resolve("00001.m2ts").writeBytes(ByteArray(192))
            root.resolve("STREAM/00042.m2ts").writeBytes(ByteArray(768))
            root.resolve("STREAM/00009.M2TS").writeBytes(ByteArray(768))
            root.resolve("STREAM/empty.m2ts").createNewFile()
            root.resolve("STREAM/cover.jpg").writeBytes(ByteArray(1024))
            lists.resolve("broken.mpls").writeText("bad")
            for ((number, times) in listOf(3, 1).withIndex()) {
                val data = ByteBuffer.allocate(200)
                data.put("MPLS0200".toByteArray()).putInt(40).putShort(46, times.toShort())
                repeat(times) {
                    val i = 50 + 34 * it
                    data.position(i)
                    data.putShort(32).put("00001M2TS".toByteArray()).putInt(i + 18, 45000 * (number + 1))
                }
                lists.resolve("0000$number.mpls").writeBytes(data.array())
            }
            val disc = requireNotNull(InternalVideoSource.Local(root.path).scanDisc {})
            assertEquals(listOf("00009.M2TS · 768 B", "00042.m2ts · 768 B", "00001.m2ts · 192 B"), disc.programs.map { it.label })
            val playlist = disc.playlist(disc.programs.last())
            assertEquals(1, playlist.initialIndex)
            assertEquals(listOf("00009.M2TS", "00001.m2ts"), playlist.streamSources?.map { it.displayName })
            assertEquals(listOf(null, null), playlist.titles.map { it.inTicks })
            val playback = disc.withPlaylists()
            assertEquals("00000.mpls", playback.feature.name)
            assertEquals(3000L, playback.feature.title.durationMs)
            assertEquals(3, playback.feature.title.spans.size)
            assertEquals(listOf("00000.mpls"), playback.playlist(playback.feature).titles.map { it.listName })
            val browser = DiscBrowser(disc)
            assertEquals(setOf("PLAYLIST", "STREAM"), browser.list().map { it.name }.toSet())
            assertEquals(5, browser.child("STREAM").list().size)
            val disk = FolderIndexDisk(parent.resolve("index"))
            val saved = IndexedDisc(disc.root.identity, 0, root.lastModified(), false, disc)
            disk.writeDisc("Movie/BDMV", saved)
            root.deleteRecursively()
            val reopened = FolderIndexDisk(disk.sourceDir)
            assertEquals(saved, reopened.readDisc("Movie/BDMV"))
            reopened.writeListing("Movie/BDMV/STREAM", emptyList())
            assertEquals(null, reopened.readDisc("Movie/BDMV"))
            reopened.writeDisc("Movie/BDMV", saved)
            reopened.removeUnder("Movie/BDMV")
            assertEquals(null, reopened.readDisc("Movie/BDMV"))
            assertEquals("00009.M2TS", disc.source(disc.feature).displayName)
            assertEquals(2, disc.playlist(disc.programs.last()).titles.size)
        } finally {
            parent.deleteRecursively()
        }
    }

    @Test
    fun repeatedClipsKeepPlaylistOrderAndDuration() {
        val data = ByteBuffer.allocate(200)
        data.put("MPLS0200".toByteArray()).putInt(40)
        data.putShort(46, 3)
        for ((i, id) in listOf("00009", "00002", "00009").withIndex()) {
            data.position(50 + 34 * i)
            data.putShort(32).put("${id}M2TS".toByteArray())
            data.position(data.position() + 3)
            data.putInt(27000000).putInt(27000000 + 45000 * (i + 1))
        }
        val titles = bluRayTitles(data.array()) { listOf(DiscPart(it, DiscExtent(0, 400))) }
        assertEquals(listOf("00009.m2ts", "00002.m2ts", "00009.m2ts"), titles.map { it.name })
        assertEquals("00002.m2ts · 0:00:02", titles[1].label)
    }

    @Test
    fun dvdCellSpansTwoVobs() {
        val data = ByteBuffer.allocate(4096)
        data.put("DVDVIDEO-VTS".toByteArray()).putInt(204, 1)
        data.putShort(2048, 1).put(2056, 0x81.toByte()).putInt(2060, 16)
        data.put(2067, 1).put(2070, 0x16).putShort(2064 + 232, 236)
        data.putInt(2308, 1).putInt(2320, 2)
        val title = dvdTitles("VTS_02", data.array()) { listOf(DiscPart(it, DiscExtent(0, 4096))) }.single()
        assertEquals(16000L, title.durationMs)
        assertEquals(listOf(DiscPart("VTS_02_1.VOB", DiscExtent(2048, 2048)), DiscPart("VTS_02_2.VOB", DiscExtent(0, 2048))), title.parts)
    }

    @Test
    fun dvdListsTimedIfoTitlesBeforeCompleteVobs() {
        val data = ByteBuffer.allocate(4096)
        data.put("DVDVIDEO-VTS".toByteArray()).putInt(204, 1)
        data.putShort(2048, 2)
        for (index in 0..1) {
            val descriptor = 2056 + index * 8
            val pgc = 2080 + index * 300
            data.put(descriptor, 0x81.toByte()).putInt(descriptor + 4, pgc - 2048)
            data.put(pgc + 3, 1).put(pgc + 6, (0x16 + index).toByte()).putShort(pgc + 232, 236)
            data.putInt(pgc + 244, 1).putInt(pgc + 256, 2)
        }
        val paths = listOf("VTS_02_2.VOB", "VTS_02_0.IFO", "VTS_02_1.VOB", "VIDEO_TS.VOB")
        val programs = dvdPrograms(paths, {}, { data.array() }) { listOf(DiscPart(it, DiscExtent(0, 4096))) }
        val disc = VideoDisc(InternalVideoSource.Local("/disc.iso"), programs, emptyMap())
        val playlist = disc.playlist(programs.last())
        assertEquals(4, playlist.initialIndex)
        assertEquals(
            listOf("VTS_02_0.IFO #1 · 0:00:16", "VTS_02_0.IFO #2 · 0:00:17", "VIDEO_TS.VOB · 4.0 KB", "VTS_02_1.VOB · 4.0 KB", "VTS_02_2.VOB · 4.0 KB"),
            programs.map { it.label },
        )
        assertEquals(programs.map { it.label }, playlist.titles.map { it.label })
        assertEquals(2, playlist.titles.first().parts.size)
        assertEquals(DiscExtent(0, 4096), playlist.titles.last().parts.single().range)
        assertEquals(programs[1], disc.feature)
    }

    @Test
    fun readsAcrossExtentsAndSeeksBack() {
        val temp = File.createTempFile("disc", ".iso")
        try {
            temp.writeText("123456789")
            val parts = listOf(DiscPart("a", DiscExtent(5, 2)), DiscPart("b", DiscExtent(1, 3)))
            DiscStream(parts) { FileArchiveByteSource(temp) }.use {
                assertEquals("67234", String(it.discBytes(0, 5)))
                assertEquals("34", String(it.discBytes(3, 2)))
                assertEquals("72", String(it.discBytes(1, 2)))
            }
        } finally {
            temp.delete()
        }
    }

    @Test
    fun videoOriginUsesFirstVideoPesTimestamp() {
        val packet = ByteBuffer.allocate(192)
        packet.putInt(4, 0x47401110)
        packet.putInt(8, 0x1e0)
        packet.put(15, 0x80.toByte())
        packet.put(17, 0x21)
        packet.putShort(18, 5)
        packet.putShort(20, 1)
        assertEquals(65536L, videoPts(packet.array()))
    }

    @Test
    fun iso9660UsesUnclippedStreamExtents() {
        val image = ByteBuffer.allocate(25 * 2048).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        image.position(16 * 2048)
        image.put(1).put("CD001".toByteArray())
        fun record(offset: Int, name: String, block: Int, directory: Boolean): Int {
            val length = (34 + name.length) and -2
            image.put(offset, length.toByte()).putInt(offset + 2, block).putInt(offset + 10, 2048)
            if (directory) image.put(offset + 25, 2)
            image.put(offset + 32, name.length.toByte()).position(offset + 33)
            image.put(name.toByteArray())
            return offset + length
        }
        record(16 * 2048 + 156, "R", 17, true)
        record(17 * 2048, "BDMV", 18, true)
        val next = record(18 * 2048, "PLAYLIST", 19, true)
        val info = record(next, "STREAM", 20, true)
        record(info, "CLIPINF", 23, true)
        record(23 * 2048, "00800.CLPI;1", 24, false)
        record(19 * 2048, "00800.MPLS;1", 21, false)
        record(20 * 2048, "00800.M2TS;1", 22, false)
        image.position(21 * 2048)
        val playlist = image.slice()
        playlist.put("MPLS0200".toByteArray()).putInt(40).putShort(46, 1)
        playlist.position(50)
        playlist.putShort(32).put("00800M2TS".toByteArray()).putInt(64, 0).putInt(68, 90000)
        val temp = File.createTempFile("feature", ".iso")
        try {
            temp.writeBytes(image.array())
            FileArchiveByteSource(temp).use { file ->
                val reads = mutableListOf<Long>()
                val counted = object : ArchiveByteSource by file {
                    override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
                        reads.add(offset / 2048)
                        return file.readAt(offset, buf, off, len)
                    }
                }
                assertEquals(true, DiscImage(counted).hasVideoRoot())
                assertEquals(listOf(16L, 17L), reads)
            }
            FileArchiveByteSource(temp).use {
                assertEquals(listOf("BDMV"), DiscImage(it).list("").map { entry -> entry.name })
                assertEquals(listOf("PLAYLIST", "STREAM", "CLIPINF"), DiscImage(it).list("BDMV").map { entry -> entry.name })
            }
            val program = FileArchiveByteSource(temp).use { imagePrograms(it) }.last()
            assertEquals("00800.M2TS · 2.0 KB", program.label)
            val title = FileArchiveByteSource(temp).use { readDiscImage(it) }.single()
            assertEquals("00800.M2TS", title.name)
            assertEquals("00800.MPLS", title.listName)
            assertEquals(2000L, title.durationMs)
            assertEquals(0L, title.inTicks)
            assertEquals(DiscExtent(24L * 2048, 2048), title.clipInfo.single().range)
            assertEquals(DiscExtent(22L * 2048, 2048), title.parts.single().range)
        } finally {
            temp.delete()
        }
    }

    @Test
    fun dvdAudioImageIndexesTracksAcrossAudioObjectFiles() {
        val sector = 2048
        val image = ByteBuffer.allocate(26 * sector).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        image.position(16 * sector)
        image.put(1).put("CD001".toByteArray())
        fun record(offset: Int, name: String, block: Int, sectors: Int, directory: Boolean = false): Int {
            val length = (34 + name.length) and -2
            image.put(offset, length.toByte()).putInt(offset + 2, block).putInt(offset + 10, sectors * sector)
            if (directory) image.put(offset + 25, 2)
            image.put(offset + 32, name.length.toByte()).position(offset + 33)
            image.put(name.toByteArray())
            return offset + length
        }
        record(16 * sector + 156, "R", 17, 1, directory = true)
        val video = record(17 * sector, "AUDIO_TS", 18, 1, directory = true)
        record(video, "VIDEO_TS", 19, 1, directory = true)
        val first = record(18 * sector, "ATS_01_0.IFO;1", 20, 2)
        val second = record(first, "ATS_01_1.AOB;1", 22, 1)
        record(second, "ATS_01_2.AOB;1", 24, 2)
        image.position(20 * sector)
        val ifo = image.slice().order(java.nio.ByteOrder.BIG_ENDIAN)
        ifo.put("DVDAUDIO-ATS".toByteArray()).putInt(204, 1)
        ifo.putShort(sector, 1).putInt(sector + 4, 119).putInt(sector + 12, 16)
        val title = sector + 16
        ifo.put(title + 2, 2).putShort(title + 14, 80)
        ifo.putInt(title + 26, 90000).putInt(title + 46, 180000)
        ifo.putInt(title + 60, 0).putInt(title + 64, 1)
        ifo.putInt(title + 72, 2).putInt(title + 76, 2)

        val file = File.createTempFile("dvd-audio", ".iso")
        try {
            file.writeBytes(image.array())
            FileArchiveByteSource(file).use { source ->
                assertEquals(false, DiscImage(source).hasVideoRoot())
                assertEquals(true, source.dvdAudioFiles().hasDvdAudio())
                val tags = source.dvdAudioTags("Concert.iso")
                val tracks = requireNotNull(tags.cue)
                assertEquals("Concert", tags.album)
                assertEquals(listOf(1, 2), tracks.map { it.trackNumber })
                assertEquals(listOf(1000L, 2000L), tracks.map { it.playingTimeMs(tags.durationMs) })
                assertEquals(listOf(DiscExtent(22L * sector, 2048), DiscExtent(24L * sector, 2048)), tracks[0].dvdAudio)
                assertEquals(listOf(DiscExtent(25L * sector, 2048)), tracks[1].dvdAudio)
            }
            assertEquals(true, isMusic("ATS_01_1.AOB"))
            assertEquals(true, isMusic("Track 01.mlp"))
        } finally {
            file.delete()
        }
    }
}
