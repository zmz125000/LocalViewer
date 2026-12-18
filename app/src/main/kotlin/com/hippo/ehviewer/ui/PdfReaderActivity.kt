package com.hippo.ehviewer.ui

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.text.TextPaint
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.NavigateNext
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.ehviewer.core.i18n.R
import com.ehviewer.core.ui.util.rememberSystemUiController
import com.ehviewer.core.ui.util.thenIf
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.coil.isBasicSdrForCrop
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.gallery.MobiSpanPageLoader
import com.hippo.ehviewer.gallery.NavigationKind
import com.hippo.ehviewer.gallery.Page
import com.hippo.ehviewer.gallery.PageLoader
import com.hippo.ehviewer.gallery.PdfRamPageLoader
import com.hippo.ehviewer.gallery.ReaderNavigation
import com.hippo.ehviewer.image.detectBorder
import com.hippo.ehviewer.image.hdr.ReaderToneMapper
import com.hippo.ehviewer.library.ArchiveByteSource
import com.hippo.ehviewer.library.BlockCacheArchiveByteSource
import com.hippo.ehviewer.library.BrowseThumbComposeJobs
import com.hippo.ehviewer.library.DocumentExtractCache
import com.hippo.ehviewer.library.EbookBodyCache
import com.hippo.ehviewer.library.GallerySiblingNavigator
import com.hippo.ehviewer.library.OriginDiskCache
import com.hippo.ehviewer.library.PdfTocCache
import com.hippo.ehviewer.library.PfdArchiveByteSource
import com.hippo.ehviewer.library.ReaderPageThumb
import com.hippo.ehviewer.library.ZipPaths
import com.hippo.ehviewer.library.document.BrokenPdfXref
import com.hippo.ehviewer.library.document.EbookChapter
import com.hippo.ehviewer.library.document.EbookEngine
import com.hippo.ehviewer.library.document.EbookImages
import com.hippo.ehviewer.library.document.EbookLine
import com.hippo.ehviewer.library.document.EbookMarks
import com.hippo.ehviewer.library.document.EbookPage
import com.hippo.ehviewer.library.document.EbookPaginator
import com.hippo.ehviewer.library.document.EbookParse
import com.hippo.ehviewer.library.document.EbookResources
import com.hippo.ehviewer.library.document.EbookStyle
import com.hippo.ehviewer.library.document.MobiText
import com.hippo.ehviewer.library.document.PdfContentKind
import com.hippo.ehviewer.library.document.PdfImageEngine
import com.hippo.ehviewer.library.document.PdfTocEntry
import com.hippo.ehviewer.library.document.TextCharset
import com.hippo.ehviewer.library.document.ebookDisplayFontSize
import com.hippo.ehviewer.library.document.ebookDisplayedPageWidthDp
import com.hippo.ehviewer.library.document.ebookTextPageAspect
import com.hippo.ehviewer.library.document.pdfTocWithFileName
import com.hippo.ehviewer.library.document.pdfXrefLoadable
import com.hippo.ehviewer.library.document.readPdfChapters
import com.hippo.ehviewer.library.isEbookFileName
import com.hippo.ehviewer.library.isMobiContainerFileName
import com.hippo.ehviewer.library.openLocalArchiveByteSource
import com.hippo.ehviewer.provider.StreamDocumentProvider
import com.hippo.ehviewer.provider.StreamDocumentRegistry
import com.hippo.ehviewer.ui.main.GalleryGridDefaults
import com.hippo.ehviewer.ui.reader.EInkRefreshOverlay
import com.hippo.ehviewer.ui.reader.GalleryDoubleTap
import com.hippo.ehviewer.ui.reader.KeepScreenOnMode
import com.hippo.ehviewer.ui.reader.NavigationOverlay
import com.hippo.ehviewer.ui.reader.PagerItem
import com.hippo.ehviewer.ui.reader.PendingReaderOpen
import com.hippo.ehviewer.ui.reader.ReaderFilterOverlay
import com.hippo.ehviewer.ui.reader.ReaderScreenArgs
import com.hippo.ehviewer.ui.reader.ReaderTaps
import com.hippo.ehviewer.ui.reader.SCROLL_FRACTION
import com.hippo.ehviewer.ui.reader.SettingsPager
import com.hippo.ehviewer.ui.reader.TwoFingerDoubleTapAction
import com.hippo.ehviewer.ui.reader.WEBTOON_HORIZONTAL_CACHE_FRACTION
import com.hippo.ehviewer.ui.reader.applyPagerContentAlignment
import com.hippo.ehviewer.ui.reader.dualFirstPageIndex
import com.hippo.ehviewer.ui.reader.dualLeftRight
import com.hippo.ehviewer.ui.reader.dualPageActive
import com.hippo.ehviewer.ui.reader.dualSpreadCount
import com.hippo.ehviewer.ui.reader.dualSpreadIndex
import com.hippo.ehviewer.ui.reader.fromPreferences
import com.hippo.ehviewer.ui.reader.insideSpreadSize
import com.hippo.ehviewer.ui.reader.isPagerDual
import com.hippo.ehviewer.ui.reader.isWebtoonDualMode
import com.hippo.ehviewer.ui.reader.isWebtoonHorizontalMode
import com.hippo.ehviewer.ui.reader.keyEventHandler
import com.hippo.ehviewer.ui.reader.readerDrawScaleProvider
import com.hippo.ehviewer.ui.reader.readerFastTaps
import com.hippo.ehviewer.ui.reader.readerKeepScreenOn
import com.hippo.ehviewer.ui.reader.readerMouseWheelList
import com.hippo.ehviewer.ui.reader.readerMouseWheelPages
import com.hippo.ehviewer.ui.reader.readerPdfCacheKey
import com.hippo.ehviewer.ui.reader.readerPhotoGridSheetMaxWidth
import com.hippo.ehviewer.ui.reader.readerSettingsSheetBox
import com.hippo.ehviewer.ui.reader.readerSheetBox
import com.hippo.ehviewer.ui.reader.readerTapPolicy
import com.hippo.ehviewer.ui.reader.readerTwoFingerDoubleTap
import com.hippo.ehviewer.ui.reader.readerZoomable
import com.hippo.ehviewer.ui.reader.rememberComicColorFilter
import com.hippo.ehviewer.ui.reader.rememberPressHoldZoom
import com.hippo.ehviewer.ui.reader.rememberReaderTaps
import com.hippo.ehviewer.ui.reader.scrollDown
import com.hippo.ehviewer.ui.reader.scrollLeft
import com.hippo.ehviewer.ui.reader.scrollRight
import com.hippo.ehviewer.ui.reader.scrollUp
import com.hippo.ehviewer.ui.reader.webtoonReadingIndex
import com.hippo.ehviewer.ui.theme.SOLARIZED_DARK_BACKGROUND
import com.hippo.ehviewer.ui.theme.SOLARIZED_DARK_FOREGROUND
import com.hippo.ehviewer.ui.theme.SOLARIZED_LIGHT_BACKGROUND
import com.hippo.ehviewer.ui.theme.SOLARIZED_LIGHT_FOREGROUND
import com.hippo.ehviewer.ui.tools.DialogState
import com.hippo.ehviewer.ui.tools.dialog
import eu.kanade.tachiyomi.ui.reader.PageIndicatorText
import eu.kanade.tachiyomi.ui.reader.ReaderAppBars
import eu.kanade.tachiyomi.ui.reader.collapseReaderPlayerOnOutsideInput
import eu.kanade.tachiyomi.ui.reader.setting.ReadingModeType
import eu.kanade.tachiyomi.ui.reader.setting.TappingInvertMode
import eu.kanade.tachiyomi.ui.reader.viewer.ViewerNavigation
import eu.kanade.tachiyomi.ui.reader.viewer.ViewerNavigation.NavigationRegion
import eu.kanade.tachiyomi.ui.reader.viewer.getAction
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import me.saket.telephoto.zoomable.EnabledZoomGestures
import me.saket.telephoto.zoomable.OverzoomEffect
import me.saket.telephoto.zoomable.ZoomLimit
import me.saket.telephoto.zoomable.ZoomSpec
import me.saket.telephoto.zoomable.ZoomableContentLocation
import me.saket.telephoto.zoomable.ZoomableState
import me.saket.telephoto.zoomable.rememberZoomableState
import okio.Path.Companion.toPath

/**
 * Full-screen in-app PDF reader.
 *
 * Text / generic PDFs: [PdfRenderer] at the current zoom (vector drawing stays sharp).
 * Image / comic PDFs: native embedded bitmaps via [PdfImageEngine] when
 * [Settings.pdfDirectImage] is on. Off uses [PdfRenderer] for every page and thumb.
 * MOBI / AZW3 comics use [Settings.comicEbookDirectImage]: on serves the embedded
 * images, off keeps the ebook page bitmap. Text novels stay reflowed either way.
 *
 * Local / SMB / WebDAV image PDFs read the origin [ArchiveByteSource] directly.
 * Vector PDFs still use a streamdoc PFD with [PdfRenderer].
 */
class PdfReaderActivity : AppCompatActivity() {
    private var doc by mutableStateOf<PdfDocumentModel?>(null)
    private var imageLoader by mutableStateOf<PageLoader?>(null)
    private var title by mutableStateOf("")
    private var error by mutableStateOf<String?>(null)
    private var streamToken: String? = null
    private var progressGid by mutableStateOf(0L)
    private var startPage by mutableStateOf(0)
    private var lastVisiblePage = 0
    private var openJob: Job? = null
    private var openGeneration = 0
    private var sourceArgs by mutableStateOf<ReaderScreenArgs?>(null)
    private val hopBusy = java.util.concurrent.atomic.AtomicBoolean(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        openFromIntent(intent, replace = false)
        setMD3Content {
            PdfReaderScreen(
                title = title,
                doc = doc,
                imageLoader = imageLoader,
                error = error,
                startPage = startPage,
                progressGid = progressGid,
                onPageChanged = { lastVisiblePage = it },
                onClose = {
                    // Leave the composed page up through the exit animation.
                    // onDestroy releases the session. Nulling doc here draws the
                    // open spinner over the page the user just double-tapped.
                    stopOpenEngines()
                    finish()
                },
                onHopSibling = { next -> hopSibling(next) },
                onDirectImageChanged = { reloadForDirectImage() },
                onEbookReload = { reloadForDirectImage() },
                sourceArgs = sourceArgs,
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        flushProgress()
        openFromIntent(intent, replace = true)
    }

    override fun onStop() {
        flushProgress()
        super.onStop()
    }

    override fun onDestroy() {
        flushProgress()
        stopOpenEngines()
        closeSession(clearUi = false)
        super.onDestroy()
    }

    private fun openFromIntent(intent: Intent, replace: Boolean, showFilename: Boolean = false) {
        val token = intent.getStringExtra(EXTRA_STREAM_TOKEN)
        val nextTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        val uri = intent.data
            ?: token?.let { StreamDocumentProvider.uriFor(it, nextTitle.ifBlank { "document.pdf" }) }
        if (uri == null) {
            if (!replace) {
                error = getString(R.string.pdf_reader_open_failed, "missing URI")
            }
            return
        }
        val nextGid = intent.getLongExtra(EXTRA_PROGRESS_GID, 0L)
        val nextStart = intent.getIntExtra(EXTRA_START_PAGE, 0).coerceAtLeast(0)
        val nextArgs = readerArgsFromIntent(intent)
        stopOpenEngines()
        val generation = ++openGeneration
        openJob = lifecycleScope.launch {
            // Drop the live session before opening the next file. Doing this inside
            // the job on IO avoids Main-thread stalls while a page finishes rendering,
            // and prevents deferred close-after-open from racing with cancel.
            if (replace) {
                val oldLoader = imageLoader
                val oldDoc = doc
                imageLoader = null
                doc = null
                oldLoader?.close()
                if (oldDoc != null) {
                    withContext(Dispatchers.IO) { oldDoc.close() }
                }
            }
            var pfd: ParcelFileDescriptor? = null
            var opened: PdfDocumentModel? = null
            var direct: ArchiveByteSource? = null
            try {
                val plainText = intent.getBooleanExtra(EXTRA_PLAIN_TEXT, false)
                // Raw source and rendered books must never share extracted chapters.
                val cacheKey = if (plainText) null else pdfCacheKeyFromIntent(intent)
                val directImage = Settings.pdfDirectImage.value
                val comicDirect = Settings.comicEbookDirectImage.value
                withContext(Dispatchers.IO) {
                    var created: PdfDocumentModel? = null
                    try {
                        val docName = if (plainText) "$nextTitle.txt" else documentNameFromIntent(intent, nextTitle)
                        if (plainText || isEbookFileName(docName)) {
                            if (comicDirect && isMobiContainerFileName(docName)) {
                                val images = tryOpenMobiDirect(intent, token)
                                if (images != null) {
                                    created = images
                                    opened = created
                                    return@withContext
                                }
                            }
                            val pageAspect = ebookSinglePageAspect(this@PdfReaderActivity)
                            created = openEbookDocument(
                                intent,
                                token,
                                docName,
                                cacheKey,
                                startPage = nextStart,
                                pageWidthDp = ebookOpenPageWidthDp(this@PdfReaderActivity, pageAspect),
                                pageAspect = pageAspect,
                                stillWanted = { isActive },
                            )
                            // Publish before returning so a cancelled withContext resume
                            // still leaves a closable handle for finally.
                            opened = created
                            return@withContext
                        }
                        if (directImage) {
                            direct = runCatching { openDirectArchiveSource(intent, token) }
                                .onFailure { logcat("PdfReader", it) }
                                .getOrNull()
                        }
                        val fromDirect = if (directImage) {
                            direct?.let { src ->
                                tryOpenImagePdf(src, nextStart, cacheKey)
                            }
                        } else {
                            null
                        }
                        if (fromDirect != null) {
                            direct = null
                            created = fromDirect
                            opened = created
                            return@withContext
                        }
                        runCatching { direct?.close() }
                        direct = null
                        val descriptor = runCatching {
                            contentResolver.openFileDescriptor(uri, "r")
                        }.getOrNull()
                        pfd = descriptor
                        if (descriptor == null) return@withContext
                        // PdfRenderer takes ownership of [descriptor]; clear [pfd] so
                        // cancel/error handlers do not close the fd without close()-ing
                        // the renderer (StrictMode LeakedClosableViolation).
                        created = openPdfDocument(descriptor) { pageCount, stillWanted ->
                            loadPdfChapters(intent, token, cacheKey, pageCount, stillWanted)
                        }
                        pfd = null
                        opened = created
                    } catch (e: Throwable) {
                        created?.close()
                        if (opened === created) opened = null
                        throw e
                    }
                }
                val model = opened
                if (generation != openGeneration) return@launch
                if (model == null) {
                    token?.let(StreamDocumentRegistry::remove)
                    error = getString(R.string.pdf_reader_open_failed, "descriptor")
                    return@launch
                }
                val oldToken = streamToken
                if (oldToken != null && oldToken != token) StreamDocumentRegistry.remove(oldToken)
                streamToken = token
                title = nextTitle.ifBlank { uri.lastPathSegment.orEmpty() }
                progressGid = nextGid
                startPage = nextStart
                lastVisiblePage = nextStart
                sourceArgs = nextArgs
                error = null
                doc = model
                imageLoader = when (val images = model) {
                    is PdfDocumentModel.Images -> PdfRamPageLoader(
                        scope = lifecycleScope,
                        engine = images.engine,
                        titleHint = title,
                        startPage = startPage,
                        cacheKey = cacheKey,
                        openExtractSource = pdfExtractOpener(intent, token),
                    )
                    is PdfDocumentModel.MobiImages -> MobiSpanPageLoader(
                        scope = lifecycleScope,
                        titleHint = title,
                        pageCount = images.pageCount,
                        extensionOf = images::extOf,
                        readPage = { images.pageBytes(it) },
                        startPage = startPage,
                    )
                    else -> null
                }
                opened = null
                if (showFilename && Settings.pdfFileOpenToast.value && title.isNotBlank()) {
                    launch { showBriefToast(title) }
                }
                if (model is PdfDocumentModel.Vector) {
                    // Outline page numbers that are already in the file finish quickly.
                    // Page-object destinations walk the page tree. This child is cancelled
                    // with [openJob] when the reader exits.
                    launch { model.ensureChapters() }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                // Only close [pfd] when openPdfDocument never took ownership.
                pfd?.let { runCatching { it.close() } }
                direct?.let { runCatching { it.close() } }
                throw e
            } catch (_: BrokenPdfXref) {
                pfd?.let { runCatching { it.close() } }
                direct?.let { runCatching { it.close() } }
                closeSession()
                openBrokenPdfInImageReader()
            } catch (e: Throwable) {
                logcat("PdfReader", e)
                pfd?.let { runCatching { it.close() } }
                direct?.let { runCatching { it.close() } }
                closeSession(removeToken = false)
                token?.let(StreamDocumentRegistry::remove)
                streamToken = null
                error = getString(R.string.pdf_reader_open_failed, e.message ?: e.toString())
            } finally {
                // Superseded / cancelled opens: close exactly once here.
                val leftover = opened
                opened = null
                if (leftover != null) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        leftover.close()
                    }
                }
            }
        }
    }

    private fun flushProgress() {
        val gid = progressGid
        if (gid == 0L) return
        runBlocking {
            runCatching { EhDB.putReadProgress(gid, lastVisiblePage.coerceAtLeast(0)) }
        }
    }

    private fun closeSession(removeToken: Boolean = true, clearUi: Boolean = true) {
        val loader = imageLoader
        val toClose = doc
        if (clearUi) {
            imageLoader = null
            doc = null
        }
        // Page render holds PdfSession's lock until PdfRenderer returns. Waiting
        // for that on the main thread freezes the process if the user leaves
        // while the page spinner is still up.
        if (loader != null || toClose != null) {
            pdfReleaseExecutor.execute {
                runCatching { loader?.close() }
                runCatching { toClose?.close() }
            }
        }
        if (removeToken) {
            streamToken?.let(StreamDocumentRegistry::remove)
            streamToken = null
        }
    }

    private fun reloadForDirectImage() {
        intent.putExtra(EXTRA_START_PAGE, lastVisiblePage.coerceAtLeast(0))
        openFromIntent(intent, replace = true)
    }

    /**
     * PdfRenderer would scan the whole file. Open the same document in the image
     * reader instead, from the start, and say why.
     */
    private fun openBrokenPdfInImageReader() {
        val args = readerArgsFromIntent(intent).asImageReader()
        if (args == null) {
            error = getString(R.string.pdf_reader_open_failed, "broken xref")
            return
        }
        PendingReaderOpen.offer(args, getString(R.string.pdf_broken_xref_image_reader))
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                action = PendingReaderOpen.ACTION
                addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
        )
        finish()
    }

    private fun stopOpenEngines() {
        openJob?.cancel()
        openJob = null
    }

