package com.hippo.ehviewer.library

import com.hippo.ehviewer.util.FileUtils

/**
 * Extensions treated as playable gallery images (folders, archives, MediaStore filter).
 *
 * Must stay aligned with native [supportExt] in `archive.c` and with formats Coil can
 * decode: Android BitmapFactory/ImageDecoder (minSdk 31) plus [coil3.svg.SvgDecoder].
 *
 * HDR / lib-still inventory (see [com.hippo.ehviewer.image.hdr.StillRoute]):
 * - Gain-map JPEG/AVIF/HEIC: Android 14+ platform decode.
 * - HEIC/HEIF (HEVC): platform ImageDecoder (not libavif).
 * - JPEG XR / JPEG XL / JPEG 2000: always lib → Coil-ready JPEG (platform cannot open them).
 * - Camera RAW (DNG, CR2, NEF, …): LibRaw direct bitmap. Not generic TIFF.
 * - Absolute PQ/HLG **AVIF**: libavif → Ultra HDR when CICP sniff hits.
 * Native codecs link only arm64-v8a + x86_64 ([EHVIEWER_HDR_CODECS]).
 */
val IMAGE_EXTENSIONS = setOf(
    // JPEG (+ common aliases)
    "jpg", "jpeg", "jpe", "jfif",
    // Lossless / general raster
    "png", "apng", "webp", "awebp", "gif", "bmp",
    // Android / Coil platform ImageDecoder (minSdk 31 — HEIC works like Aves)
    "heic", "heif", "heics", "heifs", "hif",
    "avif", "avifs",
    "ico", "wbmp",
    // Coil [coil-svg]
    "svg", "svgz",
    // JPEG XR (Windows HDR screen capture) — converted to Ultra HDR before decode
    "jxr", "wdp", "hdp",
    // JPEG XL — converted to Ultra HDR before decode
    "jxl", "ajxl",
    // JPEG 2000 — OpenJPEG, then a Coil-ready JPEG
    "jp2", "j2k", "j2c", "jpc", "jpx",
    // Camera RAW — LibRaw. Not generic TIFF.
    "dng", "cr2", "cr3", "nef", "nrw", "arw", "raf", "orf", "ori", "rw2", "pef", "srw", "raw",
)

val ARCHIVE_EXTENSIONS = setOf(
    "zip",
    "cbz",
    "rar",
    "cbr",
    "7z",
    "cbt",
    "tar",
    // Image-only document extract (see DocumentExtractCache / EpubEngine / PdfImageEngine).
    "epub",
    "pdf",
)

/**
 * PDF / EPUB — comic-style image extract, not text reflow.
 * Listed like archives; reader uses [DocumentExtractCache], not libarchive solid/stream.
 */
val DOCUMENT_EXTENSIONS = setOf("epub", "pdf")

/**
 * Folder-view Document filter: [DOCUMENT_EXTENSIONS] plus common office / text / ebook
 * types. Does not change reader extract (still PDF/EPUB only).
 */
val BROWSE_DOCUMENT_EXTENSIONS = DOCUMENT_EXTENSIONS + setOf(
    // Microsoft Office
    "doc", "docx", "docm", "dot", "dotx", "dotm",
    "xls", "xlsx", "xlsm", "xlsb", "xlt", "xltx",
    "ppt", "pptx", "pptm", "pps", "ppsx", "potx",
    // OpenDocument
    "odt", "ods", "odp", "odg", "odf", "ott", "ots", "otp",
    // Text / interchange
    "rtf", "txt", "text", "csv", "tsv", "md", "markdown",
    // HTML
    "html", "htm", "xhtml",
    // Ebooks (non-PDF/EPUB)
    "mobi", "azw", "azw3", "fb2", "djvu", "djv",
    // Apple iWork / XPS / WPS
    "pages", "numbers", "key",
    "xps", "oxps",
    "wps", "et", "dps",
    // TeX
    "tex", "latex",
)

/**
 * Solid / poor-seek archives: no ZIP-style range stream.
 * Network open uses fake-stream sequential extract ([useSolidExtractPageLoader]);
 * browse lazy thumbs use sequential first-page extract ([ArchiveCoverCache.ensureSolidStreamCover]).
 */
