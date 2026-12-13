package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.ArchiveByteSource
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** Seekable DSF to 88.2 kHz stereo PCM. Each block includes the filter history for independent seeks. */
internal class DsfPcmSource(private val raw: ArchiveByteSource, private val dop: Boolean = false) : ArchiveByteSource {
    private val reverseBits: Boolean
    private val metadataOffset: Long
    private val bytesPerSample: Int
    private val header: ByteArray
    override val size: Long
    private var cachedIndex = -1L
    private val samples: ByteArray
    private val filter: List<IntArray>

    init {
        val info = ByteBuffer.wrap(readFully(0, 92)).order(ByteOrder.LITTLE_ENDIAN)
        require(String(info.array(), 0, 4) == "DSD " && String(info.array(), 80, 4) == "data")
        require(info.getInt(40) == 0 && info.getInt(52) == 2 && info.getInt(72) == BLOCK)
        metadataOffset = info.getLong(20)
        val rate = info.getInt(56)
        require(rate in listOf(2822400, 5644800, 11289600))
        val bits = info.getInt(60)
        require(bits == 1 || bits == 8)
        reverseBits = bits == 1
        // The private USB sink adds alternating DoP markers after seeks and buffering.
        // This intermediate 16-bit payload must never reach a system AudioTrack.
        val outputRate = if (dop) rate / 16 else OUTPUT_RATE
        bytesPerSample = rate / outputRate / 8
        val count = info.getLong(64)
        require(count in 1..(raw.size - 92) * 4)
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
                        val bit = if (bits == 1) j else 7 - j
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
        val length = raw.size - metadataOffset
        if (length > 16 * 1024 * 1024) return null
        return readFully(metadataOffset, length.toInt())
    }

    private fun readFully(offset: Long, length: Int): ByteArray {
        val result = ByteArray(length)
        var done = 0
        while (done < length) {
            val n = raw.readAt(offset + done, result, done, length - done)
            if (n <= 0) throw EOFException()
            done += n
        }
        return result
    }

    private fun decode(index: Long) {
        val start = 92 + index * BLOCK * 2
        val input = readFully(start, BLOCK * 2)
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
        val history = filter.size - bytesPerSample
        for (channel in 0..1) {
            val data = ByteArray(BLOCK + history) { 0x69 }
            if (index > 0) readFully(start - (1 - channel) * BLOCK - history, history).copyInto(data)
            input.copyInto(data, history, channel * BLOCK, (channel + 1) * BLOCK)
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
        private const val BLOCK = 4096
        private const val OUTPUT_RATE = 88200
    }
}
