package com.hippo.ehviewer.library.document

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.image.hdr.ThumbnailMemory
import com.hippo.ehviewer.image.presentForReader
import com.hippo.ehviewer.jni.decodeJpeg2000Bitmap
import com.hippo.ehviewer.library.ArchiveByteSource
import com.hippo.ehviewer.library.DocumentExtractCache
import com.hippo.ehviewer.library.OriginDiskCache
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.Inflater
import okio.Path

/**
 * Image-only PDF: range I/O + embedded image XObject extract (no MuPDF / PdfRenderer).
 *
 * Targets scan/comic PDFs (typically one full-page DCT/Flate/JPX image per page).
 * JPEG 2000 is decoded with OpenJPEG and stored as WebP (ImageDecoder cannot open JP2).
 * Text-only or unsupported streams → [pageCount] 0. Cover extract treats that as
 * Skip so a document without an embedded image keeps its PDF tag.
 * Encrypted PDFs → open returns null (caller treats as Skip).
 */
class PdfImageEngine private constructor(
    private val parser: PdfParser,
    private val pages: ArrayList<ImageRef>,
    private val remoteSize: Long,
    private var pageCursor: PdfParser.PageImageCursor? = null,
    structureComplete: Boolean = true,
    private val discoveryAllowed: Boolean = false,
    /** Catalog `/Count`. Image [pageCount] stays the seek list. */
    val metadataPageCount: Int = 0,
) : ProgressiveDocumentImageEngine {

    data class ImageRef(
        val objNum: Int,
        val gen: Int,
        val ext: String,
        val width: Int,
        val height: Int,
        val streamLen: Long,
        /** File offset of stream payload after `stream` keyword; -1 if unknown. */
        val streamOffset: Long = -1L,
        /** Indexed color is re-encoded lossless WebP. That encode is heavy, so the result is always written. */
        val persistExtract: Boolean = false,
    ) {
        val hasSeek: Boolean get() = streamOffset >= 0L && streamLen > 0L
    }

    /**
     * Protects [pages] / [cursorImageIndex] only. Must never be held across parser I/O,
     * or reader UI (`pageCount` / `extOf` / `growTo` → replan) freezes during a tree walk.
     */
    private val pagesLock = Any()

    /**
     * Serializes all [PdfParser] access. The parser's xref / object cache / cursor
     * are not concurrent-safe, and the underlying [ArchiveByteSource] may not be either.
     * Never acquire [pagesLock] and then wait for this lock (deadlock with extract).
     */
    private val parserLock = Any()

    @Volatile
    private var discoveryStopped = false

    @Volatile
    private var discoveryPaused = false

    @Volatile
    private var structureCompleteState = structureComplete
    private var cursorImageIndex = 0

    override val pageCount: Int
        get() = synchronized(pagesLock) { pages.size }

    override val structureComplete: Boolean
        get() = structureCompleteState

    override fun extOf(index: Int): String? = synchronized(pagesLock) {
        pages.getOrNull(index)?.ext
    }

    fun pageAspect(index: Int): Float? = synchronized(pagesLock) {
        val ref = pages.getOrNull(index) ?: return null
        if (ref.width <= 0 || ref.height <= 0) null else ref.width.toFloat() / ref.height
    }

    /** Indexed pages are saved whatever the reader network cache toggle says. */
    fun persistsExtract(index: Int): Boolean = synchronized(pagesLock) {
        pages.getOrNull(index)?.persistExtract == true
    }

    /** File offset of page image stream for high-water ordering; -1 if unknown. */
    fun streamOffsetOf(index: Int): Long = synchronized(pagesLock) {
        pages.getOrNull(index)?.streamOffset ?: -1L
    }

    override fun pauseDiscovery() {
        discoveryPaused = true
        parser.abortWalk = true
    }

    override fun close() {
        discoveryStopped = true
        discoveryPaused = true
        parser.abortWalk = true
        pageCursor = null
    }

    override fun resumeDiscovery() {
        parser.abortWalk = false
        discoveryPaused = false
    }

    override fun toIndex(cacheKey: String, complete: Boolean): DocumentExtractCache.Index = synchronized(pagesLock) {
        DocumentExtractCache.Index(
            v = DocumentExtractCache.INDEX_VERSION,
            cacheKey = cacheKey,
            remoteSize = remoteSize,
            format = "pdf",
            complete = complete && structureCompleteState,
            structureComplete = structureCompleteState,
            members = pages.mapIndexed { i, p ->
                DocumentExtractCache.Member(
                    i = i,
                    name = if (p.persistExtract) "${p.objNum}_${p.gen}_$INDEXED_TAG" else "${p.objNum}_${p.gen}",
                    ext = p.ext,
                    uncSize = p.streamLen,
                    offset = p.streamOffset,
                )
            },
        )
    }

    /** Walk only far enough to expose [index]; cached refs are skipped while resuming. */
    override fun ensureListedThrough(index: Int): Int {
        if (index < 0 || structureCompleteState || discoveryStopped || !discoveryAllowed) {
            return synchronized(pagesLock) { pages.size }
        }
        synchronized(parserLock) {
            if (structureCompleteState || discoveryStopped || !discoveryAllowed || discoveryPaused) {
                return synchronized(pagesLock) { pages.size }
            }
            var cursor = pageCursor
            if (cursor == null) {
                if (!parser.bootstrap() || parser.encrypted) {
                    discoveryStopped = true
                    return synchronized(pagesLock) { pages.size }
                }
                cursor = parser.openPageImageCursor()
                if (cursor == null) {
                    discoveryStopped = true
                    return synchronized(pagesLock) { pages.size }
                }
                pageCursor = cursor
            }
            while (!cursor.isComplete) {
                if (discoveryPaused) break
                val size = synchronized(pagesLock) { pages.size }
                if (size > index) break
                val next = cursor.nextImage() ?: break
                // A partial disk index can serve its known seek ranges immediately. The
                // resumed cursor replays that prefix, then appends newly discovered refs.
                synchronized(pagesLock) {
                    if (cursorImageIndex >= pages.size) {
                        pages += next
                    }
                    cursorImageIndex++
                }
            }
            if (cursor.isComplete) structureCompleteState = true
            return synchronized(pagesLock) { pages.size }
        }
    }

    /**
     * Range-read a page whose stream offset is already known.
     *
     * Does not take [parserLock] and does not touch the parser xref, so several
     * pages can extract while [ensureListedThrough] keeps walking the page tree.
     * Indirect filters / color spaces return null; the caller then uses [extractBytes].
     */
    fun extractKnownBytes(
        index: Int,
        source: ArchiveByteSource,
        onIndexedBitmap: ((Bitmap) -> Boolean)? = null,
    ): ByteArray? {
        val ref = synchronized(pagesLock) {
            pages.getOrNull(index)?.takeIf { it.hasSeek }
        } ?: return null
        return parser.extractKnownImage(
            readSource = source,
            streamOffset = ref.streamOffset,
            streamLen = ref.streamLen,
            objNum = ref.objNum,
            gen = ref.gen,
            onIndexedBitmap = onIndexedBitmap,
        )
    }

    /**
     * Photo-grid thumb. Samples at [OriginDiskCache.THUMB_EDGE] and does not
     * publish a reader bitmap or take the parser for a full-page encode.
     * An indirect palette is one small locked read; the image body stays on [source].
     */
    fun extractGridThumb(
        index: Int,
        source: ArchiveByteSource,
        stillWanted: () -> Boolean = { true },
    ): ByteArray? {
        if (!stillWanted()) return null
        val ref = synchronized(pagesLock) {
            pages.getOrNull(index)?.takeIf { it.hasSeek }
        } ?: return null
        val raw = parser.extractKnownImage(
            readSource = source,
            streamOffset = ref.streamOffset,
            streamLen = ref.streamLen,
            objNum = ref.objNum,
            gen = ref.gen,
            thumbEdge = OriginDiskCache.THUMB_EDGE,
            stillWanted = stillWanted,
            resolvePayload = { num, gen ->
                if (!stillWanted()) {
                    null
                } else {
                    synchronized(parserLock) {
                        if (!stillWanted()) {
                            null
                        } else {
                            parser.loadSmallPayload(num, gen, 64 * 1024)
                        }
                    }
                }
            },
        ) ?: return null
        return if (stillWanted()) raw else null
    }

    override fun extractBytes(index: Int): ByteArray? = extractBytes(index, null)

    /** Folder covers decode at the grid-thumb size without creating a full reader page. */
    suspend fun extractCoverThumb(index: Int): ByteArray? {
        val ref = synchronized(pagesLock) { pages.getOrNull(index) } ?: return null
        return ThumbnailMemory.withPdfCover(
            ref.width,
            ref.height,
            ref.streamLen,
            rawSamples = ref.ext != "jpg",
            edge = OriginDiskCache.THUMB_EDGE,
        ) {
            extractBytes(index, null, OriginDiskCache.THUMB_EDGE)
        }
    }

    fun extractBytes(index: Int, onIndexedBitmap: ((Bitmap) -> Boolean)?): ByteArray? = extractBytes(index, onIndexedBitmap, thumbEdge = 0)

    private fun extractBytes(index: Int, onIndexedBitmap: ((Bitmap) -> Boolean)?, thumbEdge: Int): ByteArray? {
        val ref = synchronized(pagesLock) { pages.getOrNull(index) } ?: return null
        return synchronized(parserLock) {
            var lastIo: IOException? = null
            repeat(EXTRACT_IO_ATTEMPTS) { attempt ->
                try {
                    return@synchronized extractBytesLocked(ref, index, onIndexedBitmap, thumbEdge)
                } catch (e: IOException) {
                    lastIo = e
                    logcat("PdfImage", e)
                    if (attempt == EXTRACT_IO_ATTEMPTS - 1) throw e
                }
            }
            throw lastIo ?: return@synchronized null
        }
    }

    private fun extractBytesLocked(
        ref: ImageRef,
        index: Int,
        onIndexedBitmap: ((Bitmap) -> Boolean)?,
        thumbEdge: Int,
    ): ByteArray? {
        val effectiveRef = if (!ref.hasSeek) {
            val offset = parser.locateStreamDataOffset(ref.objNum) ?: -1L
            if (offset >= 0L) {
                ref.copy(streamOffset = offset).also { updated ->
                    synchronized(pagesLock) {
                        if (index < pages.size && pages[index].objNum == ref.objNum) {
                            pages[index] = updated
                        }
                    }
                }
            } else {
                ref
            }
        } else {
            ref
        }
        return if (effectiveRef.hasSeek) {
            when (
                val direct = parser.extractImageBytesAt(
                    effectiveRef.streamOffset,
                    effectiveRef.streamLen,
                    effectiveRef.objNum,
                    effectiveRef.gen,
                    onIndexedBitmap,
                    thumbEdge,
                )
            ) {
                is PdfParser.DirectExtractResult.Success -> direct.bytes
                PdfParser.DirectExtractResult.RetryWithXref -> {
                    // A stale/old index may lack enough object metadata. Rebuild once;
                    // transport failures deliberately do not trigger a duplicate fetch.
                    if (parser.bootstrap()) {
                        parser.extractImageBytes(effectiveRef.objNum, effectiveRef.gen, onIndexedBitmap, thumbEdge)
                    } else {
                        null
                    }
                }
                PdfParser.DirectExtractResult.Failed -> null
            }
        } else {
            if (parser.bootstrap()) {
                parser.extractImageBytes(effectiveRef.objNum, effectiveRef.gen, onIndexedBitmap, thumbEdge)
            } else {
                null
            }
        }
    }

    override fun extractToCache(cacheKey: String, index: Int): Path? {
        val ref = synchronized(pagesLock) { pages.getOrNull(index) } ?: return null
        if (DocumentExtractCache.isPageCached(cacheKey, index, ref.ext)) {
            return DocumentExtractCache.pagePath(cacheKey, index, ref.ext)
        }
        DocumentExtractCache.findCachedPage(cacheKey, index)?.let { return it }
        val bytes = extractBytes(index) ?: return null
        return DocumentExtractCache.writePage(cacheKey, index, ref.ext, bytes)
    }

    companion object {
        /** Third `_` part of an index member name. Older indexes omit it. */
        private const val INDEXED_TAG = "i"

        /**
         * Text/generic PDFs keep vector drawing; image-only comics use embedded bitmaps.
         */
        internal fun classify(
            source: ArchiveByteSource,
            remoteSize: Long = 0L,
        ): PdfContentKind {
            val size = remoteSize.takeIf { it > 0L }
                ?: runCatching { source.size }.getOrDefault(-1L)
            if (size < 32L) return PdfContentKind.Vector
            return runCatching {
                val parser = PdfParser(source, size)
                if (!parser.bootstrap() || parser.encrypted) return PdfContentKind.Vector
                parser.sampleFrontPages(CLASSIFY_PAGES).toKind()
            }.onFailure { logcat("PdfImage", it) }.getOrDefault(PdfContentKind.Vector)
        }

        /**
         * @return engine (possibly [pageCount] 0), or null if not a PDF / encrypted / parse failure.
         */
        fun open(
            source: ArchiveByteSource,
            remoteSize: Long = 0L,
            coverOnly: Boolean = false,
            progressive: Boolean = false,
        ): PdfImageEngine? {
            val size = remoteSize.takeIf { it > 0L }
                ?: runCatching { source.size }.getOrDefault(-1L)
            if (size < 32L) return null
            return runCatching {
                val parser = PdfParser(source, size)
                if (!parser.bootstrap()) {
                    logcat("PdfImage") { "bootstrap failed size=$size" }
                    return null
                }
                if (parser.encrypted) {
                    logcat("PdfImage") { "encrypted PDF, skip" }
                    return null
                }
                val cursor = parser.openPageImageCursor(
                    maxPages = if (coverOnly) MAX_COVER_SCAN_PAGES else MAX_PAGES,
                ) ?: return null
                val progressiveOpen = progressive &&
                    !coverOnly &&
                    cursor.declaredPageCount !in 0..NETWORK_EAGER_PAGE_LIMIT
                val engine = PdfImageEngine(
                    parser = parser,
                    pages = ArrayList(),
                    remoteSize = size,
                    pageCursor = cursor,
                    structureComplete = false,
                    discoveryAllowed = true,
                    metadataPageCount = cursor.declaredPageCount.coerceAtLeast(0),
                )
                engine.ensureListedThrough(if (progressiveOpen || coverOnly) 0 else Int.MAX_VALUE)
                logcat("PdfImage") {
                    "open ok pages=${engine.pageCount} declared=${cursor.declaredPageCount} " +
                        "progressive=$progressiveOpen structureComplete=${engine.structureComplete} " +
                        "coverOnly=$coverOnly " +
                        "xref=${parser.xrefCount} objStm=${parser.objStreamMemberCount}"
                }
                engine
            }.onFailure { logcat("PdfImage", it) }.getOrNull()
        }

        /**
         * Rebuild page image refs from a durable [DocumentExtractCache.Index]. A v3+ index
         * has absolute stream ranges, so reopen needs only the requested image header and
         * payload ranges. Older indexes bootstrap xref once as a compatibility fallback.
         */
        fun openFromIndex(
            source: ArchiveByteSource,
            index: DocumentExtractCache.Index,
            remoteSize: Long = 0L,
            progressive: Boolean = false,
        ): PdfImageEngine? {
            val size = remoteSize.takeIf { it > 0L }
                ?: index.remoteSize.takeIf { it > 0L }
                ?: runCatching { source.size }.getOrDefault(-1L)
            if (size < 32L || index.members.isEmpty()) return null
            if (!index.structureComplete && !progressive) return null
            return runCatching {
                val parser = PdfParser(source, size)
                val images = index.members.sortedBy { it.i }.mapNotNull { m ->
                    val parts = m.name.split('_')
                    val objNum = parts.getOrNull(0)?.toIntOrNull() ?: return@mapNotNull null
                    val gen = parts.getOrNull(1)?.toIntOrNull() ?: 0
                    ImageRef(
                        objNum = objNum,
                        gen = gen,
                        ext = m.ext.ifBlank { "bin" },
                        width = 0,
                        height = 0,
                        streamLen = m.uncSize,
                        streamOffset = m.offset,
                        persistExtract = parts.getOrNull(2) == INDEXED_TAG,
                    )
                }
                if (images.isEmpty()) return null
                if (images.any { !it.hasSeek } && !parser.bootstrap()) {
                    logcat("PdfImage") { "openFromIndex legacy bootstrap failed size=$size" }
                    return null
                }
                if (parser.encrypted) {
                    logcat("PdfImage") { "openFromIndex encrypted, skip" }
                    return null
                }
                logcat("PdfImage") {
                    "openFromIndex ok pages=${images.size} direct=${images.all { it.hasSeek }} " +
                        "xref=${parser.xrefCount}"
                }
                PdfImageEngine(
                    parser = parser,
                    pages = ArrayList(images),
                    remoteSize = size,
                    structureComplete = index.structureComplete,
                    discoveryAllowed = progressive && !index.structureComplete,
                )
            }.onFailure { logcat("PdfImage", it) }.getOrNull()
        }

        private const val NETWORK_EAGER_PAGE_LIMIT = 24
        private const val MAX_COVER_SCAN_PAGES = 16
        private const val MAX_PAGES = 100_000
        private const val CLASSIFY_PAGES = 8
        private const val EXTRACT_IO_ATTEMPTS = 2
    }
}

