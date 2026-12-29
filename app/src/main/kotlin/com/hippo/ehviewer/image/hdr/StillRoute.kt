package com.hippo.ehviewer.image.hdr

import android.util.Log
import com.ehviewer.core.files.read
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.util.FileUtils
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import okio.Path
import okio.Path.Companion.toPath

/**
 * Still-image display route (reader / thumbs / network cache).
 *
 * ```
 * Platform / PlatformGainMap / OppoProxdr  → Coil / ImageDecoder (no UHDR convert)
 * Lib(codec)                               → ensureUhdr → Coil  (JXR / JXL / JPEG 2000 / PQ or ISO-gain-map AVIF)
 * Lib(Raw) / Lib(HevcHdr)                  → LibDirectDecode (no Ultra HDR JPEG)
 * ```
 *
 * OppoProxdr: same present path as PlatformGainMap (ORIGIN + [Bitmap.gainmap]); the
 * gain map is attached after decode from the proprietary trailer (not ISO/Android UHDR).
 *
 * JXR/JXL/JPEG 2000 always convert: the platform cannot open them. JXR/JXL become
 * Ultra HDR JPEG. JPEG 2000 becomes a baseline JPEG (SDR).
 * Camera RAW is extension-only (TIFF magic collides with DNG) and is not converted.
 */
sealed class StillRoute {
    /** Platform ImageDecoder path (JPEG/PNG/HEIC/SDR AVIF/…). */
    data object Platform : StillRoute()

    /**
     * Ultra HDR / gain-map stills — still platform ImageDecoder, but force ORIGIN decode
     * so gain maps are not stripped by subsample.
     */
    data object PlatformGainMap : StillRoute()

    /**
     * OPPO/OnePlus ProXDR HEIC. Platform HEIC decode + attach [android.graphics.Gainmap]
     * from trailer when [com.hippo.ehviewer.Settings.readerOppoProxdr] is on (API 34+).
     * **No** Ultra HDR JPEG convert.
     */
    data object OppoProxdr : StillRoute()

    /**
     * Non-platform codec → FP16 (or equivalent) + libultrahdr → Ultra HDR JPEG cache.
     */
    data class Lib(val codec: LibCodec, val forceDirect: Boolean = false) : StillRoute()
}

enum class LibCodec {
    Jxr,
    Jxl,

    /** JPEG 2000 (JP2 / J2K). OpenJPEG → baseline JPEG. */
    Jpeg2000,

    /**
     * AVIF that libavif can open: absolute PQ/HLG, or ISO 21496-1 `tmap` gain map.
     * Apple-aux HEIC is not this route.
     */
    AvifPq,

    /** Camera RAW (DNG / CR2 / NEF / …). Direct bitmap, never Ultra HDR convert. */
    Raw,

    /**
     * PQ/HLG HEIC, or HEVC still profiles unsupported by the platform.
     * Direct bitmap via bundled libde265, with MediaCodec fallback; no JPEG convert.
     */
    HevcHdr,
}

/**
 * True → full-pixel pipeline: lib decode → libultrahdr → `.jpg` convert cache.
 * RAW has no gain map, so it stays on [LibDirectDecode].
 */
val StillRoute.needsUhdr: Boolean
    get() = this is StillRoute.Lib && codec != LibCodec.Raw && codec != LibCodec.HevcHdr

/** Formats that never go through platform ImageDecoder for pixels. */
val StillRoute.needsLibDecode: Boolean
    get() = this is StillRoute.Lib

/** Force ORIGIN + gain-map present knobs (native UHDR or ProXDR attach). */
val StillRoute.isGainMap: Boolean
    get() = this is StillRoute.PlatformGainMap || this is StillRoute.OppoProxdr

/**
 * Extensions that are **not** platform ImageDecoder stills (need lib convert).
 */
val LIB_STILL_EXTENSIONS = setOf("jxr", "wdp", "hdp", "jxl", "ajxl", "jp2", "j2k", "j2c", "jpc", "jpx")

