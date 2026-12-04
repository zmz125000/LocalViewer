package com.hippo.ehviewer.image.hdr

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Gainmap
import android.os.Build
import android.system.Os
import android.util.Log
import com.ehviewer.core.files.metadataOrNull
import com.ehviewer.core.files.openFileDescriptor
import com.ehviewer.core.util.isAtLeastU
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import okio.Path
import okio.Path.Companion.toPath

/**
 * OPPO / OnePlus / realme **ProXDR** HEIC sidecar → platform [Gainmap] attach.
 *
 * Same presentation path as Ultra HDR / gain-map AVIF in ee3d994 era:
 * **Coil / ImageDecoder base + [Bitmap.gainmap]** (no Ultra HDR JPEG convert).
 *
 * ## Container (OnePlus 15R samples)
 * After standard HEIF (`ftyp`/`meta`/`mdat`, optional `QTI ` debug):
 * ```
 * u32be trailer_size ; f32le 1.2 ; device name…  // JPEG @ offset 84
 * JPEG  local.hdr.linear.mask   // grayscale, ~½ base
 * 16×0  + 144 B local.hdr.meta.data
 * JSON catalog + 0x00 "jxrs" …
 * ```
 *
 * Meta: f32[4]=max boost, f32[33]≈displayRatio (1000/203), u32[20/21]=mask size.
 */
object OppoProxdr {
    private const val TAG = "OppoProxdr"

    private val MAGIC_JXRS = byteArrayOf(
        'j'.code.toByte(),
        'x'.code.toByte(),
        'r'.code.toByte(),
        's'.code.toByte(),
    )

    private const val HEADER_TO_JPEG = 84
    private const val META_SIZE = 144
    private const val META_PAD = 16
    private const val DEFAULT_DISPLAY_RATIO = 1000f / 203f

    data class Payload(
        val maskJpeg: ByteBuffer,
        val maxContentBoost: Float,
        val displayRatioForFullHdr: Float,
        val maskWidth: Int,
        val maskHeight: Int,
    )

