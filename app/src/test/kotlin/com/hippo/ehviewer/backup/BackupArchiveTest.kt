package com.hippo.ehviewer.backup

import com.ehviewer.core.data.model.asEntity
import com.ehviewer.core.model.BaseGalleryInfo
import com.hippo.ehviewer.library.HistoryThumbKey
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.LocalHistoryTarget
import com.hippo.ehviewer.library.SMB_FILE_TOKEN
import com.hippo.ehviewer.library.stableGalleryId
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupArchiveTest {
    @Test
    fun remapsNetworkHistoryAndItsThumbnailToTheRestoredSource() {
        val row = BaseGalleryInfo(
            gid = stableGalleryId(1, "smbf:video.mkv"),
            token = SMB_FILE_TOKEN,
            title = "Video",
            uploader = "1\u0000video.mkv",
            thumbKey = HistoryThumbKey.videoSmb(1, "video.mkv"),
        ).asEntity()
        assertFalse(HistorySourceMap(emptyMap(), emptyMap(), mapOf(1L to 12L)).remap(row))
        assertTrue(HistorySourceMap(emptyMap(), mapOf(1L to 7L), emptyMap()).remap(row))
        assertEquals(LocalHistoryTarget.SmbFile(7, "video.mkv"), LocalHistory.parse(row))
        assertEquals(stableGalleryId(7, "smbf:video.mkv"), row.gid)
        assertEquals(HistoryThumbKey.videoSmb(7, "video.mkv"), row.thumbKey)
    }

    @Test
    fun keepsRemappedMusicIdentityWithCommasInAlbumTags() {
        val key = "album:Live, Volume II\u0000Artist"
        val row = LocalHistory.musicAlbumInfo(LocalHistoryTarget.WebDavFile(1, "Artist/track.flac"), "Live", key).asEntity()
        val expected = LocalHistory.musicAlbumInfo(LocalHistoryTarget.WebDavFile(2, "Artist/track.flac"), "Live", key)
        assertTrue(HistorySourceMap(emptyMap(), emptyMap(), mapOf(1L to 2L)).remap(row))
        assertEquals(expected.gid, row.gid)
    }

    @Test
    fun easyTierCanBeSelectedAlone() = runBlocking {
        val dir = Files.createTempDirectory("lv-parts").toFile()
        try {
            listOf("easytier", "settings", "openlist", "cloudKey", "cloudSources").forEach { File(dir, it).createNewFile() }
            val parts = PortableBackup.importParts(dir)
            assertEquals(setOf("easytier", "settings", "openlist"), parts)
            val restored = mutableListOf<String>()
            val failures = PortableBackup.restoreSelected(parts intersect setOf("easytier")) { restored.add(it) }
            assertEquals(listOf("easytier"), restored)
            assertEquals(0, failures.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun sourceConflictDoesNotBlockSettings() = runBlocking {
        val restored = mutableListOf<String>()
        val failures = PortableBackup.restoreSelected(setOf("sources", "settings")) {
            if (it == "sources") throw PortableBackup.SourceConflict()
            restored.add(it)
        }
        assertEquals(setOf("sources"), failures.keys)
        assertEquals(listOf("settings"), restored)
    }

    @Test(expected = CancellationException::class)
    fun cancellationStopsRestore() {
        runBlocking {
            PortableBackup.restoreSelected(setOf("sources", "settings")) { throw CancellationException() }
        }
    }

    @Test
    fun authenticatesAllPartsAndEndMarker() {
        val dir = Files.createTempDirectory("lv-backup").toFile()
        try {
            val content = ByteArray(700000) { it.toByte() }
            File(dir, "history").writeBytes(content)
            File(dir, "settings").writeBytes(byteArrayOf())
            File(dir, "openlist").writeBytes(content)
            File(dir, "alist").writeBytes(content.reversedArray())
            val out = ByteArrayOutputStream()
            val key = BackupArchive.write(dir, out)
            val encoded = out.toByteArray()
            val target = File(dir, "out").apply { mkdir() }
            BackupArchive.read(target, encoded.inputStream(), key)
            listOf("history", "settings", "openlist", "alist").forEach {
                assertArrayEquals(File(dir, it).readBytes(), File(target, it).readBytes())
            }
            fun reject(bytes: ByteArray, password: String = key) {
                assertThrows(Exception::class.java) { BackupArchive.read(target, bytes.inputStream(), password) }
            }
            reject(encoded, BackupArchive.newKey())
            reject(encoded.copyOf(encoded.size - 21))
            reject(encoded + 1.toByte())
            reject(encoded.clone().apply { this[4] = 1 })
            reject(encoded.clone().apply { this[100]++ })
        } finally {
            dir.deleteRecursively()
        }
    }
}