/** DSLR / camera RAW. Not generic TIFF. */
val RAW_STILL_EXTENSIONS = setOf(
    "dng",
    "cr2",
    "cr3",
    "nef",
    "nrw",
    "arw",
    "raf",
    "orf",
    "ori",
    "rw2",
    "pef",
    "srw",
    "raw",
)

val JPEG2000_EXTENSIONS = setOf("jp2", "j2k", "j2c", "jpc", "jpx")

val HEIC_IMAGE_EXTENSIONS = setOf("heic", "heif", "heics", "heifs", "hif")

/** Extensions that may be absolute PQ/HLG or gain-map (sniff after bytes available). */
val HDR_MAYBE_CONVERT_EXTENSIONS = setOf("avif") + HEIC_IMAGE_EXTENSIONS

fun isHeicImageExtension(ext: String?): Boolean {
    val e = ext?.lowercase()?.removePrefix(".") ?: return false
    return e in HEIC_IMAGE_EXTENSIONS
}

fun isJpeg2000Extension(ext: String?): Boolean {
    val e = ext?.lowercase()?.removePrefix(".") ?: return false
    return e in JPEG2000_EXTENSIONS
}

fun isLibStillExtension(ext: String?): Boolean {
    val e = ext?.lowercase()?.removePrefix(".") ?: return false
    return e in LIB_STILL_EXTENSIONS
}

/**
 * Photo-grid / browse formats that need the shared, bounded thumbnail pipeline.
 * HEIC uses provider previews or a cached decode, including platform SDR input.
 * AVIF includes ISO gain-map stills (iphone18) and absolute PQ AVIF.
 */
fun needsGeneratedPageThumb(ext: String?): Boolean {
    val e = ext?.lowercase()?.removePrefix(".") ?: return false
    return isLibStillExtension(e) || e == "avif" || e == "avifs" || isHeicImageExtension(e)
}

fun isRawStillExtension(ext: String?): Boolean {
    val e = ext?.lowercase()?.removePrefix(".") ?: return false
    return e in RAW_STILL_EXTENSIONS
}

fun isHdrMaybeConvertExtension(ext: String?): Boolean {
    val e = ext?.lowercase()?.removePrefix(".") ?: return false
    return e in HDR_MAYBE_CONVERT_EXTENSIONS
}

fun isHdrConvertCandidateExtension(ext: String?): Boolean = isLibStillExtension(ext) || isHdrMaybeConvertExtension(ext)

/**
 * Extension to use when exporting a reader page.
 *
 * [decodedFileName] is the Coil-ready file after [DisplaySource.ensureReady]
 * (Ultra HDR `.jpg` for JXR/JXL/PQ-AVIF convert). Falls back to [originalExt]
 * when the page was not converted (or lib-direct skipped convert).
 */
fun exportImageExtension(originalExt: String?, decodedFileName: String? = null): String {
    FileUtils.getExtensionFromFilename(decodedFileName)
        ?.lowercase()
        ?.removePrefix(".")
        ?.takeIf { it.isNotEmpty() }
        ?.let { return it }
    return originalExt?.lowercase()?.removePrefix(".")?.ifEmpty { null } ?: "jpg"
}

/**
 * File-name only (no I/O). Lib formats always convert; AVIF needs byte sniff.
 */
fun classifyByExtension(fileName: String): StillRoute {
    val ext = FileUtils.getExtensionFromFilename(fileName)?.lowercase()
    return when {
        ext == "jxl" || ext == "ajxl" -> StillRoute.Lib(LibCodec.Jxl)
        isJpeg2000Extension(ext) -> StillRoute.Lib(LibCodec.Jpeg2000)
        isRawStillExtension(ext) -> StillRoute.Lib(LibCodec.Raw)
        isLibStillExtension(ext) -> StillRoute.Lib(LibCodec.Jxr)
        else -> StillRoute.Platform
    }
}