val SOLID_ARCHIVE_EXTENSIONS = setOf("7z", "rar", "cbr")

/** Warn before downloading a remote archive larger than this (128 MiB). */
const val ARCHIVE_DOWNLOAD_WARN_BYTES = 128L * 1024L * 1024L

/**
 * Ask before caching a remote file (or zip-as-dir member) for Open / Share.
 * Same 100 MiB threshold the zip-member NAND path used to hard-block.
 */
const val OPEN_CACHE_WARN_BYTES = 100L * 1024L * 1024L

fun needsOpenCacheConfirm(sizeBytes: Long?): Boolean = sizeBytes != null && sizeBytes > OPEN_CACHE_WARN_BYTES

fun isSolidArchiveFileName(name: String): Boolean {
    if (name.startsWith('.')) return false
    val ext = FileUtils.getExtensionFromFilename(name)?.lowercase() ?: return false
    return ext in SOLID_ARCHIVE_EXTENSIONS
}

/** ustar/GNU TAR/CBT — store members; network reader uses chunk readahead (not ZIP CD). */
val TAR_ARCHIVE_EXTENSIONS = setOf("tar", "cbt")

fun isTarArchiveFileName(name: String): Boolean {
    if (name.startsWith('.')) return false
    val ext = FileUtils.getExtensionFromFilename(name)?.lowercase() ?: return false
    return ext in TAR_ARCHIVE_EXTENSIONS
}

/** ZIP/CBZ — EOCD + central-directory index (range-friendly, no body walk). */
val ZIP_ARCHIVE_EXTENSIONS = setOf("zip", "cbz")

fun isZipArchiveFileName(name: String): Boolean {
    if (name.startsWith('.')) return false
    val ext = FileUtils.getExtensionFromFilename(name)?.lowercase() ?: return false
    return ext in ZIP_ARCHIVE_EXTENSIONS
}

fun isDocumentFileName(name: String): Boolean {
    if (name.startsWith('.')) return false
    val ext = FileUtils.getExtensionFromFilename(name)?.lowercase() ?: return false
    return ext in DOCUMENT_EXTENSIONS
}

/** Folder Document filter / [hasDocument] tag (PDF/EPUB + office / text / ebook). */
fun isBrowseDocumentFileName(name: String): Boolean {
    if (name.startsWith('.')) return false
    val ext = FileUtils.getExtensionFromFilename(name)?.lowercase() ?: return false
    return ext in BROWSE_DOCUMENT_EXTENSIONS
}

/**
 * Zip/cbz/rar/7z/tar after the thumb prefetcher finds no photo.
 * PDF and EPUB stay documents, so a no-thumb demotion does not move them here.
 */
fun isNonDocumentArchiveFileName(name: String): Boolean = isArchiveFileName(name) && !isBrowseDocumentFileName(name)

fun isEpubFileName(name: String): Boolean {
    if (name.startsWith('.')) return false
    return FileUtils.getExtensionFromFilename(name)?.lowercase() == "epub"
}

fun isPdfFileName(name: String): Boolean {
    if (name.startsWith('.')) return false
    return FileUtils.getExtensionFromFilename(name)?.lowercase() == "pdf"
}

fun isMobiFileName(name: String): Boolean {
    if (name.startsWith('.')) return false
    return FileUtils.getExtensionFromFilename(name)?.lowercase() == "mobi"
}

/** MOBI, AZW, and AZW3 share the PalmDB container. Not [isMobiFileName] (`.mobi` only). */
private val MOBI_CONTAINER_EXTENSIONS = setOf("mobi", "azw", "azw3")

fun isMobiContainerFileName(name: String): Boolean {
    if (name.startsWith('.')) return false
    val ext = FileUtils.getExtensionFromFilename(name)?.lowercase() ?: return false
    return ext in MOBI_CONTAINER_EXTENSIONS
}

/**
 * Built-in PDF-reader ebooks (text + TOC pages). Not the image/gallery reader.
 * HTML still honors [com.hippo.ehviewer.Settings.openHtmlWithBrowser] first.
 */
