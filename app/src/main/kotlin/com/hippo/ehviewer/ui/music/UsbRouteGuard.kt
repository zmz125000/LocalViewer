package com.hippo.ehviewer.ui.music

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import androidx.annotation.RequiresApi

/** A preferred mixer is a request, not proof of where the playing track is routed. */
@RequiresApi(34)
internal class UsbRouteGuard(
    private val manager: AudioManager,
    private val attributes: AudioAttributes,
    private val device: AudioDeviceInfo,
    private val format: AudioFormat,
    private val track: AudioTrack,
    private val handler: Handler,
    private val onLost: () -> Unit,
) {
    private var attached = false
    private var failed = false
    private var verified = false
    private var started = 0L
    private var checked = 0L
    private val routing = AudioRouting.OnRoutingChangedListener {
        if (attached && playing() && !routed()) invalidate()
    }
    private val preference = AudioManager.OnPreferredMixerAttributesChangedListener { attrs, output, mixer ->
        if (attached && output.id == device.id && attrs == attributes && !matches(mixer)) invalidate()
    }

    fun attach() {
        check(track.sampleRate == format.sampleRate && track.audioFormat == format.encoding && track.channelCount == format.channelCount)
        check(track.setPreferredDevice(device))
        attached = true
        track.addOnRoutingChangedListener(routing, handler)
        manager.addOnPreferredMixerAttributesChangedListener({ handler.post(it) }, preference)
    }

    fun detach() {
        attached = false
        track.removeOnRoutingChangedListener(routing)
        manager.removeOnPreferredMixerAttributesChangedListener(preference)
    }

    private fun playing() = track.playState == AudioTrack.PLAYSTATE_PLAYING

    private fun matches(mixer: AudioMixerAttributes?) = mixer?.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT && mixer.format == format

    private fun routedDeviceId(): Int? = if (Build.VERSION.SDK_INT >= 36) {
        track.routedDevices.singleOrNull()?.id
    } else {
        track.routedDevice?.id
    }

    private fun routed() = routedDeviceId() == device.id

    fun invalidate() {
        if (failed) return
        failed = true
        if (track.state == AudioTrack.STATE_INITIALIZED) {
            track.pause()
            track.flush()
        }
        onLost()
    }

    fun reset() {
        started = 0
        checked = 0
        verified = false
    }

    // AudioTrack cannot report its own route while paused. Never resume
    // queued DoP on a different system media route.
    fun canResume(): Boolean {
        if (failed) return false
        val valid = runCatching {
            matches(manager.getPreferredMixerAttributes(attributes, device)) &&
                manager.getAudioDevicesForAttributes(attributes).singleOrNull()?.id == device.id
        }.getOrDefault(false)
        if (!valid) invalidate()
        return valid
    }

    fun ready(strict: Boolean): Boolean {
        check(!failed)
        if (!playing()) return !strict
        val now = SystemClock.elapsedRealtime()
        if (started == 0L) started = now
        if (!verified || now - checked >= (if (strict) 50 else 250)) {
            if (!matches(manager.getPreferredMixerAttributes(attributes, device))) invalidate()
            checked = now
        }
        if (!failed && (!verified || strict)) {
            val currentRouteId = routedDeviceId()
            when {
                currentRouteId == device.id -> verified = true
                currentRouteId != null -> invalidate()
                verified || now - started > 1000 -> invalidate()
                strict -> {
                    // For DoP, verify the system route for these AudioAttributes before
                    // allowing the first buffer write (which activates AudioTrack routing).
                    val attrsRouted = runCatching {
                        manager.getAudioDevicesForAttributes(attributes).singleOrNull()?.id == device.id
                    }.getOrDefault(false)
                    if (!attrsRouted) invalidate()
                }
            }
        }
        check(!failed)
        // Allow writing during the initial startup window (<= 1s) while routedDevice is still
        // null so AudioFlinger activates the direct output thread and populates routedDevice.
        return true
    }
}