fun classify(
    file: File,
    maxBytes: Int = HDR_SNIFF_BYTES,
    fileNameHint: String? = null,
): StillRoute {
    if (!file.isFile || file.length() <= 0L) return StillRoute.Platform
    val hint = fileNameHint ?: file.name
    // ProXDR catalog lives after mdat — head sniff alone cannot see it.
    if (!Settings.preferNativeHeifAvif.value && Settings.readerOppoProxdr.value &&
        isHeicImageExtension(FileUtils.getExtensionFromFilename(hint)) &&
        OppoProxdr.looksLike(file.absolutePath.toPath())
    ) {
        return StillRoute.OppoProxdr
    }
    val n = minOf(maxBytes.toLong(), file.length()).toInt().coerceAtLeast(0)
    if (n <= 0) return StillRoute.Platform
    val bytes = ByteArray(n)
    val read = runCatching {
        FileInputStream(file).use { it.read(bytes) }
    }.getOrDefault(-1)
    if (read <= 0) return StillRoute.Platform
    return classify(bytes, read, hint)
}

/** Classify any Okio path. Lib stills can use extension; AVIF/gain-map need header bytes. */
fun classifyPath(
    path: Path,
    fileNameHint: String? = null,
    maxBytes: Int = HDR_SNIFF_BYTES,
    forNativeThumbnail: Boolean = false,
): StillRoute {
    val hint = fileNameHint ?: path.name
    val byExt = classifyByExtension(hint)
    if (byExt.needsLibDecode) return byExt
    // HEIC: always consider ProXDR when enabled (trailer is after mdat; extension gate only).
    val heicCandidate = isHeicImageExtension(FileUtils.getExtensionFromFilename(hint)) ||
        isHeicImageExtension(FileUtils.getExtensionFromFilename(path.name))
    if (!Settings.preferNativeHeifAvif.value && Settings.readerOppoProxdr.value && heicCandidate) {
        val match = OppoProxdr.looksLike(path)
        Log.i("OppoProxdr", "classifyPath heic toggle=on match=$match path=$path hint=$hint")
        if (match) return StillRoute.OppoProxdr
    }
    return runCatching {
        path.read {
            val bytes = ByteArray(maxBytes)
            val n = readAtMostTo(bytes)
            if (n <= 0) StillRoute.Platform else classify(bytes, n, hint, forNativeThumbnail)
        }
    }.getOrDefault(StillRoute.Platform)
}

fun classify(buffer: ByteBuffer, fileNameHint: String? = null): StillRoute {
    // SMB/archive RAM pages retain the whole file. Match the path classifier's
    // tail probe before reducing this view to the bounded header sniff.
    if (hasProxdrHeifTrailer(buffer, fileNameHint) && !Settings.preferNativeHeifAvif.value && Settings.readerOppoProxdr.value) {
        return StillRoute.OppoProxdr
    }
    val dup = buffer.asReadOnlyBuffer()
    val n = minOf(dup.remaining(), HDR_SNIFF_BYTES)
    if (n <= 0) return StillRoute.Platform
    val bytes = ByteArray(n)
    dup.get(bytes)
    return classify(bytes, n, fileNameHint)
}

/** Probe a borrowed page without copying its payload or changing position/limit. */
internal fun hasProxdrHeifTrailer(buffer: ByteBuffer, fileNameHint: String? = null): Boolean {
    if (!OppoProxdr.looksLike(buffer)) return false
    val ext = fileNameHint?.substringAfterLast('.', "")?.lowercase()
    if (isHeicImageExtension(ext)) return true
    val head = buffer.asReadOnlyBuffer()
    val bytes = ByteArray(minOf(head.remaining(), 64)).also { head.get(it) }
    return isHeifFamily(bytes, bytes.size) && !isAvifBrand(bytes, bytes.size)
}

