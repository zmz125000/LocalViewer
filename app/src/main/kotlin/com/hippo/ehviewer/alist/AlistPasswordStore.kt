package com.hippo.ehviewer.alist

import com.hippo.ehviewer.util.KeystoreSecretStore
import java.security.SecureRandom

/**
 * Stores the per-install random admin password used for the local embedded OpenList
 * instance (encrypted with Android Keystore AES-256-GCM, same as SMB/WebDAV).
 */
object AlistPasswordStore {
    private const val ADMIN_PASSWORD_KEY = 1L
    private const val STORAGE_KEY = 2L
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
    private val store = KeystoreSecretStore("alist_secrets_ks", "localviewer_alist_aes")
    private val random = SecureRandom()
    private var cachedPassword: String? = null

    fun storageKey(): String = store.getOrCreateKey(STORAGE_KEY)

    @Synchronized
    fun existingAdminPassword(): String? = cachedPassword ?: store.get(ADMIN_PASSWORD_KEY).takeIf { it.isNotEmpty() }
        ?.also { cachedPassword = it }

    @Synchronized
    fun getOrCreateAdminPassword(): String {
        existingAdminPassword()?.let { return it }
        val generated = buildString(32) {
            repeat(32) {
                append(ALPHABET[random.nextInt(ALPHABET.length)])
            }
        }
        store.set(ADMIN_PASSWORD_KEY, generated)
        cachedPassword = generated
        return generated
    }
}
