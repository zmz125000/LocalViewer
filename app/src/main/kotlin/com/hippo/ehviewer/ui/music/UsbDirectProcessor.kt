package com.hippo.ehviewer.ui.music

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.os.Build
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.DefaultAudioSink
import com.hippo.ehviewer.R
import java.nio.ByteBuffer

@UnstableApi
internal class UsbDirectProcessor(
    private val manager: AudioManager,
    private val device: AudioDeviceInfo,
    private val attributes: AudioAttributes,
    private val onFallback: (Int, String) -> Unit,
) : BaseAudioProcessor() {
    private var clearPreference: (() -> Unit)? = null
    private var configuredInput: AudioProcessor.AudioFormat? = null
    private var configuredOutput = AudioProcessor.AudioFormat.NOT_SET
    private var mixerFormat: android.media.AudioFormat? = null
    private var closed = false

    fun factory(context: Context) = object : DefaultRenderersFactory(context) {
        override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): DefaultAudioSink {
            // Silence skipping and Sonic expect PCM16. Widen only after both.
            val chain = object : DefaultAudioSink.DefaultAudioProcessorChain() {
                override fun getAudioProcessors() = super.getAudioProcessors() + this@UsbDirectProcessor
            }
            // Keep the exact platform format, including index-only channel masks.
            val provider = AudioTrackAudioOutputProvider.Builder(context)
                .setAudioTrackBuilderModifier { builder, config ->
                    val format = mixerFormat ?: return@setAudioTrackBuilderModifier
                    if (config.encoding == format.encoding && config.sampleRate == format.sampleRate &&
                        config.channelMask.countOneBits() == format.channelCount
                    ) {
                        builder.setAudioAttributes(attributes.platformAudioAttributes).setAudioFormat(format)
                    } else {
                        clear()
                        onFallback(R.string.music_no_direct, "${config.sampleRate} Hz")
                    }
                }.build()
            return DefaultAudioSink.Builder(context).setAudioProcessorChain(chain).setAudioOutputProvider(provider).build()
        }
    }

    @Synchronized
    fun close() {
        closed = true
        clear()
    }

    private fun clear() {
        runCatching { clearPreference?.invoke() }
        clearPreference = null
        mixerFormat = null
        configuredInput = null
    }

    @Synchronized
    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (closed) return AudioProcessor.AudioFormat.NOT_SET
        // Reconfiguring the same sink must not tear down an active USB route.
        if (inputAudioFormat == configuredInput) return configuredOutput
        clear()
        val encoding = if (Build.VERSION.SDK_INT >= 34) {
            runCatching { negotiate(inputAudioFormat) }.getOrElse {
                Log.w("UsbDirect", "Mixer negotiation failed", it)
                onFallback(R.string.music_direct_error, it.javaClass.simpleName)
                null
            }
        } else {
            onFallback(R.string.music_no_direct_device, "")
            null
        }
        if (encoding == null) return AudioProcessor.AudioFormat.NOT_SET
        configuredInput = inputAudioFormat
        configuredOutput = if (encoding == C.ENCODING_PCM_16BIT) {
            AudioProcessor.AudioFormat.NOT_SET
        } else {
            AudioProcessor.AudioFormat(inputAudioFormat.sampleRate, inputAudioFormat.channelCount, encoding)
        }
        return configuredOutput
    }

    @androidx.annotation.RequiresApi(34)
    private fun negotiate(input: AudioProcessor.AudioFormat): Int? {
        val platform = attributes.platformAudioAttributes
        val mixers = manager.getSupportedMixerAttributes(device)
        val direct = mixers.filter { it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT }
        val encodings = listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT)
        val requested = "${input.sampleRate} Hz · ${input.channelCount} ch"
        val candidates = direct.filter {
            val format = it.format
            format.sampleRate == input.sampleRate && format.channelCount == input.channelCount && format.encoding in encodings
        }.sortedWith(
            // Media3 opens stereo AudioTrack with a positional mask. Some DACs
            // also advertise the same rate and encoding with an index mask.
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

    override fun queueInput(inputBuffer: ByteBuffer) {
        val bytes = if (outputAudioFormat.encoding == C.ENCODING_PCM_24BIT) 3 else 4
        val output = replaceOutputBuffer(inputBuffer.remaining() / 2 * bytes)
        if (outputAudioFormat.encoding == C.ENCODING_PCM_FLOAT) {
            pcm16ToFloat(inputBuffer, output)
        } else {
            widenPcm16(inputBuffer, output, bytes)
        }
        output.flip()
    }
}

// Android PCM is little endian. Preserve the signed amplitude by adding low zero bits.
internal fun widenPcm16(input: ByteBuffer, output: ByteBuffer, bytes: Int) {
    while (input.hasRemaining()) {
        output.put(0)
        if (bytes == 4) output.put(0)
        output.put(input.get())
        output.put(input.get())
    }
}

// Every signed PCM16 sample divided by a power of two is exactly representable in float.
internal fun pcm16ToFloat(input: ByteBuffer, output: ByteBuffer) {
    while (input.hasRemaining()) output.putFloat(input.short / 32768f)
}