val EBOOK_READER_EXTENSIONS = setOf(
    "epub",
    "mobi",
    "azw",
    "azw3",
    "txt",
    "text",
    "html",
    "htm",
    "xhtml",
    "fb2",
    "md",
    "markdown",
)

fun isEbookFileName(name: String): Boolean {
    if (name.startsWith('.')) return false
    val ext = FileUtils.getExtensionFromFilename(name)?.lowercase() ?: return false
    return ext in EBOOK_READER_EXTENSIONS
}

/**
 * Double-tap sibling in the PDF reader and the image reader.
 * Comic archives stay. Every ebook stays too, whether the listing stored it
 * as an archive gallery (pdf, epub, mobi, azw, azw3, fb2) or a regular file.
 */
fun isSiblingHopArchive(fileName: String, displayName: String = fileName): Boolean = isStreamableArchiveFileName(fileName) ||
    isSolidArchiveFileName(fileName) ||
    isDocumentFileName(fileName) ||
    isEbookFileName(fileName) ||
    isEbookFileName(displayName)

/**
 * Packaged ebooks that belong in the Photo filter as galleries, same as PDF and EPUB.
 * Loose text stays documents-only: txt, Markdown, and HTML.
 * Not added to [ARCHIVE_EXTENSIONS]; libarchive and image extract stay PDF/EPUB/archives.
 */
val PHOTO_GALLERY_EBOOK_EXTENSIONS = setOf(
    "mobi",
    "azw",
    "azw3",
    "fb2",
)

/** EPUB, PDF, and [PHOTO_GALLERY_EBOOK_EXTENSIONS]. Not loose text. */
fun isHistoryGalleryEbookFileName(name: String): Boolean {
    if (name.startsWith('.')) return false
    val ext = FileUtils.getExtensionFromFilename(name)?.lowercase() ?: return false
    return ext == "epub" || ext == "pdf" || ext in PHOTO_GALLERY_EBOOK_EXTENSIONS
}

fun isPhotoGalleryEbookFileName(name: String): Boolean {
    if (name.startsWith('.')) return false
    val ext = FileUtils.getExtensionFromFilename(name)?.lowercase() ?: return false
    return ext in PHOTO_GALLERY_EBOOK_EXTENSIONS
}

/** Archive, PDF, EPUB, or a packaged ebook that the Photo filter lists as a gallery. */
fun isBrowsePhotoGalleryFileName(name: String): Boolean = isArchiveFileName(name) || isPhotoGalleryEbookFileName(name)

fun isPdfOrEbookFileName(name: String): Boolean = isPdfFileName(name) || isEbookFileName(name)

/**
 * Prefer mmap page-0 cover extract ([ArchiveCoverCache.ensureCover] non-solid branch).
 * Solid RAR/7z still get covers via sequential first-page extract in the same API.
 * Documents use [ArchiveCoverCache] document branch (not libarchive page-0).
 */
fun prefersArchiveCoverExtract(name: String): Boolean = isArchiveFileName(name) && !isSolidArchiveFileName(name) && !isDocumentFileName(name)

/**
 * Remote path for an archive row in a browse listing.
 * Must match open-archive navigation and [ReaderGalleryPlaylist] keys.
 */
fun joinRemoteArchivePath(
    parentRelative: String,
    parentRelativeName: String,
    fileName: String,
): String {
    var p = parentRelative.trim('/')
    val mid = parentRelativeName.trim('/').let { if (it == ".") "" else it }
    if (mid.isNotEmpty()) p = if (p.isEmpty()) mid else "$p/$mid"
    val name = fileName.trim('/')
    return if (p.isEmpty()) name else "$p/$name"
}

fun isImageFileName(name: String): Boolean {
    if (name.startsWith('.')) return false
    val ext = FileUtils.getExtensionFromFilename(name)?.lowercase() ?: return false
    return ext in IMAGE_EXTENSIONS
}