/**
 * Minimal PDF object/xref reader over [ArchiveByteSource].
 * Supports classic xref tables + basic xref streams; object streams (PDF 1.5+) partially.
 */
internal class PdfParser(
    private val source: ArchiveByteSource,
    private val fileSize: Long,
) {
    /** One pattern per open. Building these per object dominated large-book open. */
    private val directLength = Regex("""/Length\s+(\d+)(?!\s+\d+\s+R)""")
    private val indirectLength = Regex("""/Length\s+(\d+)\s+(\d+)\s+R""")
    data class XRefEntry(val offset: Long, val gen: Int, val free: Boolean)

    private data class XrefSection(val parsed: Boolean, val prev: Long?)

    private data class PendingPageNode(
        val value: PdfValue,
        val inheritedResources: PdfValue?,
        val depth: Int,
    )

    sealed interface DirectExtractResult {
        data class Success(val bytes: ByteArray) : DirectExtractResult
        data object RetryWithXref : DirectExtractResult
        data object Failed : DirectExtractResult
    }

    /** objNum → entry (newest section wins for incremental PDFs). */
    private val xref = HashMap<Int, XRefEntry>()
    private val objCache = HashMap<Long, PdfValue>() // key = objNum.toLong() shl 32 or just objNum
    private val streamDataOffsets = HashMap<Int, Long>()
    private var rootRef: PdfRef? = null
    private var headerValid: Boolean? = null
    private var bootstrapAttempted = false
    private var bootstrapOk = false
    private val visitedXrefOffsets = HashSet<Long>()

    /** Byte shift when `startxref` is stale but the real xref table was found later in the file. */
    private var shiftDelta: Long = 0L
    var encrypted: Boolean = false
        private set
    private var encryptRef: PdfRef? = null
    private var fileId: ByteArray? = null
    private var stringCrypt: PdfStandardCrypt? = null
    private var cryptObjNum: Int = -1
    private var cryptGen: Int = 0
    val xrefCount: Int get() = xref.size
    val objStreamMemberCount: Int get() = objStreamOf.size

    /**
     * Cooperative abort for [PageImageCursor.nextImage]. Set by [PdfImageEngine.pauseDiscovery]
     * so a visible-page extract can take the parser after at most one object/range read.
     * Does not mark the page tree complete.
     */
    @Volatile
    var abortWalk: Boolean = false

    @Synchronized
    fun validateHeader(): Boolean {
        headerValid?.let { return it }
        val head = readBytes(0, minOf(16L, fileSize).toInt()) ?: return false
        val valid = head.size >= 5 &&
            String(head, 0, minOf(8, head.size), Charsets.ISO_8859_1).startsWith("%PDF-")
        headerValid = valid
        return valid
    }

    @Synchronized
    fun bootstrap(): Boolean {
        if (bootstrapAttempted) return bootstrapOk
        bootstrapAttempted = true
        if (!validateHeader()) return false
        val startxref = findStartXref()
        if (startxref != null) {
            bootstrapOk = loadXref(startxref) && rootRef != null
        }
        if (!bootstrapOk) {
            val actualXref = scanTailForXref()
            if (actualXref != null && actualXref != startxref) {
                shiftDelta = if (startxref != null) actualXref - startxref else 0L
                clearXrefState()
                bootstrapOk = loadXref(actualXref) && rootRef != null
                if (bootstrapOk) {
                    logcat("PdfImage") { "self-healed xref offset to $actualXref (delta=$shiftDelta)" }
                }
            }
        }
        if (bootstrapOk) openStringCrypt()
        return bootstrapOk
    }

    private fun clearXrefState() {
        xref.clear()
        objCache.clear()
        objStreamOf.clear()
        streamDataOffsets.clear()
        visitedXrefOffsets.clear()
        rootRef = null
        encrypted = false
        namedDests = null
        encryptRef = null
        fileId = null
        stringCrypt = null
        cryptObjNum = -1
    }

    private fun noteTrailer(trailer: PdfDict) {
        if (trailer["/Encrypt"] != null) encrypted = true
        val enc = trailer["/Encrypt"]
        if (enc is PdfRef && encryptRef == null) encryptRef = enc
        if (rootRef == null) rootRef = trailer["/Root"] as? PdfRef
        if (fileId == null) {
            val id = (trailer["/ID"] as? PdfArray)?.items?.firstOrNull() as? PdfString
            if (id != null && id.bytes.isNotEmpty()) fileId = id.bytes
        }
    }

    /** Empty user password: decrypt strings. A real password leaves [stringCrypt] null. */
    private fun openStringCrypt() {
        if (!encrypted || stringCrypt != null) return
        val id = fileId ?: return
        val ref = encryptRef ?: return
        val dict = resolve(ref) as? PdfDict ?: return
        stringCrypt = PdfStandardCrypt.openEmptyPassword(dict, id)
    }

    private inline fun <T> withStringCrypt(objNum: Int, gen: Int, block: () -> T): T {
        val prevNum = cryptObjNum
        val prevGen = cryptGen
        cryptObjNum = if (stringCrypt != null && encryptRef?.num == objNum) -1 else objNum
        cryptGen = gen
        return try {
            block()
        } finally {
            cryptObjNum = prevNum
            cryptGen = prevGen
        }
    }

    private fun finishString(bytes: ByteArray): PdfString {
        val crypt = stringCrypt
        val num = cryptObjNum
        if (crypt == null || num < 0) return PdfString(bytes)
        return PdfString(crypt.decrypt(bytes, num, cryptGen))
    }

    private fun shiftedOffset(offset: Long): Long? {
        if (shiftDelta == 0L) return null
        val candidate = offset + shiftDelta
        return candidate.takeIf { it in 0L until fileSize }
    }

    /**
     * Index just past the last `n gen obj` in [text].
     * A compiled [Regex] per object made a 1000-page outline walk take seconds.
     */
    private fun objHeaderEnd(text: String, objNum: Int, gen: Int): Int {
        val exact = lastObjHeaderEnd(text, objNum, gen)
        if (exact >= 0) return exact
        return lastObjHeaderEnd(text, objNum, gen = null)
    }

    /** [gen] null matches any generation. Returns -1 when the header is absent. */
    private fun lastObjHeaderEnd(text: String, objNum: Int, gen: Int?): Int {
        val prefix = objNum.toString()
        var from = text.length
        while (from > 0) {
            val at = text.lastIndexOf(prefix, from - 1)
            if (at < 0) return -1
            from = at
            if (at > 0 && text[at - 1].isLetterOrDigit()) continue
            var i = at + prefix.length
            if (i >= text.length || !text[i].isPdfWs()) continue
            while (i < text.length && text[i].isPdfWs()) i++
            if (i >= text.length || !text[i].isDigit()) continue
            var parsedGen = 0
            while (i < text.length && text[i].isDigit()) {
                parsedGen = parsedGen * 10 + (text[i].code - '0'.code)
                i++
            }
            if (gen != null && parsedGen != gen) continue
            if (i >= text.length || !text[i].isPdfWs()) continue
            while (i < text.length && text[i].isPdfWs()) i++
            if (!text.startsWith("obj", i)) continue
            val end = i + 3
            if (end < text.length && text[end].isLetterOrDigit()) continue
            return end
        }
        return -1
    }

    fun openPageImageCursor(maxPages: Int = MAX_PAGES): PageImageCursor? {
        val root = rootRef?.let { resolve(it) as? PdfDict } ?: run {
            logcat("PdfImage") { "openPageImageCursor: no root dict (rootRef=$rootRef)" }
            return null
        }
        val pagesNode = root["/Pages"]?.let { resolveValue(it) } as? PdfDict ?: run {
            logcat("PdfImage") { "openPageImageCursor: no /Pages under catalog" }
            return null
        }
        return PageImageCursor(pagesNode, maxPages)
    }

    /**
     * Bookmark tree (`/Outlines`).
     *
     * The outline itself is a short linked list. A destination that is already a
     * page number needs no page-tree walk. A destination that points at a page
     * object does: [pageObjectIndex] maps that object to a 0-based index.
     * [stillWanted] false abandons the walk and returns nothing.
     */
    fun readOutlines(
        pageCount: Int = -1,
        stillWanted: () -> Boolean = { true },
    ): List<PdfTocEntry>? {
        // null = stopped or failed (do not cache). Empty = this file has no bookmarks.
        if (!stillWanted()) return null
        if (!bootstrap()) return null
        // A user password still blocks the outline. An empty password does not:
        // the strings are ciphertext, and [stringCrypt] reads them.
        if (encrypted && stringCrypt == null) return null
        val root = rootRef?.let { resolve(it) } as? PdfDict ?: return null
        val outlines = root["/Outlines"]?.let { resolveValue(it) } as? PdfDict ?: return emptyList()
        val pending = ArrayList<PendingOutline>(32)
        val seen = HashSet<Int>()
        fun walk(node: PdfDict, depth: Int) {
            if (!stillWanted() || depth > MAX_OUTLINE_DEPTH || pending.size >= MAX_OUTLINE_ENTRIES) return
            var child = node["/First"]?.let { resolveValue(it) } as? PdfDict
            var guard = 0
            while (child != null && guard++ < MAX_OUTLINE_ENTRIES && pending.size < MAX_OUTLINE_ENTRIES) {
                if (!stillWanted()) return
                val id = child.objNum
                if (id != null && !seen.add(id)) return
                val title = pdfOutlineTitle(child["/Title"])
                if (title.isNotBlank()) {
                    // A heading with no /Dest still belongs in the list. The page is
                    // filled from a neighbor after the walk.
                    pending += PendingOutline(title, depth, outlineDest(child))
                }
                if (child["/First"] != null) walk(child, depth + 1)
                child = child["/Next"]?.let { resolveValue(it) } as? PdfDict
            }
        }
        walk(outlines, 0)
        if (!stillWanted()) return null
        if (pending.isEmpty()) return emptyList()
        var carry: OutlineDest? = null
        val firstKnown = pending.firstOrNull { it.dest != null }?.dest
        for (item in pending) {
            if (item.dest != null) {
                carry = item.dest
            } else {
                item.dest = carry ?: firstKnown
            }
        }
        val pageOf = if (pending.any { it.dest is OutlineDest.PageObj }) {
            pageObjectIndex(stillWanted)
        } else {
            emptyMap()
        }
        if (!stillWanted()) return null
        val out = ArrayList<PdfTocEntry>(pending.size)
        for (item in pending) {
            val page = when (val dest = item.dest) {
                is OutlineDest.Index -> normalizeOutlinePage(dest.raw, pageCount, pageOf)
                is OutlineDest.PageObj -> pageOf[dest.num]
                null -> null
            } ?: continue
            out += PdfTocEntry(item.title, page, item.depth)
        }
        return out
    }

    private data class PendingOutline(val title: String, val depth: Int, var dest: OutlineDest?)

    private sealed interface OutlineDest {
        data class Index(val raw: Int) : OutlineDest
        data class PageObj(val num: Int) : OutlineDest
    }

    /** First element of an explicit destination. Does not load a page object. */
    private fun outlineDest(item: PdfDict): OutlineDest? {
        val raw = item["/Dest"]
            ?: (item["/A"]?.let { resolveValue(it) } as? PdfDict)?.get("/D")
            ?: return null
        // An indirect /Dest is the destination array (or a name), not the page.
        val dest = if (raw is PdfRef) resolve(raw) ?: return null else raw
        val array = destArray(dest) ?: return null
        val first = array.items.firstOrNull() ?: return null
        return when (first) {
            is PdfRef -> OutlineDest.PageObj(first.num)
            is PdfNumber -> OutlineDest.Index(first.value.toInt())
            is PdfDict -> first.objNum?.let { OutlineDest.PageObj(it) }
            else -> when (val resolved = resolveValue(first)) {
                is PdfDict -> resolved.objNum?.let { OutlineDest.PageObj(it) }
                is PdfNumber -> OutlineDest.Index(resolved.value.toInt())
                is PdfRef -> OutlineDest.PageObj(resolved.num)
                else -> null
            }
        }
    }

    /**
     * `/D` may be an array, a destination dictionary, or a name looked up in
     * the catalog name tree (`/Names /Dests` or the older `/Dests` dict).
     */
    private fun destArray(dest: PdfValue, depth: Int = 0): PdfArray? {
        if (depth > 4) return null
        return when (dest) {
            is PdfArray -> dest
            is PdfDict -> {
                val inner = dest["/D"] ?: return null
                val resolved = if (inner is PdfRef) resolve(inner) ?: return null else inner
                destArray(resolved, depth + 1)
            }
            is PdfString, is PdfName -> {
                val found = lookupNamedDest(dest) ?: return null
                destArray(found, depth + 1)
            }
            else -> null
        }
    }

    private var namedDests: Map<String, PdfValue>? = null

    private fun lookupNamedDest(token: PdfValue): PdfValue? {
        val key = when (token) {
            is PdfString -> String(token.bytes, Charsets.ISO_8859_1)
            is PdfName -> token.name.removePrefix("/")
            else -> return null
        }
        if (key.isEmpty()) return null
        val found = destinationNames()[key] ?: return null
        return resolveValue(found) ?: found
    }

    private fun destinationNames(): Map<String, PdfValue> {
        namedDests?.let { return it }
        val map = HashMap<String, PdfValue>()
        val root = rootRef?.let { resolve(it) } as? PdfDict
        if (root != null) {
            val names = root["/Names"]?.let { resolveValue(it) } as? PdfDict
            val tree = names?.get("/Dests")?.let { resolveValue(it) } as? PdfDict
            if (tree != null) collectNameTree(tree, map, 0)
            val old = root["/Dests"]?.let { resolveValue(it) } as? PdfDict
            if (old != null && old["/Names"] == null && old["/Kids"] == null) {
                for ((k, v) in old.map) {
                    if (!k.startsWith("/")) continue
                    map.putIfAbsent(k.removePrefix("/"), v)
                }
            }
        }
        namedDests = map
        return map
    }

    private fun collectNameTree(node: PdfDict, map: HashMap<String, PdfValue>, depth: Int) {
        if (depth > 32) return
        val names = node["/Names"]?.let { resolveValue(it) } as? PdfArray
        if (names != null) {
            val items = names.items
            var i = 0
            while (i + 1 < items.size) {
                val key = nameTreeKey(items[i])
                if (key != null) map.putIfAbsent(key, items[i + 1])
                i += 2
            }
        }
        val kids = node["/Kids"]?.let { resolveValue(it) } as? PdfArray ?: return
        for (kid in kids.items) {
            val dict = resolveValue(kid) as? PdfDict ?: continue
            collectNameTree(dict, map, depth + 1)
        }
    }

    private fun nameTreeKey(value: PdfValue): String? {
        val text = when (val resolved = resolveValue(value) ?: value) {
            is PdfString -> String(resolved.bytes, Charsets.ISO_8859_1)
            is PdfName -> resolved.name.removePrefix("/")
            else -> return null
        }
        return text.takeIf { it.isNotEmpty() }
    }

    private fun normalizeOutlinePage(raw: Int, pageCount: Int, pageOf: Map<Int, Int>): Int? {
        if (pageOf.isNotEmpty()) {
            return when {
                raw in pageOf.values -> raw
                raw - 1 in pageOf.values -> raw - 1
                else -> raw.coerceAtLeast(0)
            }
        }
        if (pageCount <= 0) return raw.coerceAtLeast(0)
        return when {
            raw in 0 until pageCount -> raw
            raw - 1 in 0 until pageCount -> raw - 1
            else -> null
        }
    }

    private fun pageObjectIndex(stillWanted: () -> Boolean = { true }): Map<Int, Int> {
        if (!stillWanted()) return emptyMap()
        val root = rootRef?.let { resolve(it) } as? PdfDict ?: return emptyMap()
        val pagesNode = root["/Pages"]?.let { resolveValue(it) } as? PdfDict ?: return emptyMap()
        val index = HashMap<Int, Int>()
        val pending = ArrayDeque<PdfValue>()
        pending.add(pagesNode)
        val seen = HashSet<Int>()
        var n = 0
        var steps = 0
        while (pending.isNotEmpty() && n < 100_000) {
            if (steps++ and 31 == 0 && !stillWanted()) return emptyMap()
            val node = resolveValue(pending.removeFirst()) as? PdfDict ?: continue
            val id = node.objNum
            if (id != null && !seen.add(id)) continue
            if ((node["/Type"] as? PdfName)?.name == "/Page") {
                if (id != null) index[id] = n
                n++
                continue
            }
            val kids = node["/Kids"]?.let { resolveValue(it) } as? PdfArray ?: continue
            kids.items.forEach { pending.add(it) }
        }
        return if (stillWanted()) index else emptyMap()
    }

    private fun pdfOutlineTitle(value: PdfValue?): String {
        val resolved = value?.let { resolveValue(it) } ?: value
        val bytes = (resolved as? PdfString)?.bytes ?: return ""
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE).trim()
        }
        return String(bytes, Charsets.ISO_8859_1).trim()
    }

    /**
     * Walk the first [maxPages] page objects (not image hits) to decide comic vs text PDF.
     */
    fun sampleFrontPages(maxPages: Int = 8): PdfFrontSample {
        val root = rootRef?.let { resolve(it) as? PdfDict } ?: return PdfFrontSample()
        val pagesNode = root["/Pages"]?.let { resolveValue(it) } as? PdfDict
            ?: return PdfFrontSample()
        val declared = pagesNode.intValue("/Count")?.coerceAtLeast(0) ?: -1
        data class Task(
            val value: PdfValue,
            val inheritedResources: PdfValue?,
            val inheritedBox: PdfArray?,
            val depth: Int,
        )
        val pending = ArrayDeque<Task>()
        pending.addLast(Task(pagesNode, null, asBox(pagesNode["/MediaBox"]) ?: asBox(pagesNode["/CropBox"]), 0))
        val visited = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<PdfDict, Boolean>())
        var scanned = 0
        var fullPage = 0
        var withoutImage = 0
        while (pending.isNotEmpty() && scanned < maxPages) {
            val task = pending.removeLast()
            if (task.depth > 64) continue
            val node = resolveValue(task.value) as? PdfDict ?: break
            if (!visited.add(node)) continue
            val type = (node["/Type"] as? PdfName)?.name
            val box = asBox(node["/CropBox"]) ?: asBox(node["/MediaBox"]) ?: task.inheritedBox
            if (type == "/Page") {
                val images = ArrayList<PdfImageEngine.ImageRef>()
                val resourcesReady = collectImagesFromResources(
                    node["/Resources"] ?: task.inheritedResources,
                    images,
                    depth = 0,
                )
                if (!resourcesReady) break
                scanned++
                val best = images.maxWithOrNull(
                    compareBy<PdfImageEngine.ImageRef> { it.width.toLong() * it.height.toLong() }
                        .thenBy { it.streamLen },
                )
                val pageSize = boxSizePts(box)
                when {
                    best != null &&
                        isFullPageScan(best.width, best.height, pageSize.first, pageSize.second) -> {
                        fullPage++
                    }
                    best == null -> withoutImage++
                }
                continue
            }
            val rawKids = node["/Kids"]
            val kids = rawKids?.let { resolveValue(it) } as? PdfArray
            if (rawKids != null && kids == null) break
            if (kids == null) continue
            val resources = node["/Resources"] ?: task.inheritedResources
            for (i in kids.items.indices.reversed()) {
                pending.addLast(Task(kids.items[i], resources, box, task.depth + 1))
            }
        }
        return PdfFrontSample(
            scannedPages = scanned,
            fullPageImages = fullPage,
            pagesWithoutImage = withoutImage,
            declaredPageCount = declared,
        )
    }

    private fun asBox(v: PdfValue?): PdfArray? = when (val r = v?.let { resolveValue(it) }) {
        is PdfArray -> r.takeIf { it.items.size >= 4 }
        else -> null
    }

    private fun boxSizePts(box: PdfArray?): Pair<Float, Float> {
        if (box == null || box.items.size < 4) return 0f to 0f
        fun num(i: Int) = (box.items[i] as? PdfNumber)?.value?.toFloat() ?: 0f
        return kotlin.math.abs(num(2) - num(0)) to kotlin.math.abs(num(3) - num(1))
    }

    /** Lazy, ordered page-tree walk used by remote PDFs. */
    inner class PageImageCursor internal constructor(
        pagesNode: PdfDict,
        private val maxPages: Int,
    ) {
        private val pending = java.util.ArrayDeque<PendingPageNode>().apply {
            addLast(PendingPageNode(pagesNode, null, 0))
        }
        private val visited = java.util.Collections.newSetFromMap(
            java.util.IdentityHashMap<PdfDict, Boolean>(),
        )
        var scannedPageCount: Int = 0
            private set
        var pagesWithoutImage: Int = 0
            private set
        var isComplete: Boolean = false
            private set
        val declaredPageCount: Int = pagesNode.intValue("/Count")?.coerceAtLeast(0) ?: -1

        /** Return the next supported dominant page image without walking later pages. */
        fun nextImage(): PdfImageEngine.ImageRef? {
            while (pending.isNotEmpty() && scannedPageCount < maxPages) {
                // Check before mutating [pending] so a visible-page extract can snatch
                // the parser after at most one in-flight object/range read.
                if (abortWalk) return null
                val task = pending.removeLast()
                if (task.depth > 64) continue
                val node = resolveValue(task.value) as? PdfDict
                if (node == null) {
                    // A short/failed remote read is not end-of-tree. Retain the node so a
                    // later reader request can retry instead of persisting a false full index.
                    pending.addLast(task)
                    return null
                }
                if (!visited.add(node)) continue
                val type = (node["/Type"] as? PdfName)?.name
                if (type == "/Page") {
                    val resources = node["/Resources"] ?: task.inheritedResources
                    val images = ArrayList<PdfImageEngine.ImageRef>()
                    val resourcesReady = collectImagesFromResources(
                        resources,
                        images,
                        depth = 0,
                    )
                    if (!resourcesReady) {
                        visited.remove(node)
                        pending.addLast(task)
                        return null
                    }
                    scannedPageCount++
                    val best = images.maxWithOrNull(
                        compareBy<PdfImageEngine.ImageRef> {
                            it.width.toLong() * it.height.toLong()
                        }.thenBy { it.streamLen },
                    )
                    if (best != null) return best
                    pagesWithoutImage++
                    continue
                }

                // /Pages node (or a producer that omitted /Type): defer each child so
                // only the requested prefix causes object/range reads.
                val resources = node["/Resources"] ?: task.inheritedResources
                val rawKids = node["/Kids"]
                val kids = rawKids?.let { resolveValue(it) } as? PdfArray
                if (rawKids != null && kids == null) {
                    visited.remove(node)
                    pending.addLast(task)
                    return null
                }
                if (kids == null) continue
                for (i in kids.items.indices.reversed()) {
                    pending.addLast(PendingPageNode(kids.items[i], resources, task.depth + 1))
                }
            }
            isComplete = pending.isEmpty() || scannedPageCount >= maxPages
            if (isComplete) {
                logcat("PdfImage") {
                    "page cursor complete scanned=$scannedPageCount " +
                        "withoutImage=$pagesWithoutImage declared=$declaredPageCount"
                }
            }
            return null
        }
    }

    fun extractImageBytes(
        objNum: Int,
        gen: Int,
        onIndexedBitmap: ((Bitmap) -> Boolean)? = null,
        thumbEdge: Int = 0,
    ): ByteArray? {
        val stream = loadStreamObject(objNum, gen) ?: return null
        return decodeImageStream(stream, onIndexedBitmap, thumbEdge)
    }

    /**
     * Direct Range extract when [streamOffset]/[streamLen] are known from index.
     * Small dict probe + one exact payload Range (no 1 MiB/16 MiB ladder).
     */
    fun extractImageBytesAt(
        streamOffset: Long,
        streamLen: Long,
        objNum: Int,
        gen: Int,
        onIndexedBitmap: ((Bitmap) -> Boolean)? = null,
        thumbEdge: Int = 0,
    ): DirectExtractResult {
        if (streamOffset < 0L || streamLen <= 0L || streamLen > MAX_IMAGE_STREAM_BYTES) {
            return DirectExtractResult.RetryWithXref
        }
        if (streamOffset >= fileSize || streamLen > fileSize - streamOffset) {
            return DirectExtractResult.RetryWithXref
        }
        val entry = xref[objNum]
        val dictOff = entry?.offset?.takeIf { it > 0L && it < streamOffset }
            ?: (streamOffset - MAX_STREAM_HEADER_BYTES).coerceAtLeast(0L)
        val dictLen = (streamOffset - dictOff).toInt()
        if (dictLen <= 0 || dictLen > MAX_STREAM_HEADER_BYTES) {
            return DirectExtractResult.RetryWithXref
        }
        val probe = readBytes(dictOff, dictLen, requireFull = true)
            ?: return DirectExtractResult.Failed
        val dict = parseDictOnly(probe, objNum, gen)
            ?: return DirectExtractResult.RetryWithXref
        // Exact payload; a short/error read is terminal for this request and must not
        // fall through into a second full-object network request.
        val data = readBytes(streamOffset, streamLen.toInt(), requireFull = true)
            ?: return DirectExtractResult.Failed
        val decoded = decodeImageStream(StreamObj(dict, data), onIndexedBitmap, thumbEdge)
            ?: return DirectExtractResult.Failed
        return DirectExtractResult.Success(decoded)
    }

    /**
     * Extract one image stream from [readSource] without xref or object-cache state.
     * Safe to call beside [PageImageCursor] on another source. Returns null when the
     * stream needs the shared parser (indirect length, indexed palette, ICC, …).
     */
    fun extractKnownImage(
        readSource: ArchiveByteSource,
        streamOffset: Long,
        streamLen: Long,
        objNum: Int,
        gen: Int,
        onIndexedBitmap: ((Bitmap) -> Boolean)? = null,
        thumbEdge: Int = 0,
        stillWanted: () -> Boolean = { true },
        resolvePayload: ((Int, Int) -> ByteArray?)? = null,
    ): ByteArray? {
        if (!stillWanted()) return null
        if (streamOffset < 0L || streamLen <= 0L || streamLen > MAX_IMAGE_STREAM_BYTES) return null
        if (streamLen > Int.MAX_VALUE) return null
        if (streamOffset >= fileSize || streamLen > fileSize - streamOffset) return null
        val dictLen = minOf(MAX_STREAM_HEADER_BYTES, streamOffset).toInt()
        if (dictLen <= 0) return null
        val probe = readRange(readSource, streamOffset - dictLen, dictLen) ?: return null
        val dict = parseDictOnly(probe, objNum, gen) ?: return null
        if (!stillWanted()) return null
        val data = readRange(readSource, streamOffset, streamLen.toInt()) ?: return null
        val decoded = decodeKnownStream(
            StreamObj(dict, data),
            onIndexedBitmap,
            thumbEdge,
            stillWanted,
            resolvePayload,
        ) ?: return null
        if (thumbEdge <= 0 || !stillWanted()) return decoded
        return if (decoded.size >= 2 && decoded[0] == 0xFF.toByte() && decoded[1] == 0xD8.toByte()) {
            subsampleJpeg(decoded, thumbEdge)
        } else {
            decoded
        }
    }

    /** Names only. A ref means the shared parser has to resolve it. */
    private fun directNames(v: PdfValue?): List<String>? = when (v) {
        null -> emptyList()
        is PdfName -> listOf(v.name)
        is PdfArray -> {
            val names = ArrayList<String>(v.items.size)
            for (item in v.items) {
                names += (item as? PdfName)?.name ?: return null
            }
            names
        }
        else -> null
    }

    private fun decodeKnownStream(
        stream: StreamObj,
        onIndexedBitmap: ((Bitmap) -> Boolean)?,
        thumbEdge: Int = 0,
        stillWanted: () -> Boolean = { true },
        resolvePayload: ((Int, Int) -> ByteArray?)? = null,
    ): ByteArray? {
        val filters = directNames(stream.dict["/Filter"]) ?: return null
        var data = stream.data
        for (f in filters) {
            data = when (f) {
                "/DCTDecode", "/DCT" -> return data
                "/JPXDecode" -> return encodeJpeg2000(data, thumbEdge)
                "/FlateDecode", "/Fl" -> inflate(data) ?: return null
                "/ASCII85Decode", "/A85" -> ascii85Decode(data) ?: return null
                "/ASCIIHexDecode", "/AHx" -> asciiHexDecode(data) ?: return null
                else -> return null
            }
        }
        return encodeKnownSamples(
            stream.dict,
            data,
            onIndexedBitmap,
            thumbEdge,
            stillWanted,
            resolvePayload,
        )
    }

    /** Device color, or Indexed with an inline palette string. Indirect palettes fall back. */
    private fun encodeKnownSamples(
        dict: PdfDict,
        data: ByteArray,
        onIndexedBitmap: ((Bitmap) -> Boolean)?,
        thumbEdge: Int = 0,
        stillWanted: () -> Boolean = { true },
        resolvePayload: ((Int, Int) -> ByteArray?)? = null,
    ): ByteArray? {
        val w = dict.intValue("/Width") ?: return null
        val h = dict.intValue("/Height") ?: return null
        if (w <= 0 || h <= 0 || w > 20000 || h > 20000) return null
        val bpc = dict.intValue("/BitsPerComponent") ?: 8
        if (bpc != 1 && bpc != 2 && bpc != 4 && bpc != 8) return null
        val indexed = inlineIndexedColor(dict["/ColorSpace"])
            ?: if (thumbEdge > 0) indirectIndexedColor(dict["/ColorSpace"], resolvePayload) else null
        val channels = when {
            indexed != null -> 1
            else -> when (val cs = dict["/ColorSpace"]) {
                is PdfName -> when (cs.name) {
                    "/DeviceGray", "/G" -> 1
                    "/DeviceRGB", "/RGB" -> 3
                    "/DeviceCMYK", "/CMYK" -> 4
                    else -> return null
                }
                else -> return null
            }
        }
        if (bpc != 8 && indexed == null) return null
        val params = when (val raw = dict["/DecodeParms"]) {
            null -> null
            is PdfDict -> raw
            else -> return null
        }
        val predictor = params?.intValue("/Predictor") ?: 1
        val columns = params?.intValue("/Columns") ?: w
        val colors = params?.intValue("/Colors") ?: channels
        val bits = params?.intValue("/BitsPerComponent") ?: bpc
        var samples = if (predictor >= 10) {
            undoPngPredictor(data, columns, colors, bits) ?: return null
        } else {
            data
        }
        if (bits < 8) {
            samples = PdfRawSamples.expandPackedSamples(samples, columns, colors, bits) ?: return null
        }
        val expected = w.toLong() * h * channels
        if (samples.size.toLong() < expected) return null
        if (thumbEdge > 0) {
            return encodeSampleThumb(samples, w, h, channels, indexed, thumbEdge, stillWanted)
        }
        val pixelCount = w * h
        val pixels = if (indexed != null) {
            PdfRawSamples.argbFromIndexed(samples, pixelCount, indexed.palette, indexed.baseChannels)
        } else {
            when (channels) {
                1 -> PdfRawSamples.argbFromGray(samples, pixelCount)
                3 -> PdfRawSamples.argbFromRgb(samples, pixelCount)
                4 -> PdfRawSamples.argbFromCmyk(samples, pixelCount)
                else -> return null
            }
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)
        return if (indexed != null) {
            finishExtractedBitmap(bmp, onIndexedBitmap)
        } else {
            try {
                encodeExtractedBitmap(bmp)
            } finally {
                bmp.recycle()
            }
        }
    }

    /** Shared by grid and folder covers; only the sampled pixels become ARGB. */
    private fun encodeSampleThumb(
        samples: ByteArray,
        w: Int,
        h: Int,
        channels: Int,
        indexed: InlineIndexed?,
        edge: Int,
        stillWanted: () -> Boolean = { true },
    ): ByteArray? {
        if (!stillWanted()) return null
        val step = PdfRawSamples.thumbStep(w, h, edge)
        val (tw, th) = PdfRawSamples.thumbSize(w, h, step)
        val pixels = if (indexed != null) {
            PdfRawSamples.argbSubsampledIndexed(samples, w, h, step, indexed.palette, indexed.baseChannels)
        } else {
            when (channels) {
                1 -> PdfRawSamples.argbSubsampled(samples, w, h, 1, step) { off ->
                    PdfRawSamples.packGray(samples[off].toInt())
                }
                3 -> PdfRawSamples.argbSubsampled(samples, w, h, 3, step) { off ->
                    PdfRawSamples.packRgb(
                        samples[off].toInt(),
                        samples[off + 1].toInt(),
                        samples[off + 2].toInt(),
                    )
                }
                4 -> PdfRawSamples.argbSubsampled(samples, w, h, 4, step) { off ->
                    PdfRawSamples.packCmyk(
                        samples[off].toInt(),
                        samples[off + 1].toInt(),
                        samples[off + 2].toInt(),
                        samples[off + 3].toInt(),
                    )
                }
                else -> return null
            }
        }
        if (!stillWanted()) return null
        val bmp = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
        return try {
            bmp.setPixels(pixels, 0, tw, 0, 0, tw, th)
            encodeLossyThumb(bmp)
        } finally {
            bmp.recycle()
        }
    }

    private fun readRange(readSource: ArchiveByteSource, offset: Long, len: Int): ByteArray? {
        if (len <= 0 || offset < 0L || offset >= fileSize) return null
        val n = minOf(len.toLong(), fileSize - offset).toInt()
        val buf = ByteArray(n)
        var got = 0
        var calls = 0
        var ioFails = 0
        val maxCalls = maxOf(MAX_READ_CALLS, (n + SHORT_READ_BYTES - 1) / SHORT_READ_BYTES + MAX_READ_CALLS)
        while (got < n && calls++ < maxCalls) {
            val r = try {
                readSource.readAt(offset + got, buf, got, n - got)
            } catch (_: IOException) {
                if (++ioFails >= IO_FAIL_RETRIES) return null
                continue
            }
            ioFails = 0
            if (r <= 0) return null
            if (r > n - got) return null
            got += r
        }
        return if (got == n) buf else null
    }

    /** Parse object dict from a header probe that may not include the full stream body. */
    private fun parseDictOnly(raw: ByteArray, objNum: Int, gen: Int): PdfDict? {
        val text = String(raw, Charsets.ISO_8859_1)
        val headerEnd = objHeaderEnd(text, objNum, gen)
        if (headerEnd < 0) return null
        val dictStart = text.indexOf("<<", headerEnd)
        if (dictStart < 0) return null
        val (dict, _) = parseDict(raw, dictStart) ?: return null
        dict.objNum = objNum
        dict.gen = gen
        return dict
    }

    // --- page / image walk ---

    private fun collectImagesFromResources(
        resources: PdfValue?,
        out: ArrayList<PdfImageEngine.ImageRef>,
        depth: Int,
    ): Boolean {
        if (depth > 8) return true
        val res = when (resources) {
            is PdfDict -> resources
            is PdfRef -> resolve(resources) as? PdfDict
            else -> null
        } ?: return resources == null
        val rawXObject = res["/XObject"] ?: return true
        val xobj = resolveValue(rawXObject) as? PdfDict ?: return false
        // Stable name order for multi-image pages
        val names = xobj.map.keys.sorted()
        for (name in names) {
            if (abortWalk) return false
            val raw = xobj[name] ?: continue
            val ref = raw as? PdfRef
            val obj = resolveValue(raw) as? PdfDict ?: return false
            val subtype = (obj["/Subtype"] as? PdfName)?.name
            when (subtype) {
                "/Image" -> {
                    val objNum = ref?.num ?: obj.objNum ?: continue
                    val gen = ref?.gen ?: obj.gen
                    imageRefFromDict(obj, objNum, gen)?.let { out += it }
                }
                "/Form" -> {
                    if (!collectImagesFromResources(obj["/Resources"], out, depth + 1)) {
                        return false
                    }
                }
            }
        }
        return true
    }

    private fun imageRefFromDict(dict: PdfDict, objNum: Int, gen: Int): PdfImageEngine.ImageRef? {
        if ((dict["/Subtype"] as? PdfName)?.name != "/Image") return null
        val filter = filterNames(dict["/Filter"])
        val w = dict.intValue("/Width") ?: 0
        val h = dict.intValue("/Height") ?: 0
        val ext = when {
            filter.any { it == "/DCTDecode" || it == "/DCT" } -> "jpg"
            // JPX is re-encoded to WebP; Android ImageDecoder cannot open JPEG 2000.
            filter.any { it == "/JPXDecode" } -> "webp"
            // Flate/raw samples are not a file format; re-encode lossless WebP for the reader cache.
            filter.any { it == "/FlateDecode" || it == "/Fl" } -> "webp"
            filter.isEmpty() -> "webp"
            else -> return null // CCITT, JBIG2, etc.
        }
        val indexed = isIndexedColor(dict["/ColorSpace"])
        val streamOffset = streamDataOffsets[objNum] ?: -1L
        val length = streamLengthFromXref(dict["/Length"], streamOffset)
            ?: resolveLength(dict["/Length"])
            ?: 0L
        return PdfImageEngine.ImageRef(
            objNum = objNum,
            gen = gen,
            ext = ext,
            width = w,
            height = h,
            streamLen = length,
            streamOffset = streamOffset,
            persistExtract = indexed,
        )
    }

    private fun isIndexedColor(value: PdfValue?): Boolean {
        val resolved = value?.let { resolveValue(it) } as? PdfArray ?: return false
        val head = resolved.items.firstOrNull()
        val name = (head as? PdfName)?.name
            ?: (head?.let { resolveValue(it) } as? PdfName)?.name
        return name == "/Indexed" || name == "/I"
    }

    /**
     * `/Length N 0 R` whose object sits immediately after this stream.
     * FreePic2Pdf writes `endstream`/`endobj` as 18 bytes (`\\r` or `\\n`), so the
     * length is the xref gap and the index walk does not open that object.
     */
    private fun streamLengthFromXref(length: PdfValue?, streamOffset: Long): Long? {
        if (streamOffset < 0L) return null
        val ref = length as? PdfRef ?: return null
        val entry = xref[ref.num] ?: return null
        if (entry.free || entry.offset <= streamOffset) return null
        val gap = entry.offset - streamOffset
        val trailer = 18L
        if (gap <= trailer || gap - trailer > MAX_IMAGE_STREAM_BYTES) return null
        for (other in xref.values) {
            if (other.free || other.offset == entry.offset) continue
            if (other.offset > streamOffset && other.offset < entry.offset) return null
        }
        return gap - trailer
    }

    /**
     * File offset of the stream payload for [objNum] using a small header probe
     * (no full image body download during index walk).
     */
    internal fun locateStreamDataOffset(objNum: Int): Long? {
        var entry = xref[objNum] ?: return null
        if (entry.free || entry.offset <= 0L) return null
        var probe = readBytes(entry.offset, minOf(16 * 1024, (fileSize - entry.offset).toInt()))
            ?: return null
        var text = String(probe, Charsets.ISO_8859_1)
        var objMatch = Regex("""\b$objNum\s+\d+\s+obj\b""").find(text)
        if (objMatch == null) {
            val candidate = shiftedOffset(entry.offset) ?: return null
            val candProbe = readBytes(candidate, minOf(16 * 1024, (fileSize - candidate).toInt()))
                ?: return null
            val candText = String(candProbe, Charsets.ISO_8859_1)
            val candMatch = Regex("""\b$objNum\s+\d+\s+obj\b""").find(candText) ?: return null
            entry = entry.copy(offset = candidate)
            xref[objNum] = entry
            probe = candProbe
            text = candText
            objMatch = candMatch
        }
        val dictStart = text.indexOf("<<", objMatch.range.last)
        if (dictStart < 0) return null
        val (_, dictEnd) = parseDict(probe, dictStart) ?: return null
        var i = dictEnd
        while (i < probe.size && probe[i].toInt().toChar().isPdfWs()) i++
        if (!matchWord(probe, i, "stream")) return null
        i += "stream".length
        if (i < probe.size && probe[i] == '\r'.code.toByte()) {
            i++
            if (i < probe.size && probe[i] == '\n'.code.toByte()) i++
        } else if (i < probe.size && probe[i] == '\n'.code.toByte()) {
            i++
        }
        return (entry.offset + i).also { streamDataOffsets[objNum] = it }
    }

    private fun filterNames(v: PdfValue?): List<String> = when (val r = v?.let { resolveValue(it) }) {
        is PdfName -> listOf(r.name)
        is PdfArray -> r.items.mapNotNull { (resolveValue(it) as? PdfName)?.name }
        else -> emptyList()
    }

    // --- decode ---

    private data class StreamObj(
        val dict: PdfDict,
        val data: ByteArray,
    )

    private fun loadStreamObject(objNum: Int, gen: Int, maxBytes: Int = Int.MAX_VALUE): StreamObj? {
        if (xref.isEmpty()) {
            bootstrap()
        }
        var entry = xref[objNum] ?: return null
        if (entry.free || entry.offset <= 0L) {
            // Object stream (PDF 1.5): offset == 0 and gen is index — limited support
            return loadFromObjectStream(objNum)
        }
        // Read only the object header/dictionary first, then the exact payload. Using
        // the general object reader here used to download the image once to resolve
        // its dictionary and again to extract it.
        var dict = readObjectBytes(entry.offset, includeStreamData = false)
            ?.let { parseDictOnly(it, objNum, gen) }
        if (dict == null) {
            val candidate = shiftedOffset(entry.offset) ?: return null
            dict = readObjectBytes(candidate, includeStreamData = false)
                ?.let { parseDictOnly(it, objNum, gen) }
                ?: return null
            entry = entry.copy(offset = candidate)
            xref[objNum] = entry
        }
        val streamOffset = streamDataOffsets[objNum] ?: locateStreamDataOffset(objNum) ?: return null
        val length = resolveLength(dict["/Length"]) ?: return null
        if (length <= 0L || length > maxBytes || length > MAX_IMAGE_STREAM_BYTES || length > fileSize - streamOffset) {
            return null
        }
        val data = readBytes(streamOffset, length.toInt(), requireFull = true) ?: return null
        return StreamObj(dict, data)
    }

    internal fun loadSmallPayload(objNum: Int, gen: Int, maxBytes: Int): ByteArray? {
        val st = loadStreamObject(objNum, gen, maxBytes) ?: return null
        var data = st.data
        for (f in filterNames(st.dict["/Filter"])) {
            data = when (f) {
                "/FlateDecode", "/Fl" -> inflate(data) ?: return null
                "/ASCII85Decode", "/A85" -> ascii85Decode(data) ?: return null
                "/ASCIIHexDecode", "/AHx" -> asciiHexDecode(data) ?: return null
                else -> return null
            }
        }
        return data.takeIf { it.size <= maxBytes }
    }

    private fun loadStreamPayload(objNum: Int, gen: Int = 0): ByteArray? {
        val st = loadStreamObject(objNum, gen) ?: return null
        var data = st.data
        for (f in filterNames(st.dict["/Filter"])) {
            data = when (f) {
                "/FlateDecode", "/Fl" -> inflate(data) ?: return null
                "/ASCII85Decode", "/A85" -> ascii85Decode(data) ?: return null
                "/ASCIIHexDecode", "/AHx" -> asciiHexDecode(data) ?: return null
                else -> return null
            }
        }
        return data
    }

    private fun loadFromObjectStream(_objNum: Int): StreamObj? {
        // Scan xref for object streams is expensive; skip for MVP image streams
        // (image streams are almost never in object streams as compressed content streams might be).
        return null
    }

    private fun parseStreamAt(raw: ByteArray, objNum: Int, gen: Int): StreamObj? {
        // "n g obj <<...>> stream ... endstream endobj"
        val text = String(raw, Charsets.ISO_8859_1)
        val headerEnd = objHeaderEnd(text, objNum, gen)
        if (headerEnd < 0) return null
        val dictStart = text.indexOf("<<", headerEnd)
        if (dictStart < 0) return null
        val (dict, dictEnd) = parseDict(raw, dictStart) ?: return null
        dict.objNum = objNum
        dict.gen = gen
        // Find stream keyword after dict
        var i = dictEnd
        while (i < raw.size && raw[i].toInt().toChar().isPdfWs()) i++
        val streamWord = "stream"
        if (i + streamWord.length > raw.size) return null
        val sw = String(raw, i, streamWord.length, Charsets.ISO_8859_1)
        if (sw != streamWord) {
            // Not a stream object
            return null
        }
        i += streamWord.length
        // EOL after stream: \r\n or \n or \r
        if (i < raw.size && raw[i] == '\r'.code.toByte()) {
            i++
            if (i < raw.size && raw[i] == '\n'.code.toByte()) i++
        } else if (i < raw.size && raw[i] == '\n'.code.toByte()) {
            i++
        }
        val length = resolveLength(dict["/Length"])
            ?: return null
        if (length < 0 || length > MAX_IMAGE_STREAM_BYTES) return null
        if (i.toLong() + length > raw.size.toLong()) {
            // Length extends past probe: one exact re-read of object header + body (capped).
            val entry = xref[objNum] ?: return null
            val need = boundedReadLength(entry.offset, length, 8192L) ?: return null
            if (need <= raw.size) return null
            val full = readBytes(entry.offset, need, requireFull = true) ?: return null
            return parseStreamAt(full, objNum, gen)
        }
        val data = raw.copyOfRange(i, i + length.toInt())
        return StreamObj(dict, data)
    }

    private fun decodeImageStream(
        stream: StreamObj,
        onIndexedBitmap: ((Bitmap) -> Boolean)? = null,
        thumbEdge: Int = 0,
    ): ByteArray? {
        val dict = stream.dict
        val filters = filterNames(dict["/Filter"])
        var data = stream.data
        // Apply filters in order
        for (f in filters) {
            data = when (f) {
                "/DCTDecode", "/DCT" -> return if (thumbEdge > 0) subsampleJpeg(data, thumbEdge) else data
                "/JPXDecode" -> return encodeJpeg2000(data, thumbEdge)
                "/FlateDecode", "/Fl" -> inflate(data) ?: return null
                "/ASCII85Decode", "/A85" -> ascii85Decode(data) ?: return null
                "/ASCIIHexDecode", "/AHx" -> asciiHexDecode(data) ?: return null
                else -> return null
            }
        }
        // No filter or after Flate: raw samples → lossless WebP.
        return encodeRawSamples(dict, data, onIndexedBitmap, thumbEdge)
    }

    private fun encodeRawSamples(
        dict: PdfDict,
        data: ByteArray,
        onIndexedBitmap: ((Bitmap) -> Boolean)? = null,
        thumbEdge: Int = 0,
    ): ByteArray? {
        val w = dict.intValue("/Width") ?: return null
        val h = dict.intValue("/Height") ?: return null
        if (w <= 0 || h <= 0 || w > 20000 || h > 20000) return null
        val bpc = dict.intValue("/BitsPerComponent") ?: 8
        if (bpc != 1 && bpc != 2 && bpc != 4 && bpc != 8) return null
        val cs = colorSpaceChannels(dict["/ColorSpace"])
        if (cs != 1 && cs != 3 && cs != 4) return null
        // Predictor in DecodeParms
        val params = dict["/DecodeParms"]?.let { resolveValue(it) } as? PdfDict
            ?: (dict["/DecodeParms"] as? PdfArray)?.items?.firstOrNull()?.let { resolveValue(it) } as? PdfDict
        val predictor = params?.intValue("/Predictor") ?: 1
        val columns = params?.intValue("/Columns") ?: w
        val colors = params?.intValue("/Colors") ?: cs
        val bits = params?.intValue("/BitsPerComponent") ?: bpc
        var samples = data
        if (predictor >= 10) {
            samples = undoPngPredictor(data, columns, colors, bits) ?: return null
        }
        if (bits < 8) {
            samples = PdfRawSamples.expandPackedSamples(samples, columns, colors, bits) ?: return null
        }
        val expected = w.toLong() * h * cs
        if (samples.size.toLong() < expected) return null
        val csVal = dict["/ColorSpace"]?.let { resolveValue(it) }
        val indexedArray = (csVal as? PdfArray)?.takeIf { arr ->
            val name = (arr.items.firstOrNull() as? PdfName)?.name
            name == "/Indexed" || name == "/I"
        }
        val isIndexed = indexedArray != null
        val indexedBaseCs = if (indexedArray != null) {
            val baseVal = indexedArray.items.getOrNull(1)?.let { resolveValue(it) }
            colorSpaceChannels(baseVal).takeIf { it in 1..4 } ?: 3
        } else {
            0
        }
        val indexedPalette: ByteArray? = if (indexedArray != null) {
            val lookupItem = indexedArray.items.getOrNull(3)
            val lookupRef = lookupItem as? PdfRef ?: (lookupItem?.let { resolveValue(it) } as? PdfDict)?.let { d ->
                d.objNum?.let { PdfRef(it, d.gen) }
            }
            when {
                lookupRef != null -> if (thumbEdge > 0) {
                    loadSmallPayload(lookupRef.num, lookupRef.gen, MAX_GRID_PALETTE_BYTES)
                } else {
                    loadStreamPayload(lookupRef.num, lookupRef.gen)
                }
                lookupItem is PdfString -> lookupItem.bytes
                else -> (lookupItem?.let { resolveValue(it) } as? PdfString)?.bytes
            }
        } else {
            null
        }

        if (bits < 8 && (!isIndexed || indexedPalette == null)) return null
        if (thumbEdge > 0) {
            // An unresolved indexed palette must not be interpreted as grayscale.
            if (isIndexed && indexedPalette == null) return null
            val indexed = indexedPalette?.let { InlineIndexed(indexedBaseCs, it) }
            return encodeSampleThumb(samples, w, h, cs, indexed, thumbEdge)
        }
        val pixelCount = w * h
        val pixels = if (isIndexed && indexedPalette != null) {
            PdfRawSamples.argbFromIndexed(samples, pixelCount, indexedPalette, indexedBaseCs)
        } else {
            when (cs) {
                1 -> PdfRawSamples.argbFromGray(samples, pixelCount)
                3 -> PdfRawSamples.argbFromRgb(samples, pixelCount)
                4 -> PdfRawSamples.argbFromCmyk(samples, pixelCount)
                else -> return null
            }
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)
        return if (isIndexed && indexedPalette != null) {
            finishExtractedBitmap(bmp, onIndexedBitmap)
        } else {
            try {
                encodeExtractedBitmap(bmp)
            } finally {
                bmp.recycle()
            }
        }
    }

    /**
     * Show a GPU copy before the lossless WebP encode. The software bitmap stays
     * available for that encode when the copy is a new instance.
     */
    private fun finishExtractedBitmap(
        bmp: Bitmap,
        onIndexedBitmap: ((Bitmap) -> Boolean)?,
    ): ByteArray? {
        val display = bmp.presentForReader(retainSource = true)
        val keepDisplay = onIndexedBitmap?.invoke(display) == true
        return try {
            encodeExtractedBitmap(bmp)
        } finally {
            if (display !== bmp) {
                if (!bmp.isRecycled) bmp.recycle()
                if (!keepDisplay && !display.isRecycled) display.recycle()
            } else if (!keepDisplay) {
                bmp.recycle()
            }
        }
    }

    /** JP2 / J2K → WebP. ImageDecoder cannot open JPEG 2000. */
    private fun encodeJpeg2000(data: ByteArray, thumbEdge: Int = 0): ByteArray? {
        val bmp = runCatching { decodeJpeg2000Bitmap(data, thumbEdge) }.getOrNull() ?: return null
        return try {
            if (thumbEdge > 0) encodeLossyThumb(bmp) else encodeExtractedBitmap(bmp)
        } finally {
            bmp.recycle()
        }
    }

    /** Lossy WebP at the photo-grid thumb edge. Not used for the reader page file. */
    private fun encodeLossyThumb(bmp: Bitmap): ByteArray? {
        val bos = ByteArrayOutputStream()
        if (!bmp.compress(Bitmap.CompressFormat.WEBP_LOSSY, OriginDiskCache.THUMB_QUALITY, bos)) {
            return null
        }
        return bos.toByteArray().takeIf { it.isNotEmpty() }
    }

    private fun subsampleJpeg(data: ByteArray, edge: Int): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > edge * 2) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(
            data,
            0,
            data.size,
            BitmapFactory.Options().apply { inSampleSize = sample },
        ) ?: return null
        val longEdge = maxOf(decoded.width, decoded.height)
        val scaled = if (longEdge > edge) {
            val scale = edge.toFloat() / longEdge
            Bitmap.createScaledBitmap(
                decoded,
                (decoded.width * scale).toInt().coerceAtLeast(1),
                (decoded.height * scale).toInt().coerceAtLeast(1),
                true,
            )
        } else {
            decoded
        }
        return try {
            encodeLossyThumb(scaled)
        } finally {
            if (scaled !== decoded && !scaled.isRecycled) scaled.recycle()
            if (!decoded.isRecycled) decoded.recycle()
        }
    }

    /** Lossless WebP for comic Flate pages. Quality is encoder effort (0–100), not loss. */
    private fun encodeExtractedBitmap(bmp: Bitmap): ByteArray? {
        val bos = ByteArrayOutputStream()
        if (!bmp.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, EXTRACT_WEBP_EFFORT, bos)) return null
        return bos.toByteArray().takeIf { it.isNotEmpty() }
    }

    private fun colorSpaceChannels(v: PdfValue?): Int = when (val r = v?.let { resolveValue(it) }) {
        is PdfName -> when (r.name) {
            "/DeviceGray", "/G" -> 1
            "/DeviceRGB", "/RGB" -> 3
            "/DeviceCMYK", "/CMYK" -> 4
            else -> 0
        }
        is PdfArray -> {
            val first = r.items.firstOrNull()?.let { resolveValue(it) } as? PdfName
            when (first?.name) {
                "/ICCBased" -> {
                    // Second element is stream with /N channels
                    val streamRef = r.items.getOrNull(1)
                    val st = when (streamRef) {
                        is PdfRef -> loadStreamObject(streamRef.num, streamRef.gen)
                        else -> null
                    }
                    st?.dict?.intValue("/N") ?: 3
                }
                "/CalRGB", "/DeviceRGB" -> 3
                "/CalGray", "/DeviceGray" -> 1
                "/DeviceCMYK" -> 4
                "/Indexed", "/I" -> 1
                else -> 0
            }
        }
        else -> 0
    }

    private fun undoPngPredictor(data: ByteArray, columns: Int, colors: Int, bits: Int): ByteArray? = PdfRawSamples.undoPngPredictor(data, columns, colors, bits)

    /** Indexed color whose palette is an inline string, so a side reader can decode it. */
    private fun inlineIndexedColor(v: PdfValue?): InlineIndexed? {
        val arr = v as? PdfArray ?: return null
        val name = (arr.items.firstOrNull() as? PdfName)?.name ?: return null
        if (name != "/Indexed" && name != "/I") return null
        val base = arr.items.getOrNull(1) as? PdfName ?: return null
        val baseChannels = when (base.name) {
            "/DeviceGray", "/G" -> 1
            "/DeviceRGB", "/RGB" -> 3
            "/DeviceCMYK", "/CMYK" -> 4
            else -> return null
        }
        val palette = (arr.items.getOrNull(3) as? PdfString)?.bytes ?: return null
        return InlineIndexed(baseChannels, palette)
    }

    /** Indexed palette stored as its own stream. Only used for grid thumbs. */
    private fun indirectIndexedColor(
        v: PdfValue?,
        resolvePayload: ((Int, Int) -> ByteArray?)?,
    ): InlineIndexed? {
        if (resolvePayload == null) return null
        val arr = v as? PdfArray ?: return null
        val name = (arr.items.firstOrNull() as? PdfName)?.name ?: return null
        if (name != "/Indexed" && name != "/I") return null
        val base = arr.items.getOrNull(1) as? PdfName ?: return null
        val baseChannels = when (base.name) {
            "/DeviceGray", "/G" -> 1
            "/DeviceRGB", "/RGB" -> 3
            "/DeviceCMYK", "/CMYK" -> 4
            else -> return null
        }
        val lookup = arr.items.getOrNull(3)
        val palette = when (lookup) {
            is PdfString -> lookup.bytes
            is PdfRef -> resolvePayload(lookup.num, lookup.gen)
            else -> null
        } ?: return null
        if (palette.isEmpty() || palette.size > MAX_GRID_PALETTE_BYTES) return null
        return InlineIndexed(baseChannels, palette)
    }

    private class InlineIndexed(val baseChannels: Int, val palette: ByteArray)

    private fun inflate(data: ByteArray): ByteArray? {
        // PDF Flate is zlib wrapper (Inflater false = zlib)
        val inflater = Inflater(false)
        return try {
            inflater.setInput(data)
            val bos = ByteArrayOutputStream(data.size.coerceAtLeast(4096))
            val buf = ByteArray(8192)
            while (!inflater.finished()) {
                val n = inflater.inflate(buf)
                if (n == 0) {
                    if (inflater.needsInput()) break
                    if (inflater.needsDictionary()) return null
                } else {
                    bos.write(buf, 0, n)
                }
                if (bos.size() > 256 * 1024 * 1024) return null
            }
            bos.toByteArray()
        } catch (_: Throwable) {
            // Retry raw deflate
            runCatching {
                val inf = Inflater(true)
                try {
                    inf.setInput(data)
                    val bos = ByteArrayOutputStream(data.size.coerceAtLeast(4096))
                    val buf = ByteArray(8192)
                    while (!inf.finished()) {
                        val n = inf.inflate(buf)
                        if (n == 0) break
                        bos.write(buf, 0, n)
                        if (bos.size() > 256 * 1024 * 1024) return@runCatching null
                    }
                    bos.toByteArray()
                } finally {
                    inf.end()
                }
            }.getOrNull()
        } finally {
            inflater.end()
        }
    }

    private fun asciiHexDecode(data: ByteArray): ByteArray? {
        val bos = ByteArrayOutputStream(data.size / 2)
        var hi = -1
        for (b in data) {
            val c = b.toInt().toChar()
            if (c == '>') break
            if (c.isWhitespace()) continue
            val v = when (c) {
                in '0'..'9' -> c - '0'
                in 'a'..'f' -> c - 'a' + 10
                in 'A'..'F' -> c - 'A' + 10
                else -> return null
            }
            if (hi < 0) {
                hi = v
            } else {
                bos.write((hi shl 4) or v)
                hi = -1
            }
        }
        if (hi >= 0) bos.write(hi shl 4)
        return bos.toByteArray()
    }

    private fun ascii85Decode(data: ByteArray): ByteArray? {
        val bos = ByteArrayOutputStream(data.size)
        var i = 0
        // skip optional <~
        if (data.size >= 2 && data[0] == '<'.code.toByte() && data[1] == '~'.code.toByte()) i = 2
        val tuple = IntArray(5)
        var tlen = 0
        while (i < data.size) {
            val c = data[i++].toInt().toChar()
            when {
                c == '~' -> break
                c.isWhitespace() -> Unit
                c == 'z' && tlen == 0 -> {
                    bos.write(0)
                    bos.write(0)
                    bos.write(0)
                    bos.write(0)
                }
                c in '!'..'u' -> {
                    tuple[tlen++] = c.code - 33
                    if (tlen == 5) {
                        var v = 0L
                        for (t in 0 until 5) v = v * 85 + tuple[t]
                        bos.write(((v shr 24) and 0xff).toInt())
                        bos.write(((v shr 16) and 0xff).toInt())
                        bos.write(((v shr 8) and 0xff).toInt())
                        bos.write((v and 0xff).toInt())
                        tlen = 0
                    }
                }
                else -> return null
            }
        }
        if (tlen > 1) {
            for (t in tlen until 5) tuple[t] = 84
            var v = 0L
            for (t in 0 until 5) v = v * 85 + tuple[t]
            val outCount = tlen - 1
            if (outCount >= 1) bos.write(((v shr 24) and 0xff).toInt())
            if (outCount >= 2) bos.write(((v shr 16) and 0xff).toInt())
            if (outCount >= 3) bos.write(((v shr 8) and 0xff).toInt())
        }
        return bos.toByteArray()
    }

    // --- xref ---

    private fun findStartXref(): Long? {
        val tailLen = minOf(fileSize, 65536L).toInt()
        val tail = readBytes(fileSize - tailLen, tailLen) ?: return null
        val s = String(tail, Charsets.ISO_8859_1)
        val idx = s.lastIndexOf("startxref")
        if (idx < 0) return null
        val after = s.substring(idx + "startxref".length)
        val num = Regex("""\s*(\d+)""").find(after)?.groupValues?.get(1) ?: return null
        return num.toLongOrNull()
    }

    /**
     * Fallback when [findStartXref] is stale or missing. Scan backward from EOF for a
     * classic `xref` table (`xref` as a word, then a subsection start number).
     */
    private fun scanTailForXref(): Long? {
        val tailLen = minOf(fileSize, 2L * 1024 * 1024).toInt()
        if (tailLen <= 0) return null
        val tailOffset = fileSize - tailLen
        val tail = readBytes(tailOffset, tailLen) ?: return null
        val text = String(tail, Charsets.ISO_8859_1)
        var pos = text.length
        while (pos > 0) {
            val idx = text.lastIndexOf("xref", pos - 1)
            if (idx < 0) break
            val isWordStart = idx == 0 || text[idx - 1].isPdfWs()
            if (isWordStart) {
                var p = idx + 4
                while (p < text.length && text[p].isPdfWs()) p++
                if (p < text.length && text[p].isDigit()) {
                    val candidate = tailOffset + idx
                    if (candidate in 0L until fileSize) return candidate
                }
            }
            pos = idx
        }
        return null
    }

    /** `0000000000 65535 n` at [pos]. Null when the line is not an xref entry. */
    private fun parseClassicXrefEntry(text: String, pos: Int): Triple<Long, Int, Boolean>? {
        if (pos + 18 > text.length) return null
        var offset = 0L
        for (i in 0 until 10) {
            val c = text[pos + i]
            if (c !in '0'..'9') return null
            offset = offset * 10 + (c.code - '0'.code)
        }
        if (!text[pos + 10].isPdfWs()) return null
        var gen = 0
        for (i in 11 until 16) {
            val c = text[pos + i]
            if (c !in '0'..'9') return null
            gen = gen * 10 + (c.code - '0'.code)
        }
        if (!text[pos + 16].isPdfWs()) return null
        val flag = text[pos + 17]
        if (flag != 'n' && flag != 'f') return null
        return Triple(offset, gen, flag == 'f')
    }

    /**
     * Follow `/Prev` in a loop. Recursing once per incremental section kept a
     * multi-megabyte xref chunk live on every frame and died at [MAX_XREF_SECTIONS].
     */
    private fun loadXref(start: Long): Boolean {
        var next: Long? = start
        while (next != null) {
            val at = next
            next = null
            if (at < 0L || at >= fileSize) break
            if (!visitedXrefOffsets.add(at)) break
            if (visitedXrefOffsets.size > MAX_XREF_SECTIONS) break
            var section = readXrefSection(at)
            if (!section.parsed) {
                val shifted = shiftedOffset(at)
                if (shifted != null &&
                    visitedXrefOffsets.add(shifted) &&
                    visitedXrefOffsets.size <= MAX_XREF_SECTIONS
                ) {
                    section = readXrefSection(shifted)
                }
            }
            if (!section.parsed) break
            val prev = section.prev
            if (prev != null && prev > 0L && prev != at) next = prev
        }
        return rootRef != null
    }

    private fun readXrefSection(offset: Long): XrefSection {
        val peek = readBytes(offset, minOf(64, (fileSize - offset).toInt()))
            ?: return XrefSection(parsed = false, prev = null)
        val peekStr = String(peek, Charsets.ISO_8859_1).trimStart()
        return if (peekStr.startsWith("xref")) {
            loadClassicXref(offset)
        } else {
            loadXrefStream(offset)
        }
    }

    private fun loadClassicXref(offset: Long): XrefSection {
        // Read a generous chunk for xref + trailer
        val chunkSize = minOf(fileSize - offset, 2L * 1024 * 1024).toInt().coerceAtLeast(256)
        val data = readBytes(offset, chunkSize) ?: return XrefSection(parsed = false, prev = null)
        val text = String(data, Charsets.ISO_8859_1)
        if (!text.startsWith("xref")) return XrefSection(parsed = false, prev = null)
        var pos = 4
        fun skipWs() {
            while (pos < text.length && text[pos].isPdfWs()) pos++
        }
        while (true) {
            skipWs()
            if (pos >= text.length) break
            if (text.startsWith("trailer", pos)) break
            // subsection: start count. Parsed in place — a Regex per line made open O(pages).
            if (!text[pos].isDigit()) break
            var start = 0
            while (pos < text.length && text[pos].isDigit()) {
                start = start * 10 + (text[pos].code - '0'.code)
                pos++
            }
            skipWs()
            if (pos >= text.length || !text[pos].isDigit()) break
            var count = 0
            while (pos < text.length && text[pos].isDigit()) {
                count = count * 10 + (text[pos].code - '0'.code)
                pos++
            }
            skipWs()
            for (i in 0 until count) {
                // 20-byte lines typical: 10 offset, 5 gen, n/f
                val entry = parseClassicXrefEntry(text, pos)
                if (entry != null && !entry.third) {
                    // Newest xref section is loaded first. Older /Prev sections
                    // must fill gaps, never overwrite revisions from the head.
                    xref.putIfAbsent(start + i, XRefEntry(entry.first, entry.second, free = false))
                }
                val nl = text.indexOf('\n', pos)
                pos = if (nl < 0) text.length else nl + 1
            }
        }
        val tIdx = text.indexOf("trailer")
        if (tIdx < 0) return XrefSection(parsed = false, prev = null)
        val dictStart = text.indexOf("<<", tIdx)
        if (dictStart < 0) return XrefSection(parsed = false, prev = null)
        val (trailer, _) = parseDict(data, dictStart) ?: return XrefSection(parsed = false, prev = null)
        noteTrailer(trailer)
        // Hybrid-reference PDFs keep compressed-object entries in a supplemental
        // xref stream referenced by the classic trailer.
        val xrefStream = trailer.intValue("/XRefStm")?.toLong()
        if (xrefStream != null && xrefStream > 0L && xrefStream != offset) {
            loadXref(xrefStream)
        }
        val prev = trailer.intValue("/Prev")?.toLong()
            ?: (trailer["/Prev"] as? PdfNumber)?.value?.toLong()
        return XrefSection(parsed = true, prev = prev)
    }

    private fun loadXrefStream(offset: Long): XrefSection {
        val failed = XrefSection(parsed = false, prev = null)
        val stream = run {
            val raw = readObjectBytes(offset) ?: return failed
            val text = String(raw, Charsets.ISO_8859_1)
            val om = Regex("""(\d+)\s+(\d+)\s+obj""").find(text) ?: return failed
            val num = om.groupValues[1].toInt()
            val gen = om.groupValues[2].toInt()
            parseStreamAt(raw, num, gen)
        } ?: return failed
        val dict = stream.dict
        // Prefer the most recent trailer Root (load older /Prev after this).
        noteTrailer(dict)
        val size = dict.intValue("/Size") ?: return failed
        val wArr = dict["/W"] as? PdfArray ?: return failed
        val w = wArr.items.mapNotNull { (it as? PdfNumber)?.value?.toInt() }
        if (w.size < 3) return failed
        val (w1, w2, w3) = Triple(w[0], w[1], w[2])
        val indexArr = (dict["/Index"] as? PdfArray)?.items
            ?.mapNotNull { (it as? PdfNumber)?.value?.toInt() }
            ?: listOf(0, size)
        var data = stream.data
        // Deflate if needed
        val filters = filterNames(dict["/Filter"])
        for (f in filters) {
            data = when (f) {
                "/FlateDecode", "/Fl" -> inflate(data) ?: return failed
                else -> return failed
            }
        }
        // Corel / many PDF 1.5+ producers: xref stream uses PNG predictor (Predictor 10–15).
        // Without this, every object offset is garbage → 0 page images (NoImages).
        data = applyStreamPredictor(dict, data) ?: return failed
        val entrySize = w1 + w2 + w3
        if (entrySize <= 0) return failed
        var di = 0
        var ii = 0
        var type1 = 0
        var type2 = 0
        while (ii + 1 < indexArr.size) {
            val start = indexArr[ii]
            val count = indexArr[ii + 1]
            ii += 2
            for (n in 0 until count) {
                if (di + entrySize > data.size) break
                fun readField(width: Int, at: Int): Long {
                    if (width == 0) return 0L
                    var v = 0L
                    for (b in 0 until width) {
                        v = (v shl 8) or (data[at + b].toLong() and 0xff)
                    }
                    return v
                }
                val type = if (w1 == 0) 1L else readField(w1, di)
                val f2 = readField(w2, di + w1)
                val f3 = readField(w3, di + w1 + w2)
                val objNum = start + n
                when (type.toInt()) {
                    0 -> Unit // free
                    1 -> {
                        xref.putIfAbsent(
                            objNum,
                            XRefEntry(offset = f2, gen = f3.toInt(), free = false),
                        )
                        type1++
                    }
                    2 -> {
                        // object stream: f2 = stream obj, f3 = index — mark special
                        xref.putIfAbsent(
                            objNum,
                            XRefEntry(offset = 0L, gen = f3.toInt(), free = false),
                        )
                        // Store stream obj in high bits via side map
                        objStreamOf.putIfAbsent(objNum, f2.toInt())
                        type2++
                    }
                }
                di += entrySize
            }
        }
        logcat("PdfImage") {
            "xref stream @ $offset size=$size W=$w entries=${type1 + type2} " +
                "type1=$type1 type2=$type2 root=$rootRef"
        }
        val prev = dict.intValue("/Prev")?.toLong()
        return XrefSection(parsed = true, prev = prev)
    }

    /**
     * Undo PNG / TIFF predictors from stream DecodeParms after filter decode.
     * Required for many xref streams (e.g. Corel PDF Engine: Predictor 12, Columns = sum(W)).
     */
    private fun applyStreamPredictor(dict: PdfDict, data: ByteArray): ByteArray? {
        val params = dict["/DecodeParms"]?.let { resolveValue(it) } as? PdfDict
            ?: (dict["/DecodeParms"] as? PdfArray)?.items?.lastOrNull()?.let { resolveValue(it) } as? PdfDict
            ?: return data
        val predictor = params.intValue("/Predictor") ?: 1
        if (predictor <= 1) return data
        val columns = params.intValue("/Columns") ?: return data
        val colors = params.intValue("/Colors") ?: 1
        val bits = params.intValue("/BitsPerComponent") ?: 8
        return when {
            predictor >= 10 -> undoPngPredictor(data, columns, colors, bits)
            // TIFF predictor 2 (horizontal differencing) — uncommon on xref; skip for now
            predictor == 2 -> data
            else -> data
        }
    }

    private val objStreamOf = HashMap<Int, Int>() // objNum → object stream number

    // --- object resolve ---

    private fun resolve(ref: PdfRef): PdfValue? {
        if (xref.isEmpty()) {
            bootstrap()
        }
        val key = ref.num
        objCache[key.toLong()]?.let { return it }
        val entry = xref[ref.num]
        if (entry != null && !entry.free && entry.offset > 0L) {
            var v = readObjectBytes(entry.offset, includeStreamData = false)
                ?.let { parseObjectBody(it, ref.num, ref.gen, entry.offset) }
            if (v == null) {
                val candidate = shiftedOffset(entry.offset)
                if (candidate != null) {
                    v = readObjectBytes(candidate, includeStreamData = false)
                        ?.let { parseObjectBody(it, ref.num, ref.gen, candidate) }
                    if (v != null) {
                        xref[ref.num] = entry.copy(offset = candidate)
                    }
                }
            }
            if (v != null) {
                objCache[key.toLong()] = v
                return v
            }
        }
        // Object stream member
        val streamObjNum = objStreamOf[ref.num] ?: return null
        return loadObjFromObjStream(streamObjNum, ref.num)
    }

    private fun resolveValue(v: PdfValue): PdfValue? = when (v) {
        is PdfRef -> resolve(v)
        else -> v
    }

    private fun loadObjFromObjStream(streamObjNum: Int, targetNum: Int): PdfValue? {
        val st = loadStreamObject(streamObjNum, 0) ?: return null
        var data = st.data
        for (f in filterNames(st.dict["/Filter"])) {
            data = when (f) {
                "/FlateDecode", "/Fl" -> inflate(data) ?: return null
                else -> return null
            }
        }
        val n = st.dict.intValue("/N") ?: return null
        val first = st.dict.intValue("/First") ?: return null
        if (first < 0 || first > data.size) return null
        val header = String(data, 0, first, Charsets.ISO_8859_1)
        val pairs = Regex("""(\d+)\s+(\d+)""").findAll(header).map {
            it.groupValues[1].toInt() to it.groupValues[2].toInt()
        }.toList()
        if (pairs.size < n) return null
        val idx = pairs.indexOfFirst { it.first == targetNum }
        if (idx < 0) return null
        val off = first + pairs[idx].second
        val end = if (idx + 1 < pairs.size) first + pairs[idx + 1].second else data.size
        if (off < 0 || end > data.size || off >= end) return null
        val slice = data.copyOfRange(off, end)
        // Strings inside an object stream are encrypted with the stream's number.
        val (value, _) = withStringCrypt(streamObjNum, 0) {
            parseValue(slice, 0)
        } ?: return null
        objCache[targetNum.toLong()] = value
        if (value is PdfDict) {
            value.objNum = targetNum
            value.gen = 0
        }
        return value
    }

    private fun parseObjectBody(
        raw: ByteArray,
        objNum: Int,
        gen: Int,
        objectOffset: Long = -1L,
    ): PdfValue? = withStringCrypt(objNum, gen) {
        parseObjectBodyEncrypted(raw, objNum, gen, objectOffset)
    }

    private fun parseObjectBodyEncrypted(
        raw: ByteArray,
        objNum: Int,
        gen: Int,
        objectOffset: Long = -1L,
    ): PdfValue? {
        val text = String(raw, Charsets.ISO_8859_1)
        val headerEnd = objHeaderEnd(text, objNum, gen)
        if (headerEnd < 0) return null
        var i = headerEnd
        // skip ws
        while (i < raw.size && raw[i].toInt().toChar().isPdfWs()) i++
        // stream?
        if (i + 6 < raw.size) {
            val maybe = String(raw, i, minOf(15, raw.size - i), Charsets.ISO_8859_1)
            // dict then stream
            if (raw[i] == '<'.code.toByte() && i + 1 < raw.size && raw[i + 1] == '<'.code.toByte()) {
                val (dict, dictEnd) = parseDict(raw, i) ?: return null
                dict.objNum = objNum
                dict.gen = gen
                var j = dictEnd
                while (j < raw.size && raw[j].toInt().toChar().isPdfWs()) j++
                if (j + 6 <= raw.size && String(raw, j, 6, Charsets.ISO_8859_1) == "stream") {
                    var payload = j + 6
                    if (payload < raw.size && raw[payload] == '\r'.code.toByte()) {
                        payload++
                        if (payload < raw.size && raw[payload] == '\n'.code.toByte()) payload++
                    } else if (payload < raw.size && raw[payload] == '\n'.code.toByte()) {
                        payload++
                    }
                    if (objectOffset >= 0L) {
                        streamDataOffsets[objNum] = objectOffset + payload
                    }
                    // Keep as dict (stream body loaded on demand)
                    objCache[objNum.toLong()] = dict
                    return dict
                }
                objCache[objNum.toLong()] = dict
                return dict
            }
        }
        val (value, _) = parseValue(raw, i) ?: return null
        if (value is PdfDict) {
            value.objNum = objNum
            value.gen = gen
        }
        return value
    }

    private fun readObjectBytes(
        offset: Long,
        includeStreamData: Boolean = true,
    ): ByteArray? {
        // Small header probe first — never jump 1 MiB → 16 MiB on every object.
        val probeCap = minOf(fileSize - offset, 16L * 1024L).toInt().coerceAtLeast(64)
        var data = readBytes(offset, probeCap) ?: return null
        val s = String(data, Charsets.ISO_8859_1)

        // Stream with known /Length: one exact-sized read (dict + stream keyword + body).
        val lenMatch = directLength.find(s)
        if (lenMatch != null) {
            if (!includeStreamData) return data
            val len = lenMatch.groupValues[1].toLong()
            // Object header + dict + "stream\n" + body + "\nendstream" slack
            val need = boundedReadLength(offset, len, 8192L) ?: return data
            if (need > data.size) {
                data = readBytes(offset, need, requireFull = true) ?: return null
            }
            return data
        }

        // Non-stream or indirect Length: grow once to find endobj (cap 256 KiB).
        if ("endobj" !in s && (includeStreamData || "stream" !in s) &&
            probeCap.toLong() < fileSize - offset
        ) {
            val bigger = minOf(fileSize - offset, 256L * 1024L).toInt()
            if (bigger > data.size) {
                data = readBytes(offset, bigger) ?: data
            }
        }
        if (!includeStreamData) return data
        // Indirect /Length N 0 R — resolve and re-read exact once.
        // Dict sits at the start, so the first probe is enough unless we grew past it.
        val lengthText = if (data.size == s.length) s else String(data, Charsets.ISO_8859_1)
        val indLen = indirectLength.find(lengthText)
        if (indLen != null) {
            val objN = indLen.groupValues[1].toIntOrNull()
            if (objN != null) {
                val len = (resolve(PdfRef(objN, indLen.groupValues[2].toIntOrNull() ?: 0)) as? PdfNumber)
                    ?.value?.toLong()
                if (len != null && len > 0L) {
                    val need = boundedReadLength(offset, len, 8192L) ?: return data
                    if (need > data.size) {
                        data = readBytes(offset, need, requireFull = true) ?: return null
                    }
                }
            }
        }
        return data
    }

    private fun boundedReadLength(offset: Long, payloadLength: Long, slack: Long): Int? {
        if (offset < 0L || offset >= fileSize || payloadLength < 0L) return null
        if (payloadLength > MAX_IMAGE_STREAM_BYTES) return null
        val requested = if (payloadLength > Long.MAX_VALUE - slack) Long.MAX_VALUE else payloadLength + slack
        return minOf(requested, fileSize - offset, Int.MAX_VALUE.toLong()).toInt()
            .takeIf { it > 0 }
    }

    private fun resolveLength(v: PdfValue?): Long? = when (val r = v?.let { resolveValue(it) }) {
        is PdfNumber -> r.value.toLong()
        is PdfRef -> (resolve(r) as? PdfNumber)?.value?.toLong()
        else -> null
    }

    // --- tokenizer / values ---

    private fun parseDict(data: ByteArray, start: Int): Pair<PdfDict, Int>? {
        if (start + 1 >= data.size || data[start] != '<'.code.toByte() || data[start + 1] != '<'.code.toByte()) {
            return null
        }
        var i = start + 2
        val map = LinkedHashMap<String, PdfValue>()
        while (i < data.size) {
            while (i < data.size && data[i].toInt().toChar().isPdfWs()) i++
            if (i + 1 < data.size && data[i] == '>'.code.toByte() && data[i + 1] == '>'.code.toByte()) {
                return PdfDict(map) to i + 2
            }
            val (key, keyEnd) = parseValue(data, i) ?: return null
            if (key !is PdfName) return null
            i = keyEnd
            while (i < data.size && data[i].toInt().toChar().isPdfWs()) i++
            val (value, valEnd) = parseValue(data, i) ?: return null
            map[key.name] = value
            i = valEnd
        }
        return null
    }

    private fun parseValue(data: ByteArray, start: Int): Pair<PdfValue, Int>? {
        var i = start
        while (i < data.size && data[i].toInt().toChar().isPdfWs()) i++
        if (i >= data.size) return null
        val c = data[i].toInt().toChar()
        return when {
            c == '/' -> {
                i++
                val sb = StringBuilder("/")
                while (i < data.size) {
                    val ch = data[i].toInt().toChar()
                    if (ch.isPdfWs() || ch == '/' || ch == '%' || ch == '(' || ch == ')' ||
                        ch == '<' || ch == '>' || ch == '[' || ch == ']' || ch == '{' || ch == '}'
                    ) {
                        break
                    }
                    // #HH escapes
                    if (ch == '#' && i + 2 < data.size) {
                        val h = String(data, i + 1, 2, Charsets.ISO_8859_1)
                        val v = h.toIntOrNull(16)
                        if (v != null) {
                            sb.append(v.toChar())
                            i += 3
                            continue
                        }
                    }
                    sb.append(ch)
                    i++
                }
                PdfName(sb.toString()) to i
            }
            c == '(' -> {
                i++
                val bos = ByteArrayOutputStream()
                var depth = 1
                while (i < data.size && depth > 0) {
                    val ch = data[i]
                    when {
                        ch == '\\'.code.toByte() && i + 1 < data.size -> {
                            i++
                            when (val e = data[i].toInt().toChar()) {
                                'n' -> bos.write('\n'.code)
                                'r' -> bos.write('\r'.code)
                                't' -> bos.write('\t'.code)
                                'b' -> bos.write('\b'.code)
                                'f' -> bos.write(0x0c)
                                '(', ')', '\\' -> bos.write(e.code)
                                // \<EOL> continues the string. The break is not a data byte.
                                '\r', '\n' -> {
                                    if (e == '\r' && i + 1 < data.size && data[i + 1] == '\n'.code.toByte()) {
                                        i++
                                    }
                                }
                                in '0'..'7' -> {
                                    var v = e - '0'
                                    var n = 1
                                    while (n < 3 && i + 1 < data.size) {
                                        val d = data[i + 1].toInt().toChar()
                                        if (d !in '0'..'7') break
                                        i++
                                        v = v * 8 + (d - '0')
                                        n++
                                    }
                                    bos.write(v and 0xff)
                                }
                                else -> bos.write(e.code)
                            }
                            i++
                        }
                        ch == '('.code.toByte() -> {
                            depth++
                            bos.write('('.code)
                            i++
                        }
                        ch == ')'.code.toByte() -> {
                            depth--
                            if (depth > 0) bos.write(')'.code)
                            i++
                        }
                        else -> {
                            bos.write(ch.toInt())
                            i++
                        }
                    }
                }
                finishString(bos.toByteArray()) to i
            }
            c == '<' -> {
                if (i + 1 < data.size && data[i + 1] == '<'.code.toByte()) {
                    parseDict(data, i)
                } else {
                    // hex string
                    i++
                    val bos = ByteArrayOutputStream()
                    var hi = -1
                    while (i < data.size) {
                        val ch = data[i].toInt().toChar()
                        if (ch == '>') {
                            i++
                            break
                        }
                        if (ch.isWhitespace()) {
                            i++
                            continue
                        }
                        val v = when (ch) {
                            in '0'..'9' -> ch - '0'
                            in 'a'..'f' -> ch - 'a' + 10
                            in 'A'..'F' -> ch - 'A' + 10
                            else -> break
                        }
                        if (hi < 0) {
                            hi = v
                        } else {
                            bos.write((hi shl 4) or v)
                            hi = -1
                        }
                        i++
                    }
                    if (hi >= 0) bos.write(hi shl 4)
                    finishString(bos.toByteArray()) to i
                }
            }
            c == '[' -> {
                i++
                val items = ArrayList<PdfValue>()
                while (i < data.size) {
                    while (i < data.size && data[i].toInt().toChar().isPdfWs()) i++
                    if (i < data.size && data[i] == ']'.code.toByte()) {
                        i++
                        break
                    }
                    val (v, end) = parseValue(data, i) ?: break
                    items += v
                    i = end
                }
                PdfArray(items) to i
            }
            c == '%' -> {
                while (i < data.size && data[i] != '\n'.code.toByte() && data[i] != '\r'.code.toByte()) i++
                parseValue(data, i)
            }
            c == 't' && matchWord(data, i, "true") -> PdfBool(true) to i + 4
            c == 'f' && matchWord(data, i, "false") -> PdfBool(false) to i + 5
            c == 'n' && matchWord(data, i, "null") -> PdfNull to i + 4
            c == '+' || c == '-' || c == '.' || c.isDigit() -> {
                val startNum = i
                if (c == '+' || c == '-') i++
                while (i < data.size && data[i].toInt().toChar().isDigit()) i++
                if (i < data.size && data[i] == '.'.code.toByte()) {
                    i++
                    while (i < data.size && data[i].toInt().toChar().isDigit()) i++
                }
                // Could be "12 0 R"
                val numStr = String(data, startNum, i - startNum, Charsets.ISO_8859_1)
                var j = i
                while (j < data.size && data[j].toInt().toChar().isPdfWs()) j++
                if (j < data.size && data[j].toInt().toChar().isDigit()) {
                    val genStart = j
                    while (j < data.size && data[j].toInt().toChar().isDigit()) j++
                    var k = j
                    while (k < data.size && data[k].toInt().toChar().isPdfWs()) k++
                    if (k < data.size && data[k] == 'R'.code.toByte()) {
                        val gen = String(data, genStart, j - genStart, Charsets.ISO_8859_1).toIntOrNull()
                        val obj = numStr.toIntOrNull()
                        if (obj != null && gen != null) {
                            return PdfRef(obj, gen) to k + 1
                        }
                    }
                }
                val d = numStr.toDoubleOrNull() ?: return null
                PdfNumber(d) to i
            }
            else -> null
        }
    }

    private fun matchWord(data: ByteArray, i: Int, word: String): Boolean {
        if (i + word.length > data.size) return false
        for (k in word.indices) {
            if (data[i + k].toInt().toChar() != word[k]) return false
        }
        val after = i + word.length
        if (after < data.size) {
            val ch = data[after].toInt().toChar()
            if (ch.isLetterOrDigit()) return false
        }
        return true
    }

    private fun readBytes(
        offset: Long,
        len: Int,
        requireFull: Boolean = false,
    ): ByteArray? {
        if (len <= 0 || offset < 0 || offset >= fileSize) return null
        val n = minOf(len.toLong(), fileSize - offset).toInt()
        val buf = ByteArray(n)
        var got = 0
        var calls = 0
        var ioFails = 0
        var lastIo: IOException? = null
        // Image streams are often tens of MiB. FUSE/SMB adapters return 64–128 KiB
        // per call, so a hard cap of 8 would abort a full-page JPEG mid-payload.
        val maxCalls = if (requireFull) {
            maxOf(MAX_READ_CALLS, (n + SHORT_READ_BYTES - 1) / SHORT_READ_BYTES + MAX_READ_CALLS)
        } else {
            MAX_READ_CALLS
        }
        while (got < n && calls++ < maxCalls) {
            val r = try {
                source.readAt(offset + got, buf, got, n - got)
            } catch (e: IOException) {
                lastIo = e
                if (++ioFails >= IO_FAIL_RETRIES) throw e
                continue
            }
            lastIo = null
            ioFails = 0
            if (r <= 0) break
            // Broken adapters must not advance beyond the requested destination range.
            if (r > n - got) return null
            got += r
        }
        return if (got == n) {
            buf
        } else if (got > 0 && !requireFull) {
            buf.copyOf(got)
        } else {
            lastIo?.let { throw it }
            null
        }
    }

    private companion object {
        const val MAX_READ_CALLS = 8
        const val SHORT_READ_BYTES = 64 * 1024
        const val IO_FAIL_RETRIES = 3

        // A file saved incrementally once per edit can chain well past a hundred
        // xref sections. The visited set already stops cycles.
        const val MAX_XREF_SECTIONS = 2048
        const val MAX_OUTLINE_DEPTH = 48
        const val MAX_OUTLINE_ENTRIES = 8000
        const val MAX_COVER_SCAN_PAGES = 16
        const val MAX_PAGES = 100_000
        const val MAX_STREAM_HEADER_BYTES = 32 * 1024L
        const val MAX_IMAGE_STREAM_BYTES = 256L * 1024L * 1024L

        /** Bitmap lossless-WebP effort. Higher = smaller + slower extract. */
        const val EXTRACT_WEBP_EFFORT = 75

        /** Indirect indexed palettes above this are not grid-thumb material. */
        const val MAX_GRID_PALETTE_BYTES = 64 * 1024
    }
}

