package com.hippo.ehviewer.util

import android.content.Context
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.Settings
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import splitties.init.appCtx

/**
 * Encrypted storage for archive passwords (per-archive remembered passwords and the
 * shared password book), using AES-256-GCM via Android Keystore (same crypto as [com.hippo.ehviewer.smb.SmbPasswordStore]).
 *
 * Per-archive keys are SHA-256 hashed before storing in private SharedPreferences so
 * archive paths are not leaked in plaintext.
 */
object ArchivePasswordStore {
    private const val PREFS_NAME = "archive_secrets_ks"
    private const val KEY_ALIAS = "localviewer_archive_aes"
    private const val ARCHIVE_PREFIX = "arc_"
    private const val BOOK_KEY = "password_book"
    private const val LEGACY_MIGRATED_KEY = "legacy_migrated"

    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
    private const val IV_BYTES = 12

    private val prefs by lazy {
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val archiveCache = ConcurrentHashMap<String, String>()
    private val bookLock = Any()

    @Volatile
    private var bookCache: List<String>? = null

    private inline fun <T> keystoreIo(crossinline block: () -> T): T {
        if (Looper.getMainLooper().isCurrentThread) {
            return runBlocking(Dispatchers.IO) { block() }
        }
        return block()
    }

    fun getForArchive(archiveKey: String): String? {
        if (archiveKey.isBlank()) return null
        val hashed = hashKey(archiveKey)
        archiveCache[hashed]?.let { return it.ifEmpty { null } }
        return keystoreIo {
            archiveCache[hashed]?.let { return@keystoreIo it.ifEmpty { null } }
            val packed = prefs.getString(ARCHIVE_PREFIX + hashed, null) ?: return@keystoreIo null
            val plain = runCatching { decrypt(packed) }.getOrElse { e ->
                logcat(e)
                return@keystoreIo null
            }
            archiveCache[hashed] = plain
            plain.ifEmpty { null }
        }
    }

    fun setForArchive(archiveKey: String, password: String) {
        if (archiveKey.isBlank()) return
        val hashed = hashKey(archiveKey)
        keystoreIo {
            if (password.isEmpty()) {
                prefs.edit().remove(ARCHIVE_PREFIX + hashed).apply()
                archiveCache.remove(hashed)
                return@keystoreIo
            }
            prefs.edit().putString(ARCHIVE_PREFIX + hashed, encrypt(password)).apply()
            archiveCache[hashed] = password
        }
    }

    fun getPasswordBook(): List<String> {
        bookCache?.let { return it }
        return keystoreIo {
            synchronized(bookLock) {
                bookCache?.let { return@synchronized it }
                val loaded = loadBookLocked().toMutableList()
                if (!prefs.getBoolean(LEGACY_MIGRATED_KEY, false)) {
                    val legacy = runCatching { Settings.archivePasswds }.getOrDefault(emptySet())
                    var changed = false
                    for (pw in legacy) {
                        if (pw.isNotEmpty() && pw !in loaded) {
                            loaded.add(pw)
                            changed = true
                        }
                    }
                    if (changed) saveBookLocked(loaded)
                    prefs.edit().putBoolean(LEGACY_MIGRATED_KEY, true).apply()
                    if (legacy.isNotEmpty()) {
                        runCatching { Settings.archivePasswds = emptySet() }
                    }
                }
                val immutable = loaded.toList()
                bookCache = immutable
                immutable
            }
        }
    }

    fun addToPasswordBook(password: String) {
        if (password.isEmpty()) return
        keystoreIo {
            synchronized(bookLock) {
                val current = getPasswordBook().toMutableList()
                current.remove(password)
                current.add(0, password)
                saveBookLocked(current)
                bookCache = current.toList()
            }
        }
    }

    fun clearPasswordBook() {
        keystoreIo {
            synchronized(bookLock) {
                prefs.edit()
                    .remove(BOOK_KEY)
                    .putBoolean(LEGACY_MIGRATED_KEY, true)
                    .apply()
                bookCache = emptyList()
                runCatching { Settings.archivePasswds = emptySet() }
            }
        }
    }

    fun clearAll() {
        keystoreIo {
            synchronized(bookLock) {
                prefs.edit()
                    .clear()
                    .putBoolean(LEGACY_MIGRATED_KEY, true)
                    .apply()
                archiveCache.clear()
                bookCache = emptyList()
                runCatching { Settings.archivePasswds = emptySet() }
            }
        }
    }

    private fun loadBookLocked(): List<String> {
        val packed = prefs.getString(BOOK_KEY, null) ?: return emptyList()
        val json = runCatching { decrypt(packed) }.getOrElse { e ->
            logcat(e)
            return emptyList()
        }
        return runCatching {
            val arr = JSONArray(json)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val value = arr.optString(i, "")
                    if (value.isNotEmpty()) add(value)
                }
            }
        }.getOrElse { e ->
            logcat(e)
            emptyList()
        }
    }

    private fun saveBookLocked(passwords: List<String>) {
        if (passwords.isEmpty()) {
            prefs.edit().remove(BOOK_KEY).apply()
            return
        }
        val arr = JSONArray()
        for (pw in passwords) arr.put(pw)
        prefs.edit().putString(BOOK_KEY, encrypt(arr.toString())).apply()
    }

    private fun hashKey(raw: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return buildString(digest.size * 2) {
            for (b in digest) {
                val v = b.toInt() and 0xFF
                append(HEX_CHARS[v ushr 4])
                append(HEX_CHARS[v and 0x0F])
            }
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey?.let { return it }
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        keyGenerator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return keyGenerator.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val out = ByteArray(iv.size + ciphertext.size)
        System.arraycopy(iv, 0, out, 0, iv.size)
        System.arraycopy(ciphertext, 0, out, iv.size, ciphertext.size)
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    private fun decrypt(packed: String): String {
        val all = Base64.decode(packed, Base64.NO_WRAP)
        require(all.size > IV_BYTES) { "ciphertext too short" }
        val iv = all.copyOfRange(0, IV_BYTES)
        val ciphertext = all.copyOfRange(IV_BYTES, all.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(ciphertext).toString(Charsets.UTF_8)
    }

    private val HEX_CHARS = charArrayOf('0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'a', 'b', 'c', 'd', 'e', 'f')
}
