package com.hippo.ehviewer.ui.player

import android.os.Handler
import android.os.SystemClock
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import com.hippo.ehviewer.library.RemoteRangeNotSupportedException
import com.hippo.ehviewer.webdav.MediaServerHttpError
import java.io.FileNotFoundException

/** Re-prepare the same timeline after the loader exhausts its own retries. */
internal class NetworkPlaybackRetry(private val player: Player, private val active: () -> Boolean) {
    private val handler = Handler(player.applicationLooper)
    private var deadline = 0L
    private val retry = Runnable { checkRetry() }

    fun reset() {
        handler.removeCallbacks(retry)
        deadline = 0L
    }

    fun update(error: PlaybackException? = player.playerError): Boolean {
        if (error == null || !active() || !retryableNetworkFailure(error.errorCode, error.cause)) {
            reset()
            return false
        }
        if (!player.playWhenReady) {
            reset()
        } else if (deadline == 0L) {
            deadline = SystemClock.elapsedRealtime() + 180_000L
            handler.postDelayed(retry, 3_000L)
        }
        return true
    }

    private fun checkRetry() {
        if (!active() || !player.playWhenReady || player.isPlaying) return reset()
        val remaining = deadline - SystemClock.elapsedRealtime()
        if (remaining <= 0L) {
            reset()
            player.pause()
            return
        }
        // Keep the same deadline while prepare() is buffering, even without another error.
        handler.postDelayed(retry, minOf(3_000L, remaining))
        if (player.playbackState == Player.STATE_IDLE && player.playerError != null) player.prepare()
    }
}

internal fun retryableNetworkFailure(code: Int, cause: Throwable?): Boolean {
    if (code != PlaybackException.ERROR_CODE_IO_UNSPECIFIED &&
        code != PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED &&
        code != PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
    ) {
        return false
    }
    return generateSequence(cause) { it.cause }.none {
        it is FileNotFoundException || it is RemoteRangeNotSupportedException || it is SecurityException || it is MediaServerHttpError
    }
}

@UnstableApi
internal fun playbackServerError(error: Throwable): Int? = generateSequence(error) { it.cause }.firstNotNullOfOrNull {
    when (it) {
        is MediaServerHttpError -> it.status
        is HttpDataSource.InvalidResponseCodeException -> it.responseCode
        else -> null
    }?.takeIf { status -> status in 500..599 }
}