    class DecodedGainmap(
        val bitmap: Bitmap,
        val maxContentBoost: Float,
        val displayRatioForFullHdr: Float,
    ) {
        fun recycle() {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    private data class CatalogSlice(
        val maskOffsetFromCatalog: Int,
        val maskLength: Int,
        val metaOffsetFromCatalog: Int,
        val metaLength: Int,
    )

    private val CATALOG_OBJ_REGEX = Regex("""\{[^{}]*\}""")
    private val CATALOG_NAME_REGEX = Regex(""""name"\s*:\s*"([^"]+)"""")
    private val CATALOG_OFFSET_REGEX = Regex(""""offset"\s*:\s*(\d+)""")
    private val CATALOG_LENGTH_REGEX = Regex(""""length"\s*:\s*(\d+)""")

    private fun parseCatalog(tail: ByteArray, catalogRel: Int, jxrsRel: Int): CatalogSlice? {
        if (catalogRel < 0 || jxrsRel <= catalogRel || jxrsRel > tail.size) return null
        val json = String(tail, catalogRel, jxrsRel - catalogRel, Charsets.US_ASCII)
        var maskOffset = -1
        var maskLength = -1
        var metaOffset = -1
        var metaLength = -1
        for (match in CATALOG_OBJ_REGEX.findAll(json)) {
            val obj = match.value
            val name = CATALOG_NAME_REGEX.find(obj)?.groupValues?.get(1) ?: continue
            val offset = CATALOG_OFFSET_REGEX.find(obj)?.groupValues?.get(1)?.toIntOrNull() ?: continue
            val length = CATALOG_LENGTH_REGEX.find(obj)?.groupValues?.get(1)?.toIntOrNull() ?: continue
            when (name) {
                "local.hdr.linear.mask" -> {
                    maskOffset = offset
                    maskLength = length
                }
                "local.hdr.meta.data" -> {
                    metaOffset = offset
                    metaLength = length
                }
            }
        }
        if (maskOffset <= 0 || maskLength <= 4 || metaOffset < META_SIZE || metaLength < META_SIZE) return null
        return CatalogSlice(maskOffset, maskLength, metaOffset, metaLength)
    }

    private fun preadFully(fd: java.io.FileDescriptor, dst: ByteArray, fileOffset: Long): Boolean {
        var done = 0
        while (done < dst.size) {
            val n = Os.pread(fd, dst, done, dst.size - done, fileOffset + done)
            if (n <= 0) return false
            done += n
        }
        return true
    }

    fun looksLike(bytes: ByteArray, length: Int = bytes.size): Boolean {
        if (length < 256) return false
        val n = minOf(length, bytes.size)
        val start = max(0, n - 768)
        return indexOf(bytes, start, n, MAGIC_JXRS) >= 0 &&
            indexOfAscii(bytes, start, n, "local.hdr") >= 0
    }

    /** Read only the trailer, preserving the caller's buffer position. */
    fun looksLike(buffer: ByteBuffer): Boolean {
        val tail = buffer.asReadOnlyBuffer()
        if (tail.remaining() < 256) return false
        val n = minOf(768, tail.remaining())
        tail.position(tail.limit() - n)
        return looksLike(ByteArray(n).also { tail.get(it) })
    }

    /**
     * Tail-sniff any [Path] (physical `/…`, SAF, `mediastore:`).
     * Do not use java.io.File — library photos are often non-filesystem paths.
     */
    fun looksLike(path: Path): Boolean = probeTrailer(path) == true

    /** Null means the provider cannot seek/read a tail; attachment may still read it fully. */
    private fun probeTrailer(path: Path): Boolean? {
        val metaLen = runCatching { path.metadataOrNull()?.size }.getOrNull()
        return runCatching {
            path.openFileDescriptor("r").use { pfd ->
                val fd = pfd.fileDescriptor
                val len = metaLen?.takeIf { it > 0L }
                    ?: runCatching { Os.fstat(fd).st_size }.getOrDefault(-1L)
                if (len <= 0L) return@use null
                if (len < 256L) return@use false
                val n = minOf(768L, len).toInt()
                val buf = ByteArray(n)
                val got = Os.pread(fd, buf, 0, n, len - n)
                if (got < 256) return@use null
                looksLike(buf, got)
            }
        }.onFailure {
            Log.w(TAG, "looksLike failed for $path", it)
        }.getOrNull()
    }

    fun looksLike(file: File): Boolean {
        if (!file.isFile) return false
        return looksLike(file.absolutePath.toPath())
    }

    fun parse(bytes: ByteArray): Payload? = parse(ByteBuffer.wrap(bytes))

    fun parse(path: Path): Payload? {
        val metaLen = runCatching { path.metadataOrNull()?.size }.getOrNull()
        val fast = runCatching {
            path.openFileDescriptor("r").use { pfd ->
                val fd = pfd.fileDescriptor
                val len = metaLen?.takeIf { it > 0L }
                    ?: runCatching { Os.fstat(fd).st_size }.getOrDefault(-1L)
                if (len < 256L) return@use null
                val tailLen = minOf(768L, len).toInt()
                val tailOffset = len - tailLen
                val tail = ByteArray(tailLen)
                if (!preadFully(fd, tail, tailOffset)) return@use null
                if (!looksLike(tail, tailLen)) return@use null
                val jxrsRel = lastIndexOf(tail, MAGIC_JXRS, tailLen)
                if (jxrsRel < 0) return@use null
                val catalogRel = lastIndexOfAscii(tail, 0, jxrsRel, "[{")
                if (catalogRel < 0) return@use null
                val slice = parseCatalog(tail, catalogRel, jxrsRel) ?: return@use null
                val catalogAbs = tailOffset + catalogRel
                val soiAbs = catalogAbs - slice.maskOffsetFromCatalog
                val metaAbs = catalogAbs - slice.metaOffsetFromCatalog
                if (soiAbs < HEADER_TO_JPEG || metaAbs < soiAbs || metaAbs + META_SIZE > catalogAbs) return@use null
                val regionLen = (catalogAbs - soiAbs).toInt()
                if (regionLen <= META_SIZE || regionLen > 32 * 1024 * 1024) return@use null
                val region = ByteArray(regionLen)
                if (!preadFully(fd, region, soiAbs)) return@use null
                if (region[0] != 0xff.toByte() || region[1] != 0xd8.toByte() || region[2] != 0xff.toByte()) {
                    return@use null
                }
                val metaRel = (metaAbs - soiAbs).toInt()
                val maskEndLimit = minOf(slice.maskLength, metaRel)
                val eoiRel = lastIndexOf(region, byteArrayOf(0xff.toByte(), 0xd9.toByte()), maskEndLimit)
                if (eoiRel <= 2) return@use null
                buildPayload(
                    maskJpeg = ByteBuffer.wrap(region, 0, eoiRel + 2).slice(),
                    meta = region.copyOfRange(metaRel, metaRel + META_SIZE),
                )
            }
        }.onFailure {
            Log.w(TAG, "fast parse failed for $path", it)
        }.getOrNull()
        if (fast != null) return fast
        if (probeTrailer(path) == false) return null
        return runCatching {
            withStillInput(path) { buf ->
                val p = parse(buf) ?: return@withStillInput null
                // Copy maskJpeg out of mmap'd buffer before unmapping.
                val copy = ByteArray(p.maskJpeg.remaining()).also { p.maskJpeg.duplicate().get(it) }
                p.copy(maskJpeg = ByteBuffer.wrap(copy))
            }
        }.getOrNull()
    }

    fun parse(input: ByteBuffer): Payload? {
        val bytes = input.slice()
        val total = bytes.limit()
        if (total < 256) return null
        val tailLen = minOf(768, total)
        val tailStart = total - tailLen
        val tail = bytes.copyOfRange(tailStart, total)
        if (!looksLike(tail, tailLen)) return null
        val jxrsRel = lastIndexOf(tail, MAGIC_JXRS, tailLen)
        if (jxrsRel < 0) return null
        val catalogRel = lastIndexOfAscii(tail, 0, jxrsRel, "[{")
        if (catalogRel < 0) return null
        val catalog = tailStart + catalogRel

        // Fast O(1) path using the JSON catalog offsets.
        val slice = parseCatalog(tail, catalogRel, jxrsRel)
        if (slice != null) {
            val soi = catalog - slice.maskOffsetFromCatalog
            val metaStart = catalog - slice.metaOffsetFromCatalog
            if (soi >= HEADER_TO_JPEG && metaStart > soi && metaStart + META_SIZE <= catalog &&
                bytes[soi] == 0xff.toByte() && bytes[soi + 1] == 0xd8.toByte() && bytes[soi + 2] == 0xff.toByte()
            ) {
                val searchEnd = minOf(soi + slice.maskLength, metaStart)
                val searchStart = max(soi, searchEnd - 64)
                val eoiWindow = bytes.copyOfRange(searchStart, searchEnd)
                val eoiRel = lastIndexOf(eoiWindow, byteArrayOf(0xff.toByte(), 0xd9.toByte()), eoiWindow.size)
                if (eoiRel >= 0) {
                    val eoi = searchStart + eoiRel
                    val maskJpeg = bytes.duplicate().apply {
                        position(soi)
                        limit(eoi + 2)
                    }.slice()
                    val meta = bytes.copyOfRange(metaStart, metaStart + META_SIZE)
                    return buildPayload(maskJpeg, meta)
                }
            }
        }

        // Fallback backwards scan when catalog offsets are absent or unexpected.
        val eoi = lastIndexOf(bytes, byteArrayOf(0xff.toByte(), 0xd9.toByte()), catalog)
        if (eoi < 0) return null
        val soi = lastIndexOf(bytes, byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte()), eoi)
        if (soi < 0 || soi < HEADER_TO_JPEG) return null

        val trailerStart = soi - HEADER_TO_JPEG
        if (trailerStart < 0 || trailerStart + 8 > bytes.limit()) return null

        val maskJpeg = bytes.duplicate().apply {
            position(soi)
            limit(eoi + 2)
        }.slice()
        val metaStart = eoi + 2 + META_PAD
        if (metaStart + META_SIZE > catalog) {
            Log.e(TAG, "meta does not fit before catalog")
            return null
        }
        val meta = bytes.copyOfRange(metaStart, metaStart + META_SIZE)
        return buildPayload(maskJpeg, meta)
    }

    private fun buildPayload(maskJpeg: ByteBuffer, meta: ByteArray): Payload? {
        val bb = ByteBuffer.wrap(meta).order(ByteOrder.LITTLE_ENDIAN)

        val maxBoost = bb.getFloat(4 * 4).let { v ->
            if (v.isFinite() && v >= 1.01f && v <= 64f) v else 2.5f
        }
        val displayRatio = bb.getFloat(33 * 4).let { v ->
            if (v.isFinite() && v >= 1.01f && v <= 64f) v else DEFAULT_DISPLAY_RATIO
        }.coerceAtLeast(maxBoost)

        var maskW = bb.getInt(20 * 4)
        var maskH = bb.getInt(21 * 4)
        if (maskW <= 0 || maskH <= 0 || maskW > 16384 || maskH > 16384) {
            val sof = jpegSofSize(maskJpeg)
            maskW = sof?.first ?: 0
            maskH = sof?.second ?: 0
        }
        if (maskW <= 0 || maskH <= 0) {
            runCatching { Log.e(TAG, "bad mask dimensions") }
            return null
        }

        runCatching {
            Log.i(
                TAG,
                "parsed ProXDR mask=${maskW}x$maskH jpeg=${maskJpeg.remaining()}b " +
                    "maxBoost=$maxBoost displayRatio=$displayRatio",
            )
        }
        return Payload(
            maskJpeg = maskJpeg,
            maxContentBoost = maxBoost,
            displayRatioForFullHdr = displayRatio,
            maskWidth = maskW,
            maskHeight = maskH,
        )
    }

    /** Decode the ProXDR gain map JPEG independently so it can overlap with HEIC base decode. */
    fun decodeGainmap(
        path: Path,
        targetBaseWidth: Int = 0,
        targetBaseHeight: Int = 0,
    ): DecodedGainmap? {
        if (!isAtLeastU) return null
        val payload = parse(path) ?: return null
        return decodePayload(payload, targetBaseWidth, targetBaseHeight)
    }

    fun decodeGainmap(
        heicBytes: ByteBuffer,
        targetBaseWidth: Int = 0,
        targetBaseHeight: Int = 0,
    ): DecodedGainmap? {
        if (!isAtLeastU) return null
        val payload = parse(heicBytes) ?: return null
        return decodePayload(payload, targetBaseWidth, targetBaseHeight)
    }

    private fun decodePayload(
        payload: Payload,
        targetBaseWidth: Int,
        targetBaseHeight: Int,
    ): DecodedGainmap? = runCatching {
        val sampleSize = if (targetBaseWidth > 0 && targetBaseHeight > 0) {
            var s = 1
            val maxW = max(1, targetBaseWidth / 2)
            val maxH = max(1, targetBaseHeight / 2)
            while (payload.maskWidth / (s * 2) >= maxW && payload.maskHeight / (s * 2) >= maxH) {
                s *= 2
            }
            s
        } else {
            1
        }
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inScaled = false
            inSampleSize = sampleSize
        }
        val buf = payload.maskJpeg.slice()
        val map = if (buf.hasArray()) {
            BitmapFactory.decodeByteArray(
                buf.array(),
                buf.arrayOffset() + buf.position(),
                buf.remaining(),
                opts,
            )
        } else {
            val copy = ByteArray(buf.remaining()).also { buf.get(it) }
            BitmapFactory.decodeByteArray(copy, 0, copy.size, opts)
        } ?: return@runCatching null
        DecodedGainmap(
            bitmap = map,
            maxContentBoost = payload.maxContentBoost,
            displayRatioForFullHdr = payload.displayRatioForFullHdr,
        )
    }.onFailure {
        Log.e(TAG, "decodePayload failed", it)
    }.getOrNull()

    /** Attach a pre-decoded gain map to [base]; takes ownership of [decoded] (recycles on failure). */
    fun attachDecoded(base: Bitmap, decoded: DecodedGainmap): Bitmap? {
        if (!isAtLeastU || base.isRecycled || decoded.bitmap.isRecycled ||
            Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        ) {
            decoded.recycle()
            return null
        }
        var ownedMap: Bitmap? = decoded.bitmap
        return runCatching {
            val mapForGain = shrinkGainmap(decoded.bitmap, base)
            ownedMap = mapForGain
            val gm = Gainmap(mapForGain)
            val maxB = decoded.maxContentBoost
            val disp = decoded.displayRatioForFullHdr
            gm.setRatioMax(maxB, maxB, maxB)
            gm.setRatioMin(1f, 1f, 1f)
            gm.setGamma(1f, 1f, 1f)
            gm.setEpsilonSdr(0f, 0f, 0f)
            gm.setEpsilonHdr(0f, 0f, 0f)
            gm.setDisplayRatioForFullHdr(disp)
            gm.setMinDisplayRatioForHdrTransition(1f)
            // setGainmap changes metadata, not pixels: it accepts immutable and
            // HARDWARE bitmaps. Keep Coil's original precision and color space.
            base.gainmap = gm
            ownedMap = null // The base bitmap now owns the gain map.
            Log.i(
                TAG,
                "ProXDR gainmap attached ${base.width}x${base.height} " +
                    "map=${mapForGain.width}x${mapForGain.height} maxBoost=$maxB displayRatio=$disp",
            )
            base
        }.onFailure {
            ownedMap?.recycle()
            Log.e(TAG, "attachDecoded failed", it)
        }.getOrNull()
    }

    /** Attach to the existing bitmap, including immutable and HARDWARE bases. */
    fun attachToDecodedBase(base: Bitmap, path: Path): Boolean = attachOrCopy(base, path) != null

    fun attachToDecodedBase(base: Bitmap, heicBytes: ByteArray): Boolean = attachOrCopy(base, heicBytes) != null

    /** Reject ordinary files using a small tail read before loading the HEIC. */
    fun attachOrCopy(base: Bitmap, path: Path): Bitmap? {
        if (!isAtLeastU || base.isRecycled) return null
        val decoded = decodeGainmap(path, base.width, base.height) ?: return null
        return attachDecoded(base, decoded)
    }

    fun attachOrCopy(base: Bitmap, heicBytes: ByteArray): Bitmap? = attachOrCopy(base, ByteBuffer.wrap(heicBytes))

    fun attachOrCopy(base: Bitmap, heicBytes: ByteBuffer): Bitmap? {
        if (!isAtLeastU || base.isRecycled) return null
        val decoded = decodeGainmap(heicBytes, base.width, base.height) ?: return null
        return attachDecoded(base, decoded)
    }

    /** Bound map memory for reduced previews without enlarging or stretching it. */
    private fun shrinkGainmap(map: Bitmap, base: Bitmap): Bitmap {
        val scale = minOf(
            1.0,
            max(1, base.width / 2).toDouble() / map.width,
            max(1, base.height / 2).toDouble() / map.height,
        )
        if (scale >= 1.0) return map
        val width = (map.width * scale).toInt().coerceAtLeast(1)
        val height = (map.height * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(map, width, height, true).also {
            if (it !== map) map.recycle()
        }
    }

    private fun jpegSofSize(jpeg: ByteBuffer): Pair<Int, Int>? {
        var i = 2
        while (i + 9 < jpeg.remaining()) {
            if (jpeg[i] != 0xff.toByte()) {
                i++
                continue
            }
            val marker = jpeg[i + 1].toInt() and 0xff
            if (marker == 0xd8 || marker == 0xd9 || marker == 0x00 || marker == 0xff) {
                i += 2
                continue
            }
            if (i + 4 >= jpeg.remaining()) break
            val seglen = ((jpeg[i + 2].toInt() and 0xff) shl 8) or (jpeg[i + 3].toInt() and 0xff)
            if (marker == 0xc0 || marker == 0xc2) {
                val h = ((jpeg[i + 5].toInt() and 0xff) shl 8) or (jpeg[i + 6].toInt() and 0xff)
                val w = ((jpeg[i + 7].toInt() and 0xff) shl 8) or (jpeg[i + 8].toInt() and 0xff)
                if (w > 0 && h > 0) return w to h
            }
            if (marker == 0xda) break
            i += 2 + seglen
        }
        return null
    }

    private fun u32be(b: ByteArray, off: Int): Int = ((b[off].toInt() and 0xff) shl 24) or
        ((b[off + 1].toInt() and 0xff) shl 16) or
        ((b[off + 2].toInt() and 0xff) shl 8) or
        (b[off + 3].toInt() and 0xff)

    private fun indexOf(hay: ByteArray, start: Int, end: Int, needle: ByteArray): Int {
        if (needle.isEmpty() || end - start < needle.size) return -1
        outer@ for (i in start..end - needle.size) {
            for (j in needle.indices) {
                if (hay[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private fun lastIndexOf(hay: ByteArray, needle: ByteArray, endExclusive: Int = hay.size): Int {
        if (needle.isEmpty() || endExclusive < needle.size) return -1
        val end = minOf(endExclusive, hay.size)
        outer@ for (i in end - needle.size downTo 0) {
            for (j in needle.indices) {
                if (hay[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private fun indexOfAscii(hay: ByteArray, start: Int, end: Int, needle: String): Int {
        val n = ByteArray(needle.length) { needle[it].code.toByte() }
        return indexOf(hay, start, end, n)
    }

    private fun lastIndexOfAscii(hay: ByteArray, start: Int, end: Int, needle: String): Int {
        val n = ByteArray(needle.length) { needle[it].code.toByte() }
        if (end <= start) return -1
        return lastIndexOf(hay, n, minOf(end, hay.size))
    }
    private fun lastIndexOf(hay: ByteBuffer, needle: ByteArray, endExclusive: Int = hay.limit()): Int {
        if (needle.isEmpty() || endExclusive < needle.size) return -1
        val end = minOf(endExclusive, hay.limit())
        outer@ for (i in end - needle.size downTo 0) {
            for (j in needle.indices) {
                if (hay[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private fun lastIndexOfAscii(hay: ByteBuffer, start: Int, end: Int, needle: String): Int {
        val n = ByteArray(needle.length) { needle[it].code.toByte() }
        if (end <= start) return -1
        return lastIndexOf(hay, n, minOf(end, hay.limit()))
    }
    private fun ByteBuffer.copyOfRange(from: Int, to: Int): ByteArray = ByteArray(to - from).also {
        duplicate().apply {
            position(from)
            limit(to)
        }.get(it)
    }
}
