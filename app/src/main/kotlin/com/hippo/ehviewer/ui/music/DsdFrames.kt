package com.hippo.ehviewer.ui.music

import androidx.annotation.Keep
import com.hippo.ehviewer.library.ArchiveByteSource
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

@Keep
internal object DstDecoder {
    external fun decode(data: ByteArray, channels: Int, out: ByteArray): Boolean
}

/** Cache adjacent frames so the PCM filter can look back across a seek or block boundary. */
internal class DsdFrames(private val channels: Int, private val frameSize: Int, private val compressed: Boolean, private val packet: (Int) -> ByteArray) {
    private val cache = linkedMapOf<Int, ByteArray>()

    fun read(offset: Long, count: Int): ByteArray {
        val result = ByteArray(count)
        var pos = 0
        while (pos < count) {
            val frame = ((offset + pos) / frameSize).toInt()
            val start = ((offset + pos) % frameSize).toInt()
            val data = cache.getOrPut(frame) {
                if (cache.size >= 4) cache.remove(cache.keys.first())
                val bytes = packet(frame)
                if (compressed) {
                    ByteArray(frameSize).also { require(DstDecoder.decode(bytes, channels, it)) { "Invalid or unsupported DST frame" } }
                } else {
                    require(bytes.size == frameSize)
                    bytes
                }
            }
            val n = minOf(count - pos, frameSize - start)
            data.copyInto(result, pos, start, start + n)
            pos += n
        }
        return result
    }
}

internal fun ArchiveByteSource.dffFrames(first: Long, end: Long, channels: Int, frameSize: Int, frameCount: Int, index: Long): DsdFrames {
    // DSTI is optional. Build the fallback index lazily from DSTF and DSTC chunk headers.
    val offsets = mutableListOf<Long>()
    // Keep DSTI separate from the audio window. Alternating between the end of
    // the file and DSTF for every frame would evict read-ahead 75 times/sec.
    var indexStart = -1
    var entries = ByteBuffer.allocate(0)
    var next = first
    return DsdFrames(channels, frameSize, true) { frame ->
        val offset = if (index > 0) {
            if (frame !in indexStart until indexStart + entries.capacity() / 12) {
                val start = frame / 4096 * 4096
                val count = minOf(4096, frameCount - start)
                entries = ByteBuffer.wrap(dsdBytes(index + start * 12L, count * 12))
                indexStart = start
            }
            entries.getLong((frame - indexStart) * 12) - 12
        } else {
            while (offsets.size <= frame) {
                require(next <= end - 12)
                val h = dsdBytes(next, 12)
                val n = ByteBuffer.wrap(h).getLong(4)
                require(n in 1..end - next - 12)
                if (h.ascii(0, 4) == "DSTF") offsets.add(next)
                next += 12 + n + (n and 1)
            }
            offsets[frame]
        }
        require(offset in first..end - 12)
        val h = dsdBytes(offset, 12)
        val n = ByteBuffer.wrap(h).getLong(4)
        require(h.ascii(0, 4) == "DSTF" && n in 1..minOf(end - offset - 12, frameSize + 1L))
        dsdBytes(offset + 12, n.toInt())
    }
}

/** Variable-sized SACD frames. Locate seek targets by sector timecode, then read sequentially. */
internal fun ArchiveByteSource.discFrames(start: Long, end: Long, channels: Int, compressed: Boolean): DsdFrames {
    val sectors = (end - start) / 2048
    var base = -1L
    var window = ByteArray(0)
    fun sector(i: Long): ByteArray {
        require(i in 0 until sectors)
        if (i < base || i >= base + window.size / 2048) {
            window = dsdBytes(start + i * 2048, minOf(64L, sectors - i).toInt() * 2048)
            base = i
        }
        val offset = (i - base).toInt() * 2048
        return window.copyOfRange(offset, offset + 2048)
    }
    fun firstTime(data: ByteArray): Int {
        val pos = 1 + (data.u8(0) shr 5) * 2
        return (data.u8(pos) * 60 + data.u8(pos + 1)) * 75 + data.u8(pos + 2)
    }
    fun find(target: Int): Long {
        var lo = 0L
        var hi = sectors
        while (hi - lo > 1) {
            val mid = (lo + hi) / 2
            var i = mid
            while (i < hi && sector(i).u8(0) and 28 == 0) {
                require(i - mid < 32)
                ++i
            }
            if (i < hi && firstTime(sector(i)) <= target) lo = i else hi = mid
        }
        return lo
    }
    val origin by lazy { firstTime(sector(0)) }
    var cursor = 0L
    var expected = 0
    val frameSize = 4704 * channels
    return DsdFrames(channels, frameSize, compressed) { frame ->
        val target = origin + frame
        if (frame != expected) cursor = find(target)
        val out = ByteArrayOutputStream(frameSize)
        var copying = false
        val limit = minOf(cursor + 40, sectors)
        scan@ while (cursor < limit) {
            val data = sector(cursor)
            val header = data.u8(0)
            require((header and 1 != 0) == compressed)
            val packets = header shr 5
            var payload = 1 + packets * 2 + (header shr 2 and 7) * (if (compressed) 4 else 3)
            var time = firstTime(data)
            for (p in 0 until packets) {
                val desc = data.u16(1 + p * 2)
                val n = desc and 2047
                require(payload + n <= 2048)
                if (desc shr 11 and 7 == 2) {
                    if (desc and 32768 != 0) {
                        if (copying) break@scan
                        copying = time++ == target
                    }
                    if (copying) out.write(data, payload, n)
                }
                payload += n
            }
            cursor++
        }
        require(copying && out.size() in 1..frameSize + 1)
        expected = frame + 1
        out.toByteArray()
    }
}
