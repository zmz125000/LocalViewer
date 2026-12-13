package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.ArchiveByteSource
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** Seekable stereo DSD to PCM or a private payload for the USB DoP sink. */
internal class DsfPcmSource(private val raw: ArchiveByteSource, private val dop: Boolean = false, private val layout: StereoDsd? = null, pcmRates: List<Int> = emptyList()) : ArchiveByteSource {
    private val reverseBits: Boolean
    private val metadataOffset: Long
    private val bytesPerSample: Int
    private val header: ByteArray
    override val size: Long
    private var cachedIndex = -1L
    private val samples: ByteArray
    private val filter: List<IntArray>

    init {
        val rate: Int
        val count: Long
        if (layout != null) {
            rate = layout.rate
            count = layout.length * 4
            metadataOffset = layout.id3
            reverseBits = false
        } else {
            val info = ByteBuffer.wrap(raw.dsdBytes(0, 92)).order(ByteOrder.LITTLE_ENDIAN)
            require(String(info.array(), 0, 4) == "DSD " && String(info.array(), 80, 4) == "data")
            require(info.getInt(40) == 0 && info.getInt(52) == 2 && info.getInt(72) == BLOCK)
            metadataOffset = info.getLong(20)
            rate = info.getInt(56)
            val bits = info.getInt(60)
            require(bits == 1 || bits == 8)
            reverseBits = bits == 1
            count = info.getLong(64)
            require(count in 1..(raw.size - 92) * 4)
        }
        require(rate in listOf(2822400, 5644800, 11289600))
        // The private USB sink adds alternating DoP markers after seeks and buffering.
        // This intermediate 16-bit payload must never reach a system AudioTrack.
        // Preserve at least 32 DSD samples per PCM frame. Stay in the 44.1 kHz family.
        val outputRate = if (dop) rate / 16 else pcmRates.firstOrNull { it <= rate / 32 && it in DSD_PCM_RATES } ?: OUTPUT_RATE
        bytesPerSample = rate / outputRate / 8
        val length = count / (bytesPerSample * 8) * 4
        require(length in 1..(Int.MAX_VALUE - 44).toLong())
        size = length + 44
        samples = ByteArray(BLOCK / bytesPerSample * 4)
        header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(length.toInt() + 36)
            put("WAVEfmt ".toByteArray())
            putInt(16)
            putShort(1)
            putShort(2)
            putInt(outputRate)
            putInt(outputRate * 4)
            putShort(4)
            putShort(16)
            put("data".toByteArray())
            putInt(length.toInt())
        }.array()
        // Four cascaded moving averages. Precompute the contribution of every possible DSD byte.
        val width = bytesPerSample * 8
        var weights = doubleArrayOf(1.0)
        repeat(4) {
            val next = DoubleArray(weights.size + width - 1)
            weights.forEachIndexed { i, value ->
                for (j in 0 until width) next[i + j] += value / width
            }
            weights = next
        }
        filter = if (dop) {
            emptyList()
        } else {
            List(bytesPerSample * 4) { i ->
                IntArray(256) { byte ->
                    var sum = 0.0
                    for (j in 0..7) {
                        val bit = if (reverseBits) j else 7 - j
                        val weight = weights.getOrNull(i * 8 + j) ?: 0.0
                        sum += if (byte and (1 shl bit) == 0) -weight else weight
                    }
                    (sum * 32767 * 256).roundToInt()
                }
            }
        }
    }

    fun id3(): ByteArray? {
        if (metadataOffset !in 92..raw.size - 10) return null
        val length = layout?.id3Size?.toLong() ?: (raw.size - metadataOffset)
        if (length > 16 * 1024 * 1024) return null
        return raw.dsdBytes(metadataOffset, length.toInt())
    }

    private fun decode(index: Long) {
        val offset = index * BLOCK * 2
        val start = 92 + offset
        val history = if (dop || index == 0L) 0 else filter.size - bytesPerSample
        val input = if (layout == null) {
            raw.dsdBytes(start, BLOCK * 2)
        } else {
            // Read the preceding filter window with this block, including after random seeks.
            val length = minOf(BLOCK * 2L, layout.length - offset).toInt()
            val bytes = layout.read(raw, offset - history * 2, length + history * 2)
            val planar = ByteArray(BLOCK * 2 + history * 2) { 0x69 }
            for (i in bytes.indices) {
                val sample = i / 2 - history
                val channel = i and 1
                val pos = if (sample >= 0) channel * BLOCK + sample else BLOCK * 2 + (channel + 1) * history + sample
                planar[pos] = bytes[i]
            }
            planar
        }
        if (dop) {
            for (channel in 0..1) {
                for (i in 0 until BLOCK) {
                    val byte = input[channel * BLOCK + i]
                    samples[(i / 2) * 4 + channel * 2 + 1 - i % 2] =
                        if (reverseBits) (Integer.reverse(byte.toInt()) ushr 24).toByte() else byte
                }
            }
            cachedIndex = index
            return
        }
        val window = filter.size - bytesPerSample
        for (channel in 0..1) {
            val data = ByteArray(BLOCK + window) { 0x69 }
            if (history > 0) {
                if (layout == null) {
                    raw.dsdBytes(start - (1 - channel) * BLOCK - history, history).copyInto(data)
                } else {
                    val pos = BLOCK * 2 + channel * history
                    input.copyInto(data, 0, pos, pos + history)
                }
            }
            input.copyInto(data, window, channel * BLOCK, (channel + 1) * BLOCK)
            for (frame in 0 until BLOCK / bytesPerSample) {
                var sample = 0
                for (i in filter.indices) sample += filter[i][data[frame * bytesPerSample + i].toInt() and 255]
                sample += 128
                val pos = frame * 4 + channel * 2
                samples[pos] = (sample shr 8).toByte()
                samples[pos + 1] = (sample shr 16).toByte()
            }
        }
        cachedIndex = index
    }

    override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
        if (offset >= size) return 0
        if (offset < 44) {
            val count = minOf(len, 44 - offset.toInt())
            header.copyInto(buf, off, offset.toInt(), offset.toInt() + count)
            return count
        }
        val index = (offset - 44) / samples.size
        if (index != cachedIndex) decode(index)
        val pos = ((offset - 44) % samples.size).toInt()
        val count = minOf(len, samples.size - pos, (size - offset).toInt())
        samples.copyInto(buf, off, pos, pos + count)
        return count
    }

    override fun close() = raw.close()

    companion object {
        val DSD_PCM_RATES = listOf(352800, 176400, 88200, 44100)
        private const val BLOCK = 4096
        private const val OUTPUT_RATE = 88200
    }
}
