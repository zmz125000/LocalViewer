package com.hippo.ehviewer.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Handler
import android.os.Looper
import androidx.media3.common.Player

/** Media3 handles transient interruptions. A permanent loss has no matching gain callback. */
internal object PlaybackFocus : AudioManager.AudioPlaybackCallback() {
    private val handler = Handler(Looper.getMainLooper())
    private var context: Context? = null
    private var pending: Player? = null
    private var resume: (() -> Unit)? = null
    private var registered = false
    private var heardMedia = false
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = clear()
    }

    fun waitingFor(player: Player?) = player != null && pending === player

    fun cancel(player: Player?) {
        if (waitingFor(player)) clear()
    }

    fun changed(app: Context, player: Player, ready: Boolean, reason: Int, onResume: () -> Unit) {
        if (ready) {
            clear()
            return
        }
        cancel(player)
        if (reason != Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) return
        clear()
        val application = app.applicationContext
        context = application
        pending = player
        resume = onResume
        application.registerReceiver(noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        // Allow our own AudioTrack to stop before sampling the anonymous system list.
        handler.postDelayed({
            val manager = application.getSystemService(AudioManager::class.java)
            manager.registerAudioPlaybackCallback(this, handler)
            registered = true
            inspect(manager)
        }, 500)
        handler.postDelayed({ if (!heardMedia) clear() }, 5000)
    }

    override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) {
        context?.let { inspect(it.getSystemService(AudioManager::class.java)) }
    }

    private val retry = Runnable {
        val player = pending ?: return@Runnable
        val action = resume
        val manager = context!!.getSystemService(AudioManager::class.java)
        if (manager.activePlaybackConfigurations.isNotEmpty()) return@Runnable
        clear()
        if (!player.playWhenReady && player.playerError == null &&
            (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING)
        ) {
            action?.invoke()
        }
    }

    private fun inspect(manager: AudioManager) {
        handler.removeCallbacks(retry)
        val active = manager.activePlaybackConfigurations
        if (active.any { it.audioAttributes.usage == AudioAttributes.USAGE_MEDIA }) heardMedia = true
        // Debounce short gaps between streams. play() requests focus again through Media3.
        if (heardMedia && active.isEmpty()) handler.postDelayed(retry, 800)
    }

    private fun clear() {
        val app = context ?: return
        context = null
        pending = null
        resume = null
        heardMedia = false
        handler.removeCallbacksAndMessages(null)
        if (registered) app.getSystemService(AudioManager::class.java).unregisterAudioPlaybackCallback(this)
        registered = false
        app.unregisterReceiver(noisy)
    }
}
