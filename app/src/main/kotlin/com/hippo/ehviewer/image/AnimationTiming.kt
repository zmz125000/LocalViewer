package com.hippo.ehviewer.image

import com.hippo.ehviewer.image.hdr.heifFrameEnds
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

internal data class AnimationProgress(val frame: Int, val total: Int, val delayMs: Int) {
    val label: String
        get() {
            val count = if (total > 0) "$frame/$total" else frame.toString()
            if (delayMs <= 0) return count
            val fps = (1000.0 / delayMs).roundToInt()
            return "$count · ${if (fps == 0) "<1" else fps} fps"
        }
}

// AnimatedImageDrawable exposes playback state but no frame index. Walk container
// headers once, skipping compressed pixels, then locate frames by their end times.
internal class AnimationTiming(private val ends: LongArray) {
    fun progress(elapsedMs: Long, finished: Boolean): AnimationProgress {
        val time = if (finished) ends.last() - 1 else elapsedMs.coerceAtLeast(0) % ends.last()
        val index = ends.binarySearch(time + 1).let { if (it < 0) it.inv() else it }
        val delay = ends[index] - (if (index == 0) 0 else ends[index - 1])
        return AnimationProgress(index + 1, ends.size, delay.toInt())
    }
}

internal fun animationTiming(input: ByteBuffer): AnimationTiming? {
    val data = input.slice().order(ByteOrder.LITTLE_ENDIAN)
    if (data.remaining() < 13) return null
    val ends = ArrayList<Long>()
    fun frame(ms: Int) {
        require(ends.size < 100_000)
        ends.add((ends.lastOrNull() ?: 0L) + if (ms < 20) 100 else ms)
    }
    fun byte() = data.get().toInt() and 255
    fun skip(n: Int) {
        require(n in 0..data.remaining())
        data.position(data.position() + n)
    }
    fun palette(flags: Int) {
        if (flags and 128 != 0) skip(6 shl (flags and 7))
    }
    fun blocks() {
        while (true) {
            val size = byte()
            if (size == 0) return
            skip(size)
        }
    }
    try {
        when {
            data.getInt(4) == 0x70797466 -> return heifFrameEnds(data.order(ByteOrder.BIG_ENDIAN))?.let(::AnimationTiming) // ftyp
            data.getInt(0) and 0xffffff == 0x464947 -> { // GIF
                skip(10)
                val flags = byte()
                skip(2)
                palette(flags)
                var delay = 100
                while (data.hasRemaining()) {
                    when (byte()) {
                        0x3b -> break
                        0x21 -> if (byte() == 0xf9) {
                            if (byte() != 4) return null
                            skip(1)
                            delay = (data.short.toInt() and 65535) * 10
                            skip(2)
                        } else {
                            blocks()
                        }
                        0x2c -> {
                            skip(8)
                            palette(byte())
                            skip(1)
                            blocks()
                            frame(delay)
                            delay = 100
                        }
                        else -> return null
                    }
                }
            }
            data.getInt(0) == 0x46464952 && data.getInt(8) == 0x50424557 -> { // RIFF WEBP
                skip(12)
                while (data.remaining() >= 8) {
                    val type = data.int
                    val size = data.int
                    if (size !in 0..data.remaining()) return null
                    if (type == 0x464d4e41) { // ANMF
                        if (size < 16) return null
                        frame(data.getInt(data.position() + 12) and 0xffffff)
                    }
                    skip(size + (size and 1))
                }
            }
        }
    } catch (_: BufferUnderflowException) {
        return null
    } catch (_: IllegalArgumentException) {
        return null
    }
    return if (ends.size > 1) AnimationTiming(ends.toLongArray()) else null
}