    private fun hopSibling(next: Boolean) {
        val current = sourceArgs ?: return
        if (!hopBusy.compareAndSet(false, true)) return
        lifecycleScope.launch {
            try {
                val sibling = withContext(Dispatchers.IO) {
                    runCatching { GallerySiblingNavigator.sibling(current, next) }.getOrNull()
                } ?: return@launch
                flushProgress()
                stopOpenEngines()
                // Detach and close the current session on IO before the next
                // open/handoff so hops cannot pile up unclosed PdfRenderers or
                // block the main thread on an in-flight page render.
                val oldLoader = imageLoader
                val oldDoc = doc
                imageLoader = null
                doc = null
                oldLoader?.close()
                if (oldDoc != null) {
                    withContext(Dispatchers.IO) { oldDoc.close() }
                }
                when {
                    OpenPdfBySettings.shouldOpenInternal(sibling) -> {
                        val hopIntent = OpenPdfBySettings.prepareInternal(
                            this@PdfReaderActivity,
                            sibling,
                        )
                        setIntent(hopIntent)
                        openFromIntent(hopIntent, replace = true, showFilename = true)
                    }
                    OpenPdfBySettings.shouldRedirect(sibling) -> {
                        streamToken?.let(StreamDocumentRegistry::remove)
                        streamToken = null
                        when (val outcome = OpenPdfBySettings.open(this@PdfReaderActivity, sibling)) {
                            is OpenPdfBySettings.Outcome.Gallery -> {
                                OpenPdfBySettings.handoffGallery(
                                    this@PdfReaderActivity,
                                    outcome.args,
                                )
                            }
                            OpenPdfBySettings.Outcome.Handled -> Unit
                        }
                        finish()
                    }
                    else -> {
                        streamToken?.let(StreamDocumentRegistry::remove)
                        streamToken = null
                        PendingReaderOpen.offer(sibling)
                        startActivity(
                            Intent(this@PdfReaderActivity, MainActivity::class.java).apply {
                                action = PendingReaderOpen.ACTION
                                addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            },
                        )
                        finish()
                    }
                }
            } finally {
                hopBusy.set(false)
            }
        }
    }

