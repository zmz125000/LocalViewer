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
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import com.hippo.ehviewer.R
import java.nio.ByteBuffer
import java.nio.ByteOrder

@UnstableApi
internal class UsbDirectProcessor(
    private val manager: AudioManager,
    private val device: AudioDeviceInfo,
    private val attributes: AudioAttributes,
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
            if (Build.VERSION.SDK_INT >= 34 && next.encoderDelay == 0 && next.encoderPadding == 0 &&
                audioSinkConfig.outputChannelMapping == null && playbackParameters == PlaybackParameters.DEFAULT
            ) {
                try {
                    val encoding = negotiate(next)
                    if (encoding != null) {
                        super.flush()
                        val config = AudioOutputProvider.FormatConfig.Builder(next.buildUpon().setPcmEncoding(encoding).build())
                            .setAudioAttributes(attributes).setPreferredDevice(device).setEnableHighResolutionPcmOutput(true).build()
                        output = provider.getAudioOutput(provider.getOutputConfig(config))
                        checkNotNull(output).apply {
                            setPreferredDevice(device)
                            setVolume(volume)
                            if (playing) play()
                        }
                        return
                    }
                } catch (e: Exception) {
                    Log.w("UsbDirect", "Failed to open bit-perfect track", e)
                    releaseDirect()
                    onFallback(R.string.music_direct_error, e.javaClass.simpleName)
                }
            } else {
                onFallback(R.string.music_no_direct, "${next.sampleRate} Hz")
            }
            super.configure(audioSinkConfig)
        }

        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            val track = output ?: return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
            val format = checkNotNull(mixerFormat)
            if (!converted.hasRemaining() && presentationTimeUs != C.TIME_UNSET &&
                (baseUs == C.TIME_UNSET || kotlin.math.abs(presentationTimeUs - baseUs - durationUs()) > 200000L)
            ) {
                val changed = baseUs != C.TIME_UNSET
                baseUs = presentationTimeUs - durationUs()
                if (changed) listener?.onPositionDiscontinuity()
            }
            val bytes = pcmBytes(format.encoding)
            val data = if (format.encoding == input.pcmEncoding) {
                buffer
            } else {
                if (!converted.hasRemaining()) {
                    val size = buffer.remaining() / pcmBytes(input.pcmEncoding) * bytes
                    if (converted.capacity() < size) converted = ByteBuffer.allocateDirect(size).order(ByteOrder.LITTLE_ENDIAN)
                    converted.clear()
                    expandPcm(buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN), converted, input.pcmEncoding, format.encoding)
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
            written += (before - data.remaining()) / (bytes * input.channelCount)
            if (!done && track.isStalled) throw AudioSink.WriteException(android.media.AudioTrack.ERROR_DEAD_OBJECT, input, false)
            if (done) buffer.position(buffer.limit())
            return done
        }

        private fun durationUs() = written * 1000000L / input.sampleRate

        override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
            val track = output ?: return super.getCurrentPositionUs(sourceEnded)
            if (baseUs == C.TIME_UNSET) return AudioSink.CURRENT_POSITION_NOT_SET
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
            output?.setVolume(volume)
        }

        override fun play() {
            playing = true
            super.play()
            output?.play()
        }

        override fun pause() {
            playing = false
            output?.pause()
            super.pause()
        }

        private fun clearPosition() {
            converted.limit(0)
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
        val encodings = directEncodings(input.pcmEncoding)
        val requested = "${input.sampleRate} Hz · ${input.channelCount} ch"
        val candidates = direct.filter {
            val format = it.format
            format.sampleRate == input.sampleRate && format.channelCount == input.channelCount && format.encoding in encodings &&
                (input.channelMask <= 0 || format.channelMask == 0 || input.channelMask == format.channelMask)
        }.sortedWith(
            // Prefer an explicit speaker layout over an index-only channel mask.
            compareBy({ it.format.channelMask == 0 }, { encodings.indexOf(it.format.encoding) }),
        )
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
            mixerFormat = mixer.format
            Log.i("UsbDirect", "$tag selected $mixer for $input")
            return mixer.format.encoding
        }
        val profiles = direct.groupBy { it.format.channelCount to it.format.encoding }.map { (key, modes) ->
            "${key.first}ch encoding=${key.second} Hz=${modes.map { it.format.sampleRate }.distinct().sorted()}"
        }
        Log.w("UsbDirect", "$tag input=$input matching=${candidates.size} direct=$profiles total=${mixers.size}")
        when {
            direct.isEmpty() -> onFallback(R.string.music_no_direct_device, "")
            candidates.isEmpty() -> onFallback(R.string.music_no_direct, requested)
            failure != null -> onFallback(R.string.music_direct_error, failure.javaClass.simpleName)
            else -> onFallback(R.string.music_direct_rejected, requested)
        }
        return null
    }
}

// Float has 24 significant bits. Never offer it as a lossless path for PCM32.
internal fun directEncodings(input: Int) = when (input) {
    C.ENCODING_PCM_16BIT -> listOf(input, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT)
    C.ENCODING_PCM_24BIT -> listOf(input, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT)
    C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> listOf(input)
    else -> emptyList()
}

private fun pcmBytes(encoding: Int) = when (encoding) {
    C.ENCODING_PCM_16BIT -> 2
    C.ENCODING_PCM_24BIT -> 3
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

internal fun AudioManager.usbAudioDevice() = getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
    it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
        it.type == AudioDeviceInfo.TYPE_USB_ACCESSORY
}
