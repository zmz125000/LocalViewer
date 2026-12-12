package com.hippo.ehviewer.ui.music

import android.app.Application
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ClippingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.hippo.ehviewer.R
import com.hippo.ehviewer.ui.player.StreamDocDataSource

internal val LocalMusicPlayer = staticCompositionLocalOf<MusicPlayer> { error("Missing music player") }

internal enum class MusicOutput(val label: Int) {
    System(R.string.music_system),
    FloatPcm(R.string.music_float),
    Usb(R.string.music_usb),
    UsbDirect(R.string.music_direct),
}

@UnstableApi
internal class MusicPlayer(application: Application) : AndroidViewModel(application) {
    var docked by mutableStateOf(false)
    var hiddenByScroll by mutableStateOf(false)
    var expanded by mutableStateOf(false)
    var height by mutableStateOf(0.dp)
    val pinnedHeight get() = if (docked) 0.dp else height
    private val manager = application.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
    private val preferences = application.getSharedPreferences("music", 0)
    private var usbCallback: AudioDeviceCallback? = null
    var configuring by mutableStateOf(false)
        private set
    private var clearMixer: (() -> Unit)? = null
    var output by mutableStateOf(MusicOutput.entries.firstOrNull { it.name == preferences.getString("output", null) } ?: MusicOutput.System)
        private set
    var queue by mutableStateOf(emptyList<MusicTrack>())
        private set
    var index by mutableStateOf(0)
        private set
    var engine by mutableStateOf<ExoPlayer?>(null)
        private set
    var failure by mutableStateOf<String?>(null)
        private set

    fun play(tracks: List<MusicTrack>, start: Int) {
        hiddenByScroll = false
        queue = tracks
        select(start)
    }

    fun changeOutput(value: MusicOutput) {
        val position = engine?.currentPosition ?: 0L
        val play = failure != null || configuring || engine?.playWhenReady != false
        output = value
        preferences.edit().putString("output", value.name).apply()
        select(index, position, play)
    }

    fun select(next: Int, position: Long = 0L, play: Boolean = true) {
        val track = queue.getOrNull(next) ?: return
        release()
        index = next
        failure = null
        val context = getApplication<Application>()
        val usb = if (output == MusicOutput.Usb || output == MusicOutput.UsbDirect) {
            manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
                it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET
            } ?: run {
                failure = context.getString(R.string.music_no_usb)
                return
            }
        } else {
            null
        }
        val factory = DefaultRenderersFactory(context)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableAudioFloatOutput(output == MusicOutput.FloatPcm || output == MusicOutput.Usb)
        val player = ExoPlayer.Builder(context, factory).build()
        engine = player
        player.setAudioAttributes(attributes, true)
        player.setHandleAudioBecomingNoisy(true)
        if (usb != null) {
            player.setPreferredAudioDevice(usb)
            val callback = object : AudioDeviceCallback() {
                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                    if (engine === player && removedDevices.any { it.id == usb.id }) {
                        release()
                        failure = context.getString(R.string.music_no_usb)
                    }
                }
            }
            usbCallback = callback
            manager.registerAudioDeviceCallback(callback, null)
        }
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED && index < queue.lastIndex) {
                    android.os.Handler(player.applicationLooper).post {
                        if (engine === player) select(index + 1)
                    }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                configuring = false
                failure = error.errorCodeName
            }
        })
        if (track.streamUrl != null) {
            player.setMediaItem(MediaItem.fromUri(track.streamUrl), position)
        } else {
            val source = ProgressiveMediaSource.Factory(StreamDocDataSource.Factory("music", track::playbackSource))
                .createMediaSource(MediaItem.fromUri(StreamDocDataSource.uriFor(track.name)))
            val entry = track.entry
            if (entry != null && (entry.startUs > 0 || entry.endUs != null)) {
                val clip = ClippingMediaSource.Builder(source).setStartPositionUs(entry.startUs)
                entry.endUs?.let { clip.setEndPositionUs(it) }
                player.setMediaSource(clip.build(), position)
            } else {
                player.setMediaSource(source, position)
            }
        }
        if (output == MusicOutput.UsbDirect && usb != null) {
            configuring = true
            player.addListener(object : Player.Listener {
                override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                    val group = tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected } ?: return
                    player.removeListener(this)
                    val format = group.getTrackFormat((0 until group.length).first { group.isTrackSelected(it) })
                    configuring = false
                    val accepted = Build.VERSION.SDK_INT >= 34 && runCatching {
                        configureDirect(usb, format.sampleRate, format.channelCount)
                    }.getOrDefault(false)
                    if (accepted) {
                        player.playWhenReady = play
                    } else {
                        failure = context.getString(R.string.music_no_direct)
                        player.stop()
                    }
                }
            })
        }
        player.playWhenReady = play && !configuring
        player.prepare()
    }

    @androidx.annotation.RequiresApi(34)
    private fun configureDirect(device: AudioDeviceInfo, rate: Int, channels: Int): Boolean {
        val platform = attributes.platformAudioAttributes
        val mixer = manager.getSupportedMixerAttributes(device).firstOrNull {
            it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT &&
                it.format.sampleRate == rate && it.format.channelCount == channels &&
                it.format.encoding == AudioFormat.ENCODING_PCM_16BIT
        } ?: return false
        if (!manager.setPreferredMixerAttributes(platform, device, mixer)) return false
        clearMixer = { manager.clearPreferredMixerAttributes(platform, device) }
        return true
    }

    private fun release() {
        usbCallback?.let(manager::unregisterAudioDeviceCallback)
        usbCallback = null
        configuring = false
        engine?.release()
        engine = null
        runCatching { clearMixer?.invoke() }
        clearMixer = null
    }

    fun close() {
        release()
        expanded = false
        docked = false
        height = 0.dp
        queue = emptyList()
    }

    override fun onCleared() = close()
}