    companion object {
        const val EXTRA_STREAM_TOKEN = "stream_token"
        const val EXTRA_TITLE = "title"
        const val EXTRA_PLAIN_TEXT = "plain_text"
        const val EXTRA_PROGRESS_GID = "progress_gid"
        const val EXTRA_START_PAGE = "start_page"
        const val EXTRA_SOURCE_KIND = "source_kind"
        const val EXTRA_LOCAL_PATH = "local_path"
        const val EXTRA_SOURCE_ID = "source_id"
        const val EXTRA_REMOTE_PATH = "remote_path"

        const val KIND_LOCAL = "local"
        const val KIND_SMB = "smb"
        const val KIND_WEBDAV = "webdav"

        fun intent(
            context: Context,
            uri: Uri,
            title: String,
            streamToken: String,
            progressGid: Long = 0L,
            startPage: Int = 0,
            sourceKind: String? = null,
            localPath: String? = null,
            sourceId: Long = 0L,
            remotePath: String? = null,
        ): Intent = Intent(context, PdfReaderActivity::class.java).apply {
            setDataAndType(uri, DefaultPdfReader.MIME_TYPE)
            putExtra(EXTRA_STREAM_TOKEN, streamToken)
            putExtra(EXTRA_TITLE, title)
            putExtra(EXTRA_PROGRESS_GID, progressGid)
            putExtra(EXTRA_START_PAGE, startPage)
            sourceKind?.let { putExtra(EXTRA_SOURCE_KIND, it) }
            localPath?.let { putExtra(EXTRA_LOCAL_PATH, it) }
            if (sourceId != 0L) putExtra(EXTRA_SOURCE_ID, sourceId)
            remotePath?.let { putExtra(EXTRA_REMOTE_PATH, it) }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}

private fun ReaderScreenArgs?.asImageReader(): ReaderScreenArgs? = when (this) {
    is ReaderScreenArgs.Archive -> copy(skipPdfPrimary = true)
    is ReaderScreenArgs.SmbStreamArchive -> copy(skipPdfPrimary = true)
    is ReaderScreenArgs.WebDavStreamArchive -> copy(skipPdfPrimary = true)
    else -> null
}

private fun readerArgsFromIntent(intent: Intent): ReaderScreenArgs? {
    val remote = intent.getStringExtra(PdfReaderActivity.EXTRA_REMOTE_PATH).orEmpty().trim('/')
    val sourceId = intent.getLongExtra(PdfReaderActivity.EXTRA_SOURCE_ID, 0L)
    return when (intent.getStringExtra(PdfReaderActivity.EXTRA_SOURCE_KIND)) {
        PdfReaderActivity.KIND_LOCAL -> {
            val path = intent.getStringExtra(PdfReaderActivity.EXTRA_LOCAL_PATH) ?: return null
            ReaderScreenArgs.Archive(path)
        }
        PdfReaderActivity.KIND_SMB -> {
            if (sourceId == 0L || remote.isEmpty()) {
                null
            } else {
                ReaderScreenArgs.SmbStreamArchive(sourceId, remote)
            }
        }
        PdfReaderActivity.KIND_WEBDAV -> {
            if (sourceId == 0L || remote.isEmpty()) {
                null
            } else {
                ReaderScreenArgs.WebDavStreamArchive(sourceId, remote)
            }
        }
        else -> null
    }
}

private fun pdfCacheKeyFromIntent(intent: Intent): String? {
    val remote = intent.getStringExtra(PdfReaderActivity.EXTRA_REMOTE_PATH).orEmpty().trim('/')
    val sourceId = intent.getLongExtra(PdfReaderActivity.EXTRA_SOURCE_ID, 0L)
    return when (intent.getStringExtra(PdfReaderActivity.EXTRA_SOURCE_KIND)) {
        PdfReaderActivity.KIND_LOCAL ->
            intent.getStringExtra(PdfReaderActivity.EXTRA_LOCAL_PATH)?.takeIf { it.isNotBlank() }
        PdfReaderActivity.KIND_SMB ->
            if (sourceId != 0L && remote.isNotEmpty()) "smb:$sourceId:$remote" else null
        PdfReaderActivity.KIND_WEBDAV ->
            if (sourceId != 0L && remote.isNotEmpty()) "webdav:$sourceId:$remote" else null
        else -> intent.getStringExtra(PdfReaderActivity.EXTRA_LOCAL_PATH)?.takeIf { it.isNotBlank() }
    }
}

/**
 * Extra SMB/WebDAV/file handles for page-body extract. The engine source stays
 * with the serial page-tree walk.
 */
private fun pdfExtractOpener(intent: Intent, token: String?): (() -> ArchiveByteSource)? {
    val entry = token?.let { StreamDocumentRegistry.get(it) }
    val open = entry?.openSource
    if (entry != null && open != null) {
        val (blockSize, maxBlocks) = BlockCacheArchiveByteSource.forMimeType(
            entry.mimeType,
            entry.displayName,
        )
        val knownSize = entry.sizeBytes
        return {
            BlockCacheArchiveByteSource(
                open(),
                knownSize = knownSize,
                blockSize = blockSize,
                maxBlocks = maxBlocks,
            )
        }
    }
    val local = intent.getStringExtra(PdfReaderActivity.EXTRA_LOCAL_PATH)?.takeIf { it.isNotBlank() }
    if (local != null) {
        return { openLocalArchiveByteSource(local.toPath()) ?: error("PDF extract source") }
    }
    val reopen = entry?.openFileDescriptor
    if (reopen != null) {
        return { PfdArchiveByteSource(reopen(), ownsPfd = true) }
    }
    return null
}

private fun openDirectArchiveSource(intent: Intent, token: String?): ArchiveByteSource? {
    val entry = token?.let { StreamDocumentRegistry.get(it) }
    entry?.openSource?.let { open ->
        val raw = open()
        val (blockSize, maxBlocks) = BlockCacheArchiveByteSource.forMimeType(
            entry.mimeType,
            entry.displayName,
        )
        return BlockCacheArchiveByteSource(
            raw,
            knownSize = entry.sizeBytes,
            blockSize = blockSize,
            maxBlocks = maxBlocks,
        )
    }
    val local = intent.getStringExtra(PdfReaderActivity.EXTRA_LOCAL_PATH)?.takeIf { it.isNotBlank() }
        ?: return null
    return openLocalArchiveByteSource(local.toPath())
}

private fun tryOpenImagePdf(
    source: ArchiveByteSource,
    startPage: Int,
    cacheKey: String?,
): PdfDocumentModel.Images? {
    val size = source.size
    val kind = runCatching { PdfImageEngine.classify(source, size) }
        .getOrDefault(PdfContentKind.Vector)
    if (kind != PdfContentKind.Image) return null
    val cached = cacheKey?.let { DocumentExtractCache.loadUsableIndex(it, size) }
    val engine = if (cached != null) {
        PdfImageEngine.openFromIndex(
            source,
            cached,
            remoteSize = size,
            progressive = true,
        ) ?: PdfImageEngine.open(
            source,
            remoteSize = size,
            coverOnly = false,
            progressive = true,
        )
    } else {
        PdfImageEngine.open(
            source,
            remoteSize = size,
            coverOnly = false,
            progressive = true,
        )
    }
    cacheKey?.let { com.hippo.ehviewer.library.PdfPageCounts.note(it, engine?.metadataPageCount ?: 0) }
    if (engine == null || engine.ensureListedThrough(startPage.coerceAtLeast(0)) <= 0) {
        runCatching { engine?.close() }
        return null
    }
    logcat("PdfReader") {
        "image PDF pages=${engine.pageCount} cached=${cached != null} " +
            "structureComplete=${engine.structureComplete}"
    }
    return PdfDocumentModel.Images(engine, source)
}

private fun openPdfDocument(
    pfd: ParcelFileDescriptor,
    loadChapters: (suspend (pageCount: Int, stillWanted: () -> Boolean) -> List<PdfTocEntry>)? = null,
): PdfDocumentModel {
    // Do not walk the page tree before the first page. Contents load after open.
    // On success PdfRenderer owns [pfd] and closes it from PdfSession.close().
    // On failure the caller still owns [pfd] and must close it.
    // A stale startxref makes PdfRenderer scan the whole file to rebuild the xref.
    // That heap is collected on the main thread when the reader closes.
    if (!pdfXrefLoadable(pfd.statSize) { offset, length -> preadPdf(pfd, offset, length) }) {
        logcat("PdfReader") { "skip PdfRenderer; startxref is not an xref" }
        throw BrokenPdfXref()
    }
    val renderer = PdfRenderer(pfd)
    logcat("PdfReader") { "vector PDF pages=${renderer.pageCount}" }
    val pages = renderer.pageCount
    val loader: (suspend (() -> Boolean) -> List<PdfTocEntry>)? = loadChapters?.let { load ->
        { stillWanted -> load(pages, stillWanted) }
    }
    return PdfDocumentModel.Vector(PdfSession(renderer), emptyList(), loader)
}

private fun preadPdf(pfd: ParcelFileDescriptor, offset: Long, length: Int): ByteArray? {
    if (offset < 0L || length <= 0) return null
    val buf = ByteArray(length)
    var got = 0
    try {
        while (got < length) {
            val n = Os.pread(pfd.fileDescriptor, buf, got, length - got, offset + got)
            if (n <= 0) return null
            got += n
        }
    } catch (_: ErrnoException) {
        return null
    }
    return buf
}

/**
 * Bookmark page index on its own descriptor, so it does not share PdfRenderer's
 * seek position. [stillWanted] false stops a page-tree walk.
 */
private fun loadPdfChapters(
    intent: Intent,
    token: String?,
    cacheKey: String?,
    pageCount: Int,
    stillWanted: () -> Boolean,
): List<PdfTocEntry> {
    if (!stillWanted()) return emptyList()
    val source = runCatching { openDirectArchiveSource(intent, token) }.getOrNull()
        ?: token?.let { StreamDocumentRegistry.get(it)?.openFileDescriptor }?.let { open ->
            runCatching { PfdArchiveByteSource(open(), ownsPfd = true) }.getOrNull()
        }
        ?: return emptyList()
    val previous = android.os.Process.getThreadPriority(android.os.Process.myTid())
    return try {
        val size = source.size
        if (cacheKey != null) {
            PdfTocCache.load(cacheKey, size, pageCount)?.let { return it }
        }
        if (!stillWanted()) return emptyList()
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
        // null = stopped or failed. Do not store that as "this file has no TOC".
        val chapters = readPdfChapters(source, size, pageCount, stillWanted) ?: return emptyList()
        if (cacheKey != null && stillWanted()) {
            PdfTocCache.save(cacheKey, size, pageCount, chapters)
        }
        chapters
    } finally {
        android.os.Process.setThreadPriority(previous)
        runCatching { source.close() }
    }
}

private fun documentNameFromIntent(intent: Intent, title: String): String {
    fun leaf(path: String?): String? {
        if (path.isNullOrBlank()) return null
        ZipPaths.memberLeafName(path)?.let { return it }
        return path.substringAfterLast('/').substringAfterLast('\\').ifBlank { null }
    }
    val fromPath = leaf(intent.getStringExtra(PdfReaderActivity.EXTRA_LOCAL_PATH))
        ?: leaf(intent.getStringExtra(PdfReaderActivity.EXTRA_REMOTE_PATH))
        ?: leaf(intent.data?.lastPathSegment)
    if (fromPath != null && isEbookFileName(fromPath)) return fromPath
    if (isEbookFileName(title)) return title
    return fromPath ?: title
}

private fun unsizedEbookCache(
    token: String?,
    cacheKey: String?,
    charsetKey: String,
    pageWidthDp: Float,
    startPage: Int,
    stillWanted: () -> Boolean,
    pageAspect: Float,
): PdfDocumentModel.Vector? {
    val registered = token?.let { StreamDocumentRegistry.get(it) } ?: return null
    if (cacheKey == null || registered.sizeBytes > 0L) return null
    val cached = EbookBodyCache.loadLast(cacheKey, charsetKey)
    if (cached.isNullOrEmpty()) return null
    return ebookVector(
        cached,
        resources = null,
        pageWidthDp,
        startPage,
        stillWanted,
        fromCache = true,
        pageAspect = pageAspect,
    )
}

private fun shouldCacheEbook(cached: List<EbookChapter>?, chapters: List<EbookChapter>, size: Long): Boolean {
    if (cached != null || size <= 0L) return false
    return chapters.none { EbookImages.hasMarker(it.text) }
}

private class EbookLoad(val vector: PdfDocumentModel.Vector?, val sourceHeld: Boolean)

/**
 * Comic MOBI / AZW / AZW3 when Comic Ebook Direct Image is on: raw embedded images,
 * not the ebook page bitmap. Text novels and Huff/DRM files return null.
 */
private fun tryOpenMobiDirect(intent: Intent, token: String?): PdfDocumentModel.MobiImages? {
    var owned: ArchiveByteSource? = null
    val source = openEbookSource(intent, token) { owned = it } ?: return null
    var held = false
    return try {
        val comic = MobiText.openComic(source) ?: return null
        if (comic.pages.size < 3) return null
        held = true
        PdfDocumentModel.MobiImages(source, owned, comic.pages)
    } finally {
        if (!held) releaseUnheldEbook(source, owned)
    }
}

private fun openEbookDocument(
    intent: Intent,
    token: String?,
    fileName: String,
    cacheKey: String?,
    startPage: Int,
    pageWidthDp: Float,
    pageAspect: Float,
    stillWanted: () -> Boolean,
): PdfDocumentModel.Vector? {
    if (!stillWanted()) return null
    val charsetPref = Settings.ebookCharset.value
    val forced = TextCharset.forcedCharset(charsetPref)
    val charsetKey = TextCharset.cacheLabel(charsetPref)
    unsizedEbookCache(token, cacheKey, charsetKey, pageWidthDp, startPage, stillWanted, pageAspect)?.let { return it }
    var owned: ArchiveByteSource? = null
    val source = openEbookSource(intent, token) { owned = it } ?: return null
    var sourceHeld = false
    return try {
        val loaded = readOpenedEbook(
            source, fileName, cacheKey, charsetKey, charsetPref, forced, pageWidthDp, startPage, stillWanted,
            pageAspect,
        )
        sourceHeld = loaded.sourceHeld
        loaded.vector
    } finally {
        if (!sourceHeld) releaseUnheldEbook(source, owned)
    }
}

private fun openEbookSource(intent: Intent, token: String?, own: (ArchiveByteSource) -> Unit): ArchiveByteSource? {
    runCatching { openDirectArchiveSource(intent, token) }
        .onFailure { logcat("PdfReader", it) }
        .getOrNull()
        ?.let { return it }
    val pfd = token?.let { StreamDocumentRegistry.get(it)?.openFileDescriptor?.invoke() } ?: return null
    return PfdArchiveByteSource(pfd, ownsPfd = true).also(own)
}

private fun readOpenedEbook(
    source: ArchiveByteSource,
    fileName: String,
    cacheKey: String?,
    charsetKey: String,
    charsetPref: Int,
    forced: java.nio.charset.Charset?,
    pageWidthDp: Float,
    startPage: Int,
    stillWanted: () -> Boolean,
    pageAspect: Float,
): EbookLoad {
    val savedBody = savedNetworkEbookBody(cacheKey, charsetKey)
    val size = if (savedBody != null) {
        -1L
    } else {
        runCatching { source.size }.getOrDefault(-1L)
    }
    val cached = savedBody ?: cachedEbookChapters(cacheKey, size, charsetKey)
    val book = if (cached != null) {
        EbookParse(cached, null)
    } else {
        EbookEngine.parseBook(source, fileName, stillWanted, forced, charsetPref)
    }
    val chapters = book?.chapters
    if (chapters.isNullOrEmpty() || !stillWanted()) {
        book?.resources?.close()
        return EbookLoad(null, book?.resources != null)
    }
    saveEbookCache(cacheKey, size, chapters, charsetKey, cached, stillWanted)
    val vector = ebookVector(
        chapters,
        book.resources,
        pageWidthDp,
        startPage,
        stillWanted,
        fromCache = cached != null,
        pageAspect = pageAspect,
    )
    return EbookLoad(vector, vector != null && book.resources != null)
}

/**
 * Network text book with file-change checks off: the saved body, without
 * stating the remote file. Null asks the caller to read a live size.
 */
private fun savedNetworkEbookBody(cacheKey: String?, charsetKey: String): List<EbookChapter>? {
    if (cacheKey == null || Settings.ebookCheckFileChange.value) return null
    if (!cacheKey.startsWith("smb:") && !cacheKey.startsWith("webdav:")) return null
    return EbookBodyCache.loadLast(cacheKey, charsetKey)
}

private fun cachedEbookChapters(cacheKey: String?, size: Long, charsetKey: String): List<EbookChapter>? {
    if (cacheKey == null || size <= 0L) return null
    return EbookBodyCache.load(cacheKey, size, charsetKey)
}

private fun saveEbookCache(
    cacheKey: String?,
    size: Long,
    chapters: List<EbookChapter>,
    charsetKey: String,
    cached: List<EbookChapter>?,
    stillWanted: () -> Boolean,
) {
    val key = cacheKey ?: return
    if (shouldCacheEbook(cached, chapters, size) && stillWanted()) {
        EbookBodyCache.save(key, size, chapters, charsetKey)
    }
}

private fun releaseUnheldEbook(source: ArchiveByteSource, owned: ArchiveByteSource?) {
    runCatching { source.close() }
    if (owned !== source) runCatching { owned?.close() }
}

private fun ebookVector(
    chapters: List<EbookChapter>,
    resources: EbookResources?,
    pageWidthDp: Float,
    startPage: Int,
    stillWanted: () -> Boolean,
    fromCache: Boolean,
    pageAspect: Float = EbookPaginator.ASPECT,
): PdfDocumentModel.Vector? {
    val style = ebookStyleFromSettings(pageWidthDp, pageAspect)
    val session = EbookSession(chapters, style, ebookPaintFromSettings(dark = false), resources)
    if (!session.ensurePagesThrough(startPage.coerceAtLeast(0), stillWanted)) {
        session.close()
        return null
    }
    logcat("PdfReader") {
        "ebook pages=${session.pageCount} chapters=${chapters.size} cached=$fromCache"
    }
    return PdfDocumentModel.Vector(
        session = session,
        chapters = session.toc,
        chapterLoader = { wanted -> session.finishPaginate(wanted) },
        isEbook = true,
    )
}

private sealed interface PdfDocumentModel {
    val pageCount: Int
    val chapters: List<PdfTocEntry>
    fun close()

    class Vector(
        val session: PageBitmapSession,
        chapters: List<PdfTocEntry>,
        private val chapterLoader: (suspend (stillWanted: () -> Boolean) -> List<PdfTocEntry>)? = null,
        val isEbook: Boolean = false,
    ) : PdfDocumentModel {
        override var chapters by mutableStateOf(chapters)
        private var chaptersLoaded = chapterLoader == null
        private val chapterMutex = Mutex()

        override val pageCount get() = session.pageCount
        override fun close() = session.close()

        /** PDF outlines, or remaining ebook pages. Cancelled with the open job. */
        suspend fun ensureChapters() {
            val load = chapterLoader ?: return
            chapterMutex.withLock {
                if (chaptersLoaded) return@withLock
                val loaded = withContext(Dispatchers.IO) {
                    load { isActive } to isActive
                }
                if (session is EbookSession) {
                    chapters = session.toc.ifEmpty { chapters }
                }
                if (!loaded.second) return@withLock
                chapters = loaded.first
                chaptersLoaded = true
            }
        }
    }

    class Images(
        val engine: PdfImageEngine,
        private val source: ArchiveByteSource,
        override var chapters: List<PdfTocEntry> = emptyList(),
    ) : PdfDocumentModel {
        override val pageCount get() = engine.pageCount
        override fun close() {
            runCatching { engine.close() }
            runCatching { source.close() }
        }
    }

    /** Raw MOBI / AZW3 comic pages. Records are read when a page is shown. */
    class MobiImages(
        private val source: ArchiveByteSource,
        private val owned: ArchiveByteSource?,
        private val pages: List<MobiText.ImagePage>,
    ) : PdfDocumentModel {
        override val pageCount get() = pages.size
        override val chapters: List<PdfTocEntry> = emptyList()

        private val sniffed = java.util.concurrent.ConcurrentHashMap<Int, String>()

        fun extOf(index: Int): String? = pages.getOrNull(index)?.ext ?: sniffed[index]

        fun pageBytes(index: Int): ByteArray? {
            val page = pages.getOrNull(index) ?: return null
            if (page.length <= 0) return null
            val buf = ByteArray(page.length)
            var got = 0
            while (got < page.length) {
                val n = source.readAt(page.offset + got, buf, got, page.length - got)
                if (n <= 0) return null
                got += n
            }
            if (page.ext == null) MobiText.imageExt(buf)?.let { sniffed[index] = it }
            return buf
        }

        override fun close() {
            runCatching { source.close() }
            val extra = owned
            if (extra != null && extra !== source) runCatching { extra.close() }
        }
    }
}

private interface PageBitmapSession {
    val pageCount: Int
    val styleGeneration: Int get() = 0
    suspend fun render(index: Int, widthPx: Int): Bitmap
    suspend fun pageAspect(index: Int): Float
    fun close()

    /** Photo-grid thumb. PDF overrides this to measure and draw in one page open. */
    suspend fun renderLongEdge(index: Int, edge: Int): Bitmap {
        val aspect = pageAspect(index)
        val width = if (aspect >= 1f) edge else (edge * aspect).roundToInt().coerceAtLeast(1)
        return render(index, width)
    }
}

/** Closes a reader session without blocking the main thread on [PdfRenderer.Page.render]. */
private val pdfReleaseExecutor = Executors.newSingleThreadExecutor { runnable ->
    Thread(runnable, "pdf-release").apply { isDaemon = true }
}

private class PdfSession(private val renderer: PdfRenderer) : PageBitmapSession {
    override val pageCount: Int get() = renderer.pageCount

    /**
     * Serializes openPage / render / close. A plain monitor (not [Mutex] +
     * [runBlocking]) so [close] cannot deadlock against a coroutine that needs
     * the main dispatcher to finish and release a Mutex.
     *
     * Do not take this lock on the main thread. [PdfRenderer.Page.render] holds
     * it for the whole draw, and [closeSession] therefore runs on [pdfReleaseExecutor].
     */
    private val lock = Any()
    private val aspects = java.util.concurrent.ConcurrentHashMap<Int, Float>()

    @Volatile private var closed = false

    override suspend fun render(index: Int, widthPx: Int): Bitmap = withContext(Dispatchers.IO) {
        synchronized(lock) {
            if (closed) error("closed")
            renderer.openPage(index).use { page ->
                noteAspect(index, page)
                renderOpened(page, widthPx)
            }
        }
    }

    /** One [PdfRenderer.Page] open. Long edge is [edge] px (photo-grid thumb). */
    override suspend fun renderLongEdge(index: Int, edge: Int): Bitmap = withContext(Dispatchers.IO) {
        synchronized(lock) {
            if (closed) error("closed")
            renderer.openPage(index).use { page ->
                val aspect = noteAspect(index, page)
                val width = if (aspect >= 1f) edge else (edge * aspect).roundToInt().coerceAtLeast(1)
                renderOpened(page, width)
            }
        }
    }

    override suspend fun pageAspect(index: Int): Float {
        aspects[index]?.let { return it }
        return withContext(Dispatchers.IO) {
            synchronized(lock) {
                if (closed) error("closed")
                aspects[index] ?: renderer.openPage(index).use { page -> noteAspect(index, page) }
            }
        }
    }

    private fun noteAspect(index: Int, page: PdfRenderer.Page): Float {
        val aspect = page.width.toFloat() / page.height.coerceAtLeast(1)
        aspects[index] = aspect
        return aspect
    }

    private fun renderOpened(page: PdfRenderer.Page, widthPx: Int): Bitmap {
        val w = widthPx.coerceAtLeast(1)
        val h = (page.height.toFloat() / page.width.coerceAtLeast(1) * w)
            .toInt()
            .coerceAtLeast(1)
        val (rw, rh) = cappedBitmapSize(w, h)
        return Bitmap.createBitmap(rw, rh, Bitmap.Config.ARGB_8888).also { bitmap ->
            bitmap.eraseColor(android.graphics.Color.WHITE)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            runCatching { renderer.close() }
        }
    }
}

private class EbookSession(
    body: List<EbookChapter>,
    initialStyle: EbookStyle,
    initialPaint: EbookPaint,
    private val resources: EbookResources? = null,
) : PageBitmapSession {
    private val source = body
    private val mutex = Mutex()

    /** True for reflowable text books (TXT/EPUB/FB2/HTML/MD); false for pure full-page-image comics. */
    val isTextBook: Boolean = source.isEmpty() || source.any { ch ->
        val parts = EbookImages.split(ch.text)
        val singleFullImage = parts.size == 1 &&
            (parts[0] as? EbookImages.Part.Image)?.ref?.fullPage == true
        !singleFullImage
    }
    private var style = initialStyle
    private var pages: List<EbookPage> = emptyList()
    private var nextChapter = 0
    var toc: List<PdfTocEntry> = emptyList()
        private set

    @Volatile var paint: EbookPaint = initialPaint
        private set

    @Volatile override var styleGeneration: Int = 0
        private set

    @Volatile private var closed = false

    private val imageAspects = HashMap<Int, Float>()

    private var pageCountState by mutableIntStateOf(0)
    override val pageCount: Int get() = pageCountState

    private fun publishPageCount() {
        pageCountState = pages.size
    }

    fun anchorAt(pageIndex: Int): Pair<Int, Int> {
        val p = pages.getOrNull(pageIndex.coerceIn(0, (pages.size - 1).coerceAtLeast(0)))
        return (p?.chapterIndex ?: 0) to (p?.charOffset ?: 0)
    }

    fun pageIndexFor(anchor: Pair<Int, Int>): Int = EbookPaginator.pageIndexFor(pages, anchor.first, anchor.second)

    fun ensurePagesThrough(index: Int, stillWanted: () -> Boolean): Boolean {
        val extraPages = ArrayList<EbookPage>()
        val extraToc = ArrayList<PdfTocEntry>()
        var from = nextChapter
        while (stillWanted() && !closed && pages.size + extraPages.size <= index && from < source.size) {
            EbookPaginator.appendChapter(
                source[from],
                from,
                style,
                extraPages,
                extraToc,
                pageBase = pages.size,
            )
            from++
        }
        if (!stillWanted() || closed) return false
        pages = pages + extraPages
        toc = toc + extraToc
        nextChapter = from
        if (pages.isEmpty() && nextChapter >= source.size) {
            pages = listOf(EbookPage(listOf(EbookLine("", heightEm = style.lineHeightEm)), 0, 0))
        }
        publishPageCount()
        return pages.isNotEmpty()
    }

    suspend fun finishPaginate(stillWanted: () -> Boolean): List<PdfTocEntry> {
        while (stillWanted() && !closed) {
            val next = mutex.withLock {
                if (nextChapter >= source.size) {
                    null
                } else {
                    Triple(source[nextChapter], nextChapter, pages.size)
                }
            } ?: break
            val extraPages = ArrayList<EbookPage>()
            val extraToc = ArrayList<PdfTocEntry>()
            EbookPaginator.appendChapter(
                next.first,
                next.second,
                style,
                extraPages,
                extraToc,
                pageBase = next.third,
            )
            mutex.withLock {
                if (closed || nextChapter != next.second) return@withLock
                pages = pages + extraPages
                toc = toc + extraToc
                nextChapter++
                publishPageCount()
            }
            yield()
        }
        return mutex.withLock { toc }
    }

    suspend fun applyPaint(next: EbookPaint): Boolean = mutex.withLock {
        if (next == paint) return false
        if (paint.seamless != next.seamless) imageAspects.clear()
        paint = next
        styleGeneration++
        true
    }

    suspend fun applyLayout(next: EbookStyle): Boolean = mutex.withLock {
        if (next == style) return false
        style = next
        imageAspects.clear()
        val (nextPages, nextToc) = EbookPaginator.paginate(source, next)
        pages = nextPages
        toc = nextToc
        nextChapter = source.size
        publishPageCount()
        styleGeneration++
        true
    }

    override suspend fun render(index: Int, widthPx: Int): Bitmap = mutex.withLock {
        if (closed) error("closed")
        val page = pages.getOrNull(index) ?: error("page")
        val w = widthPx.coerceAtLeast(1)
        val aspect = aspectOf(index, page)
        val h = (w / aspect.coerceAtLeast(0.01f)).toInt().coerceAtLeast(1)
        val (rw, rh) = cappedBitmapSize(w, h)
        Bitmap.createBitmap(rw, rh, Bitmap.Config.ARGB_8888).also { bitmap ->
            drawEbookPage(bitmap, page, style, paint) { key ->
                if (closed) null else resources?.bytes(key)
            }
        }
    }

    override suspend fun pageAspect(index: Int): Float = mutex.withLock {
        if (closed) error("closed")
        val page = pages.getOrNull(index) ?: return@withLock style.pageAspect.coerceIn(0.25f, 2.8f)
        aspectOf(index, page)
    }

    private fun aspectOf(index: Int, page: EbookPage): Float {
        imageAspects[index]?.let { return it }
        val picture = page.lines.singleOrNull()?.takeIf { it.fullPage && it.imageKey != null }
        val aspect = if (picture == null) {
            EbookPaginator.textPageAspect(page, style, paint.seamless)
        } else {
            val bytes = resources?.bytes(picture.imageKey!!)
            val raw = bytes?.let { EbookImages.aspectOf(it) } ?: picture.imageAspect
            raw.takeIf { it > 0.05f } ?: EbookPaginator.ASPECT
        }
        imageAspects[index] = aspect
        return aspect
    }

    override fun close() {
        if (closed) return
        closed = true
        resources?.close()
    }
}

private data class EbookPaint(
    val seamless: Boolean = false,
    val font: Int,
    val bg: Int,
    val fg: Int,
)

private fun ebookAlignJustifies(align: Int): Boolean = align == Settings.EBOOK_ALIGN_JUSTIFY || align == Settings.EBOOK_ALIGN_JUSTIFY_HYPHEN

private fun ebookAlignHyphenates(align: Int): Boolean = align == Settings.EBOOK_ALIGN_START_HYPHEN || align == Settings.EBOOK_ALIGN_JUSTIFY_HYPHEN

/** Viewer width/height for paged text. Wide windows grow past the A-series sheet. */
private fun ebookSinglePageAspect(context: Context): Float {
    val mode = ebookReadingMode()
    val cfg = context.resources.configuration
    val landscape = cfg.orientation == Configuration.ORIENTATION_LANDSCAPE
    val dualActive = dualPageActive(Settings.dualPageLandscape.value, landscape)
    val webtoonMode = Settings.pdfWebtoonLandscapeMode.value.let {
        if (it == Settings.WEBTOON_LANDSCAPE_DUAL) Settings.WEBTOON_LANDSCAPE_HORIZONTAL else it
    }
    val webtoonStrip = isWebtoonHorizontalMode(webtoonMode, landscape, mode)
    val half = isPagerDual(dualActive, mode) || webtoonStrip
    if (ReadingModeType.isWebtoon(mode) || half) {
        return ebookTextPageAspect(
            cfg.screenWidthDp.toFloat(),
            cfg.screenHeightDp.toFloat(),
            halfWidth = half,
            lockToViewer = webtoonStrip,
        )
    }
    val dm = context.resources.displayMetrics
    return (dm.widthPixels.toFloat() / dm.heightPixels.coerceAtLeast(1)).coerceIn(0.3f, 2.5f)
}

/** Page width used to turn the font slider into a fraction before the viewer is measured. */
private fun ebookOpenPageWidthDp(context: Context, pageAspect: Float): Float {
    val cfg = context.resources.configuration
    val landscape = cfg.orientation == Configuration.ORIENTATION_LANDSCAPE
    val mode = ebookReadingMode()
    val dualActive = dualPageActive(Settings.dualPageLandscape.value, landscape)
    val webtoonMode = Settings.pdfWebtoonLandscapeMode.value.let {
        if (it == Settings.WEBTOON_LANDSCAPE_DUAL) Settings.WEBTOON_LANDSCAPE_HORIZONTAL else it
    }
    val half = isPagerDual(dualActive, mode) || isWebtoonHorizontalMode(webtoonMode, landscape, mode)
    return ebookDisplayedPageWidthDp(
        cfg.screenWidthDp.toFloat(),
        cfg.screenHeightDp.toFloat(),
        pageAspect,
        halfWidth = half,
    )
}

private fun ebookReadingMode(): ReadingModeType = ReadingModeType.fromPdfPreference(Settings.readingMode.value)

private fun ebookStyleFromSettings(
    pageWidthDp: Float,
    pageAspect: Float = EbookPaginator.ASPECT,
): EbookStyle = EbookStyle(
    fontSize = ebookDisplayFontSize(Settings.ebookFontSize.value, pageWidthDp),
    lineHeightPercent = Settings.ebookLineHeight.value.coerceIn(100, 200),
    paragraphPercent = Settings.ebookParagraphSpacing.value.coerceIn(0, 200),
    indentEm = Settings.ebookIndent.value.coerceIn(0, 2),
    marginPercent = Settings.ebookMargin.value.coerceIn(4, 12),
    verticalMarginPercent = Settings.ebookVerticalMargin.value.coerceIn(0, 12),
    pageAspect = pageAspect.coerceIn(0.3f, 2.5f),
    justify = ebookAlignJustifies(Settings.ebookAlign.value),
    hyphenate = ebookAlignHyphenates(Settings.ebookAlign.value),
    bookFormat = Settings.ebookBookAlign.value,
    latinScale = ebookLatinScale(Settings.ebookFont.value),
    showPictures = Settings.ebookShowPictures.value,
    paragraphMode = Settings.ebookParagraphMode.value.coerceIn(0, 2),
)

/**
 * Ratio of measured Latin advances to [EbookPaginator.charEm].
 * The table is narrower than the serif used to draw, which pushed English
 * past the right margin. CJK stays 1 em and is not scaled.
 */
private fun ebookLatinScale(font: Int): Float {
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 1000f
        typeface = ebookTypeface(font)
    }
    val sample = "The quick brown fox jumps over the lazy dog."
    var estimated = 0f
    for (c in sample) estimated += EbookPaginator.charEm(c)
    if (estimated <= 0.01f) return 1f
    val measured = paint.measureText(sample) / 1000f
    return (measured / estimated).coerceIn(0.75f, 2f)
}

private fun ebookPaintFromSettings(dark: Boolean): EbookPaint {
    val (bg, fg) = ebookPageColors(Settings.ebookTheme.value, dark)
    return EbookPaint(font = Settings.ebookFont.value, bg = bg, fg = fg)
}

private fun ebookPageColors(theme: Int, dark: Boolean): Pair<Int, Int> {
    val grey = 0xFF202125.toInt()
    val white = android.graphics.Color.WHITE
    val black = android.graphics.Color.BLACK
    val light = 0xFFEEEEEE.toInt()
    return when (theme) {
        0 -> white to black
        2 -> grey to light
        3 -> if (dark) grey to light else white to black
        4 -> SOLARIZED_LIGHT_BACKGROUND.toInt() to SOLARIZED_LIGHT_FOREGROUND.toInt()
        5 -> SOLARIZED_DARK_BACKGROUND.toInt() to SOLARIZED_DARK_FOREGROUND.toInt()
        else -> black to light
    }
}

private fun ebookTypeface(font: Int): Typeface = when (font) {
    Settings.EBOOK_FONT_SANS -> Typeface.SANS_SERIF
    Settings.EBOOK_FONT_SYSTEM -> Typeface.DEFAULT
    else -> Typeface.SERIF
}

private fun drawEbookPage(
    bitmap: Bitmap,
    page: EbookPage,
    style: EbookStyle,
    colors: EbookPaint,
    imageBytes: (String) -> ByteArray? = { null },
) {
    val canvas = Canvas(bitmap)
    bitmap.eraseColor(colors.bg)
    val w = bitmap.width.toFloat().coerceAtLeast(1f)
    val h = bitmap.height.toFloat().coerceAtLeast(1f)
    val padX = w * style.margin
    val padY = if (colors.seamless) w * EbookPaginator.seamlessTopInset(page, style) else h * style.verticalMargin
    val contentW = (w - 2f * padX).coerceAtLeast(1f)
    val fontSize = w * style.fontFraction
    val baseFace = ebookTypeface(colors.font)
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = colors.fg
        textSize = fontSize
        typeface = baseFace
    }
    val onlyPicture = page.lines.singleOrNull()?.takeIf { it.fullPage && it.imageKey != null }
    if (onlyPicture != null) {
        drawEbookImage(canvas, imageBytes(onlyPicture.imageKey!!), 0f, 0f, w, h)
        return
    }
    var y = padY
    val maxY = h - padY
    for (line in page.lines) {
        val imageKey = line.imageKey
        if (imageKey != null) {
            val boxH = fontSize * line.heightEm
            if (!colors.seamless && y + boxH > maxY && y > padY) break
            drawEbookImage(canvas, imageBytes(imageKey), padX, y, contentW, boxH)
            y += boxH
            continue
        }
        if (line.text.isEmpty()) {
            y += fontSize * line.heightEm
            continue
        }
        val scale = line.scale.coerceAtLeast(0.5f)
        // Allow room for descenders at the bottom of tightly spaced strips.
        val baselineEm = if (colors.seamless) minOf(scale, line.heightEm - 0.2f * scale) else scale
        val baseline = y + fontSize * baselineEm
        if (!colors.seamless && baseline > maxY) break
        drawEbookLine(canvas, line, padX, baseline, contentW, fontSize, paint, baseFace)
        y += fontSize * line.heightEm.coerceAtLeast(scale)
    }
}