/**
 * Metadata-first route classification. Never full-pixel until decode/convert.
 *
 * JXL / JXR: magic or extension → always Lib (convert).
 * AVIF: ftyp + nclx CICP (PQ/HLG → Lib AvifPq). ISO `tmap` gain-map AVIF → Lib AvifPq.
 * Other gain-map markers → PlatformGainMap. Absolute PQ/HLG HEIC → Lib HevcHdr.
 * HEIC + OPPO ProXDR trailer (when setting on) → OppoProxdr (platform + attach).
 */
fun classify(
    bytes: ByteArray,
    length: Int = bytes.size,
    fileNameHint: String? = null,
    forNativeThumbnail: Boolean = false,
): StillRoute {
    val n = length.coerceIn(0, bytes.size)
    if (n <= 0) return StillRoute.Platform

    val ext = FileUtils.getExtensionFromFilename(fileNameHint)?.lowercase()

    // Camera RAW is extension-only. The container often starts with TIFF or an
    // embedded JPEG, which must not win over the RAW route.
    if (isRawStillExtension(ext)) {
        return StillRoute.Lib(LibCodec.Raw)
    }

    // JPEG XL — platform cannot open; always Ultra HDR convert path.
    if (isJpegXlMagic(bytes, n) || ext == "jxl" || ext == "ajxl") {
        return StillRoute.Lib(LibCodec.Jxl)
    }

    // JPEG 2000 — platform cannot open; OpenJPEG → baseline JPEG.
    if (isJpeg2000Magic(bytes, n) || isJpeg2000Extension(ext)) {
        return StillRoute.Lib(LibCodec.Jpeg2000)
    }

    // JPEG XR — same: always convert.
    if (isJpegXrMagic(bytes, n) || (isLibStillExtension(ext) && ext != "jxl")) {
        return StillRoute.Lib(LibCodec.Jxr)
    }

    // The AVIF thumbnail decoder can take a single frame from the track.
    // Keep sequences intact on the regular reader and cache routes.
    if (forNativeThumbnail && ByteBuffer.wrap(bytes, 0, n).isAvifSequence()) {
        return StillRoute.Lib(LibCodec.AvifPq)
    }
    val heifPrecision = if (isHeifFamily(bytes, n)) HeifPrecisionProbe.probe(bytes, n) else null
    if (heifPrecision?.animated == true) return StillRoute.Platform
    if (Settings.preferNativeHeifAvif.value &&
        (heifPrecision != null || isHeifFamily(bytes, n) || ext == "avif" || isHeicImageExtension(ext))
    ) {
        return StillRoute.Lib(
            if (heifPrecision?.avif == true || isAvifBrand(bytes, n) || ext == "avif") LibCodec.AvifPq else LibCodec.HevcHdr,
            forceDirect = true,
        )
    }
    // HEVC 4:2:2 / 4:4:4 and AV1 Level 5+ stills can be unsupported by
    // the platform even at 8 bits. Keep the original and decode natively,
    // independently of HDR settings and the optional JPEG-cache reader path.
    if (heifPrecision?.needsSoftware == true) {
        return StillRoute.Lib(
            if (heifPrecision.avif) LibCodec.AvifPq else LibCodec.HevcHdr,
            forceDirect = heifPrecision.avif,
        )
    }

    // Explicit primary-item PQ/HLG takes precedence over loose XMP markers.
    // Adobe XMP can include hdrgm:Version on an absolute-HDR AVIF with no gain
    // map (DSC3752.avif). Header and full-file scans must select the same codec.
    val primaryTransfer = heifPrecision?.transfer
    if (primaryTransfer == 16 || primaryTransfer == 18) {
        return StillRoute.Lib(if (heifPrecision.avif) LibCodec.AvifPq else LibCodec.HevcHdr)
    }

    // Gain-map markers. ISO `tmap` AVIF is applied by libavif. Apple aux HEIC and
    // JPEG/AVIF gain maps the platform already understands stay on ImageDecoder.
    if (bytes.containsAscii("GainMap", n) ||
        bytes.containsAscii("hdrgm", n) ||
        bytes.containsAscii("HDRGainMap", n) ||
        bytes.containsAscii("urn:iso:std:iso:ts:21496:-1", n) ||
        bytes.containsAscii("tmap", n)
    ) {
        if (isAvifBrand(bytes, n) && bytes.containsAscii("tmap", n)) {
            return StillRoute.Lib(LibCodec.AvifPq)
        }
        return StillRoute.PlatformGainMap
    }

    // OPPO/OnePlus ProXDR HEIC trailer (opt-in). Sniff uses full buffer because the
    // catalog/`jxrs` footer sits after mdat (often multi‑MB); [looksLike] only scans the tail.
    if (OppoProxdr.looksLike(bytes, n) &&
        (isHeicImageExtension(ext) || isHeifFamily(bytes, minOf(n, 64))) &&
        Settings.readerOppoProxdr.value
    ) {
        return StillRoute.OppoProxdr
    }

    // Absolute PQ/HLG. AVIF → libavif. HEIC → libde265 (libavif cannot decode HEVC).
    // CICP/nclx belongs to HEIF containers. The fallback can rescan the buffer for
    // every candidate byte pair, so running it on large JPEG entropy data stalls
    // browse thumbnail workers even though its result is discarded for JPEGs.
    if (isHeifFamily(bytes, n)) {
        val absoluteHdr = primaryTransfer?.let { it == 16 || it == 18 } ?: hasAbsoluteHdrCicp(bytes, n)
        if (absoluteHdr) {
            return if (isAvifBrand(bytes, n)) {
                StillRoute.Lib(LibCodec.AvifPq)
            } else {
                StillRoute.Lib(LibCodec.HevcHdr)
            }
        }
    }

    if (fileNameHint != null) {
        val lower = fileNameHint.lowercase()
        if (lower.contains("gainmap") || lower.contains("gain_map")) {
            if (ext == "avif" || isHeicImageExtension(ext) || isHeifFamily(bytes, n)) {
                return StillRoute.PlatformGainMap
            }
        }
    }

    if (isHeicImageExtension(ext) || (isHeifFamily(bytes, n) && isHeicBrand(bytes, n))) {
        return StillRoute.Platform
    }

    return StillRoute.Platform
}

