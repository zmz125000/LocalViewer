package com.hippo.ehviewer.ui.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/** Linked peak compressor for quiet listening. Keep the stereo image stable through loud effects. */
@UnstableApi
internal class NightAudioProcessor : BaseAudioProcessor() {
    private var peak = 0f
    private var decay = 1f

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT || inputAudioFormat.channelCount !in 1..2) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        return inputAudioFormat
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        peak = 0f
        decay = exp(-1.0 / (0.35 * inputAudioFormat.sampleRate)).toFloat()
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val frameSize = inputAudioFormat.bytesPerFrame
        val output = replaceOutputBuffer(inputBuffer.remaining())
        while (inputBuffer.remaining() >= frameSize) {
            val left = inputBuffer.short.toInt()
            val right = if (frameSize == 4) inputBuffer.short.toInt() else left
            peak = maxOf(peak * decay, abs(left).toFloat(), abs(right).toFloat())
            // +6 dB for quiet passages, 4:1 above the knee.
            val gain = if (peak <= 4096f) 2f else (8192f + (peak - 4096f) / 4f) / peak
            output.putShort((left * gain).roundToInt().toShort())
            if (frameSize == 4) output.putShort((right * gain).roundToInt().toShort())
        }
        inputBuffer.position(inputBuffer.limit())
        output.flip()
    }
}
