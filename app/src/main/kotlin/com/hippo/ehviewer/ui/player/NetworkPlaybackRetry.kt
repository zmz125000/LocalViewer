package com.hippo.ehviewer.ui.player

import android.os.Handler
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import com.hippo.ehviewer.library.RemoteRangeNotSupportedException
import java.io.FileNotFoundException

/** Re-prepare the same timeline after the loader exhausts its own retries. */
internal class NetworkPlaybackRetry(private val player: Player, private val active: () -> Boolean) {
    private val handler = Handler(player.applicationLooper)
    private var pending: Runnable? = null

    fun update(error: PlaybackException? = player.playerError): Boolean {
        pending?.let(handler::removeCallbacks)
        pending = null
        if (error == null || !active() || !retryableNetworkFailure(error.errorCode, error.cause)) return false
        if (player.playWhenReady) {
            val retry = Runnable {
                pending = null
                if (active() && player.playWhenReady && player.playerError === error && player.playbackState == Player.STATE_IDLE) {
                    player.prepare()
                }
            }
            pending = retry
            handler.postDelayed(retry, 3_000L)
        }
        return true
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
        it is FileNotFoundException || it is RemoteRangeNotSupportedException || it is SecurityException
    }
}
