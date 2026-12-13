package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.ArchiveByteSource
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

internal val dsdRates = listOf(64, 128, 256, 512, 1024).map { it * 44100 }

/** Seekable DSD to PCM or a private bitstream for the exclusive USB sink. */
internal class DsfPcmSource(private val raw: ArchiveByteSource, private val dop: Boolean = false, private val layout: StereoDsd? = null, pcmRates: List<Int> = emptyList(), private val nativeDsd: Boolean = false, pcmChannels: List<Int> = emptyList()) : ArchiveByteSource {
    private val channels: Int
    private val outputChannels: Int
    private val direct = dop || nativeDsd
    private val reverseBits: Boolean
    private val metadataOffset: Long
    private val bytesPerSample: Int
    private val header: ByteArray
    override val size: Long
    val durationMs: Long
    private var cachedIndex = -1L
    private val samples: ByteArray
    private val filter: List<IntArray>

    init {
        val rate: Int
        val count: Long
        if (layout != null) {
            rate = layout.rate
            channels = layout.channels
            count = layout.length / channels * 8
            metadataOffset = layout.id3
            reverseBits = false
        } else {
            val info = ByteBuffer.wrap(raw.dsdBytes(0, 92)).order(ByteOrder.LITTLE_ENDIAN)
            require(String(info.array(), 0, 4) == "DSD " && String(info.array(), 80, 4) == "data")
            channels = info.getInt(52)
            require(info.getInt(40) == 0 && channels in 1..6 && info.getInt(72) == BLOCK)
            metadataOffset = info.getLong(20)
            rate = info.getInt(56)
            val bits = info.getInt(60)
            require(bits == 1 || bits == 8)
            reverseBits = bits == 1
            count = info.getLong(64)
            require(count in 1..(raw.size - 92) / channels * 8)
        }
        require(rate in dsdRates && !(dop && nativeDsd))
        require(!direct || channels == 2) { "Use PCM output to downmix multichannel DSD" }
        val outputRate = when {
            nativeDsd -> rate / 32
            dop -> rate / 16
            else -> pcmRates.firstOrNull { it <= rate / 32 && it in DSD_PCM_RATES } ?: OUTPUT_RATE
        }
        durationMs = count * 1000 / rate
        outputChannels = if (!direct && channels in pcmChannels) channels else 2
        val depth = if (nativeDsd) 32 else 16
        val stride = outputChannels * (depth / 8)
        bytesPerSample = rate / outputRate / 8
        val length = count / (bytesPerSample * 8) * stride
        require(length > 0)
        val rf64 = length > 0xffffffffL - 36
        size = length + if (rf64) 80 else 44
        samples = ByteArray(BLOCK / bytesPerSample * stride)
        header = ByteBuffer.allocate(if (rf64) 80 else 44).order(ByteOrder.LITTLE_ENDIAN).apply {
            if (rf64) {
                put("RF64".toByteArray())
                putInt(-1)
                put("WAVEds64".toByteArray())
                putInt(28)
                putLong(size - 8)
                putLong(length)
                putLong(length / stride)
                putInt(0)
            } else {
                put("RIFF".toByteArray())
                putInt(length.toInt() + 36)
                put("WAVE".toByteArray())
            }
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1)
            putShort(outputChannels.toShort())
            putInt(outputRate)
            putInt(outputRate * stride)
            putShort(stride.toShort())
            putShort(depth.toShort())
            put("data".toByteArray())
            putInt(if (rf64) -1 else length.toInt())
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
        filter = if (direct) {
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
        val offset = index * BLOCK * channels
        val window = if (direct) 0 else filter.size - bytesPerSample
        val history = if (index == 0L) 0 else window
        val input = Array(channels) { ByteArray(BLOCK + window) { 0x69 } }
        if (layout == null) {
            val block = raw.dsdBytes(92 + offset, BLOCK * channels)
            for (ch in input.indices) {
                if (history > 0) {
                    raw.dsdBytes(92 + offset - (channels - 1 - ch) * BLOCK - history, history).copyInto(input[ch])
                }
                block.copyInto(input[ch], window, ch * BLOCK, (ch + 1) * BLOCK)
            }
        } else {
            val length = minOf(BLOCK * channels.toLong(), layout.length - offset).toInt()
            val bytes = layout.read(raw, offset - history * channels, length + history * channels)
            for (i in bytes.indices) input[i % channels][window - history + i / channels] = bytes[i]
        }
        if (direct) {
            // U32_BE transmits the oldest byte first. DoP transports pairs in little-endian PCM.
            for (ch in input.indices) {
                for (i in 0 until BLOCK) {
                    val byte = input[ch][i]
                    val pos = if (nativeDsd) (i / 4) * 8 + ch * 4 + i % 4 else (i / 2) * 4 + ch * 2 + 1 - i % 2
                    samples[pos] = if (reverseBits) (Integer.reverse(byte.toInt()) ushr 24).toByte() else byte
                }
            }
        } else {
            // Standard DSD order L R [C] [LFE] [Ls Rs]. Normalize to leave headroom.
            val pcm = IntArray(channels)
            for (frame in 0 until BLOCK / bytesPerSample) {
                for (ch in input.indices) {
                    var sample = 0
                    val data = input[ch]
                    for (i in filter.indices) sample += filter[i][data[frame * bytesPerSample + i].toInt() and 255]
                    pcm[ch] = (sample + 128) shr 8
                }
                if (outputChannels == channels) {
                    for (ch in pcm.indices) {
                        val pos = (frame * channels + ch) * 2
                        val value = pcm[ch].coerceIn(-32768, 32767)
                        samples[pos] = value.toByte()
                        samples[pos + 1] = (value shr 8).toByte()
                    }
                    continue
                }
                for (side in 0..1) {
                    val value = when (channels) {
                        1 -> pcm[0]
                        3 -> (100 * pcm[side] + 71 * pcm[2]) / 171
                        4 -> (100 * pcm[side] + 71 * pcm[2 + side]) / 171
                        5 -> (100 * pcm[side] + 71 * (pcm[2] + pcm[3 + side])) / 242
                        else -> (100 * pcm[side] + 71 * (pcm[2] + pcm[4 + side]) + 50 * pcm[3]) / 292
                    }.coerceIn(-32768, 32767)
                    val pos = frame * 4 + side * 2
                    samples[pos] = value.toByte()
                    samples[pos + 1] = (value shr 8).toByte()
                }
            }
        }
        cachedIndex = index
    }

    override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
        if (offset >= size) return 0
        if (offset < header.size) {
            val count = minOf(len, header.size - offset.toInt())
            header.copyInto(buf, off, offset.toInt(), offset.toInt() + count)
            return count
        }
        val index = (offset - header.size) / samples.size
        if (index != cachedIndex) decode(index)
        val pos = ((offset - header.size) % samples.size).toInt()
        val count = minOf(minOf(len, samples.size - pos).toLong(), size - offset).toInt()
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
