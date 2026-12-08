package com.hippo.ehviewer.alist

import com.hippo.ehviewer.util.KeystoreSecretStore
import java.security.SecureRandom

/**
 * Stores the per-install random admin password used for the local embedded AList
 * instance (encrypted with Android Keystore AES-256-GCM, same as SMB/WebDAV).
 */
object AlistPasswordStore {
    private const val ADMIN_PASSWORD_KEY = 1L
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
    private val store = KeystoreSecretStore("alist_secrets_ks", "localviewer_alist_aes")
    private val random = SecureRandom()

    @Synchronized
    fun getOrCreateAdminPassword(): String {
        val existing = store.get(ADMIN_PASSWORD_KEY)
        if (existing.isNotEmpty()) return existing
        val generated = buildString(32) {
            repeat(32) {
                append(ALPHABET[random.nextInt(ALPHABET.length)])
            }
        }
        store.set(ADMIN_PASSWORD_KEY, generated)
        return generated
    }

    @Synchronized
    fun clear() {
        store.remove(ADMIN_PASSWORD_KEY)
    }
}
