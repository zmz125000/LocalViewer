package com.hippo.ehviewer.ui.player

import java.nio.ByteBuffer
import kotlin.math.roundToLong

/** Interleaved coefficient pairs in Android PCM channel order. */
internal fun stereoWeights(channels: Int, dialogue: Boolean = false, centerGain: Float? = null): FloatArray {
    require(channels in 1..8)
    if (channels == 1) return floatArrayOf(1f, 1f)
    val weights = FloatArray(channels * 2)
    val center = channels == 3 || channels >= 5
    val cross = if (dialogue && !center) 0.25f else 0f
    weights[0] = 1f - cross
    weights[1] = cross
    weights[2] = cross
    weights[3] = 1f - cross
    fun shared(index: Int, gain: Float) {
        weights[index * 2] = gain
        weights[index * 2 + 1] = gain
    }
    fun pair(index: Int) {
        weights[index * 2] = when {
            dialogue -> 0.35f
            centerGain != null && channels == 8 -> 0.5f
            centerGain != null -> 0.7071068f
            else -> 0.707f
        }
        weights[index * 2 + 3] = weights[index * 2]
    }
    if (center) shared(2, centerGain ?: if (dialogue) 1.6f else 0.707f)
    if (channels >= 6 && centerGain == null) shared(3, if (dialogue) 0.1f else 0.35f)
    when (channels) {
        4 -> pair(2)
        5 -> pair(3)
        6 -> pair(4)
        7 -> {
            shared(4, if (dialogue) 0.25f else 0.5f)
            pair(5)
        }
        8 -> {
            pair(4)
            pair(6)
        }
    }
    // Preserve the relative levels while reserving headroom for correlated full-scale channels.
    var sum = 0f
    for (i in weights.indices step 2) sum += weights[i]
    for (i in weights.indices) weights[i] /= sum
    return weights
}

/** Round only at the DAC boundary when the device requires a narrower integer format. */
internal class StereoMix(private val channels: Int, private val width: Int, private val outputWidth: Int = width) {
    private val weights = stereoWeights(channels)
    private val max = (1L shl (8 * outputWidth - 1)) - 1
    private val scale = if (width >= outputWidth) {
        (1L shl (8 * (width - outputWidth))).toDouble()
    } else {
        1.0 / (1L shl (8 * (outputWidth - width))).toDouble()
    }
    private val output = ByteBuffer.allocateDirect(1024 * outputWidth * 2)

    fun convert(input: ByteBuffer): ByteBuffer {
        output.clear()
        var offset = input.position()
        val frames = minOf(1024, input.remaining() / (channels * width))
        repeat(frames) {
            var left = 0.0
            var right = 0.0
            for (ch in 0 until channels) {
                var value = input.get(offset + width - 1).toInt()
                for (i in width - 2 downTo 0) value = (value shl 8) or (input.get(offset + i).toInt() and 255)
                offset += width
                left += value.toDouble() * weights[ch * 2]
                right += value.toDouble() * weights[ch * 2 + 1]
            }
            write(left)
            write(right)
        }
        output.flip()
        return output
    }

    private fun write(value: Double) {
        val sample = (value / scale).roundToLong().coerceIn(-max - 1, max)
        repeat(outputWidth) { output.put((sample shr (it * 8)).toByte()) }
    }
}