/** SVGs remain viewable images, but are never browse thumbnail sources. */
fun isSvgFileName(name: String): Boolean = when (FileUtils.getExtensionFromFilename(name)?.lowercase()) {
    "svg", "svgz" -> true
    else -> false
}

fun isThumbnailImageFileName(name: String): Boolean = isImageFileName(name) && !isSvgFileName(name)

fun isArchiveFileName(name: String): Boolean {
    if (name.startsWith('.')) return false
    val ext = FileUtils.getExtensionFromFilename(name)?.lowercase() ?: return false
    return ext in ARCHIVE_EXTENSIONS
}

/**
 * Common container formats treated as playable video in folder browse.
 * Tap → in-app Media3 player; long-press → external app via StreamDocumentProvider.
 */
val VIDEO_EXTENSIONS = setOf(
    "mp4", "m4v", "mkv", "webm", "avi", "mov", "wmv", "asf", "flv", "rm", "rmvb",
    "ts", "m2ts", "mts", "mpegts", "3gp", "mpg", "mpeg", "vob", "ogv", "mpls", "ifo",
)

/**
 * Playable videos that must not be sent to MediaCodec or
 * [android.media.MediaMetadataRetriever]. That retriever cannot be interrupted,
 * and these containers often stick it. Filenames containing Hi10P are the same:
 * High 10 AVC often hangs the decoder. Every other [VIDEO_EXTENSIONS] entry is attempted.
 */
val PLATFORM_VIDEO_THUMB_BLOCKED_EXTENSIONS = setOf(
    "avi",
    "wmv",
    "asf",
    "flv",
    "rm",
    "rmvb",
    "mpg",
    "mpeg",
    "vob",
    "ogv",
)

fun isPlatformVideoThumbFileName(name: String): Boolean {
    if (!isVideoFileName(name)) return false
    if (name.contains("hi10p", ignoreCase = true)) return false
    val ext = FileUtils.getExtensionFromFilename(name)?.lowercase() ?: return false
    return ext !in PLATFORM_VIDEO_THUMB_BLOCKED_EXTENSIONS
}

/** Keep the conservative thumbnail exclusions independent of player decoder availability. */
fun isMedia3UnsupportedVideoFileName(name: String): Boolean = isVideoFileName(name) && !isPlatformVideoThumbFileName(name) && !androidx.media3.decoder.ffmpeg.FfmpegLibrary.isAvailable()

fun isVideoFileName(name: String): Boolean {
    if (name.startsWith('.')) return false
    val ext = FileUtils.getExtensionFromFilename(name)?.lowercase() ?: return false
    return ext in VIDEO_EXTENSIONS
}

/**
 * [ZipMemberCover.ensure] may write these members to `zip_folder_pages`.
 * [ZipMemberCover.extractBytes] keeps them in RAM. Other zip-as-dir files
 * (PDF, nested archives, docs) stay unextracted until a user-initiated open
 * that does not go through the cover cache.
 */
fun isZipMemberCoverExtractAllowed(name: String): Boolean = isImageFileName(name) || isVideoFileName(name)

/** Leaf folder name excluded from video promote/tag (preview packs). */
fun isSampleDirName(name: String): Boolean = name.equals("sample", ignoreCase = true)

/**
 * Preview clip filenames (`sample-….mp4`) — still playable by extension, but not
 * tagged/promoted as browse video content.
 */
fun isSampleVideoFileName(name: String): Boolean {
    val base = name.substringAfterLast('/').substringAfterLast('\\')
    return base.startsWith("sample-", ignoreCase = true)
}

/** Video that counts for browse tags / promote (excludes sample previews). */
fun isBrowseVideoFileName(name: String): Boolean = isVideoFileName(name) && !isSampleVideoFileName(name)

/**
 * Browse video from filename and/or MediaStore MIME. DISPLAY_NAME is sometimes
 * a title without an extension; video MIME still counts (not sample-*).
 */
fun isBrowseVideoEntry(name: String, mimeType: String? = null): Boolean {
    if (isBrowseVideoFileName(name)) return true
    val mime = mimeType?.lowercase() ?: return false
    return mime.startsWith("video/") && !isSampleVideoFileName(name)
}

