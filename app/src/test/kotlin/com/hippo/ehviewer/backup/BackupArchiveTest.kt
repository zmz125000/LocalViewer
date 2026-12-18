package com.hippo.ehviewer.backup

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class BackupArchiveTest {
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