const val HDR_SNIFF_BYTES = 256 * 1024

private fun isJpegXrMagic(bytes: ByteArray, n: Int): Boolean {
    if (n < 4) return false
    return bytes[0] == 'I'.code.toByte() &&
        bytes[1] == 'I'.code.toByte() &&
        bytes[2].toInt() and 0xff == 0xbc &&
        bytes[3].toInt() and 0xff == 0x01
}

private fun isJpeg2000Magic(bytes: ByteArray, n: Int): Boolean {
    if (n >= 12 &&
        bytes[4] == 'j'.code.toByte() &&
        bytes[5] == 'P'.code.toByte() &&
        bytes[6] == ' '.code.toByte() &&
        bytes[7] == ' '.code.toByte()
    ) {
        return true
    }
    // SOC + SIZ. SIZ is required immediately after SOC.
    return n >= 4 &&
        bytes[0].toInt() and 0xff == 0xff &&
        bytes[1].toInt() and 0xff == 0x4f &&
        bytes[2].toInt() and 0xff == 0xff &&
        bytes[3].toInt() and 0xff == 0x51
}

internal fun isJpegXlMagic(bytes: ByteArray, n: Int): Boolean {
    if (n >= 2 &&
        bytes[0].toInt() and 0xff == 0xff &&
        bytes[1].toInt() and 0xff == 0x0a
    ) {
        return true
    }
    if (n >= 12 &&
        bytes[4] == 'J'.code.toByte() &&
        bytes[5] == 'X'.code.toByte() &&
        bytes[6] == 'L'.code.toByte() &&
        bytes[7] == ' '.code.toByte()
    ) {
        return true
    }
    return false
}

