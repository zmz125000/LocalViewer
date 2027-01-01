package com.hippo.ehviewer.ui.music

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.os.Build
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import com.hippo.ehviewer.R
import com.hippo.ehviewer.ui.player.StereoMix
import java.nio.ByteBuffer
import java.nio.ByteOrder

@UnstableApi
internal class UsbDirectProcessor(
    private val manager: AudioManager,
    private val device: AudioDeviceInfo,
    private val attributes: AudioAttributes,
    private val dop: Boolean = false,
    private val status: UsbOutputStatus? = null,
    private val onDopLost: () -> Unit = {},
    private val onFallback: (Int, String) -> Unit,
) {
    private var clearPreference: (() -> Unit)? = null

    @Volatile
    private var mixerFormat: android.media.AudioFormat? = null

    val isActive get() = mixerFormat != null

    fun factory(context: Context) = object : DefaultRenderersFactory(context) {
        override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink = sink(context, DefaultAudioSink.Builder(context).setEnableFloatOutput(true).build())
    }

    fun sink(context: Context, fallback: AudioSink): AudioSink = DirectSink(context, fallback)

    fun close() {
        runCatching { clearPreference?.invoke() }
        clearPreference = null
        mixerFormat = null
    }

    // Use Media3's AudioTrack output directly. DefaultAudioSink runs its PCM16
    // converter before custom processors, which would discard the low bits.
    private inner class DirectSink(context: Context, fallback: AudioSink) : ForwardingAudioSink(fallback) {
        private val provider = AudioTrackAudioOutputProvider.Builder(context)
            .setAudioTrackBuilderModifier { builder, _ ->
                builder.setAudioAttributes(attributes.platformAudioAttributes).setAudioFormat(checkNotNull(mixerFormat))
            }.build()
        private var guard: UsbRouteGuard? = null
        private var marker = 5
        private var output: AudioOutput? = null
        private var listener: AudioSink.Listener? = null
        private lateinit var input: Format
        private var playing = false
        private var volume = 1f
        private var baseUs = C.TIME_UNSET
        private var written = 0L
        private var advanced = false
        private var ended = false
        private var converted = ByteBuffer.allocateDirect(0)
        private var stereoMixer: StereoMix? = null
        private var mixed: ByteBuffer? = null

        override fun setListener(listener: AudioSink.Listener) {
            this.listener = listener
            super.setListener(listener)
        }

        override fun supportsFormat(format: Format) = getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED

        override fun getFormatSupport(format: Format) = when {
            format.sampleMimeType != MimeTypes.AUDIO_RAW -> AudioSink.SINK_FORMAT_UNSUPPORTED
            directEncodings(format.pcmEncoding).isNotEmpty() -> AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
            else -> super.getFormatSupport(format)
        }

        override fun getFormatOffloadSupport(format: Format) = AudioOffloadSupport.DEFAULT_UNSUPPORTED

        override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
            val next = audioSinkConfig.format
            if (output != null && input == next && !ended && audioSinkConfig.outputChannelMapping == null) return
            releaseDirect()
            input = next
            if (dop && (
                    volume != 1f || next.channelCount != 2 || next.pcmEncoding != C.ENCODING_PCM_16BIT ||
                        next.sampleRate !in listOf(176400, 352800, 705600)
                    )
            ) {
                throw AudioSink.ConfigurationException("Unsupported DoP carrier", next)
            }
            if (Build.VERSION.SDK_INT >= 34 && (!dop || (next.encoderDelay == 0 && next.encoderPadding == 0)) &&
                audioSinkConfig.outputChannelMapping == null && playbackParameters == PlaybackParameters.DEFAULT
            ) {
                try {
                    val encoding = negotiate(next)
                    if (encoding != null) {
                        super.flush()
                        val targetFormat = checkNotNull(mixerFormat)
                        val outputChannels = targetFormat.channelCount
                        val downmix = !dop && outputChannels == 2 && next.channelCount != 2
                        stereoMixer = if (downmix) StereoMix(next.channelCount, pcmBytes(next.pcmEncoding), pcmBytes(encoding)) else null
                        mixed = null
                        val config = AudioOutputProvider.FormatConfig.Builder(
                            next.buildUpon().setPcmEncoding(encoding).setChannelCount(outputChannels).build(),
                        ).setAudioAttributes(attributes).setPreferredDevice(device).setEnableHighResolutionPcmOutput(true).build()
                        output = provider.getAudioOutput(provider.getOutputConfig(config))
                        val raw = (output as AudioTrackAudioOutput).audioTrack
                        guard = UsbRouteGuard(
                            manager,
                            attributes.platformAudioAttributes,
                            device,
                            targetFormat,
                            raw,
                            android.os.Handler(checkNotNull(android.os.Looper.myLooper())),
                            { if (dop) onDopLost() },
                        )
                        guard?.attach()
                        val kind = when {
                            dop -> "DoP"
                            downmix -> "PCM (${next.channelCount} ch → 2 ch)"
                            encoding == C.ENCODING_PCM_FLOAT -> "Float"
                            else -> "PCM"
                        }
                        status?.description = "${device.productName} · $kind ${pcmBytes(encoding) * 8} bit · ${next.sampleRate} Hz · $outputChannels ch"
                        checkNotNull(output).apply {
                            setVolume(volume)
                            if (playing) play()
                        }
                        return
                    }
                } catch (e: Exception) {
                    Log.w("UsbDirect", "Failed to open bit-perfect track", e)
                    releaseDirect()
                    if (dop) throw AudioSink.ConfigurationException(e, next)
                    onFallback(R.string.music_direct_error, e.javaClass.simpleName)
                }
            } else if (!dop) {
                onFallback(R.string.music_no_direct, "${next.sampleRate} Hz")
            }
            if (dop) throw AudioSink.ConfigurationException("No verified DoP output", next)
            super.configure(audioSinkConfig)
        }

        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            val track = output
            if (track == null) {
                if (dop) throw AudioSink.WriteException(-22, input, false)
                return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
            }
            if (Build.VERSION.SDK_INT >= 34) {
                try {
                    if (!checkNotNull(guard).ready(dop)) return false
                } catch (e: RuntimeException) {
                    Log.w("UsbDirect", "USB mixer or route lost", e)
                    throw AudioSink.WriteException(android.media.AudioTrack.ERROR_DEAD_OBJECT, input, false)
                }
            }
            val format = checkNotNull(mixerFormat)
            val outputChannels = format.channelCount
            val hasPending = converted.hasRemaining() || mixed?.hasRemaining() == true
            if (!hasPending && presentationTimeUs != C.TIME_UNSET &&
                (baseUs == C.TIME_UNSET || kotlin.math.abs(presentationTimeUs - baseUs - durationUs()) > 200000L)
            ) {
                val changed = baseUs != C.TIME_UNSET
                baseUs = presentationTimeUs - durationUs()
                if (changed) listener?.onPositionDiscontinuity()
            }
            val targetEncoding = platformToMedia3PcmEncoding(format.encoding)
            val bytes = pcmBytes(targetEncoding)
            val downmixer = stereoMixer
            if (downmixer != null) {
                if (!buffer.hasRemaining()) return true
                val data = mixed ?: downmixer.convert(buffer).also { mixed = it }
                val before = data.remaining()
                val chunkDone = try {
                    track.write(data, encodedAccessUnitCount, presentationTimeUs)
                } catch (e: AudioOutput.WriteException) {
                    throw AudioSink.WriteException(e.errorCode, input, e.isRecoverable)
                }
                val writtenBytes = before - data.remaining()
                val frames = writtenBytes / (bytes * outputChannels)
                written += frames
                buffer.position(buffer.position() + frames * pcmBytes(input.pcmEncoding) * input.channelCount)
                if (!data.hasRemaining()) mixed = null
                if (!chunkDone && track.isStalled) throw AudioSink.WriteException(android.media.AudioTrack.ERROR_DEAD_OBJECT, input, false)
                return !buffer.hasRemaining() && mixed == null
            }
            val data = if (!dop && targetEncoding == input.pcmEncoding) {
                buffer
            } else {
                if (!converted.hasRemaining()) {
                    val size = buffer.remaining() / pcmBytes(input.pcmEncoding) * bytes
                    if (converted.capacity() < size) converted = ByteBuffer.allocateDirect(size).order(ByteOrder.LITTLE_ENDIAN)
                    converted.clear()
                    if (dop) {
                        marker = packDop(buffer.duplicate(), converted, bytes, marker)
                    } else {
                        expandPcm(buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN), converted, input.pcmEncoding, targetEncoding)
                    }
                    converted.flip()
                }
                converted
            }
            val before = data.remaining()
            val done = try {
                track.write(data, encodedAccessUnitCount, presentationTimeUs)
            } catch (e: AudioOutput.WriteException) {
                throw AudioSink.WriteException(e.errorCode, input, e.isRecoverable)
            }
            written += (before - data.remaining()) / (bytes * outputChannels)
            if (!done && track.isStalled) throw AudioSink.WriteException(android.media.AudioTrack.ERROR_DEAD_OBJECT, input, false)
            if (done) buffer.position(buffer.limit())
            return done
        }

        private fun durationUs() = written * 1000000L / input.sampleRate

        override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
            val track = output ?: return super.getCurrentPositionUs(sourceEnded)
            if (baseUs == C.TIME_UNSET) return AudioSink.CURRENT_POSITION_NOT_SET
            if (status != null && written > 0) status.underruns = (track as AudioTrackAudioOutput).audioTrack.underrunCount
            val pos = track.positionUs.coerceIn(0, durationUs())
            if (pos > 0 && !advanced) {
                advanced = true
                listener?.onPositionAdvancing(System.currentTimeMillis())
            }
            return baseUs + pos
        }

        override fun hasPendingData() = output?.let { it.positionUs < durationUs() } ?: super.hasPendingData()
        override fun isEnded() = if (output == null) super.isEnded() else ended && !hasPendingData()

        override fun playToEndOfStream() {
            val track = output ?: return super.playToEndOfStream()
            if (!ended) track.stop()
            ended = true
        }

        override fun handleDiscontinuity() {
            if (output == null) return super.handleDiscontinuity()
            baseUs = C.TIME_UNSET
            listener?.onPositionDiscontinuity()
        }

        override fun setVolume(volume: Float) {
            this.volume = volume
            super.setVolume(volume)
            if (dop && volume != 1f && Build.VERSION.SDK_INT >= 34) {
                guard?.invalidate()
            } else {
                output?.setVolume(volume)
            }
        }

        override fun play() {
            playing = true
            super.play()
            if (dop && written > 0 && Build.VERSION.SDK_INT >= 34 && guard?.canResume() != true) return
            output?.play()
        }

        override fun pause() {
            playing = false
            if (Build.VERSION.SDK_INT >= 34) guard?.reset()
            output?.pause()
            super.pause()
        }

        private fun clearPosition() {
            marker = 5
            if (Build.VERSION.SDK_INT >= 34) guard?.reset()
            converted.limit(0)
            mixed = null
            baseUs = C.TIME_UNSET
            written = 0
            advanced = false
            ended = false
        }

        override fun flush() {
            super.flush()
            output?.apply {
                pause()
                flush()
                if (playing) play()
            }
            clearPosition()
        }

        private fun releaseDirect() {
            if (Build.VERSION.SDK_INT >= 34) runCatching { guard?.detach() }
            guard = null
            stereoMixer = null
            output?.release()
            output = null
            clearPosition()
            close()
        }

        override fun reset() {
            playing = false
            releaseDirect()
            super.reset()
        }

        override fun release() {
            releaseDirect()
            provider.release()
            super.release()
        }
    }

    @androidx.annotation.RequiresApi(34)
    private fun negotiate(input: Format): Int? {
        val platform = attributes.platformAudioAttributes
        val mixers = manager.getSupportedMixerAttributes(device)
        val direct = mixers.filter { it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT }
        val encodings = if (dop) listOf(C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT) else directEncodings(input.pcmEncoding)
        val requested = "${input.sampleRate} Hz · ${input.channelCount} ch"
        val exactCandidates = direct.filter {
            val format = it.format
            val media3Encoding = platformToMedia3PcmEncoding(format.encoding)
            format.sampleRate == input.sampleRate && format.channelCount == input.channelCount && media3Encoding in encodings &&
                (input.channelMask <= 0 || format.channelMask == 0 || input.channelMask == format.channelMask)
        }.sortedWith(
            // Prefer an explicit speaker layout over an index-only channel mask.
            compareBy({ it.format.channelMask == 0 }, { encodings.indexOf(platformToMedia3PcmEncoding(it.format.encoding)) }),
        )
        // If a surround/mono track plays on a stereo-only USB DAC, downmix to 2ch stereo
        // at the native sample rate and bit depth instead of falling back to resampled mixing.
        val stereoFallbackCandidates = if (!dop && input.channelCount != 2 && input.channelCount in 1..8 &&
            input.pcmEncoding != C.ENCODING_PCM_FLOAT
        ) {
            direct.filter {
                val format = it.format
                val media3Encoding = platformToMedia3PcmEncoding(format.encoding)
                format.sampleRate == input.sampleRate && format.channelCount == 2 &&
                    media3Encoding in encodings && media3Encoding != C.ENCODING_PCM_FLOAT
            }.sortedWith(
                compareBy({ it.format.channelMask == 0 }, { encodings.indexOf(platformToMedia3PcmEncoding(it.format.encoding)) }),
            )
        } else {
            emptyList()
        }
        val candidates = exactCandidates + stereoFallbackCandidates
        val tag = "${device.productName} #${device.id}"
        var failure: Exception? = null
        for (mixer in candidates) {
            // A rejected profile must not prevent trying a wider matching format.
            val accepted = try {
                manager.setPreferredMixerAttributes(platform, device, mixer)
            } catch (e: RuntimeException) {
                failure = e
                Log.w("UsbDirect", "$tag failed to set $mixer", e)
                continue
            }
            if (!accepted) {
                Log.w("UsbDirect", "$tag rejected $mixer")
                continue
            }
            clearPreference = { manager.clearPreferredMixerAttributes(platform, device) }
            val active = manager.getPreferredMixerAttributes(platform, device)
            if (active?.mixerBehavior != AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT || active.format != mixer.format) {
                close()
                continue
            }
            mixerFormat = mixer.format
            val media3Encoding = platformToMedia3PcmEncoding(mixer.format.encoding)
            Log.i("UsbDirect", "$tag selected $mixer (media3Encoding=$media3Encoding) for $input")
            return media3Encoding
        }
        val profiles = direct.groupBy { it.format.channelCount to it.format.encoding }.map { (key, modes) ->
            "${key.first}ch encoding=${key.second} Hz=${modes.map { it.format.sampleRate }.distinct().sorted()}"
        }
        Log.w("UsbDirect", "$tag input=$input matching=${candidates.size} direct=$profiles total=${mixers.size}")
        if (dop) return null
        when {
            direct.isEmpty() -> onFallback(R.string.music_no_direct_device, "")
            candidates.isEmpty() -> onFallback(R.string.music_no_direct, requested)
            failure != null -> onFallback(R.string.music_direct_error, failure.javaClass.simpleName)
            else -> onFallback(R.string.music_direct_rejected, requested)
        }
        return null
    }
}