private fun drawEbookImage(
    canvas: Canvas,
    bytes: ByteArray?,
    left: Float,
    top: Float,
    width: Float,
    height: Float,
) {
    if (bytes == null || bytes.isEmpty() || width < 1f || height < 1f) return
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    val srcW = bounds.outWidth.coerceAtLeast(1)
    val srcH = bounds.outHeight.coerceAtLeast(1)
    while (srcW / sample > width * 2 && srcH / sample > height * 2 && sample < 32) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return
    val scale = minOf(width / bmp.width.coerceAtLeast(1), height / bmp.height.coerceAtLeast(1))
    val dw = bmp.width * scale
    val dh = bmp.height * scale
    val dest = RectF(left + (width - dw) / 2f, top + (height - dh) / 2f, left + (width + dw) / 2f, top + (height + dh) / 2f)
    canvas.drawBitmap(bmp, null, dest, Paint(Paint.FILTER_BITMAP_FLAG))
    bmp.recycle()
}

private fun drawEbookLine(
    canvas: Canvas,
    line: EbookLine,
    left: Float,
    y: Float,
    contentW: Float,
    fontSize: Float,
    paint: TextPaint,
    baseFace: Typeface,
) {
    val text = line.text
    if (text.isEmpty()) return
    val size = fontSize * line.scale.coerceAtLeast(0.5f)
    val ink = paint.color
    paint.textSize = size
    paint.isUnderlineText = false
    paint.isStrikeThruText = false
    paint.bgColor = 0
    val x0 = left + line.indentEm * fontSize
    if (line.quote) drawQuoteBar(canvas, paint, x0, y, size, fontSize)
    if (text.indexOf(EbookMarks.STYLE) < 0) {
        drawUnstyledEbookLine(canvas, line, text, x0, y, contentW, fontSize, paint, baseFace)
        return
    }
    drawStyledEbookLine(canvas, line, text, x0, y, contentW, fontSize, size, ink, paint, baseFace)
    paint.color = ink
    paint.isUnderlineText = false
    paint.isStrikeThruText = false
    paint.textSize = size
}

private fun drawQuoteBar(canvas: Canvas, paint: TextPaint, x0: Float, y: Float, size: Float, fontSize: Float) {
    val bar = x0 - fontSize * 0.5f
    val stroke = paint.strokeWidth
    val style = paint.style
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = (fontSize * 0.07f).coerceAtLeast(1f)
    canvas.drawLine(bar, y - size * 0.9f, bar, y + size * 0.22f, paint)
    paint.style = style
    paint.strokeWidth = stroke
}

private fun drawUnstyledEbookLine(
    canvas: Canvas,
    line: EbookLine,
    text: String,
    x0: Float,
    y: Float,
    contentW: Float,
    fontSize: Float,
    paint: TextPaint,
    baseFace: Typeface,
) {
    paint.typeface = plainEbookFace(line, baseFace)
    paint.isFakeBoldText = false
    drawPlainRun(canvas, text, x0, y, contentW - line.indentEm * fontSize, line.justify, line.align, paint)
}

private fun plainEbookFace(line: EbookLine, baseFace: Typeface): Typeface {
    if (line.code) return Typeface.MONOSPACE
    if (line.bold) return Typeface.create(baseFace, Typeface.BOLD)
    return baseFace
}

private fun drawStyledEbookLine(
    canvas: Canvas,
    line: EbookLine,
    text: String,
    x0: Float,
    y: Float,
    contentW: Float,
    fontSize: Float,
    size: Float,
    ink: Int,
    paint: TextPaint,
    baseFace: Typeface,
) {
    val runs = EbookMarks.runs(text)
    if (runs.isEmpty()) return
    val avail = (contentW - line.indentEm * fontSize).coerceAtLeast(1f)
    var natural = 0f
    var spaces = 0
    for (run in runs) {
        applyRun(paint, baseFace, line, run.bits, size)
        natural += paint.measureText(run.text)
        spaces += countSpaces(run.text)
    }
    val gap = justifyGap(line.justify, natural, avail, spaces)
    val align = if (gap > 0f) EbookMarks.LINE_START else line.align
    var x = lineOrigin(x0, natural, avail, align)
    for (run in runs) {
        x = drawStyledRun(canvas, paint, baseFace, line, run, x, y, size, gap, ink)
    }
}

private fun countSpaces(text: String): Int {
    var n = 0
    for (c in text) if (c == ' ') n++
    return n
}

private fun drawStyledRun(
    canvas: Canvas,
    paint: TextPaint,
    baseFace: Typeface,
    line: EbookLine,
    run: EbookMarks.Run,
    x0: Float,
    y: Float,
    size: Float,
    gap: Float,
    ink: Int,
): Float {
    applyRun(paint, baseFace, line, run.bits, size)
    val dy = runBaselineShift(run.bits, size)
    var x = x0
    var start = 0
    val body = run.text
    while (start < body.length) {
        val sp = body.indexOf(' ', start)
        val end = if (sp < 0) body.length else sp
        if (end > start) x = drawStyledWord(canvas, paint, body.substring(start, end), x, y + dy, run.bits, ink)
        if (sp < 0) break
        x += paint.measureText(" ") + gap
        start = sp + 1
    }
    return x
}

private fun runBaselineShift(bits: Int, size: Float): Float {
    if (bits and EbookMarks.SUP != 0) return -size * 0.34f
    if (bits and EbookMarks.SUB != 0) return size * 0.16f
    return 0f
}

private fun drawStyledWord(
    canvas: Canvas,
    paint: TextPaint,
    word: String,
    x: Float,
    y: Float,
    bits: Int,
    ink: Int,
): Float {
    val w = paint.measureText(word)
    if (bits and EbookMarks.MARK != 0) {
        paint.color = 0x55F6D56A
        canvas.drawRect(x, y - paint.textSize * 0.92f, x + w, y + paint.textSize * 0.22f, paint)
        paint.color = ink
    }
    canvas.drawText(word, x, y, paint)
    return x + w
}

private fun applyRun(paint: TextPaint, baseFace: Typeface, line: EbookLine, bits: Int, size: Float) {
    val bold = line.bold || bits and EbookMarks.BOLD != 0
    val italic = bits and EbookMarks.ITALIC != 0
    val code = line.code || bits and EbookMarks.CODE != 0
    paint.typeface = when {
        code && bold -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        code -> Typeface.MONOSPACE
        bold && italic -> Typeface.create(baseFace, Typeface.BOLD_ITALIC)
        bold -> Typeface.create(baseFace, Typeface.BOLD)
        italic -> Typeface.create(baseFace, Typeface.ITALIC)
        else -> baseFace
    }
    paint.isFakeBoldText = false
    paint.isUnderlineText = bits and EbookMarks.UNDER != 0
    paint.isStrikeThruText = bits and EbookMarks.STRIKE != 0
    paint.textSize = size * EbookMarks.sizeScale(bits)
}

/** A short line must stay ragged. Stretching a few leftover words opens huge gaps. */
private const val JUSTIFY_MIN_FILL = 0.82f

private fun lineOrigin(x0: Float, natural: Float, avail: Float, align: Int): Float {
    val slack = (avail - natural).coerceAtLeast(0f)
    return when (align) {
        EbookMarks.LINE_CENTER -> x0 + slack / 2f
        EbookMarks.LINE_END -> x0 + slack
        else -> x0
    }
}

private fun shouldJustify(justify: Boolean, natural: Float, avail: Float): Boolean {
    if (!justify || avail <= 1f) return false
    if (natural < avail * JUSTIFY_MIN_FILL) return false
    return avail - natural > 1f
}

private fun justifyGap(justify: Boolean, natural: Float, avail: Float, spaces: Int): Float {
    if (!shouldJustify(justify, natural, avail) || spaces <= 0) return 0f
    return (avail - natural) / spaces
}

private fun drawPlainRun(
    canvas: Canvas,
    text: String,
    x0: Float,
    y: Float,
    avail: Float,
    justify: Boolean,
    align: Int,
    paint: TextPaint,
) {
    val natural = paint.measureText(text)
    var spaces = 0
    for (c in text) if (c == ' ') spaces++
    if (!shouldJustify(justify, natural, avail)) {
        canvas.drawText(text, lineOrigin(x0, natural, avail, align), y, paint)
        return
    }
    if (spaces > 0) {
        val gap = (avail - natural) / spaces
        var x = x0
        var start = 0
        while (start < text.length) {
            val sp = text.indexOf(' ', start)
            val end = if (sp < 0) text.length else sp
            if (end > start) {
                val word = text.substring(start, end)
                canvas.drawText(word, x, y, paint)
                x += paint.measureText(word)
            }
            if (sp < 0) break
            x += paint.measureText(" ") + gap
            start = sp + 1
        }
        return
    }
    if (text.length <= 1) {
        canvas.drawText(text, x0, y, paint)
        return
    }
    val charGap = (avail - natural) / (text.length - 1)
    var x = x0
    for (i in text.indices) {
        val s = text[i].toString()
        canvas.drawText(s, x, y, paint)
        x += paint.measureText(s) + charGap
    }
}

private fun cappedBitmapSize(width: Int, height: Int): Pair<Int, Int> {
    val pixels = width.toLong() * height
    if (pixels <= MAX_VECTOR_PIXELS && width <= MAX_VECTOR_EDGE && height <= MAX_VECTOR_EDGE) {
        return width to height
    }
    val edgeScale = minOf(
        MAX_VECTOR_EDGE.toFloat() / width.coerceAtLeast(1),
        MAX_VECTOR_EDGE.toFloat() / height.coerceAtLeast(1),
        1f,
    )
    val pixelScale = kotlin.math.sqrt(MAX_VECTOR_PIXELS.toDouble() / pixels.coerceAtLeast(1L)).toFloat()
        .coerceAtMost(1f)
    val scale = minOf(edgeScale, pixelScale)
    return (width * scale).roundToInt().coerceAtLeast(1) to
        (height * scale).roundToInt().coerceAtLeast(1)
}