// --- PDF value model ---

internal sealed interface PdfValue

internal data class PdfName(val name: String) : PdfValue // includes leading /
internal data class PdfNumber(val value: Double) : PdfValue
internal data class PdfString(val bytes: ByteArray) : PdfValue
internal data class PdfBool(val value: Boolean) : PdfValue
internal data object PdfNull : PdfValue
internal data class PdfRef(val num: Int, val gen: Int) : PdfValue
internal data class PdfArray(val items: List<PdfValue>) : PdfValue
internal class PdfDict(
    val map: MutableMap<String, PdfValue> = LinkedHashMap(),
) : PdfValue {
    var objNum: Int? = null
    var gen: Int = 0
    operator fun get(key: String): PdfValue? = map[key]
    fun intValue(key: String): Int? = (map[key] as? PdfNumber)?.value?.toInt()
}

private fun Char.isPdfWs(): Boolean = this == ' ' || this == '\t' || this == '\n' || this == '\r' || this == '\u0000' || this == '\u000c'

internal enum class PdfContentKind { Vector, Image }

internal data class PdfTocEntry(
    val title: String,
    val pageIndex: Int,
    val depth: Int,
)

/** File name as the first TOC row (page 0). Empty outline becomes name then 2, 3, … */
internal fun pdfTocWithFileName(
    fileName: String,
    chapters: List<PdfTocEntry>,
    pageCount: Int,
): List<PdfTocEntry> {
    val name = fileName.substringAfterLast('/').substringAfterLast('\\').trim()
    val body = if (chapters.isNotEmpty()) {
        chapters
    } else {
        List(pageCount.coerceAtLeast(0)) { index ->
            PdfTocEntry(title = "${index + 1}", pageIndex = index, depth = 0)
        }
    }
    if (name.isEmpty()) return body
    val first = body.firstOrNull()
    val skipFirst = first != null &&
        first.pageIndex == 0 &&
        (first.title == name || (chapters.isEmpty() && first.title == "1"))
    val rest = if (skipFirst) body.drop(1) else body
    return listOf(PdfTocEntry(name, 0, 0)) + rest
}