/** HTML / XHTML webpage files opened via loopback HTTP + browser. */
fun isHtmlFileName(name: String): Boolean {
    val ext = FileUtils.getExtensionFromFilename(name)?.lowercase() ?: return false
    return ext == "html" || ext == "htm" || ext == "xhtml"
}

/**
 * Unknown / no-extension files. `application/octet-stream` matches almost no
 * ACTION_VIEW filters, so the system picker shows the wrong category (or none).
 * Wildcard MIME ([GENERIC_FILE_MIME]) is what file managers use so any handler
 * can appear.
 */
const val GENERIC_FILE_MIME = "*/*"

/** MIME for external open. Unknown extensions use [GENERIC_FILE_MIME]. */
fun mimeTypeForFileName(name: String): String {
    val ext = FileUtils.getExtensionFromFilename(name)?.lowercase() ?: return GENERIC_FILE_MIME
    return when {
        ext in IMAGE_EXTENSIONS -> when (ext) {
            "jpg", "jpe", "jfif" -> "image/jpeg"
            "apng" -> "image/apng"
            "awebp" -> "image/webp"
            "ajxl" -> "image/jxl"
            "avifs" -> "image/avif"
            "svg", "svgz" -> "image/svg+xml"
            "jxr", "wdp", "hdp" -> "image/vnd.ms-photo"
            "jp2", "j2k", "j2c", "jpc" -> "image/jp2"
            "jpx" -> "image/jpx"
            "dng" -> "image/dng"
            "cr2" -> "image/x-canon-cr2"
            "cr3" -> "image/x-canon-cr3"
            "nef", "nrw" -> "image/x-nikon-nef"
            "arw" -> "image/x-sony-arw"
            "raf" -> "image/x-fuji-raf"
            "orf", "ori" -> "image/x-olympus-orf"
            "rw2" -> "image/x-panasonic-rw2"
            "pef" -> "image/x-pentax-pef"
            "srw" -> "image/x-samsung-srw"
            "raw" -> "image/x-raw"
            "ico" -> "image/x-icon"
            "heics", "heifs", "hif" -> "image/heif"
            else -> "image/$ext"
        }
        ext in VIDEO_EXTENSIONS -> when (ext) {
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "avi" -> "video/x-msvideo"
            "mov" -> "video/quicktime"
            "wmv" -> "video/x-ms-wmv"
            "asf" -> "video/x-ms-asf"
            "flv" -> "video/x-flv"
            "rm", "rmvb" -> "video/vnd.rn-realvideo"
            "ts", "m2ts", "mts", "mpegts" -> "video/mp2t"
            "3gp" -> "video/3gpp"
            "mpg", "mpeg", "vob" -> "video/mpeg"
            "ogv" -> "video/ogg"
            else -> "video/*"
        }
        ext in ARCHIVE_EXTENSIONS -> when (ext) {
            "pdf" -> "application/pdf"
            "epub" -> "application/epub+zip"
            "zip", "cbz" -> "application/zip"
            "rar", "cbr" -> "application/vnd.rar"
            "7z" -> "application/x-7z-compressed"
            "tar", "cbt" -> "application/x-tar"
            else -> GENERIC_FILE_MIME
        }
        // Unknown extensions (incl. .exe, .iso, .img, …) → [GENERIC_FILE_MIME] so the
        // system "Open with" picker lists general handlers, not a niche type filter.
        else -> extraMimeForExtension(ext) ?: GENERIC_FILE_MIME
    }
}