@Composable
context(_: DialogState)
private fun PdfReaderScreen(
    title: String,
    doc: PdfDocumentModel?,
    imageLoader: PageLoader?,
    error: String?,
    startPage: Int,
    progressGid: Long,
    onPageChanged: (Int) -> Unit,
    onClose: () -> Unit,
    onHopSibling: (next: Boolean) -> Unit,
    onDirectImageChanged: () -> Unit,
    onEbookReload: () -> Unit,
    sourceArgs: ReaderScreenArgs?,
) {
    val pageCount = imageLoader?.size ?: (doc?.pageCount ?: 0)
    val initial = startPage.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
    val scope = rememberCoroutineScope()
    val showSeekbar by Settings.showReaderSeekbar.collectAsState()
    val hideFab by Settings.readerHideFab.collectAsState()
    val hideTopBar by Settings.readerHideTopBar.collectAsState()
    val showPageNumber by Settings.showPageNumber.collectAsState()
    val readerPhotoGrid by Settings.readerPhotoGrid.collectAsState()
    val downloadNetworkThumbs by Settings.downloadNetworkPhotoGridThumb.collectAsState()
    val networkPdf = sourceArgs is ReaderScreenArgs.SmbStreamArchive ||
        sourceArgs is ReaderScreenArgs.WebDavStreamArchive
    var photoGridOpen by remember { mutableStateOf(false) }
    var contentsOpen by remember { mutableStateOf(false) }
    val thumbGridState = rememberLazyGridState()
    var thumbAspect by remember(doc) { mutableStateOf<Float?>(null) }
    val contentsListState = rememberLazyListState()
    val scrollGridToProgress by Settings.photoGridScrollToProgress.collectAsState()
    val directImage by Settings.pdfDirectImage.collectAsState()
    val comicDirect by Settings.comicEbookDirectImage.collectAsState()
    var appliedDirectImage by remember { mutableStateOf<Boolean?>(null) }
    var appliedComicDirect by remember { mutableStateOf<Boolean?>(null) }
    val mobiComic = isMobiContainerFileName(title) || when (sourceArgs) {
        is ReaderScreenArgs.Archive -> isMobiContainerFileName(
            ZipPaths.memberLeafName(sourceArgs.path) ?: sourceArgs.path,
        )
        is ReaderScreenArgs.SmbStreamArchive -> isMobiContainerFileName(sourceArgs.remotePath)
        is ReaderScreenArgs.WebDavStreamArchive -> isMobiContainerFileName(sourceArgs.remotePath)
        else -> false
    }
    LaunchedEffect(directImage, comicDirect) {
        val previousPdf = appliedDirectImage
        val previousComic = appliedComicDirect
        appliedDirectImage = directImage
        appliedComicDirect = comicDirect
        val pdfChanged = previousPdf != null && previousPdf != directImage
        val comicChanged = previousComic != null && previousComic != comicDirect
        if (mobiComic) {
            if (comicChanged) onDirectImageChanged()
        } else if (pdfChanged) {
            onDirectImageChanged()
        }
    }
    val fullscreen by Settings.fullscreen.collectAsState()
    val keepScreenOnMode by Settings.keepScreenOnMode.collectAsState { KeepScreenOnMode.fromPreference(it) }
    val twoFingerDoubleTapAction by Settings.readerTwoFingerDoubleTap.collectAsState {
        TwoFingerDoubleTapAction.fromPreference(it)
    }
    val volumeKeysMode by Settings.readWithVolumeKeysMode.collectAsState()
    val volumeKeysInverted by Settings.readWithVolumeKeysInverted.collectAsState()
    val uiController = rememberSystemUiController()
    val appDarkTheme = isSystemInDarkTheme()
    val isEbook = (doc as? PdfDocumentModel.Vector)?.isEbook == true
    val ebookFont by Settings.ebookFont.collectAsState()
    val ebookFontSize by Settings.ebookFontSize.collectAsState()
    val ebookLineHeight by Settings.ebookLineHeight.collectAsState()
    val ebookParagraph by Settings.ebookParagraphSpacing.collectAsState()
    val ebookIndent by Settings.ebookIndent.collectAsState()
    val ebookAlign by Settings.ebookAlign.collectAsState()
    val ebookBookAlign by Settings.ebookBookAlign.collectAsState()
    val ebookShowPictures by Settings.ebookShowPictures.collectAsState()
    val ebookMargin by Settings.ebookMargin.collectAsState()
    val ebookVerticalMargin by Settings.ebookVerticalMargin.collectAsState()
    val ebookParaMode by Settings.ebookParagraphMode.collectAsState()
    val ebookTheme by Settings.ebookTheme.collectAsState()
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val ebookCharset by Settings.ebookCharset.collectAsState()
    var appliedEbookCharset by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(ebookCharset, isEbook) {
        if (!isEbook) {
            appliedEbookCharset = ebookCharset
            return@LaunchedEffect
        }
        val previous = appliedEbookCharset
        appliedEbookCharset = ebookCharset
        if (previous != null && previous != ebookCharset) onEbookReload()
    }
    val ebookLayout = remember(
        ebookFontSize,
        ebookLineHeight,
        ebookParagraph,
        ebookIndent,
        ebookFont,
        ebookAlign,
        ebookBookAlign,
        ebookShowPictures,
        ebookMargin,
        ebookVerticalMargin,
        ebookParaMode,
    ) {
        EbookStyle(
            fontSize = ebookFontSize,
            lineHeightPercent = ebookLineHeight.coerceIn(100, 200),
            paragraphPercent = ebookParagraph.coerceIn(0, 200),
            indentEm = ebookIndent.coerceIn(0, 2),
            marginPercent = ebookMargin.coerceIn(4, 12),
            verticalMarginPercent = ebookVerticalMargin.coerceIn(0, 12),
            justify = ebookAlignJustifies(ebookAlign),
            hyphenate = ebookAlignHyphenates(ebookAlign),
            bookFormat = ebookBookAlign,
            latinScale = ebookLatinScale(ebookFont),
            showPictures = ebookShowPictures,
            paragraphMode = ebookParaMode.coerceIn(0, 2),
        )
    }
    val readingMode by Settings.readingMode.collectAsState {
        ReadingModeType.fromPdfPreference(it)
    }
    val seamlessScrolling by Settings.ebookSeamlessScrolling.collectAsState()
    val seamless = seamlessScrolling && !isLandscape && readingMode == ReadingModeType.WEBTOON
    val ebookPaint = remember(ebookFont, ebookTheme, appDarkTheme, seamless) {
        val (bg, fg) = ebookPageColors(ebookTheme, appDarkTheme)
        EbookPaint(seamless = seamless, font = ebookFont, bg = bg, fg = fg)
    }
    var ebookStyleGen by remember { mutableIntStateOf(0) }
    SideEffect {
        uiController.statusBarDarkContentEnabled = appDarkTheme
    }
    DisposableEffect(uiController) {
        uiController.showTransientSystemBarsBySwipe = true
        if (Settings.fullscreen.value) {
            uiController.isSystemBarsVisible = false
        }
        onDispose {
            uiController.isSystemBarsVisible = true
            uiController.showTransientSystemBarsBySwipe = false
        }
    }
    LaunchedEffect(fullscreen, uiController) {
        if (fullscreen) {
            uiController.isSystemBarsVisible = false
            uiController.showTransientSystemBarsBySwipe = true
        } else {
            uiController.isSystemBarsVisible = true
        }
    }
    val isWebtoon = ReadingModeType.isWebtoon(readingMode)
    val dualPagePref by Settings.dualPageLandscape.collectAsState()
    val dualPageGap by Settings.dualPageGap.collectAsState()
    val webtoonLandscapeMode by Settings.pdfWebtoonLandscapeMode.collectAsState()
    val webtoonRtl by Settings.webtoonRtl.collectAsState()
    val effectiveWebtoonMode = if (isEbook && webtoonLandscapeMode == Settings.WEBTOON_LANDSCAPE_DUAL) {
        Settings.WEBTOON_LANDSCAPE_HORIZONTAL
    } else {
        webtoonLandscapeMode
    }
    val dualActive = dualPageActive(dualPagePref, isLandscape)
    val pagerDual = isPagerDual(dualActive, readingMode)
    val webtoonHorizontal = isWebtoonHorizontalMode(effectiveWebtoonMode, isLandscape, readingMode)
    val webtoonDual = isWebtoonDualMode(effectiveWebtoonMode, isLandscape, readingMode)
    val dualSpreadActive = pagerDual || webtoonDual
    var measuredViewerAspect by remember { mutableFloatStateOf(0f) }
    var measuredViewerWidthDp by remember { mutableFloatStateOf(0f) }
    var measuredViewerHeightDp by remember { mutableFloatStateOf(0f) }
    var measuredAtScreenWidthDp by remember { mutableIntStateOf(0) }
    var measuredAtScreenHeightDp by remember { mutableIntStateOf(0) }
    val singlePageEbook = isEbook && !isWebtoon && !pagerDual
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val screenHeightDp = LocalConfiguration.current.screenHeightDp.coerceAtLeast(1)
    val screenAspect = screenWidthDp.toFloat() / screenHeightDp.toFloat()
    val viewerSizeCurrent = measuredAtScreenWidthDp == screenWidthDp &&
        measuredAtScreenHeightDp == screenHeightDp &&
        measuredViewerWidthDp > 0f
    val viewerWidthDp = if (viewerSizeCurrent) measuredViewerWidthDp else screenWidthDp.toFloat()
    val viewerHeightDp = if (viewerSizeCurrent) measuredViewerHeightDp else screenHeightDp.toFloat()
    // Webtoon horizontal/dual sizes each text page to half the viewer so two pages fill
    // one screen, same as single-page dual.
    val ebookHalfPage = pagerDual || (isEbook && (webtoonHorizontal || webtoonDual))
    val ebookPageAspect = if (!singlePageEbook) {
        ebookTextPageAspect(
            viewerWidthDp,
            viewerHeightDp,
            halfWidth = ebookHalfPage,
            lockToViewer = isEbook && webtoonHorizontal,
        )
    } else {
        (if (measuredViewerAspect > 0f && viewerSizeCurrent) measuredViewerAspect else screenAspect).coerceIn(0.3f, 2.5f)
    }
    val displayedPageWidthDp = ebookDisplayedPageWidthDp(
        viewerWidthDp,
        viewerHeightDp,
        ebookPageAspect,
        halfWidth = ebookHalfPage,
    )
    val pagedEbookLayout = remember(ebookLayout, ebookPageAspect, displayedPageWidthDp, ebookFontSize) {
        ebookLayout.copy(
            pageAspect = ebookPageAspect,
            fontSize = ebookDisplayFontSize(ebookFontSize, displayedPageWidthDp),
        )
    }
    // Off (default): compose a page as it reaches the screen. On: keep the next page composed.
    val composeAhead by Settings.vectorComposeAhead.collectAsState()
    var keptIndex by remember { mutableIntStateOf(initial) }
    var keptOffset by remember { mutableIntStateOf(0) }
    val listState = key(composeAhead, if (composeAhead) webtoonHorizontal else false) {
        if (composeAhead) {
            val fraction = if (webtoonHorizontal) {
                WEBTOON_HORIZONTAL_CACHE_FRACTION
            } else {
                SCROLL_FRACTION
            }
            rememberLazyListState(
                LazyLayoutCacheWindow(fraction, fraction),
                keptIndex,
                keptOffset,
            )
        } else {
            rememberLazyListState(keptIndex, keptOffset)
        }
    }
    SideEffect {
        keptIndex = listState.firstVisibleItemIndex
        keptOffset = listState.firstVisibleItemScrollOffset
    }
    val tapRtl = readingMode == ReadingModeType.RIGHT_TO_LEFT || (webtoonHorizontal && webtoonRtl)
    val landscapeCoverMode by Settings.landscapeCover.collectAsState()
    var page0Landscape by remember(doc, imageLoader) { mutableStateOf(false) }
    LaunchedEffect(doc, imageLoader, dualSpreadActive, landscapeCoverMode) {
        // Opening page 0 just to read its aspect parses that page. Skip it unless a
        // side-by-side spread actually needs to know whether the cover is landscape.
        if (!dualSpreadActive || landscapeCoverMode != Settings.LANDSCAPE_COVER_AUTO) {
            page0Landscape = false
            return@LaunchedEffect
        }
        page0Landscape = when {
            imageLoader != null -> (imageLoader.pages.getOrNull(0)?.layoutAspect ?: 0f) > 1f
            doc is PdfDocumentModel.Vector -> withContext(Dispatchers.IO) {
                runCatching { doc.session.pageAspect(0) }.getOrDefault(0f) > 1f
            }
            else -> false
        }
    }
    val landscapeCover = dualSpreadActive && when (landscapeCoverMode) {
        Settings.LANDSCAPE_COVER_ON -> true
        Settings.LANDSCAPE_COVER_OFF -> false
        else -> page0Landscape
    }
    val pageCountState = rememberUpdatedState(pageCount)
    val pagerDualState = rememberUpdatedState(pagerDual)
    val coverState = rememberUpdatedState(landscapeCover)
    val pagerState = rememberPagerState(initialPage = initial) {
        val count = pageCountState.value
        if (pagerDualState.value) {
            dualSpreadCount(count, coverState.value).coerceAtLeast(1)
        } else {
            count.coerceAtLeast(1)
        }
    }
    fun realPageIndex(): Int {
        // derivedStateOf keeps the first realPageIndex. Read the session
        // count here; the composition-local pageCount stays at open time.
        val n = imageLoader?.size ?: (doc?.pageCount ?: 0)
        val raw = if (isWebtoon) {
            val slot = listState.layoutInfo.webtoonReadingIndex(webtoonHorizontal)
                ?: listState.firstVisibleItemIndex
            if (webtoonDual) dualFirstPageIndex(slot, landscapeCover) else slot
        } else if (pagerDual) {
            dualFirstPageIndex(pagerState.currentPage, landscapeCover)
        } else {
            pagerState.currentPage
        }
        return raw.coerceIn(0, (n - 1).coerceAtLeast(0))
    }
    val currentPage by remember(imageLoader, doc, pagerDual, webtoonDual, landscapeCover, isWebtoon, webtoonHorizontal) {
        derivedStateOf {
            val n = imageLoader?.size ?: (doc?.pageCount ?: 0)
            if (n <= 0) 0 else (realPageIndex() + 1).coerceIn(1, n)
        }
    }
    LaunchedEffect(photoGridOpen) {
        if (!photoGridOpen || !scrollGridToProgress || pageCount <= 0) return@LaunchedEffect
        thumbGridState.scrollToItem((currentPage - 1).coerceIn(0, pageCount - 1))
    }
    val pagerNavigation by Settings.readerPagerNav.collectAsState()
    val pagerInvertMode by Settings.readerPagerNavInverted.collectAsState()
    val webtoonNavigation by Settings.readerWebtoonNav.collectAsState()
    val webtoonInvertMode by Settings.readerWebtoonNavInverted.collectAsState()
    val navigationType = if (isWebtoon) webtoonNavigation else pagerNavigation
    val invertMode = if (isWebtoon) webtoonInvertMode else pagerInvertMode
    val navigation = remember(navigationType, readingMode) {
        ViewerNavigation.fromPreference(navigationType, ReadingModeType.isVertical(readingMode))
    }
    val regions = remember(navigation, invertMode) {
        navigation.regions(TappingInvertMode.entries[invertMode])
    }
    val navigator by rememberUpdatedState(regions)
    var showNavigationOverlay by remember {
        val showOnStart = Settings.showNavigationOverlayNewUser.value ||
            Settings.showNavigationOverlayOnStart.value
        Settings.showNavigationOverlayNewUser.value = false
        mutableStateOf(showOnStart)
    }
    var skipPagerNavHint by remember { mutableStateOf(true) }
    var skipWebtoonNavHint by remember { mutableStateOf(true) }
    LaunchedEffect(pagerNavigation, pagerInvertMode) {
        if (skipPagerNavHint) {
            skipPagerNavHint = false
            return@LaunchedEffect
        }
        if (!isWebtoon) showNavigationOverlay = true
    }
    LaunchedEffect(webtoonNavigation, webtoonInvertMode) {
        if (skipWebtoonNavHint) {
            skipWebtoonNavHint = false
            return@LaunchedEffect
        }
        if (isWebtoon) showNavigationOverlay = true
    }
    var appbarVisible by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    val chromeVisible by rememberUpdatedState(appbarVisible)
    LaunchedEffect(fullscreen) {
        snapshotFlow { appbarVisible }.collect { visible ->
            uiController.isSystemBarsVisible = visible || !fullscreen
            uiController.showTransientSystemBarsBySwipe = true
        }
    }
    var suppressPageClick by remember { mutableStateOf(false) }
    var viewportPx by remember { mutableStateOf(IntSize.Zero) }
    val hopSibling by rememberUpdatedState(onHopSibling)
    val tapPolicy = readerTapPolicy()
    val doubleTapListener = remember(navigator, onClose, viewportPx, readingMode, webtoonHorizontal) {
        GalleryDoubleTap(
            isRtl = tapRtl,
            getViewportSize = {
                Size(viewportPx.width.toFloat(), viewportPx.height.toFloat())
            },
            getNavigator = { navigator },
            onPrevFolder = { hopSibling(false) },
            onNextFolder = { hopSibling(true) },
            onBack = onClose,
        )
    }
    LaunchedEffect(error) {
        if (error != null) appbarVisible = true
    }
    LaunchedEffect(imageLoader) {
        val loader = imageLoader ?: return@LaunchedEffect
        snapshotFlow {
            val count = loader.size
            if (count <= 0) return@snapshotFlow null
            val last = count - 1
            val visibleItems = listState.layoutInfo.visibleItemsInfo
            val fallback = listState.firstVisibleItemIndex.coerceIn(0, last)
            val first = visibleItems.minOfOrNull { it.index }?.coerceIn(0, last) ?: fallback
            val end = visibleItems.maxOfOrNull { it.index }?.coerceIn(first, last) ?: fallback
            ReaderNavigation(
                anchor = listState.firstVisibleItemIndex.coerceIn(first, end),
                visiblePages = first..end,
                kind = if (listState.isScrollInProgress) {
                    NavigationKind.Scroll
                } else {
                    NavigationKind.Settled
                },
            )
        }.distinctUntilChanged().collect { navigation ->
            if (navigation != null) loader.navigate(navigation)
        }
    }
    LaunchedEffect(imageLoader) {
        val loader = imageLoader ?: return@LaunchedEffect
        with(Settings) {
            merge(
                stripExtraneousAds.changesFlow(),
                readerHardwareBitmap.changesFlow(),
                readerLibDirectBitmap.changesFlow(),
                readerDecodeSize.changesFlow(),
                readerHiResOptimize.changesFlow(),
                readerComicRendering.changesFlow(),
                readerDecodeScaler.changesFlow(),
                readerHiResSoftwareDownscale.changesFlow(),
                readerAdvancedColor.changesFlow(),
                readerHdrToneMapper.changesFlow().filter { !readerHdrDisplay.value },
                readerHdrAutoToneCurve.changesFlow().filter { readerSdrToneMappingEnabled && ReaderToneMapper.fromPreference(readerHdrToneMapper.value).custom },
                readerHdrToneShoulder.changesFlow().filter { readerSdrToneMappingEnabled && ReaderToneMapper.fromPreference(readerHdrToneMapper.value).custom },
                readerHdrToneRange.changesFlow().filter { readerSdrToneMappingEnabled && ReaderToneMapper.fromPreference(readerHdrToneMapper.value).custom },
                readerHdrDisplay.changesFlow().filter { readerHdrToneMapper.value != 0 },
                readerOppoProxdr.changesFlow(),
            ).collect {
                loader.restart()
            }
        }
    }
    LaunchedEffect(imageLoader) {
        val loader = imageLoader ?: return@LaunchedEffect
        merge(
            Settings.preloadImage.changesFlow(),
            Settings.readerDecodeAhead.changesFlow(),
        ).collect {
            loader.replan()
        }
    }
    var anchorPage by remember { mutableIntStateOf(initial) }
    suspend fun jumpToPdfPage(index: Int) {
        val n = imageLoader?.size ?: (doc?.pageCount ?: 0)
        val target = index.coerceIn(0, (n - 1).coerceAtLeast(0))
        anchorPage = target
        if (isWebtoon) {
            val slot = if (webtoonDual) dualSpreadIndex(target, landscapeCover) else target
            listState.scrollToItem(slot)
        } else {
            val slot = if (pagerDual) dualSpreadIndex(target, landscapeCover) else target
            pagerState.scrollToPage(slot)
        }
        onPageChanged(target)
    }
    suspend fun stepPdfPage(forward: Boolean) {
        when {
            webtoonHorizontal -> if (forward) listState.scrollRight() else listState.scrollLeft()
            isWebtoon -> if (forward) listState.scrollDown() else listState.scrollUp()
            else -> {
                val delta = if (forward) 1 else -1
                val last = (pagerState.pageCount - 1).coerceAtLeast(0)
                pagerState.animateScrollToPage((pagerState.currentPage + delta).coerceIn(0, last))
            }
        }
    }
    LaunchedEffect(doc, imageLoader, startPage) {
        if (doc == null || pageCount <= 0) return@LaunchedEffect
        jumpToPdfPage(startPage)
    }
    val currentPageRef = rememberUpdatedState(currentPage)
    LaunchedEffect(doc, pagedEbookLayout, ebookPaint) {
        val vector = doc as? PdfDocumentModel.Vector ?: return@LaunchedEffect
        val session = vector.session as? EbookSession ?: return@LaunchedEffect
        val anchor = session.anchorAt((currentPageRef.value - 1).coerceAtLeast(0))
        val remapped = withContext(Dispatchers.IO) {
            session.applyPaint(ebookPaint)
            session.applyLayout(pagedEbookLayout)
        }
        vector.chapters = session.toc
        ebookStyleGen = session.styleGeneration
        if (remapped) {
            val target = session.pageIndexFor(anchor)
            val needed = session.pageCount.coerceAtLeast(1)
            val slots = if (dualSpreadActive) {
                dualSpreadCount(needed, landscapeCover).coerceAtLeast(1)
            } else {
                needed
            }
            // scrollToPage clamps to the pager's previous page count.
            if (isWebtoon) {
                snapshotFlow { listState.layoutInfo.totalItemsCount }.first { it >= slots }
            } else {
                snapshotFlow { pagerState.pageCount }.first { it >= slots }
            }
            jumpToPdfPage(target)
        }
    }
    var layoutReady by remember { mutableStateOf(false) }
    LaunchedEffect(readingMode, pagerDual, webtoonHorizontal, webtoonDual, landscapeCover) {
        if (!layoutReady) {
            layoutReady = true
            return@LaunchedEffect
        }
        if (pageCount <= 0) return@LaunchedEffect
        jumpToPdfPage(anchorPage)
    }
    LaunchedEffect(doc, readingMode, pagerDual, webtoonDual, landscapeCover) {
        if (doc == null) return@LaunchedEffect
        snapshotFlow { realPageIndex() }
            .distinctUntilChanged()
            .collect {
                anchorPage = it
                onPageChanged(it)
            }
    }
    LaunchedEffect(progressGid, doc, readingMode, pagerDual, webtoonDual, landscapeCover) {
        if (progressGid == 0L || doc == null) return@LaunchedEffect
        snapshotFlow { realPageIndex() }
            .distinctUntilChanged()
            .debounce(1_000)
            .collect { page ->
                runCatching { EhDB.putReadProgress(progressGid, page) }
            }
    }
    val scaleType by Settings.imageScaleType.collectAsState()
    // PDF reader currently ignores Settings.cropBorder (keep cropPdfBitmapBorder wiring intact).
    val pdfCropBorders = false
    Box(
        modifier = Modifier
            .keyEventHandler(
                volumeKeysEnabled = { volumeKeysMode != Settings.READER_VOLUME_KEYS_OFF && !appbarVisible },
                volumeKeysInverted = { volumeKeysInverted },
                movePrevious = { scope.launch { stepPdfPage(forward = false) } },
                moveNext = { scope.launch { stepPdfPage(forward = true) } },
                volumePrevious = {
                    if (volumeKeysMode == Settings.READER_VOLUME_KEYS_CHANGE_GALLERIES) {
                        hopSibling(false)
                    } else {
                        scope.launch { stepPdfPage(forward = false) }
                    }
                },
                volumeNext = {
                    if (volumeKeysMode == Settings.READER_VOLUME_KEYS_CHANGE_GALLERIES) {
                        hopSibling(true)
                    } else {
                        scope.launch { stepPdfPage(forward = true) }
                    }
                },
            )
            .focusRequester(focusRequester)
            .focusable()
            .fillMaxSize()
            .background(if (isEbook) Color(ebookPaint.bg.toLong() and 0xFFFFFFFFL) else PageBackdrop)
            .readerKeepScreenOn(keepScreenOnMode).collapseReaderPlayerOnOutsideInput(appbarVisible),
    ) {
        LaunchedEffect(Unit) {
            focusRequester.requestFocus()
        }
        when {
            error != null -> {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(error, color = Color.White, modifier = Modifier.padding(24.dp))
                }
            }
            doc == null -> {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }
            else -> key(progressGid, sourceArgs, tapPolicy) {
                val taps = rememberReaderTaps(doubleTapListener, tapPolicy)
                var viewportBoundsInRoot by remember { mutableStateOf(Rect.Zero) }
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .readerTwoFingerDoubleTap(
                            action = twoFingerDoubleTapAction,
                            isDocument = true,
                            onGoToFirstPage = { scope.launch { jumpToPdfPage(0) } },
                        )
                        .onGloballyPositioned { viewportBoundsInRoot = it.boundsInRoot() },
                ) {
                    val widthPx = with(LocalDensity.current) { maxWidth.roundToPx() }
                    val zoomableState = rememberZoomableState(zoomSpec = PdfZoomSpec)
                    val zoomedIn = (zoomableState.zoomFraction ?: 0f) > 0.01f
                    val gestures = if (zoomedIn) {
                        EnabledZoomGestures.ZoomAndPan
                    } else {
                        EnabledZoomGestures(zoom = true, pan = false)
                    }
                    val liveZoom by remember {
                        derivedStateOf {
                            val t = zoomableState.contentTransformation
                            if (!t.isSpecified) 1f else t.scale.scaleX.coerceAtLeast(1f)
                        }
                    }
                    var renderZoom by remember { mutableFloatStateOf(1f) }
                    LaunchedEffect(zoomableState) {
                        snapshotFlow { liveZoom }
                            .debounce(120)
                            .distinctUntilChanged { a, b -> abs(a - b) < 0.08f }
                            .collect { renderZoom = it }
                    }
                    var settledViewportTick by remember { mutableIntStateOf(0) }
                    LaunchedEffect(zoomableState, listState, isWebtoon) {
                        if (!isWebtoon) return@LaunchedEffect
                        snapshotFlow {
                            val t = zoomableState.contentTransformation
                            val scale = if (!t.isSpecified) 1f else t.scale.scaleX.coerceAtLeast(1f)
                            if (scale <= ZOOM_RERENDER_THRESHOLD && renderZoom <= ZOOM_RERENDER_THRESHOLD) {
                                0L
                            } else {
                                val offset = if (!t.isSpecified) Offset.Zero else t.offset
                                val qx = (offset.x / 8f).roundToInt().toLong()
                                val qy = (offset.y / 8f).roundToInt().toLong()
                                val qScale = (scale * 100f).roundToInt().toLong()
                                val scroll = listState.firstVisibleItemIndex.toLong() * 100_000L +
                                    (listState.firstVisibleItemScrollOffset / 8).toLong()
                                (qScale shl 48) xor (qx shl 32) xor (qy shl 16) xor scroll
                            }
                        }
                            .distinctUntilChanged()
                            .debounce(120)
                            .collect {
                                settledViewportTick++
                            }
                    }
                    val heightPx = with(LocalDensity.current) { maxHeight.roundToPx() }.coerceAtLeast(1)
                    if (isEbook && widthPx > 0) {
                        val next = widthPx.toFloat() / heightPx.toFloat()
                        val widthDp = maxWidth.value
                        val heightDp = maxHeight.value
                        SideEffect {
                            if (abs(measuredViewerWidthDp - widthDp) > 1f) measuredViewerWidthDp = widthDp
                            if (abs(measuredViewerHeightDp - heightDp) > 1f) measuredViewerHeightDp = heightDp
                            if (measuredAtScreenWidthDp != screenWidthDp) measuredAtScreenWidthDp = screenWidthDp
                            if (measuredAtScreenHeightDp != screenHeightDp) measuredAtScreenHeightDp = screenHeightDp
                            if (singlePageEbook && abs(measuredViewerAspect - next) > 0.02f) {
                                measuredViewerAspect = next
                            }
                        }
                    }
                    // Contain the page. Single-page text uses the viewer aspect so Fit
                    // fills the screen; webtoon stays an A-series sheet.
                    val ebookScaleType = 1
                    val vectorScaleType = if (isEbook) ebookScaleType else scaleType
                    var appliedScale by remember { mutableIntStateOf(scaleType) }
                    LaunchedEffect(scaleType) {
                        if (appliedScale == scaleType) return@LaunchedEffect
                        appliedScale = scaleType
                        zoomableState.resetZoom()
                    }
                    var multiTouch by remember { mutableStateOf(false) }
                    val webtoonPressHoldZoom = rememberPressHoldZoom(zoomableState)
                    val viewerModifier = Modifier
                        .fillMaxSize()
                        .readerFastTaps(taps) { if (!suppressPageClick) appbarVisible = !appbarVisible }
                        .onSizeChanged { size ->
                            if (size != viewportPx) viewportPx = size
                        }
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    multiTouch = event.changes.count { it.pressed } >= 2
                                    if (event.changes.any { it.changedToDown() }) {
                                        val hide = chromeVisible
                                        suppressPageClick = hide
                                        if (hide) appbarVisible = false
                                    }
                                }
                            }
                        }
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                waitForUpOrCancellation()
                                showNavigationOverlay = false
                            }
                        }
                        .thenIf(isWebtoon) {
                            then(webtoonPressHoldZoom.releaseModifier)
                                .readerZoomable(
                                    state = zoomableState,
                                    gestures = gestures,
                                    onClick = { offset ->
                                        val w = viewportPx.width.takeIf { it > 0 }
                                            ?: listState.layoutInfo.viewportSize.width
                                        val h = viewportPx.height.takeIf { it > 0 }
                                            ?: listState.layoutInfo.viewportSize.height
                                        if (w <= 0 || h <= 0) return@readerZoomable
                                        when (navigator.getAction(Offset(offset.x / w, offset.y / h))) {
                                            NavigationRegion.MENU -> {
                                                if (taps.listener == null && !suppressPageClick) appbarVisible = !appbarVisible
                                            }
                                            NavigationRegion.NEXT -> {
                                                scope.launch { stepPdfPage(forward = true) }
                                            }
                                            NavigationRegion.PREV -> {
                                                scope.launch { stepPdfPage(forward = false) }
                                            }
                                            NavigationRegion.RIGHT -> {
                                                scope.launch { stepPdfPage(forward = !tapRtl) }
                                            }
                                            NavigationRegion.LEFT -> {
                                                scope.launch { stepPdfPage(forward = tapRtl) }
                                            }
                                        }
                                    },
                                    onLongClick = webtoonPressHoldZoom.onLongClick,
                                    taps = taps,
                                )
                        }
                        .then(
                            if (isWebtoon) {
                                Modifier.readerMouseWheelList(listState)
                            } else {
                                Modifier.readerMouseWheelPages { forward -> stepPdfPage(forward) }
                            },
                        )
                    val sidePadding = with(LocalDensity.current) {
                        val edge = if (webtoonHorizontal) heightPx else widthPx
                        (edge * Settings.webtoonSidePadding.value / 100f).toDp()
                    }
                    val pageGap = if (readingMode == ReadingModeType.CONTINUOUS_VERTICAL) 15.dp else 0.dp
                    var dualZoom by remember { mutableFloatStateOf(1f) }
                    val pageClick: (Offset) -> Unit = { offset ->
                        val w = viewportPx.width.takeIf { it > 0 } ?: widthPx
                        val h = viewportPx.height.takeIf { it > 0 } ?: heightPx
                        if (w > 0 && h > 0) {
                            when (navigator.getAction(Offset(offset.x / w, offset.y / h))) {
                                NavigationRegion.MENU -> {
                                    if (taps.listener == null && !suppressPageClick) appbarVisible = !appbarVisible
                                }
                                NavigationRegion.NEXT -> scope.launch { stepPdfPage(forward = true) }
                                NavigationRegion.PREV -> scope.launch { stepPdfPage(forward = false) }
                                NavigationRegion.RIGHT -> scope.launch { stepPdfPage(forward = !tapRtl) }
                                NavigationRegion.LEFT -> scope.launch { stepPdfPage(forward = tapRtl) }
                            }
                        }
                    }
                    val pageAt: @Composable (Int, PdfPageBox, Int, Int) -> Unit =
                        { index, box, cellW, cellH ->
                            val viewport = Size(cellW.toFloat(), cellH.toFloat())
                            when {
                                imageLoader != null && box == PdfPageBox.Single -> {
                                    val page = imageLoader.pages.getOrNull(index)
                                    if (page != null) {
                                        PdfSingleImagePage(
                                            page = page,
                                            pageLoader = imageLoader,
                                            viewWidthPx = cellW,
                                            viewHeightPx = cellH,
                                            scaleType = scaleType,
                                            isRtl = readingMode == ReadingModeType.RIGHT_TO_LEFT,
                                            isVertical = readingMode == ReadingModeType.VERTICAL,
                                            onClick = pageClick,
                                            taps = taps,
                                        )
                                    }
                                }
                                imageLoader != null -> {
                                    val page = imageLoader.pages.getOrNull(index)
                                    if (page != null) {
                                        val scale = when (box) {
                                            PdfPageBox.Strip -> ContentScale.FillHeight
                                            PdfPageBox.Webtoon -> ContentScale.FillWidth
                                            PdfPageBox.Cell -> ContentScale.Fit
                                            PdfPageBox.Single -> ContentScale.fromPreferences(
                                                scaleType,
                                                Size(page.layoutAspect.coerceAtLeast(0.01f), 1f),
                                                viewport,
                                            )
                                        }
                                        PagerItem(
                                            page = page,
                                            pageLoader = imageLoader,
                                            contentScale = scale,
                                            viewportSize = viewport,
                                            allowDisplayScaler = false,
                                            allowGrayscaleDithering = false,
                                            horizontalStrip = box == PdfPageBox.Strip,
                                            modifier = if (box == PdfPageBox.Strip) {
                                                Modifier.fillMaxHeight()
                                            } else {
                                                Modifier.fillMaxSize()
                                            },
                                        )
                                    }
                                }
                                doc is PdfDocumentModel.Vector -> if (box == PdfPageBox.Single) {
                                    PdfSingleVectorPage(
                                        session = doc.session,
                                        index = index,
                                        viewWidthPx = cellW,
                                        viewHeightPx = cellH,
                                        scaleType = vectorScaleType,
                                        isRtl = readingMode == ReadingModeType.RIGHT_TO_LEFT,
                                        isVertical = readingMode == ReadingModeType.VERTICAL,
                                        taps = taps,
                                        onClick = pageClick,
                                        styleGeneration = ebookStyleGen,
                                        containPage = isEbook,
                                        cropBorders = pdfCropBorders,
                                    )
                                } else {
                                    PdfVectorPage(
                                        session = doc.session,
                                        index = index,
                                        zoom = if (isWebtoon) renderZoom else dualZoom,
                                        viewWidthPx = cellW,
                                        viewHeightPx = cellH,
                                        box = box,
                                        scaleType = if (box == PdfPageBox.Cell || isEbook) {
                                            ebookScaleType
                                        } else {
                                            scaleType
                                        },
                                        styleGeneration = ebookStyleGen,
                                        containPage = isEbook,
                                        cropBorders = pdfCropBorders,
                                        viewportZoomOnly = isWebtoon,
                                        viewportBoundsInRoot = viewportBoundsInRoot,
                                        settledViewportTick = settledViewportTick,
                                    )
                                }
                            }
                        }
                    if (isWebtoon) {
                        readerDrawScaleProvider(zoomableState) {
                            key(webtoonHorizontal, webtoonRtl, webtoonDual, landscapeCover) {
                                if (webtoonHorizontal) {
                                    LazyRow(
                                        state = listState,
                                        reverseLayout = webtoonRtl,
                                        userScrollEnabled = !multiTouch,
                                        contentPadding = PaddingValues(vertical = sidePadding),
                                        horizontalArrangement = Arrangement.spacedBy(pageGap),
                                        modifier = viewerModifier,
                                    ) {
                                        items(pageCount, key = { it }) { index ->
                                            pageAt(index, PdfPageBox.Strip, widthPx, heightPx)
                                        }
                                    }
                                } else if (webtoonDual) {
                                    val spreadCount = dualSpreadCount(pageCount, landscapeCover)
                                    val sidePaddingPx = with(LocalDensity.current) { (sidePadding * 2).roundToPx() }
                                    val stripWidthPx = (widthPx - sidePaddingPx).coerceAtLeast(1)
                                    LazyColumn(
                                        state = listState,
                                        userScrollEnabled = !multiTouch,
                                        contentPadding = PaddingValues(horizontal = sidePadding),
                                        verticalArrangement = Arrangement.spacedBy(pageGap),
                                        modifier = viewerModifier,
                                    ) {
                                        items(
                                            count = spreadCount,
                                            key = { dualFirstPageIndex(it, landscapeCover) },
                                        ) { spread ->
                                            val (leftIdx, rightIdx) = dualLeftRight(
                                                spread,
                                                pageCount,
                                                isRtl = false,
                                                cover = landscapeCover,
                                            )
                                            if (leftIdx != null && rightIdx != null) {
                                                var leftAspect by remember(leftIdx, ebookStyleGen) {
                                                    mutableFloatStateOf(
                                                        imageLoader?.pages?.getOrNull(leftIdx)?.layoutAspect
                                                            ?.takeIf { it > 0f } ?: (1f / 1.414f),
                                                    )
                                                }
                                                var rightAspect by remember(rightIdx, ebookStyleGen) {
                                                    mutableFloatStateOf(
                                                        imageLoader?.pages?.getOrNull(rightIdx)?.layoutAspect
                                                            ?.takeIf { it > 0f } ?: (1f / 1.414f),
                                                    )
                                                }
                                                LaunchedEffect(leftIdx, rightIdx, doc, imageLoader, ebookStyleGen) {
                                                    if (doc is PdfDocumentModel.Vector) {
                                                        val (la, ra) = withContext(Dispatchers.IO) {
                                                            val l = runCatching { doc.session.pageAspect(leftIdx) }.getOrDefault(1f / 1.414f)
                                                            val r = runCatching { doc.session.pageAspect(rightIdx) }.getOrDefault(1f / 1.414f)
                                                            l to r
                                                        }
                                                        if (la > 0f) leftAspect = la
                                                        if (ra > 0f) rightAspect = ra
                                                    } else {
                                                        imageLoader?.pages?.getOrNull(leftIdx)?.layoutAspect?.takeIf { it > 0f }?.let { leftAspect = it }
                                                        imageLoader?.pages?.getOrNull(rightIdx)?.layoutAspect?.takeIf { it > 0f }?.let { rightAspect = it }
                                                    }
                                                }
                                                val combinedAspect = (leftAspect + rightAspect).coerceAtLeast(0.01f)
                                                val rowHeightPx = (stripWidthPx / combinedAspect).roundToInt().coerceAtLeast(1)
                                                val leftWidthPx = (stripWidthPx * leftAspect / combinedAspect).roundToInt().coerceAtLeast(1)
                                                val rightWidthPx = (stripWidthPx - leftWidthPx).coerceAtLeast(1)
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .aspectRatio(combinedAspect),
                                                ) {
                                                    Box(Modifier.weight(leftAspect).fillMaxHeight()) {
                                                        pageAt(leftIdx, PdfPageBox.Cell, leftWidthPx, rowHeightPx)
                                                    }
                                                    Box(Modifier.weight(rightAspect).fillMaxHeight()) {
                                                        pageAt(rightIdx, PdfPageBox.Cell, rightWidthPx, rowHeightPx)
                                                    }
                                                }
                                            } else {
                                                val page = leftIdx ?: rightIdx ?: return@items
                                                pageAt(page, PdfPageBox.Webtoon, widthPx, heightPx)
                                            }
                                        }
                                    }
                                } else {
                                    LazyColumn(
                                        state = listState,
                                        userScrollEnabled = !multiTouch,
                                        contentPadding = PaddingValues(horizontal = sidePadding),
                                        verticalArrangement = Arrangement.spacedBy(pageGap),
                                        modifier = viewerModifier,
                                    ) {
                                        items(pageCount, key = { it }) { index ->
                                            pageAt(index, PdfPageBox.Webtoon, widthPx, heightPx)
                                        }
                                    }
                                }
                            }
                        }
                    } else if (pagerDual) {
                        val spreadAt: @Composable (Int) -> Unit = { spread ->
                            PdfDualSpread(
                                spread = spread,
                                pageCount = pageCount,
                                isRtl = readingMode == ReadingModeType.RIGHT_TO_LEFT,
                                cover = landscapeCover,
                                gap = dualPageGap,
                                viewWidthPx = widthPx,
                                viewHeightPx = heightPx,
                                scaleType = scaleType,
                                isVertical = readingMode == ReadingModeType.VERTICAL,
                                styleGeneration = ebookStyleGen,
                                onClick = pageClick,
                                taps = taps,
                                onRenderZoom = { dualZoom = it },
                                aspectOf = { index ->
                                    val fromImage = imageLoader?.pages?.getOrNull(index)?.layoutAspect ?: 0f
                                    if (fromImage > 0f) {
                                        fromImage
                                    } else if (doc is PdfDocumentModel.Vector) {
                                        withContext(Dispatchers.IO) {
                                            runCatching { doc.session.pageAspect(index) }.getOrDefault(1f / 1.414f)
                                        }
                                    } else {
                                        1f / 1.414f
                                    }
                                },
                                pageAt = pageAt,
                            )
                        }
                        if (readingMode == ReadingModeType.VERTICAL) {
                            VerticalPager(
                                state = pagerState,
                                userScrollEnabled = !multiTouch,
                                modifier = viewerModifier,
                            ) { index -> spreadAt(index) }
                        } else {
                            val pagerRtl = readingMode == ReadingModeType.RIGHT_TO_LEFT
                            val isRtlLayout = LocalLayoutDirection.current == LayoutDirection.Rtl
                            HorizontalPager(
                                state = pagerState,
                                reverseLayout = pagerRtl xor isRtlLayout,
                                userScrollEnabled = !multiTouch,
                                modifier = viewerModifier,
                            ) { index -> spreadAt(index) }
                        }
                    } else if (readingMode == ReadingModeType.VERTICAL) {
                        VerticalPager(
                            state = pagerState,
                            userScrollEnabled = !multiTouch,
                            modifier = viewerModifier,
                        ) { index -> pageAt(index, PdfPageBox.Single, widthPx, heightPx) }
                    } else {
                        HorizontalPager(
                            state = pagerState,
                            reverseLayout = (readingMode == ReadingModeType.RIGHT_TO_LEFT) xor
                                (LocalLayoutDirection.current == LayoutDirection.Rtl),
                            userScrollEnabled = !multiTouch,
                            modifier = viewerModifier,
                        ) { index -> pageAt(index, PdfPageBox.Single, widthPx, heightPx) }
                    }
                    NavigationOverlay(
                        visible = showNavigationOverlay,
                        regions = regions,
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (!isWebtoon) {
                        EInkRefreshOverlay(pagerState = pagerState)
                    }
                }
            }
        }
        ReaderFilterOverlay(supportsSlideshow = false)
        ReaderAppBars(
            visible = appbarVisible,
            onNavigateUp = onClose,
            showTopBar = !hideTopBar,
            title = title,
            isRtl = tapRtl,
            showSeekBar = showSeekbar,
            currentPage = currentPage,
            totalPages = pageCount,
            onSliderValueChange = { page ->
                scope.launch {
                    jumpToPdfPage(page - 1)
                }
            },
            onClickSettings = {
                scope.launch {
                    dialog { cont ->
                        fun dispose() {
                            if (cont.isActive) cont.resume(Unit)
                        }
                        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                        ModalBottomSheet(
                            onDismissRequest = { dispose() },
                            modifier = Modifier.windowInsetsPadding(
                                WindowInsets.safeDrawing.only(WindowInsetsSides.Top),
                            ),
                            sheetState = sheetState,
                            scrimColor = Color.Transparent,
                            dragHandle = null,
                            contentWindowInsets = { WindowInsets() },
                        ) {
                            Box(Modifier.readerSettingsSheetBox()) {
                                val sheetMode by Settings.readingMode.collectAsState {
                                    ReadingModeType.fromPdfPreference(it)
                                }
                                SettingsPager(
                                    isWebtoon = ReadingModeType.isWebtoon(sheetMode),
                                    isDocument = isEbook,
                                    showImageScaler = false,
                                    showGrayscaleDithering = false,
                                    supportsSlideshow = false,
                                    supportsPageTransitions = false,
                                    supportsScreenWidget = false,
                                    isPdfReader = true,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                    }
                }
            },
            onClickPhotoGrid = if (readerPhotoGrid && doc != null) {
                { photoGridOpen = true }
            } else {
                null
            },
            showScaleFitCycle = !isWebtoon && (!pagerDual || !dualPageGap),
            showLandscapeCover = dualSpreadActive,
            onClickContents = { contentsOpen = true },
        )
        if (contentsOpen) {
            PdfContentsSheet(
                fileName = title,
                chapters = doc?.chapters.orEmpty(),
                pageCount = pageCount,
                currentPage = currentPage,
                listState = contentsListState,
                onDismiss = { contentsOpen = false },
                onPick = { page ->
                    contentsOpen = false
                    scope.launch { jumpToPdfPage(page) }
                },
            )
        }
        if (photoGridOpen && doc != null) {
            PdfThumbGridSheet(
                doc = doc,
                imageLoader = imageLoader as? PdfRamPageLoader,
                pageCount = pageCount,
                currentPage = currentPage,
                styleGeneration = ebookStyleGen,
                cacheKey = sourceArgs?.let { readerPdfCacheKey(it) },
                allowGenerate = !networkPdf || downloadNetworkThumbs,
                gridState = thumbGridState,
                cellAspect = thumbAspect,
                onCellAspect = { aspect -> thumbAspect = aspect },
                onDismiss = { photoGridOpen = false },
                onPick = { page ->
                    photoGridOpen = false
                    scope.launch { jumpToPdfPage(page - 1) }
                },
            )
        }
        if (showPageNumber && !appbarVisible && currentPage > 0 && pageCount > 0) {
            CompositionLocalProvider(LocalTextStyle provides MaterialTheme.typography.bodySmall) {
                PageIndicatorText(
                    currentPage = currentPage,
                    totalPages = pageCount,
                    modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding(),
                )
            }
        }
        var showNextGalleryFab by remember { mutableStateOf(false) }
        var hasNextGallery by remember { mutableStateOf(false) }
        var lastTrackedPage by remember { mutableIntStateOf(currentPage) }
        LaunchedEffect(sourceArgs) {
            hasNextGallery = withContext(Dispatchers.IO) {
                val current = sourceArgs
                if (current == null) {
                    false
                } else {
                    runCatching { GallerySiblingNavigator.sibling(current, next = true) }
                        .getOrNull() != null
                }
            }
        }
        LaunchedEffect(Unit) {
            snapshotFlow { Triple(currentPage, pageCount, hasNextGallery) }
                .collect { (page, total, canNext) ->
                    val prev = lastTrackedPage
                    lastTrackedPage = page
                    val onLast = total > 0 && page >= total
                    showNextGalleryFab = when {
                        page < prev -> false
                        onLast && canNext -> true
                        else -> false
                    }
                }
        }
        AnimatedVisibility(
            visible = !hideFab && showNextGalleryFab && pageCount > 0 && currentPage >= pageCount,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .padding(end = 16.dp, bottom = 16.dp),
            enter = fadeIn() + scaleIn(),
            exit = fadeOut() + scaleOut(),
        ) {
            FloatingActionButton(onClick = { hopSibling(true) }) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.NavigateNext,
                    contentDescription = stringResource(R.string.go_to_next_gallery),
                )
            }
        }
    }
}

