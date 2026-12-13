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
import androidx.media3.exoplayer.audio.DefaultAudioSink
import com.hippo.ehviewer.R
import java.nio.ByteBuffer

@UnstableApi
internal class UsbDirectProcessor(
    private val manager: AudioManager,
    private val device: AudioDeviceInfo,
    private val attributes: AudioAttributes,
    private val onFallback: (Int) -> Unit,
) : BaseAudioProcessor() {
    private var clearPreference: (() -> Unit)? = null
    private var closed = false

    fun factory(context: Context) = object : DefaultRenderersFactory(context) {
        override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): DefaultAudioSink {
            // Silence skipping and Sonic expect PCM16. Widen only after both.
            val chain = object : DefaultAudioSink.DefaultAudioProcessorChain() {
                override fun getAudioProcessors() = super.getAudioProcessors() + this@UsbDirectProcessor
            }
            return DefaultAudioSink.Builder(context).setAudioProcessorChain(chain).build()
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
    }

    @Synchronized
    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (closed) return AudioProcessor.AudioFormat.NOT_SET
        clear()
        val encoding = if (Build.VERSION.SDK_INT >= 34) {
            runCatching { negotiate(inputAudioFormat) }.getOrElse {
                Log.w("UsbDirect", "Mixer negotiation failed", it)
                onFallback(R.string.music_no_direct)
                null
            }
        } else {
            onFallback(R.string.music_no_direct_device)
            null
        }
        if (encoding == null || encoding == C.ENCODING_PCM_16BIT) return AudioProcessor.AudioFormat.NOT_SET
        return AudioProcessor.AudioFormat(inputAudioFormat.sampleRate, inputAudioFormat.channelCount, encoding)
    }

    @androidx.annotation.RequiresApi(34)
    private fun negotiate(input: AudioProcessor.AudioFormat): Int? {
        val platform = attributes.platformAudioAttributes
        val mixers = manager.getSupportedMixerAttributes(device)
        val direct = mixers.filter { it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT }
        val encodings = listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT)
        for (encoding in encodings) {
            for (mixer in direct) {
                val format = mixer.format
                if (format.sampleRate != input.sampleRate || format.channelCount != input.channelCount || format.encoding != encoding) continue
                if (!manager.setPreferredMixerAttributes(platform, device, mixer)) continue
                clearPreference = { manager.clearPreferredMixerAttributes(platform, device) }
                Log.i("UsbDirect", "Selected $mixer for $input")
                return encoding
            }
        }
        Log.w("UsbDirect", "No accepted mixer for $input on ${device.productName}. Android reported $mixers")
        onFallback(if (direct.isEmpty()) R.string.music_no_direct_device else R.string.music_no_direct)
        return null
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val bytes = if (outputAudioFormat.encoding == C.ENCODING_PCM_24BIT) 3 else 4
        val output = replaceOutputBuffer(inputBuffer.remaining() / 2 * bytes)
        widenPcm16(inputBuffer, output, bytes)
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