/** Explicit reader option only. Keep normal file and playlist routing unchanged. */
internal fun canOpenAsText(name: String): Boolean {
    val leaf = name.substringAfterLast('/').substringAfterLast('\\').lowercase()
    return when (leaf.substringAfterLast('.')) {
        "cue", "m3u", "m3u8", "pls", "xspf", "wpl", "asx", "strm", "lrc",
        "srt", "ttml", "smi", "sami", "sbv", "scc",
        "json", "jsonl", "json5", "xml", "fb2", "svg", "rss", "atom", "opml", "rtf",
        "tsv", "toml", "properties", "env", "config", "desktop", "url",
        "ics", "vcf", "sfv", "md5", "sha1", "sha256", "sha512", "asc", "pem",
        "rst", "tex", "org", "adoc", "readme", "license", "changelog", "authors",
        "makefile", "dockerfile", "gitignore", "gitattributes", "editorconfig",
        "sh", "bash", "zsh", "fish", "bat", "cmd", "ps1", "py", "rb", "php", "pl", "lua",
        "c", "h", "cpp", "hpp", "cc", "cs", "java", "kt", "kts", "gradle", "go", "rs",
        "swift", "dart", "jsx", "tsx", "cjs", "vue", "scss", "less", "sql", "diff", "patch",
        -> true
        else -> mimeTypeForFileName(leaf).startsWith("text/")
    }
}

/** Non-image / non-video / non-archive types opened as browse regular files. */
private fun extraMimeForExtension(ext: String): String? = when (ext) {
    "txt", "text", "log", "nfo", "ini", "conf", "cfg", "yml", "yaml" -> "text/plain"
    "md", "markdown" -> "text/markdown"
    "csv" -> "text/csv"
    "json" -> "application/json"
    "xml" -> "application/xml"
    "html", "htm", "xhtml" -> "text/html"
    "fb2" -> "application/x-fictionbook+xml"
    "css" -> "text/css"
    "js", "mjs" -> "text/javascript"
    "wasm" -> "application/wasm"
    "rtf" -> "application/rtf"
    "srt" -> "application/x-subrip"
    "ass", "ssa" -> "text/x-ssa"
    "vtt" -> "text/vtt"
    "ttml" -> "application/ttml+xml"
    "smi", "sami" -> "application/smil+xml"
    "sub" -> "text/x-microdvd"
    "mp1", "mp2", "mp3" -> "audio/mpeg"
    "m4a", "m4b" -> "audio/mp4"
    "aac" -> "audio/aac"
    "ac3" -> "audio/ac3"
    "eac3", "ec3" -> "audio/eac3"
    "dts", "dtshd" -> "audio/vnd.dts"
    "flac" -> "audio/flac"
    "ogg", "oga" -> "audio/ogg"
    "opus" -> "audio/opus"
    "wav", "rf64" -> "audio/wav"
    "w64" -> "audio/x-w64"
    "au", "snd" -> "audio/basic"
    "weba" -> "audio/webm"
    "wma" -> "audio/x-ms-wma"
    "aiff", "aif", "aifc" -> "audio/aiff"
    "ape" -> "audio/x-ape"
    "wv" -> "audio/x-wavpack"
    "tak" -> "audio/x-tak"
    "aob" -> "audio/x-dvd-audio"
    "mlp" -> "audio/vnd.dolby.mlp"
    "mka" -> "audio/x-matroska"
    "mid", "midi" -> "audio/midi"
    "amr" -> "audio/amr"
    "doc" -> "application/msword"
    "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    "xls" -> "application/vnd.ms-excel"
    "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    "ppt" -> "application/vnd.ms-powerpoint"
    "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
    "odt" -> "application/vnd.oasis.opendocument.text"
    "ods" -> "application/vnd.oasis.opendocument.spreadsheet"
    "odp" -> "application/vnd.oasis.opendocument.presentation"
    "apk", "xapk" -> "application/vnd.android.package-archive"
    "ttf" -> "font/ttf"
    "otf" -> "font/otf"
    "woff" -> "font/woff"
    "woff2" -> "font/woff2"
    "gz" -> "application/gzip"
    "bz2" -> "application/x-bzip2"
    "xz" -> "application/x-xz"
    "zst" -> "application/zstd"
    "torrent" -> "application/x-bittorrent"
    else -> null
}

/**
 * Turn a SAF tree document-id path segment into a human folder name.
 *
 * Okio [okio.Path.name] for a tree root is often the raw/URL-encoded document id,
 * e.g. `primary%3APictures` or `8254-36A8%3ADCIM`, not the display name.
 */
private val SAF_VOLUME_ID = Regex("^(?:primary|[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}):")