private fun isHeifFamily(bytes: ByteArray, n: Int): Boolean {
    if (n < 12) return false
    return bytes[4] == 'f'.code.toByte() &&
        bytes[5] == 't'.code.toByte() &&
        bytes[6] == 'y'.code.toByte() &&
        bytes[7] == 'p'.code.toByte()
}

private fun isAvifBrand(bytes: ByteArray, n: Int): Boolean = heifFtypHasBrand(bytes, n, "avif") || heifFtypHasBrand(bytes, n, "avis")

private fun isHeicBrand(bytes: ByteArray, n: Int): Boolean {
    if (!isHeifFamily(bytes, n)) return false
    if (isAvifBrand(bytes, n)) return false
    return heifFtypHasBrand(bytes, n, "heic") ||
        heifFtypHasBrand(bytes, n, "heix") ||
        heifFtypHasBrand(bytes, n, "hevc") ||
        heifFtypHasBrand(bytes, n, "hevx") ||
        heifFtypHasBrand(bytes, n, "heim") ||
        heifFtypHasBrand(bytes, n, "heis") ||
        heifFtypHasBrand(bytes, n, "hevm") ||
        heifFtypHasBrand(bytes, n, "hevs") ||
        heifFtypHasBrand(bytes, n, "mif1") ||
        heifFtypHasBrand(bytes, n, "msf1") ||
        heifFtypHasBrand(bytes, n, "heif")
}

private fun heifFtypHasBrand(bytes: ByteArray, n: Int, brand: String): Boolean {
    if (brand.length != 4 || n < 12) return false
    val b0 = brand[0].code.toByte()
    val b1 = brand[1].code.toByte()
    val b2 = brand[2].code.toByte()
    val b3 = brand[3].code.toByte()
    val ftypSize = if (n >= 8) {
        ((bytes[0].toInt() and 0xff) shl 24) or
            ((bytes[1].toInt() and 0xff) shl 16) or
            ((bytes[2].toInt() and 0xff) shl 8) or
            (bytes[3].toInt() and 0xff)
    } else {
        0
    }
    val end = when {
        ftypSize in 16..n -> ftypSize
        else -> minOf(n, 256)
    }
    var i = 8
    while (i + 4 <= end) {
        if (bytes[i] == b0 && bytes[i + 1] == b1 && bytes[i + 2] == b2 && bytes[i + 3] == b3) {
            return true
        }
        i += 4
    }
    return bytes.containsAscii(brand, minOf(n, 256))
}

private fun hasAbsoluteHdrCicp(bytes: ByteArray, n: Int): Boolean {
    val limit = n - 8
    if (limit <= 0) return false
    var i = 0
    while (i < limit) {
        if (bytes[i] == 'n'.code.toByte() &&
            bytes[i + 1] == 'c'.code.toByte() &&
            bytes[i + 2] == 'l'.code.toByte() &&
            bytes[i + 3] == 'x'.code.toByte()
        ) {
            if (i + 8 <= n) {
                val transfer = ((bytes[i + 6].toInt() and 0xff) shl 8) or (bytes[i + 7].toInt() and 0xff)
                if (transfer == 16 || transfer == 18) return true
            }
            if (i + 6 <= n) {
                val t = bytes[i + 5].toInt() and 0xff
                if (t == 16 || t == 18) return true
            }
        }
        i++
    }
    i = 0
    while (i < n - 2) {
        val p = bytes[i].toInt() and 0xff
        val t = bytes[i + 1].toInt() and 0xff
        if (p == 9 && (t == 16 || t == 18)) {
            if (bytes.containsAscii("colr", n) || bytes.containsAscii("nclx", n)) return true
        }
        i++
    }
    return false
}

private fun ByteArray.containsAscii(needle: String, length: Int): Boolean {
    if (needle.isEmpty() || length < needle.length) return false
    val first = needle[0].code.toByte()
    outer@ for (i in 0..length - needle.length) {
        if (this[i] != first) continue
        for (j in 1 until needle.length) {
            if (this[i + j] != needle[j].code.toByte()) continue@outer
        }
        return true
    }
    return false
}