private enum class PdfPageBox { Single, Webtoon, Strip, Cell }

@Composable
private fun PdfZoomStartAlignment(
    zoomableState: ZoomableState,
    contentSize: Size,
    viewport: Size,
    contentScale: ContentScale,
    isRtl: Boolean,
    isVertical: Boolean,
    gap: Boolean = false,
) {
    val zoomStart by Settings.zoomStart.collectAsState()
    val alignment = Alignment.fromPreferences(zoomStart, isRtl, isVertical)
    if (gap) {
        zoomableState.contentAlignment = Alignment.Center
    } else {
        LaunchedEffect(contentSize, contentScale, alignment, viewport) {
            zoomableState.applyPagerContentAlignment(contentSize, contentScale, viewport, alignment)
        }
    }
}

@Composable
private fun PdfSingleImagePage(
    page: Page,
    pageLoader: PageLoader,
    viewWidthPx: Int,
    viewHeightPx: Int,
    scaleType: Int,
    isRtl: Boolean,
    isVertical: Boolean,
    onClick: (Offset) -> Unit,
    taps: ReaderTaps,
) {
    val zoomableState = rememberZoomableState(zoomSpec = PdfZoomSpec)
    val aspect = page.layoutAspect.coerceAtLeast(0.01f)
    val contentSize = Size(
        viewWidthPx.toFloat().coerceAtLeast(1f),
        (viewWidthPx / aspect).coerceAtLeast(1f),
    )
    val viewport = Size(viewWidthPx.toFloat().coerceAtLeast(1f), viewHeightPx.toFloat().coerceAtLeast(1f))
    val contentScale = ContentScale.fromPreferences(scaleType, contentSize, viewport)
    zoomableState.contentScale = contentScale
    PdfZoomStartAlignment(
        zoomableState = zoomableState,
        contentSize = contentSize,
        viewport = viewport,
        contentScale = contentScale,
        isRtl = isRtl,
        isVertical = isVertical,
    )
    LaunchedEffect(contentSize) {
        zoomableState.setContentLocation(ZoomableContentLocation.scaledInsideAndCenterAligned(contentSize))
    }
    var appliedScale by remember { mutableIntStateOf(scaleType) }
    LaunchedEffect(scaleType) {
        if (appliedScale == scaleType) return@LaunchedEffect
        appliedScale = scaleType
        zoomableState.resetZoom()
    }
    val pressHoldZoom = rememberPressHoldZoom(zoomableState)
    readerDrawScaleProvider(zoomableState) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(pressHoldZoom.releaseModifier)
                .readerZoomable(
                    state = zoomableState,
                    onClick = onClick,
                    onLongClick = pressHoldZoom.onLongClick,
                    taps = taps,
                ),
        ) {
            PagerItem(
                page = page,
                pageLoader = pageLoader,
                contentScale = ContentScale.Inside,
                viewportSize = viewport,
                allowDisplayScaler = false,
                allowGrayscaleDithering = false,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun PdfDualSpread(
    spread: Int,
    pageCount: Int,
    isRtl: Boolean,
    cover: Boolean,
    gap: Boolean,
    viewWidthPx: Int,
    viewHeightPx: Int,
    scaleType: Int,
    isVertical: Boolean,
    styleGeneration: Int = 0,
    onClick: (Offset) -> Unit,
    taps: ReaderTaps,
    onRenderZoom: (Float) -> Unit,
    aspectOf: suspend (Int) -> Float,
    pageAt: @Composable (Int, PdfPageBox, Int, Int) -> Unit,
) {
    val zoomableState = rememberZoomableState(zoomSpec = PdfZoomSpec)
    val (left, right) = dualLeftRight(spread, pageCount, isRtl, cover)
    val solo = left == null || right == null
    if (solo) {
        val only = left ?: right ?: return
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            pageAt(only, PdfPageBox.Single, viewWidthPx, viewHeightPx)
        }
        return
    }
    var leftAspect by remember(left) { mutableFloatStateOf(1f / 1.414f) }
    var rightAspect by remember(right) { mutableFloatStateOf(1f / 1.414f) }
    val leftIndex = left
    val rightIndex = right
    LaunchedEffect(leftIndex, rightIndex, styleGeneration) {
        if (!gap) {
            leftAspect = aspectOf(leftIndex)
            rightAspect = aspectOf(rightIndex)
        }
    }
    val combined = (leftAspect + rightAspect).coerceAtLeast(0.01f)
    val contentSize = if (gap) {
        Size(viewWidthPx.toFloat().coerceAtLeast(1f), viewHeightPx.toFloat().coerceAtLeast(1f))
    } else {
        Size(
            viewWidthPx.toFloat().coerceAtLeast(1f),
            (viewWidthPx / combined).coerceAtLeast(1f),
        )
    }
    val viewport = Size(viewWidthPx.toFloat().coerceAtLeast(1f), viewHeightPx.toFloat().coerceAtLeast(1f))
    val contentScale = if (gap) {
        ContentScale.Fit
    } else {
        ContentScale.fromPreferences(scaleType, contentSize, viewport)
    }
    zoomableState.contentScale = contentScale
    PdfZoomStartAlignment(
        zoomableState = zoomableState,
        contentSize = contentSize,
        viewport = viewport,
        contentScale = contentScale,
        isRtl = isRtl,
        isVertical = isVertical,
        gap = gap,
    )
    LaunchedEffect(contentSize, gap) {
        zoomableState.setContentLocation(ZoomableContentLocation.scaledInsideAndCenterAligned(contentSize))
    }
    var appliedScale by remember { mutableIntStateOf(scaleType) }
    LaunchedEffect(scaleType) {
        if (appliedScale == scaleType) return@LaunchedEffect
        appliedScale = scaleType
        zoomableState.resetZoom()
    }
    val liveZoom by remember {
        derivedStateOf {
            val t = zoomableState.contentTransformation
            if (!t.isSpecified) 1f else t.scale.scaleX.coerceAtLeast(1f)
        }
    }
    LaunchedEffect(zoomableState) {
        snapshotFlow { liveZoom }
            .debounce(120)
            .distinctUntilChanged { a, b -> abs(a - b) < 0.08f }
            .collect { onRenderZoom(it) }
    }
    val spreadPx = if (gap) {
        viewport
    } else {
        insideSpreadSize(contentSize, viewport).takeIf { it.width > 0f && it.height > 0f } ?: contentSize
    }
    val leftW = (spreadPx.width * if (gap) 0.5f else leftAspect / combined).roundToInt().coerceAtLeast(1)
    val rightW = (spreadPx.width.roundToInt() - leftW).coerceAtLeast(1)
    val cellH = spreadPx.height.roundToInt().coerceAtLeast(1)
    val pressHoldZoom = rememberPressHoldZoom(zoomableState)
    readerDrawScaleProvider(zoomableState) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(pressHoldZoom.releaseModifier)
                .readerZoomable(
                    state = zoomableState,
                    onClick = onClick,
                    onLongClick = pressHoldZoom.onLongClick,
                    taps = taps,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = if (gap) {
                    Modifier.fillMaxSize()
                } else {
                    Modifier.layout { measurable, _ ->
                        val w = spreadPx.width.roundToInt().coerceAtLeast(1)
                        val h = spreadPx.height.roundToInt().coerceAtLeast(1)
                        val placeable = measurable.measure(Constraints.fixed(w, h))
                        layout(w, h) { placeable.place(0, 0) }
                    }
                },
            ) {
                Box(Modifier.weight(if (gap) 1f else leftAspect).fillMaxHeight()) {
                    pageAt(left, PdfPageBox.Cell, leftW, cellH)
                }
                Box(Modifier.weight(if (gap) 1f else rightAspect).fillMaxHeight()) {
                    pageAt(right, PdfPageBox.Cell, rightW, cellH)
                }
            }
        }
    }
}