/** Map Android [android.media.AudioFormat] PCM encoding to Media3 [C.PcmEncoding]. */
internal fun platformToMedia3PcmEncoding(platformEncoding: Int): Int = when (platformEncoding) {
    android.media.AudioFormat.ENCODING_PCM_16BIT -> C.ENCODING_PCM_16BIT
    android.media.AudioFormat.ENCODING_PCM_FLOAT -> C.ENCODING_PCM_FLOAT
    android.media.AudioFormat.ENCODING_PCM_24BIT_PACKED -> C.ENCODING_PCM_24BIT
    android.media.AudioFormat.ENCODING_PCM_32BIT -> C.ENCODING_PCM_32BIT
    else -> C.ENCODING_INVALID
}

// Float has 24 significant bits. Never offer it as a lossless path for PCM32.
internal fun directEncodings(input: Int) = when (input) {
    C.ENCODING_PCM_16BIT -> listOf(input, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT)
    C.ENCODING_PCM_24BIT -> listOf(input, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT)
    C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> listOf(input)
    else -> emptyList()
}

internal fun pcmBytes(encoding: Int) = when (encoding) {
    C.ENCODING_PCM_16BIT -> 2
    C.ENCODING_PCM_24BIT, android.media.AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
    else -> 4
}

internal fun expandPcm(input: ByteBuffer, output: ByteBuffer, from: Int, to: Int) {
    val padding = pcmBytes(to) - pcmBytes(from)
    while (input.hasRemaining()) {
        if (to == C.ENCODING_PCM_FLOAT) {
            val low = if (from == C.ENCODING_PCM_24BIT) input.get().toInt() and 255 else 0
            output.putFloat(((input.short.toInt() shl 8) or low) / 8388608f)
        } else {
            repeat(padding) { output.put(0) }
            repeat(pcmBytes(from)) { output.put(input.get()) }
        }
    }
}

