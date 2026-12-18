package com.hippo.ehviewer.backup

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Each export uses a fresh key. Authenticate chunk order, part identity and the final marker. */
internal object BackupArchive {
    private const val MAGIC = 0x4C564201
    private const val CHUNK = 256 * 1024
    private val random = SecureRandom()

    fun newKey(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))

    private fun cipher(key: String, mode: Int, index: Long, part: Int): Cipher {
        val bytes = Base64.getUrlDecoder().decode(key.trim())
        require(bytes.size == 32)
        val nonce = ByteBuffer.allocate(12).putInt(MAGIC).putLong(index).array()
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(bytes, "AES"), GCMParameterSpec(128, nonce))
            updateAAD(byteArrayOf(part.toByte()))
        }
    }

    private val names = listOf("history", "sources", "settings", "easytier", "openlist", "cloudKey", "cloudSources", "alist")

    fun write(directory: File, output: OutputStream): String {
        val key = newKey()
        val out = DataOutputStream(output)
        out.writeInt(MAGIC)
        var index = 0L
        val buffer = ByteArray(CHUNK)
        fun record(id: Int, length: Int) {
            val sealed = cipher(key, Cipher.ENCRYPT_MODE, index++, id).doFinal(buffer, 0, length)
            out.writeByte(id)
            out.writeInt(sealed.size)
            out.write(sealed)
        }
        names.forEachIndexed { id, name ->
            val file = File(directory, name)
            if (file.isFile) {
                file.inputStream().use { input ->
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        record(id, n)
                    }
                    record(id, 0)
                }
            }
        }
        record(255, 0)
        out.flush()
        return key
    }

    // Only private staging files are touched until the complete archive authenticates.
    fun read(directory: File, stream: InputStream, key: String) {
        val input = DataInputStream(stream)
        require(input.readInt() == MAGIC)
        var index = 0L
        var previous = -1
        fun record(id: Int): ByteArray {
            val size = input.readInt()
            require(size in 16..CHUNK + 16)
            val sealed = ByteArray(size).also { input.readFully(it) }
            return cipher(key, Cipher.DECRYPT_MODE, index++, id).doFinal(sealed)
        }
        while (true) {
            val id = input.readUnsignedByte()
            if (id == 255) {
                require(record(id).isEmpty() && input.read() == -1 && previous >= 0)
                return
            }
            require(id in names.indices && id > previous)
            previous = id
            File(directory, names[id]).outputStream().use { out ->
                while (true) {
                    val chunk = record(id)
                    if (chunk.isEmpty()) break
                    out.write(chunk)
                    require(input.readUnsignedByte() == id)
                }
            }
        }
    }
}