@Composable
private fun PdfSingleVectorPage(
    session: PageBitmapSession,
    index: Int,
    viewWidthPx: Int,
    viewHeightPx: Int,
    scaleType: Int,
    isRtl: Boolean,
    isVertical: Boolean,
    onClick: (Offset) -> Unit,
    taps: ReaderTaps,
    styleGeneration: Int = 0,
    containPage: Boolean = false,
    cropBorders: Boolean = false,
) {
    val zoomableState = rememberZoomableState(zoomSpec = PdfZoomSpec)
    val (aspect, aspectReady) = rememberPdfPageAspect(session, index, styleGeneration)
    var bitmap by remember(index, styleGeneration) { mutableStateOf<Bitmap?>(null) }
    val displayAspect = bitmap?.takeIf { !it.isRecycled && it.height > 0 }
        ?.let { it.width.toFloat() / it.height }
        ?: aspect
    val contentSize = Size(
        viewWidthPx.toFloat().coerceAtLeast(1f),
        (viewWidthPx / displayAspect.coerceAtLeast(0.01f)).coerceAtLeast(1f),
    )
    val viewport = Size(viewWidthPx.toFloat().coerceAtLeast(1f), viewHeightPx.toFloat().coerceAtLeast(1f))
    val contentScale = ContentScale.fromPreferences(scaleType, contentSize, viewport)
    zoomableState.contentScale = contentScale
    PdfZoomStartAlignment(
        zoomableState = zoomableState,
        contentSize = contentSize,
        viewport = viewport,
        contentScale = contentScale,
        isRtl = isRtl,
        isVertical = isVertical,
    )
    LaunchedEffect(contentSize) {
        zoomableState.setContentLocation(ZoomableContentLocation.scaledInsideAndCenterAligned(contentSize))
    }
    var appliedScale by remember { mutableIntStateOf(scaleType) }
    LaunchedEffect(scaleType) {
        if (appliedScale == scaleType) return@LaunchedEffect
        appliedScale = scaleType
        zoomableState.resetZoom()
    }
    val liveZoom by remember {
        derivedStateOf {
            val t = zoomableState.contentTransformation
            if (!t.isSpecified) 1f else t.scale.scaleX.coerceAtLeast(1f)
        }
    }
    val zoomedIn = (zoomableState.zoomFraction ?: 0f) > 0.01f
    var renderZoom by remember { mutableFloatStateOf(1f) }
    LaunchedEffect(zoomableState) {
        snapshotFlow { liveZoom }
            .debounce(120)
            .distinctUntilChanged { a, b -> abs(a - b) < 0.08f }
            .collect { renderZoom = it }
    }
    val renderWidth = if (!aspectReady) {
        0
    } else {
        (pdfScaleRenderWidth(aspect, viewWidthPx, viewHeightPx, scaleType) * renderZoom)
            .roundToInt()
            .coerceIn(1, MAX_VECTOR_EDGE)
    }
    LaunchedEffect(session, index, renderWidth, scaleType, styleGeneration, cropBorders) {
        if (renderWidth <= 0) return@LaunchedEffect
        var next: Bitmap? = null
        try {
            next = withContext(Dispatchers.IO) {
                runCatching { session.render(index, renderWidth) }.getOrNull()?.let { rendered ->
                    val processed = if (cropBorders) cropPdfBitmapBorder(rendered) else rendered
                    // Upload off the main thread. The page spinner is still up until
                    // this returns, and a main-thread upload freezes the process.
                    processed.prepareToDraw()
                    processed
                }
            }
            if (next != null) {
                val prev = bitmap
                bitmap = next
                next = null
                if (prev != null && prev !== bitmap) prev.recycle()
            }
        } finally {
            next?.recycle()
        }
    }
    DisposableEffect(index, styleGeneration) {
        onDispose { bitmap?.recycle() }
    }
    val pressHoldZoom = rememberPressHoldZoom(zoomableState)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(pressHoldZoom.releaseModifier)
            .readerZoomable(
                state = zoomableState,
                // A fitted ebook page matches the viewer. Pan at rest steals the
                // pager drag after rotation, while the old tall aspect is still
                // larger than the landscape viewport.
                gestures = if (!containPage || zoomedIn) {
                    EnabledZoomGestures.ZoomAndPan
                } else {
                    EnabledZoomGestures(zoom = true, pan = false)
                },
                onClick = onClick,
                onLongClick = pressHoldZoom.onLongClick,
                taps = taps,
            ),
        contentAlignment = Alignment.Center,
    ) {
        PdfPageBitmap(
            bitmap = bitmap,
            pageLabel = index + 1,
            pageCount = session.pageCount,
            box = PdfPageBox.Single,
            scaleType = scaleType,
            aspect = displayAspect,
            containPage = containPage,
            viewWidthPx = viewWidthPx,
            viewHeightPx = viewHeightPx,
        )
    }
}

@Composable
private fun PdfVectorPage(
    session: PageBitmapSession,
    index: Int,
    zoom: Float,
    viewWidthPx: Int,
    viewHeightPx: Int,
    box: PdfPageBox,
    scaleType: Int,
    styleGeneration: Int = 0,
    containPage: Boolean = false,
    cropBorders: Boolean = false,
    viewportZoomOnly: Boolean = false,
    viewportBoundsInRoot: Rect = Rect.Zero,
    settledViewportTick: Int = 0,
) {
    val (aspect, aspectReady) = rememberPdfPageAspect(session, index, styleGeneration)
    val baseRenderWidth = if (!aspectReady) {
        0
    } else {
        val fitted = pdfScaleRenderWidth(aspect, viewWidthPx, viewHeightPx, scaleType)
            .coerceIn(1, MAX_VECTOR_EDGE)
        if (containPage) {
            fitted
        } else {
            when (box) {
                PdfPageBox.Webtoon -> viewWidthPx.coerceIn(1, MAX_VECTOR_EDGE)
                PdfPageBox.Strip -> (viewHeightPx * aspect).roundToInt().coerceIn(1, MAX_VECTOR_EDGE)
                else -> fitted
            }
        }
    }
    var pageCoordinates by remember(index, styleGeneration) { mutableStateOf<LayoutCoordinates?>(null) }
    val inZoomedViewport = remember(settledViewportTick, viewportBoundsInRoot, pageCoordinates, zoom, viewportZoomOnly) {
        if (!viewportZoomOnly || zoom <= ZOOM_RERENDER_THRESHOLD) {
            false
        } else {
            val coords = pageCoordinates
            coords != null && coords.isAttached && !viewportBoundsInRoot.isEmpty &&
                coords.boundsInRoot().overlaps(viewportBoundsInRoot)
        }
    }
    val effectiveZoom = if (zoom > ZOOM_RERENDER_THRESHOLD && (!viewportZoomOnly || inZoomedViewport)) {
        zoom
    } else {
        1f
    }
    val zoomRenderWidth = if (baseRenderWidth > 0 && effectiveZoom > ZOOM_RERENDER_THRESHOLD) {
        (baseRenderWidth * effectiveZoom).roundToInt().coerceIn(baseRenderWidth, MAX_VECTOR_EDGE)
    } else {
        0
    }
    var baseBitmap by remember(index, styleGeneration) { mutableStateOf<Bitmap?>(null) }
    var zoomBitmap by remember(index, styleGeneration) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(session, index, baseRenderWidth, scaleType, styleGeneration, cropBorders) {
        if (baseRenderWidth <= 0) return@LaunchedEffect
        var next: Bitmap? = null
        try {
            next = withContext(Dispatchers.IO) {
                runCatching { session.render(index, baseRenderWidth) }.getOrNull()?.let { rendered ->
                    val processed = if (cropBorders) cropPdfBitmapBorder(rendered) else rendered
                    // Upload off the main thread. The page spinner is still up until
                    // this returns, and a main-thread upload freezes the process.
                    processed.prepareToDraw()
                    processed
                }
            }
            if (next != null) {
                val prev = baseBitmap
                baseBitmap = next
                next = null
                if (prev != null && prev !== baseBitmap) prev.recycle()
            }
        } finally {
            next?.recycle()
        }
    }
    LaunchedEffect(session, index, baseRenderWidth, zoomRenderWidth, scaleType, styleGeneration, cropBorders) {
        if (zoomRenderWidth <= baseRenderWidth) {
            val prev = zoomBitmap
            zoomBitmap = null
            prev?.recycle()
            return@LaunchedEffect
        }
        var next: Bitmap? = null
        try {
            next = withContext(Dispatchers.IO) {
                runCatching { session.render(index, zoomRenderWidth) }.getOrNull()?.let { rendered ->
                    val processed = if (cropBorders) cropPdfBitmapBorder(rendered) else rendered
                    processed.prepareToDraw()
                    processed
                }
            }
            if (next != null) {
                val prev = zoomBitmap
                zoomBitmap = next
                next = null
                if (prev != null && prev !== zoomBitmap) prev.recycle()
            }
        } finally {
            next?.recycle()
        }
    }
    DisposableEffect(index, styleGeneration) {
        onDispose {
            zoomBitmap?.recycle()
            zoomBitmap = null
            baseBitmap?.recycle()
            baseBitmap = null
        }
    }
    val activeBitmap = zoomBitmap?.takeIf { !it.isRecycled } ?: baseBitmap
    val displayAspect = activeBitmap?.takeIf { !it.isRecycled && it.height > 0 }
        ?.let { it.width.toFloat() / it.height }
        ?: aspect
    PdfPageBitmap(
        bitmap = activeBitmap,
        pageLabel = index + 1,
        pageCount = session.pageCount,
        box = box,
        scaleType = scaleType,
        aspect = displayAspect,
        containPage = containPage,
        viewWidthPx = viewWidthPx,
        viewHeightPx = viewHeightPx,
        modifier = if (viewportZoomOnly) {
            Modifier.onGloballyPositioned { pageCoordinates = it }
        } else {
            Modifier
        },
    )
}

private fun cropPdfBitmapBorder(src: Bitmap): Bitmap {
    if (!src.isBasicSdrForCrop()) return src
    val w = src.width
    val h = src.height
    if (w <= 0 || h <= 0) return src
    val ratio = if (h > w) h / w else w / h
    if (ratio >= 2) return src
    val array = detectBorder(src)
    val left = array[0].coerceIn(0, w)
    val top = array[1].coerceIn(0, h)
    val right = array[2].coerceIn(left, w)
    val bottom = array[3].coerceIn(top, h)
    val cw = right - left
    val ch = bottom - top
    if (cw > w * 0.75f && ch > h * 0.75f && (cw != w || ch != h)) {
        val cropped = Bitmap.createBitmap(src, left, top, cw, ch)
        src.recycle()
        return cropped
    }
    return src
}

private fun pdfScaleRenderWidth(aspect: Float, viewW: Int, viewH: Int, scaleType: Int): Int {
    val safeAspect = aspect.coerceAtLeast(0.01f)
    val width = when (scaleType) {
        3 -> viewW.toFloat()
        4 -> viewH * safeAspect
        2 -> maxOf(viewW.toFloat(), viewH * safeAspect)
        6 -> if (safeAspect > 1f) viewH * safeAspect else viewW.toFloat()
        else -> minOf(viewW.toFloat(), viewH * safeAspect)
    }
    return width.roundToInt().coerceIn(1, MAX_VECTOR_EDGE)
}

