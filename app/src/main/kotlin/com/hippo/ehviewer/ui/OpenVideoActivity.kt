package com.hippo.ehviewer.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import java.io.File

/** Only forward the requested video. Stream tokens and playlist IDs are internal to the player. */
class OpenVideoActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            if (intent.action != Intent.ACTION_VIEW) return
            val uri = intent.data ?: return
            if (!isExternalMediaUri(uri, allowNetwork = true)) return
            val mime = intent.type ?: "video/*"
            if (!DefaultVideoPlayer.isVideoMime(mime)) return
            startActivity(
                Intent(this, VideoPlayerActivity::class.java).apply {
                    action = Intent.ACTION_VIEW
                    setDataAndType(uri, mime)
                    if (uri.scheme == "content") addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    uri.lastPathSegment?.substringAfterLast('/')?.let { putExtra(VideoPlayerActivity.EXTRA_TITLE, it) }
                },
            )
        } finally {
            finish()
        }
    }
}

internal fun Activity.isExternalMediaUri(uri: Uri, allowNetwork: Boolean = false): Boolean {
    return when (uri.scheme) {
        "content" -> {
            val authority = uri.authority?.substringAfterLast('@') ?: return false
            authority != "$packageName.fileprovider" && authority != "$packageName.streamdoc"
        }
        "file" -> {
            val path = uri.path ?: return false
            val canonical = runCatching { File(path).canonicalPath }.getOrNull() ?: return false
            canonical.startsWith("/storage/") && !canonical.contains("/Android/data/")
        }
        "http", "https" -> allowNetwork && !uri.host.isNullOrEmpty()
        else -> false
    }
}