/**
 * Folder label safe to show in Manage Sources, the library, and folder browse.
 * Real names pass through. SAF document ids (`primary%3APictures`, `primary:Pictures`)
 * become the last path segment.
 */
fun String.safFolderLabel(): String {
    if (isEmpty()) return this
    val decoded = runCatching {
        java.net.URLDecoder.decode(this, "UTF-8")
    }.getOrDefault(this)
    val encodedId = contains("%3A", ignoreCase = true)
    if (!encodedId && !SAF_VOLUME_ID.containsMatchIn(decoded)) return this
    return humanizePathName(this)
}

fun humanizePathName(raw: String): String {
    if (raw.isEmpty()) return raw
    val decoded = runCatching {
        java.net.URLDecoder.decode(raw, "UTF-8")
    }.getOrDefault(raw)
    // ExternalStorageProvider document ids: "primary:Pictures" or "UUID:DCIM/..."
    val afterVolume = if (':' in decoded && !decoded.contains('/')) {
        decoded.substringAfterLast(':')
    } else if (':' in decoded) {
        // "primary:Pictures/Album" → use path after volume
        decoded.substringAfter(':', missingDelimiterValue = decoded)
    } else {
        decoded
    }
    return afterVolume
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .ifEmpty { decoded }
}

/**
 * Natural-order comparison for file names (digit runs compared as integers).
 *
 * Must be a total order for [java.util.TimSort] (transitive, antisymetric).
 * The previous implementation used [Char.isDigit] (Unicode) but only stripped ASCII
 * `'0'`, and treated case-insensitive equal chars as fully equal without a
 * case-sensitive tie-break — both can throw
 * `Comparison method violates its general contract` on large WebDAV/SMB lists.
 */
fun naturalCompare(a: String, b: String, startA: Int = 0, startB: Int = 0): Int {
    var i = startA
    var j = startB
    val na = a.length
    val nb = b.length
    // Group leading punctuation and symbols before numbered and lettered names.
    if (i < na && j < nb) {
        val wordA = Character.isLetterOrDigit(a.codePointAt(i))
        val wordB = Character.isLetterOrDigit(b.codePointAt(j))
        if (wordA != wordB) return wordA.compareTo(wordB)
    }
    while (i < na && j < nb) {
        val ca = a[i]
        val cb = b[j]
        val da = ca.isAsciiDigit()
        val db = cb.isAsciiDigit()
        if (da && db) {
            // Full digit runs (including leading zeros).
            val iRun = i
            val jRun = j
            while (i < na && a[i].isAsciiDigit()) i++
            while (j < nb && b[j].isAsciiDigit()) j++
            // Significant digits (skip leading zeros; all-zero → one zero).
            var iSig = iRun
            var jSig = jRun
            while (iSig < i - 1 && a[iSig] == '0') iSig++
            while (jSig < j - 1 && b[jSig] == '0') jSig++
            val lenA = i - iSig
            val lenB = j - jSig
            if (lenA != lenB) return lenA.compareTo(lenB)
            for (k in 0 until lenA) {
                val d = a[iSig + k].compareTo(b[jSig + k])
                if (d != 0) return d
            }
            // Same numeric value: shorter digit spelling first ("1" before "01"), then done.
            val runLen = (i - iRun).compareTo(j - jRun)
            if (runLen != 0) return runLen
        } else {
            // Case-insensitive primary; case-sensitive tie-break for total order.
            val d = ca.lowercaseChar().compareTo(cb.lowercaseChar())
            if (d != 0) return d
            if (ca != cb) return ca.compareTo(cb)
            i++
            j++
        }
    }
    return (na - i).compareTo(nb - j)
}

/** Natural sort by display name (stripping any media-server `~lv1~...~` ID prefix), with raw tiebreak. */
fun naturalCompareDisplayName(a: String, b: String): Int {
    val byLabel = naturalCompare(a.serverLabel(), b.serverLabel())
    return if (byLabel != 0) byLabel else naturalCompare(a, b)
}

private fun Char.isAsciiDigit(): Boolean = this in '0'..'9'