@Composable
private fun PdfPageBitmap(
    bitmap: Bitmap?,
    pageLabel: Int,
    pageCount: Int,
    box: PdfPageBox,
    scaleType: Int,
    aspect: Float,
    containPage: Boolean = false,
    viewWidthPx: Int = 0,
    viewHeightPx: Int = 0,
    modifier: Modifier = Modifier,
) {
    val safeAspect = aspect.coerceAtLeast(0.01f)
    val fittedWidthPx = if (containPage && viewWidthPx > 0 && viewHeightPx > 0) {
        pdfScaleRenderWidth(safeAspect, viewWidthPx, viewHeightPx, 1)
    } else {
        0
    }
    val frame = when {
        containPage && box == PdfPageBox.Webtoon -> Modifier.fillMaxWidth()
        containPage && box == PdfPageBox.Strip ->
            Modifier.fillMaxHeight().aspectRatio(safeAspect, matchHeightConstraintsFirst = true)
        box == PdfPageBox.Strip ->
            Modifier.fillMaxHeight().aspectRatio(safeAspect, matchHeightConstraintsFirst = true)
        // Placeholder must have a real height. A zero-height row makes LazyColumn
        // compose every page of a long book before the first bitmap exists.
        box == PdfPageBox.Webtoon -> Modifier.fillMaxWidth().aspectRatio(safeAspect)
        else -> Modifier.fillMaxSize()
    }
    BoxWithConstraints(modifier = frame.then(modifier), contentAlignment = Alignment.Center) {
        val pageMod = if (containPage && fittedWidthPx > 0 &&
            (box == PdfPageBox.Webtoon || box == PdfPageBox.Strip)
        ) {
            Modifier
                .width(with(LocalDensity.current) { fittedWidthPx.toDp() })
                .aspectRatio(safeAspect)
        } else if (bitmap == null || bitmap.isRecycled) {
            Modifier.fillMaxWidth().aspectRatio(safeAspect)
        } else {
            when (box) {
                PdfPageBox.Webtoon -> Modifier.fillMaxWidth()
                PdfPageBox.Strip -> Modifier.fillMaxHeight()
                else -> Modifier.fillMaxSize()
            }
        }
        if (bitmap == null || bitmap.isRecycled) {
            Box(
                modifier = pageMod,
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
        } else {
            val contentScale = if (containPage) {
                ContentScale.Fit
            } else {
                when (box) {
                    PdfPageBox.Single -> ContentScale.Inside
                    PdfPageBox.Cell -> ContentScale.Fit
                    PdfPageBox.Strip -> ContentScale.FillHeight
                    PdfPageBox.Webtoon -> ContentScale.FillWidth
                }
            }
            Image(
                bitmap = bitmap.asImageBitmap(),
                colorFilter = rememberComicColorFilter(),
                contentDescription = stringResource(R.string.pdf_reader_page, pageLabel, pageCount),
                contentScale = contentScale,
                modifier = pageMod,
            )
        }
    }
}

@Composable
private fun PdfContentsSheet(
    fileName: String,
    chapters: List<PdfTocEntry>,
    pageCount: Int,
    currentPage: Int,
    listState: androidx.compose.foundation.lazy.LazyListState,
    onDismiss: () -> Unit,
    onPick: (Int) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val pageIndex = (currentPage - 1).coerceAtLeast(0)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)),
        scrimColor = Color.Transparent,
        dragHandle = null,
        contentWindowInsets = { WindowInsets() },
    ) {
        val pagesOnly = chapters.isEmpty()
        val entries = remember(chapters, pageCount, fileName) {
            pdfTocWithFileName(fileName, chapters, pageCount)
        }
        val nearest = if (entries.isEmpty()) -1 else nearestPdfTocIndex(entries, pageIndex)
        var searching by remember { mutableStateOf(false) }
        var query by remember { mutableStateOf("") }
        val queryTrim = query.trim()
        val visible = remember(entries, queryTrim) {
            entries.mapIndexed { index, entry -> index to entry }.filter { (_, entry) ->
                queryTrim.isEmpty() || entry.title.contains(queryTrim, ignoreCase = true)
            }
        }
        val headerStyle = MaterialTheme.typography.bodyLarge
        val iconSize = with(LocalDensity.current) { headerStyle.fontSize.toDp() }
        val focusRequester = remember { FocusRequester() }
        val keyboard = LocalSoftwareKeyboardController.current
        LaunchedEffect(searching) {
            if (searching) {
                focusRequester.requestFocus()
                keyboard?.show()
            }
        }
        LaunchedEffect(queryTrim) {
            if (queryTrim.isNotEmpty() && visible.isNotEmpty()) {
                listState.scrollToItem(0)
            }
        }
        fun jumpToFirstResult() {
            val first = visible.firstOrNull()?.second ?: return
            onPick(first.pageIndex)
        }
        Column(Modifier.readerSheetBox(GalleryGridDefaults.capReaderSheet()).navigationBarsPadding()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 12.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (searching) {
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        textStyle = headerStyle.copy(color = MaterialTheme.colorScheme.onSurface),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { jumpToFirstResult() }),
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(focusRequester),
                        decorationBox = { inner ->
                            if (query.isEmpty()) {
                                Text(
                                    stringResource(R.string.pdf_reader_contents_search),
                                    style = headerStyle,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            inner()
                        },
                    )
                } else {
                    Text(
                        when {
                            pagesOnly -> stringResource(R.string.pdf_reader_pages)
                            nearest >= 0 -> entries[nearest].title
                            else -> stringResource(R.string.pdf_reader_contents)
                        },
                        style = headerStyle,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (entries.isNotEmpty()) {
                    val searchInteraction = remember { MutableInteractionSource() }
                    val locateInteraction = remember { MutableInteractionSource() }
                    Icon(
                        imageVector = Icons.Outlined.Search,
                        contentDescription = stringResource(R.string.pdf_reader_contents_search),
                        modifier = Modifier
                            .padding(start = 12.dp)
                            .size(iconSize + 4.dp)
                            .clickable(
                                interactionSource = searchInteraction,
                                indication = null,
                            ) {
                                searching = !searching
                                if (!searching) {
                                    query = ""
                                    keyboard?.hide()
                                }
                            },
                    )
                    Icon(
                        imageVector = Icons.Outlined.MyLocation,
                        contentDescription = stringResource(R.string.pdf_reader_contents_locate),
                        modifier = Modifier
                            .padding(start = 12.dp)
                            .size(iconSize + 4.dp)
                            .clickable(
                                interactionSource = locateInteraction,
                                indication = null,
                            ) {
                                val target = visible.indexOfFirst { it.first == nearest }.let { found ->
                                    if (found >= 0) found else 0
                                }
                                scope.launch { listState.animateScrollToItem(target) }
                            },
                    )
                }
            }
            if (visible.isEmpty()) {
                Text(
                    stringResource(R.string.pdf_reader_contents_no_matches),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp),
                )
            } else {
                LazyColumn(Modifier.fillMaxSize(), state = listState) {
                    itemsIndexed(visible, key = { _, item -> "${item.first}-${item.second.pageIndex}-${item.second.depth}-${item.second.title}" }) { _, item ->
                        val index = item.first
                        val entry = item.second
                        val selected = index == nearest
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    if (selected) {
                                        MaterialTheme.colorScheme.secondaryContainer
                                    } else {
                                        Color.Transparent
                                    },
                                )
                                .clickable { onPick(entry.pageIndex) }
                                .padding(
                                    start = if (pagesOnly) 16.dp else (12 + entry.depth * 12).dp,
                                    end = 16.dp,
                                    top = 10.dp,
                                    bottom = 10.dp,
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                entry.title,
                                style = if (pagesOnly || entry.depth <= 1) {
                                    MaterialTheme.typography.bodyLarge
                                } else {
                                    MaterialTheme.typography.bodyMedium
                                },
                                color = if (pagesOnly || entry.depth <= 1) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                textAlign = if (pagesOnly) TextAlign.Center else TextAlign.Start,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (!pagesOnly) {
                                Text(
                                    "${entry.pageIndex + 1}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.padding(start = 12.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun nearestPdfTocIndex(chapters: List<PdfTocEntry>, pageIndex: Int): Int {
    var best = -1
    var bestPage = Int.MIN_VALUE
    chapters.forEachIndexed { index, entry ->
        if (entry.pageIndex <= pageIndex && entry.pageIndex >= bestPage) {
            best = index
            bestPage = entry.pageIndex
        }
    }
    if (best >= 0) return best
    return chapters.indices.minByOrNull { kotlin.math.abs(chapters[it].pageIndex - pageIndex) } ?: 0
}

@Composable
private fun PdfThumbGridSheet(
    doc: PdfDocumentModel,
    imageLoader: PdfRamPageLoader?,
    pageCount: Int,
    currentPage: Int,
    styleGeneration: Int,
    cacheKey: String?,
    allowGenerate: Boolean,
    gridState: LazyGridState,
    cellAspect: Float?,
    onCellAspect: (Float) -> Unit,
    onDismiss: () -> Unit,
    onPick: (Int) -> Unit,
) {
    val isTextFormat = doc is PdfDocumentModel.Vector && (doc.session as? EbookSession)?.isTextBook == true
    LaunchedEffect(doc, imageLoader, pageCount, styleGeneration, cacheKey, allowGenerate, isTextFormat) {
        if (isTextFormat) {
            onCellAspect(EbookPaginator.ASPECT)
            return@LaunchedEffect
        }
        if (cellAspect != null || pageCount <= 0) return@LaunchedEffect
        val sampled = withContext(Dispatchers.IO) {
            sampleFixedGridAspect(
                doc = doc,
                imageLoader = imageLoader,
                pageCount = pageCount,
                styleGeneration = styleGeneration,
                cacheKey = cacheKey,
                allowGenerate = allowGenerate,
            )
        }
        onCellAspect(sampled)
    }
    val resolvedAspect = if (isTextFormat) {
        EbookPaginator.ASPECT
    } else {
        cellAspect ?: 1f
    }
    val thumbScale = if (isTextFormat) ContentScale.Crop else ContentScale.Fit
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetMaxWidth = readerPhotoGridSheetMaxWidth(),
        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)),
        scrimColor = Color.Transparent,
        dragHandle = null,
        contentWindowInsets = { WindowInsets() },
    ) {
        LazyVerticalGrid(
            columns = GalleryGridDefaults.columns(),
            state = gridState,
            modifier = Modifier
                .readerSheetBox(GalleryGridDefaults.capReaderSheet())
                .navigationBarsPadding()
                .padding(8.dp),
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
        ) {
            items(pageCount, key = { it }) { index ->
                PdfPageThumb(
                    doc = doc,
                    imageLoader = imageLoader,
                    index = index,
                    styleGeneration = styleGeneration,
                    cacheKey = cacheKey,
                    allowGenerate = allowGenerate,
                    selected = index == currentPage - 1,
                    cellAspect = resolvedAspect,
                    contentScale = thumbScale,
                    onClick = { onPick(index + 1) },
                )
            }
        }
    }
}

private fun quantizeAspect(aspect: Float): Int = (aspect * 100f).roundToInt()

/**
 * Sample 1st, 3rd, and 5th pages (0-based indices 0, 2, 4) for fixed-layout documents.
 * Round aspect ratios to 2 decimals for comparison; if all sampled pages mismatch, fall back to 1:1.
 */
private suspend fun sampleFixedGridAspect(
    doc: PdfDocumentModel,
    imageLoader: PdfRamPageLoader?,
    pageCount: Int,
    styleGeneration: Int,
    cacheKey: String?,
    allowGenerate: Boolean,
): Float {
    val indices = listOf(0, 2, 4).filter { it < pageCount }
    if (indices.isEmpty()) return 1f
    val samples = ArrayList<Float>(indices.size)
    for (index in indices) {
        val ar = probePageAspect(
            doc = doc,
            imageLoader = imageLoader,
            index = index,
            styleGeneration = styleGeneration,
            cacheKey = cacheKey,
            allowGenerate = allowGenerate,
        )
        if (ar != null && ar.isFinite() && ar > 0.05f) {
            samples += ar.coerceIn(0.35f, 3f)
        }
    }
    return matchSampledAspects(samples)
}

private fun matchSampledAspects(samples: List<Float>): Float = when (samples.size) {
    0 -> 1f
    1 -> samples[0]
    2 -> if (quantizeAspect(samples[0]) == quantizeAspect(samples[1])) samples[0] else 1f
    else -> {
        val q0 = quantizeAspect(samples[0])
        val q1 = quantizeAspect(samples[1])
        val q2 = quantizeAspect(samples[2])
        when {
            q0 == q1 || q0 == q2 -> samples[0]
            q1 == q2 -> samples[1]
            else -> 1f
        }
    }
}

private suspend fun probePageAspect(
    doc: PdfDocumentModel,
    imageLoader: PdfRamPageLoader?,
    index: Int,
    styleGeneration: Int,
    cacheKey: String?,
    allowGenerate: Boolean,
): Float? {
    when (doc) {
        is PdfDocumentModel.Vector -> {
            return runCatching { doc.session.pageAspect(index) }.getOrNull()
        }
        is PdfDocumentModel.Images -> {
            doc.engine.pageAspect(index)?.let { return it }
            if (allowGenerate) {
                runCatching { doc.engine.ensureListedThrough(index) }
                doc.engine.pageAspect(index)?.let { return it }
            }
        }
        is PdfDocumentModel.MobiImages -> Unit
    }
    val identity = cacheKey?.let { key ->
        val prefix = if (doc is PdfDocumentModel.Vector) "pdfrender" else "doc"
        if (styleGeneration > 0) "$prefix:$key:$index:e$styleGeneration" else "$prefix:$key:$index"
    }
    identity?.let { id ->
        ReaderPageThumb.find(id)?.let { path ->
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path.toString(), bounds)
            if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                return bounds.outWidth.toFloat() / bounds.outHeight
            }
        }
    }
    if (!allowGenerate) return null
    val bytes = when (doc) {
        is PdfDocumentModel.Images -> runCatching {
            imageLoader?.extractGridThumb(index) { true } ?: run {
                doc.engine.ensureListedThrough(index)
                doc.engine.extractBytes(index)
            }
        }.getOrNull()
        is PdfDocumentModel.MobiImages -> runCatching { doc.pageBytes(index) }.getOrNull()
        is PdfDocumentModel.Vector -> null
    } ?: return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth > 0 && bounds.outHeight > 0) {
        return bounds.outWidth.toFloat() / bounds.outHeight
    }
    return null
}

@Composable
private fun PdfPageThumb(
    doc: PdfDocumentModel,
    imageLoader: PdfRamPageLoader?,
    index: Int,
    styleGeneration: Int,
    cacheKey: String?,
    allowGenerate: Boolean,
    selected: Boolean,
    cellAspect: Float,
    contentScale: ContentScale,
    onClick: () -> Unit,
) {
    val identity = cacheKey?.let { key ->
        val prefix = if (doc is PdfDocumentModel.Vector) "pdfrender" else "doc"
        if (styleGeneration > 0) {
            "$prefix:$key:$index:e$styleGeneration"
        } else {
            "$prefix:$key:$index"
        }
    }
    var bitmap by remember(identity, doc, index) { mutableStateOf<Bitmap?>(null) }
    var skipped by remember(identity) { mutableStateOf(false) }
    LaunchedEffect(doc, imageLoader, index, identity, allowGenerate) {
        skipped = false
        val cached = identity?.let { id ->
            withContext(Dispatchers.IO) {
                ReaderPageThumb.find(id)?.let { BitmapFactory.decodeFile(it.toString()) }
            }
        }
        if (cached != null) {
            bitmap = cached
            return@LaunchedEffect
        }
        if (!allowGenerate) {
            skipped = true
            return@LaunchedEffect
        }
        // Cache miss: admit render/extract so a full-screen grid cannot stampede Pdfium.
        // Publish [bitmap] after release so other cells can generate while this paints.
        var rendered: Bitmap? = null
        var encodedThumb: ByteArray? = null
        try {
            rendered = BrowseThumbComposeJobs.withJob {
                withContext(Dispatchers.IO) {
                    when (doc) {
                        is PdfDocumentModel.Vector -> runCatching {
                            doc.session.renderLongEdge(index, OriginDiskCache.THUMB_EDGE)
                        }.getOrNull()
                        is PdfDocumentModel.Images -> runCatching {
                            // Same sampled, parallel path as the image reader's
                            // PDF grid. The shared parser is only a fallback for
                            // pages without a reusable independent stream.
                            encodedThumb = imageLoader?.extractGridThumb(index) { isActive }
                            val bytes = encodedThumb ?: run {
                                doc.engine.ensureListedThrough(index)
                                doc.engine.extractBytes(index)
                            }
                            bytes?.let(::decodePdfThumb)
                        }.getOrNull()
                        is PdfDocumentModel.MobiImages -> runCatching {
                            doc.pageBytes(index)?.let(::decodePdfThumb)
                        }.getOrNull()
                    }
                }
            }
            val thumb = rendered
            if (thumb != null && identity != null) {
                // Keep the file even if this cell scrolls off before the encode returns.
                withContext(NonCancellable + Dispatchers.IO) {
                    runCatching {
                        val encoded = encodedThumb
                        if (encoded != null) {
                            ReaderPageThumb.writeEncoded(identity, encoded)
                        } else {
                            ReaderPageThumb.ensureFromBitmap(identity, thumb)
                        }
                    }
                }
            }
            if (!isActive) return@LaunchedEffect
            bitmap = rendered
            rendered = null
        } finally {
            rendered?.recycle()
        }
    }
    DisposableEffect(index) {
        onDispose { bitmap?.recycle() }
    }
    val bmp = bitmap
    val shape = MaterialTheme.shapes.medium
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(cellAspect)
            .clip(shape)
            .clickable(onClick = onClick)
            .then(
                if (selected) {
                    Modifier.border(2.dp, MaterialTheme.colorScheme.primary, shape)
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (bmp == null || bmp.isRecycled) {
            if (!skipped) CircularProgressIndicator()
        } else {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = stringResource(R.string.pdf_reader_page, index + 1, doc.pageCount),
                contentScale = contentScale,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

private fun decodePdfThumb(bytes: ByteArray): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val edge = maxOf(bounds.outWidth, bounds.outHeight)
    if (edge <= 0) return null
    val target = OriginDiskCache.THUMB_EDGE
    var sample = 1
    while (edge / sample > target * 2 && sample < 32) sample *= 2
    val decoded = BitmapFactory.decodeByteArray(
        bytes,
        0,
        bytes.size,
        BitmapFactory.Options().apply { inSampleSize = sample },
    ) ?: return null
    val longEdge = maxOf(decoded.width, decoded.height)
    if (longEdge <= target) return decoded
    val scale = target.toFloat() / longEdge
    val scaled = Bitmap.createScaledBitmap(
        decoded,
        (decoded.width * scale).toInt().coerceAtLeast(1),
        (decoded.height * scale).toInt().coerceAtLeast(1),
        true,
    )
    if (scaled !== decoded && !decoded.isRecycled) decoded.recycle()
    return scaled
}

private val PageBackdrop = Color(0xFF2B2B2B)

private val PdfZoomSpec = ZoomSpec(
    maximum = ZoomLimit(factor = 5f),
    minimum = ZoomLimit(factor = 1f, overzoomEffect = OverzoomEffect.Disabled),
)

private const val MAX_VECTOR_EDGE = 6144
private const val MAX_VECTOR_PIXELS = 6144 * 6144
private const val ZOOM_RERENDER_THRESHOLD = 1.05f
private const val DEFAULT_PDF_ASPECT = 1f / 1.41421356f

/** PDF page aspect from PdfRenderer, not the bitmap pixel ratio (integer rounding twitch). */
@Composable
private fun rememberPdfPageAspect(
    session: PageBitmapSession,
    index: Int,
    styleGeneration: Int = 0,
): Pair<Float, Boolean> {
    var aspect by remember(session, index) { mutableFloatStateOf(DEFAULT_PDF_ASPECT) }
    var ready by remember(session, index) { mutableStateOf(false) }
    // Ebook text pages change aspect on rotation. The session is the same object,
    // so this has to rerun when the layout generation changes or the pager keeps
    // the portrait sheet and Fit shrinks it into the landscape viewport.
    LaunchedEffect(session, index, styleGeneration) {
        aspect = withContext(Dispatchers.IO) {
            runCatching { session.pageAspect(index) }.getOrDefault(DEFAULT_PDF_ASPECT)
        }.coerceAtLeast(0.01f)
        ready = true
    }
    return aspect to ready
}
