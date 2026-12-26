package com.hippo.ehviewer.webdav

import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.Toast
import com.ehviewer.core.i18n.R
import com.hippo.ehviewer.Settings
import splitties.init.appCtx

internal object PlexConnectionNotices {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lastNotice = LruCache<String, Pair<String?, String?>>(32)

    fun show(key: String, name: String, host: String?, reason: String? = null) {
        val notice = host to reason
        if (!Settings.plexConnectionNotices.value) {
            lastNotice.remove(key)
            return
        }
        if (lastNotice.put(key, notice) == notice) return
        mainHandler.post {
            if (!Settings.plexConnectionNotices.value) return@post
            val message = if (host != null) {
                appCtx.getString(R.string.settings_plex_connection_connected, host)
            } else {
                appCtx.getString(R.string.settings_plex_connection_failed, name, reason)
            }
            Toast.makeText(appCtx, message, Toast.LENGTH_SHORT).show()
        }
    }
}
