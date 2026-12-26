package com.hippo.ehviewer.webdav

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import android.widget.Toast
import com.ehviewer.core.i18n.R
import com.hippo.ehviewer.Settings
import splitties.init.appCtx

internal object PlexConnectionNotices {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lastNotice = LruCache<Pair<String, Int>, String>(64)
    private val lastHttpError = LruCache<Pair<String, Int>, Long>(64)

    fun httpError(host: String, status: Int) {
        if (status !in 400..599 || !Settings.plexConnectionNotices.value) return
        val key = host to status
        val now = SystemClock.elapsedRealtime()
        synchronized(lastHttpError) {
            val previous = lastHttpError.get(key)
            if (previous != null && now - previous < 15_000L) return
            lastHttpError.put(key, now)
        }
        toast(appCtx.getString(R.string.plex_notice_http_error, status))
    }

    fun show(key: String, name: String, host: String?, reason: String? = null) {
        val message = if (host != null) {
            appCtx.getString(R.string.settings_plex_connection_connected, host)
        } else {
            appCtx.getString(R.string.settings_plex_connection_failed, name, reason)
        }
        post(key to R.string.settings_plex_connection_notices, message)
    }

    fun gdm(serverId: String, hint: PlexHint?) {
        val message = if (hint == null) {
            appCtx.getString(R.string.plex_notice_gdm_not_found)
        } else {
            appCtx.getString(R.string.plex_notice_gdm_found, "${hint.ip}:${hint.port}")
        }
        post(serverId to R.string.plex_notice_gdm_found, message)
    }

    fun serverUrls(serverId: String, count: Int) {
        val message = if (count == 0) {
            appCtx.getString(R.string.plex_notice_no_server_urls)
        } else {
            appCtx.getString(R.string.plex_notice_server_urls, count)
        }
        post(serverId to R.string.plex_notice_server_urls, message)
    }

    fun serverUrlsFailed(serverId: String, error: Exception) {
        val reason = if (error is MediaServerHttpError) "HTTP ${error.status}" else error.javaClass.simpleName
        val message = appCtx.getString(R.string.plex_notice_server_urls_failed, reason)
        post(serverId to R.string.plex_notice_server_urls, message)
    }

    private fun post(key: Pair<String, Int>, message: String) {
        if (!Settings.plexConnectionNotices.value) {
            lastNotice.remove(key)
            return
        }
        if (lastNotice.put(key, message) == message) return
        toast(message)
    }

    private fun toast(message: String) {
        mainHandler.post {
            if (!Settings.plexConnectionNotices.value) return@post
            Toast.makeText(appCtx, message, Toast.LENGTH_SHORT).show()
        }
    }
}