/**
 * @return chapters, an empty list when the file has no outline, or null when the
 * walk was stopped or failed. Null must not be stored as a TOC cache hit.
 */
internal fun readPdfChapters(
    source: ArchiveByteSource,
    size: Long,
    pageCount: Int = -1,
    stillWanted: () -> Boolean = { true },
): List<PdfTocEntry>? = runCatching {
    if (!stillWanted()) {
        null
    } else {
        PdfParser(source, size).readOutlines(pageCount, stillWanted)
    }
}.getOrNull()

internal data class PdfFrontSample(
    val scannedPages: Int = 0,
    val fullPageImages: Int = 0,
    val pagesWithoutImage: Int = 0,
    val declaredPageCount: Int = -1,
)

internal fun PdfFrontSample.toKind(): PdfContentKind {
    if (scannedPages <= 0 || fullPageImages != scannedPages) return PdfContentKind.Vector
    val sampledEnough = scannedPages >= 8 ||
        (declaredPageCount > 0 && scannedPages >= declaredPageCount)
    return if (sampledEnough) PdfContentKind.Image else PdfContentKind.Vector
}

/** Embedded image covers the page at scan/comic resolution (not a small figure). */
internal fun isFullPageScan(imgW: Int, imgH: Int, pageWpts: Float, pageHpts: Float): Boolean {
    if (imgW < 600 || imgH < 600) return false
    if (pageWpts >= 50f && pageHpts >= 50f) {
        val dpiX = imgW * 72f / pageWpts
        val dpiY = imgH * 72f / pageHpts
        val imgAspect = imgW.toFloat() / imgH.coerceAtLeast(1)
        val pageAspect = pageWpts / pageHpts
        val aspectOk = kotlin.math.abs(imgAspect - pageAspect) / pageAspect < 0.25f
        if (aspectOk && dpiX >= 100f && dpiY >= 100f) return true
    }
    return minOf(imgW, imgH) >= 1000 && maxOf(imgW, imgH) >= 1400
}