internal fun AudioManager.usbAudioDevice(): AudioDeviceInfo? {
    val usbDevices = getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter {
        it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
            it.type == AudioDeviceInfo.TYPE_USB_ACCESSORY
    }
    if (usbDevices.size <= 1) return usbDevices.firstOrNull()
    return usbDevices.sortedWith(
        compareBy<AudioDeviceInfo>(
            {
                if (Build.VERSION.SDK_INT >= 34) {
                    val hasBitPerfect = runCatching {
                        getSupportedMixerAttributes(it).any { m ->
                            m.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT
                        }
                    }.getOrDefault(false)
                    if (hasBitPerfect) 0 else 1
                } else {
                    0
                }
            },
            { if (it.type == AudioDeviceInfo.TYPE_USB_ACCESSORY) 1 else 0 },
        ),
    ).firstOrNull()
}

// DsfPcmSource supplies two DSD bytes per channel in little-endian carrier order.
internal fun packDop(input: ByteBuffer, output: ByteBuffer, width: Int, initial: Int): Int {
    require(width in 3..4 && input.remaining() % 4 == 0)
    var marker = initial
    while (input.hasRemaining()) {
        repeat(2) {
            if (width == 4) output.put(0)
            output.put(input.get()).put(input.get()).put(marker.toByte())
        }
        marker = marker xor 255
    }
    return marker
}
