package com.hippo.ehviewer.webdav

import com.ehviewer.core.database.model.WebDavSourceEntity
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.library.serverHistoryKey
import java.io.File
import java.security.MessageDigest
import splitties.init.appCtx

internal object PlexPosterMarkers {
    private const val MAX_AGE_MS = 24 * 60 * 60 * 1000L
    private val directory get() = File(appCtx.cacheDir, "plex-poster-markers")

    private fun file(source: WebDavSourceEntity, path: String): File {
        val key = WebDavGateway.sourceConfigKey(source) + '\u0000' + serverHistoryKey(path)
        val hash = MessageDigest.getInstance("SHA-256").digest(key.encodeToByteArray()).toHexString()
        return File(directory, hash)
    }

    @Synchronized
    fun contains(source: WebDavSourceEntity, path: String): Boolean {
        if (!Settings.savePlexMarkers.value) return false
        val marker = file(source, path)
        val time = marker.lastModified()
        if (time == 0L) return false
        if (System.currentTimeMillis() - time in 0 until MAX_AGE_MS) return true
        marker.delete()
        return false
    }

    @Synchronized
    fun record(source: WebDavSourceEntity, path: String) {
        if (!Settings.savePlexMarkers.value) return
        val marker = file(source, path)
        runCatching {
            directory.mkdirs()
            marker.createNewFile()
            marker.setLastModified(System.currentTimeMillis())
        }
    }

    @Synchronized
    fun clear() {
        directory.deleteRecursively()
    }
}
