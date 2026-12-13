package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.ArchiveByteSource
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** Present uncompressed audio as seekable WAV without downloading or transcoding the file. */
internal class PcmWaveSource(private val raw: ArchiveByteSource) : ArchiveByteSource {
    private data class Audio(
        val offset: Long,
        val length: Long,
        val channels: Int,
        val rate: Int,
        val bits: Int,
        val format: Int = 1,
        val bigEndian: Boolean = true,
    )

    private fun read(at: Long, length: Int): ByteBuffer {
        require(at >= 0 && at <= raw.size - length)
        val bytes = ByteArray(length)
        var done = 0
        while (done < length) {
            val n = raw.readAt(at + done, bytes, done, length - done)
            if (n <= 0) throw EOFException()
            done += n
        }
        return ByteBuffer.wrap(bytes)
    }

    private fun ByteBuffer.uint(at: Int) = getInt(at).toLong() and 0xffffffffL

    private fun au(): Audio {
        val info = read(0, 24)
        val start = info.uint(4)
        require(start >= 24)
        val length = info.uint(8).let { if (it == 0xffffffffL) raw.size - start else it }
        val encoding = info.getInt(12)
        val channels = info.getInt(20)
        val rate = info.getInt(16)
        return when (encoding) {
            1, 27 -> Audio(start, length, channels, rate, 8, if (encoding == 1) 7 else 6)
            in 2..5 -> Audio(start, length, channels, rate, (encoding - 1) * 8)
            6 -> Audio(start, length, channels, rate, 32, 3)
            else -> error("Unsupported AU encoding")
        }
    }

    private fun aiff(): Audio {
        val kind = read(8, 4).int
        require(kind == 0x41494646 || kind == 0x41494643)
        var pos = 12L
        var format: Audio? = null
        repeat(256) {
            val header = read(pos, 8)
            val length = header.uint(4)
            pos += 8
            require(length <= raw.size - pos)
            when (header.int) {
                0x434f4d4d -> { // COMM
                    val bytes = if (kind == 0x41494643) 22 else 18
                    require(length >= bytes)
                    val info = read(pos, bytes)
                    // 80-bit extended sample rate, with an explicit integer bit.
                    val rate = Math.scalb(info.uint(10).toDouble(), info.getShort(8).toInt() - 16383 - 31).roundToInt()
                    val codec = if (bytes == 22) info.getInt(18) else 0x4e4f4e45
                    require(codec == 0x4e4f4e45 || codec == 0x736f7774 || codec == 0x74776f73) // NONE, sowt, twos
                    format = Audio(0, 0, info.short.toInt(), rate, info.getShort(6).toInt(), bigEndian = codec != 0x736f7774)
                }
                0x53534e44 -> { // SSND
                    require(length >= 8)
                    val skip = 8 + read(pos, 4).uint(0)
                    return requireNotNull(format).copy(offset = pos + skip, length = length - skip)
                }
            }
            pos += length + (length and 1L)
        }
        error("Missing AIFF sound data")
    }

    private fun wave64(): Audio {
        require(read(24, 4).int == 0x77617665)
        var pos = 40L
        var format: Audio? = null
        repeat(256) {
            val header = read(pos, 24)
            val id = header.int
            val length = header.order(ByteOrder.LITTLE_ENDIAN).getLong(16)
            require(length in 24..raw.size - pos)
            when (id) {
                0x666d7420 -> { // fmt
                    require(length >= 40)
                    val info = read(pos + 24, minOf(40L, length - 24).toInt()).order(ByteOrder.LITTLE_ENDIAN)
                    val code = if (info.short.toInt() == -2 && info.limit() >= 40) info.getShort(24) else info.getShort(0)
                    require(code.toInt() in listOf(1, 3, 6, 7))
                    format = Audio(0, 0, info.getShort(2).toInt(), info.getInt(4), info.getShort(14).toInt(), code.toInt(), false)
                }
                0x64617461 -> return requireNotNull(format).copy(offset = pos + 24, length = length - 24)
            }
            pos += (length + 7) and -8L
        }
        error("Missing Wave64 sound data")
    }

    private val audio = when (read(0, 4).int) {
        0x464f524d -> aiff()
        0x2e736e64 -> au()
        0x72696666 -> wave64()
        else -> error("Unknown PCM container")
    }
    private val width = audio.bits / 8
    private val header = with(audio) {
        require(channels in 1..8 && rate in 1..768000 && bits in listOf(8, 16, 24, 32))
        require(format == 1 || (format == 3 && bits == 32) || (format in 6..7 && bits == 8))
        val frame = channels * width
        require(length in frame.toLong()..raw.size - offset && length % width == 0L)
        waveHeader(length, channels, rate, bits, format)
    }
    override val size = header.size + audio.length

    override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
        if (offset >= size || len == 0) return 0
        if (offset < header.size) {
            val count = minOf(len, header.size - offset.toInt())
            header.copyInto(buf, off, offset.toInt(), offset.toInt() + count)
            return count
        }
        val pos = offset - header.size
        val count = minOf(len.toLong(), size - offset, 65536L).toInt()
        if (!audio.bigEndian || audio.format in 6..7) return raw.readAt(audio.offset + pos, buf, off, count)
        // Media3 can split a sample across two reads, especially for 24-bit PCM.
        val skip = (pos % width).toInt()
        val bytes = read(audio.offset + pos - skip, (skip + count + width - 1) / width * width).array()
        for (i in 0 until count) {
            val index = skip + i
            buf[off + i] = if (width == 1) (bytes[index].toInt() xor 128).toByte() else bytes[index + width - 1 - 2 * (index % width)]
        }
        return count
    }

    override fun close() = raw.close()
}

internal fun waveHeader(length: Long, channels: Int, rate: Int, bits: Int, format: Int = 1): ByteArray {
    val frame = channels * (bits / 8)
    val wide = length > 0xffffffffL - 36
    return ByteBuffer.allocate(if (wide) 80 else 44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put(if (wide) "RF64".toByteArray() else "RIFF".toByteArray())
        putInt(if (wide) -1 else (length + 36).toInt())
        put("WAVE".toByteArray())
        if (wide) put("ds64".toByteArray()).putInt(28).putLong(length + 72).putLong(length).putLong(length / frame).putInt(0)
        put("fmt ".toByteArray()).putInt(16).putShort(format.toShort()).putShort(channels.toShort())
        putInt(rate).putInt(rate * frame).putShort(frame.toShort()).putShort(bits.toShort())
        put("data".toByteArray()).putInt(if (wide) -1 else length.toInt())
    }.array()
}
