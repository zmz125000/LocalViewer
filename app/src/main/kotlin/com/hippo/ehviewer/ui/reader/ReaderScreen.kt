package com.hippo.ehviewer.ui.reader

import android.content.Context
import android.content.res.Configuration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.NavigateNext
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import arrow.core.Either
import arrow.core.Either.Companion.catch
import arrow.core.raise.ensure
import arrow.core.right
import com.ehviewer.core.i18n.R
import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.ui.util.Await
import com.ehviewer.core.ui.util.asyncInVM
import com.ehviewer.core.ui.util.rememberSystemUiController
import com.ehviewer.core.ui.util.thenIf
import com.ehviewer.core.util.launch
import com.ehviewer.core.util.launchIO
import com.ehviewer.core.util.unreachable
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.alist.AlistWebDavBridge
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.gallery.NavigationKind
import com.hippo.ehviewer.gallery.Page
import com.hippo.ehviewer.gallery.PageLoader
import com.hippo.ehviewer.gallery.PageStatus
import com.hippo.ehviewer.gallery.PasswdProvider
import com.hippo.ehviewer.gallery.ReaderNavigation
import com.hippo.ehviewer.gallery.ReaderSession
import com.hippo.ehviewer.gallery.status
import com.hippo.ehviewer.gallery.unblock
import com.hippo.ehviewer.gallery.useArchivePageLoader
import com.hippo.ehviewer.gallery.useDocumentExtractPageLoader
import com.hippo.ehviewer.gallery.useFolderPageLoader
import com.hippo.ehviewer.gallery.useLocalDocumentExtractPageLoader
import com.hippo.ehviewer.gallery.useSmbFolderPageLoader
import com.hippo.ehviewer.gallery.useSolidExtractPageLoader
import com.hippo.ehviewer.gallery.useStreamArchivePageLoader
import com.hippo.ehviewer.gallery.useTarChunkPageLoader
import com.hippo.ehviewer.gallery.useWebDavFolderPageLoader
import com.hippo.ehviewer.gallery.useZipFolderPageLoader
import com.hippo.ehviewer.image.hdr.ReaderToneMapper
import com.hippo.ehviewer.image.hdr.StillExportTarget
import com.hippo.ehviewer.image.hdr.isStillExportFileName
import com.hippo.ehviewer.library.FolderGalleryIndex
import com.hippo.ehviewer.library.GallerySiblingNavigator
import com.hippo.ehviewer.library.LandscapeCoverMarks
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.MediaStoreFs
import com.hippo.ehviewer.library.ReaderImageList
import com.hippo.ehviewer.library.TransferFile
import com.hippo.ehviewer.library.ZipAsDirListing
import com.hippo.ehviewer.library.ZipPaths
import com.hippo.ehviewer.library.document.MobiImageEngine
import com.hippo.ehviewer.library.isDocumentFileName
import com.hippo.ehviewer.library.isEpubFileName
import com.hippo.ehviewer.library.isMobiContainerFileName
import com.hippo.ehviewer.library.isSolidArchiveFileName
import com.hippo.ehviewer.library.isTarArchiveFileName
import com.hippo.ehviewer.library.isZipArchiveFileName
import com.hippo.ehviewer.smb.SmbArchiveByteSource
import com.hippo.ehviewer.smb.SmbPasswordStore
import com.hippo.ehviewer.smb.SmbRepository
import com.hippo.ehviewer.ui.MainActivity
import com.hippo.ehviewer.ui.OpenPdfBySettings
import com.hippo.ehviewer.ui.Screen
import com.hippo.ehviewer.ui.destinations.ReaderScreenDestination
import com.hippo.ehviewer.ui.main.GalleryGridDefaults
import com.hippo.ehviewer.ui.main.UploadTransfers
import com.hippo.ehviewer.ui.main.browseCoverThumbIdentity
import com.hippo.ehviewer.ui.screen.LocalExplorerPanel
import com.hippo.ehviewer.ui.theme.EhTheme
import com.hippo.ehviewer.ui.theme.SOLARIZED_DARK_BACKGROUND
import com.hippo.ehviewer.ui.theme.SOLARIZED_LIGHT_BACKGROUND
import com.hippo.ehviewer.ui.tools.DialogState
import com.hippo.ehviewer.ui.tools.awaitInputText
import com.hippo.ehviewer.ui.tools.dialog
import com.hippo.ehviewer.util.displayString
import com.hippo.ehviewer.util.findActivity
import com.hippo.ehviewer.util.hasAds
import com.hippo.ehviewer.util.setReaderColorMode
import com.hippo.ehviewer.webdav.WebDavArchiveByteSource
import com.hippo.ehviewer.webdav.WebDavGateway
import com.hippo.ehviewer.webdav.WebDavPasswordStore
import com.hippo.ehviewer.webdav.WebDavRepository
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import eu.kanade.tachiyomi.ui.reader.PageIndicatorText
import eu.kanade.tachiyomi.ui.reader.ReaderAppBars
import eu.kanade.tachiyomi.ui.reader.ReaderPageSheetMeta
import eu.kanade.tachiyomi.ui.reader.collapseReaderPlayerOnOutsideInput
import eu.kanade.tachiyomi.ui.reader.setting.PageTransitionType
import eu.kanade.tachiyomi.ui.reader.setting.ReadingModeType
import eu.kanade.tachiyomi.ui.reader.setting.SlideshowPlaybackMode
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.Serializable
import moe.tarsin.snackbar
import moe.tarsin.string
import okio.Path.Companion.toPath

@Serializable
sealed interface ReaderScreenArgs {
    /** When true, do not honor [com.hippo.ehviewer.Settings.pdfReaderMode] (overflow Image). */
    val skipPdfPrimary: Boolean get() = false

    /** Local archive file (ZIP/RAR/7z/PDF/EPUB). [info]/[page] optional; resolved on open. */
    @Serializable
    data class Archive(
        val path: String,
        val page: Int = -1,
        val info: BaseGalleryInfo? = null,
        override val skipPdfPrimary: Boolean = false,
    ) : ReaderScreenArgs

    /** Local image folder (direct children only). */
    @Serializable
    data class LocalFolder(
        val path: String,
        val page: Int = -1,
        val info: BaseGalleryInfo? = null,
        /** Basenames from the browse listing; empty → resolve from folder index, else list. */
        val imageNames: List<String> = emptyList(),
        /** Library photo-sort-by-date. Live updates keep modified-time order. */
        val dateOrdered: Boolean? = null,
        val selectedImage: String? = null,
    ) : ReaderScreenArgs

    /**
     * Flattened All photos list. Paths live in [com.hippo.ehviewer.library.ReaderImageList]
     * (not nav args). No [info] → no reading progress; start at [page].
     */
    @Serializable
    data class LocalImageList(
        val page: Int = 0,
        val title: String = "",
        /** Explicit files for external opens; empty uses the library's All photos list. */
        val paths: List<String> = emptyList(),
    ) : ReaderScreenArgs

    /**
     * Image folder inside a local ZIP/CBZ ([innerRel] prefix). Pages are members
     * listed in [imageNames] (basenames under that prefix).
     */
    @Serializable
    data class LocalZipFolder(
        val zipPath: String,
        val innerRel: String,
        val imageNames: List<String>,
        val page: Int = -1,
        val info: BaseGalleryInfo? = null,
        val selectedImage: String? = null,
    ) : ReaderScreenArgs

    /** SMB image folder — pages fetched into local disk cache on demand. */
    @Serializable
    data class SmbFolder(
        val sourceId: Long,
        val remoteDir: String,
        val imageNames: List<String>,
        val page: Int = -1,
        val info: BaseGalleryInfo? = null,
        val selectedImage: String? = null,
    ) : ReaderScreenArgs

    /** WebDAV image folder — pages fetched into local disk cache on demand. */
    @Serializable
    data class WebDavFolder(
        val sourceId: Long,
        val remoteDir: String,
        val imageNames: List<String>,
        val page: Int = -1,
        val info: BaseGalleryInfo? = null,
        val selectedImage: String? = null,
    ) : ReaderScreenArgs

    /**
     * Stream-open SMB archive (ZIP/CBZ/TAR/CBT): range reads + extract pages to image cache.
     * Does not download the whole archive.
     */
    @Serializable
    data class SmbStreamArchive(
        val sourceId: Long,
        val remotePath: String,
        val page: Int = -1,
        val info: BaseGalleryInfo? = null,
        override val skipPdfPrimary: Boolean = false,
    ) : ReaderScreenArgs

    /** Stream-open WebDAV archive (ZIP/CBZ/TAR/CBT). */
    @Serializable
    data class WebDavStreamArchive(
        val sourceId: Long,
        val remotePath: String,
        val page: Int = -1,
        val info: BaseGalleryInfo? = null,
        override val skipPdfPrimary: Boolean = false,
    ) : ReaderScreenArgs
}

@Composable
private fun Background(
    color: Color,
    content: @Composable () -> Unit,
) = Box(Modifier.fillMaxSize().background(color), contentAlignment = Alignment.Center) {
    // Page-bg theme for content colors only — do not rewrite system bar icons.
    EhTheme(useDarkTheme = color != Color.White, applySystemBarAppearance = false, content = content)
}

@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.ReaderScreen(args: ReaderScreenArgs, navigator: DestinationsNavigator) = Screen(navigator) {
    val bgColor by collectBackgroundColorAsState()
    val fullscreen by Settings.fullscreen.collectAsState()
    val advancedColorEnabled by Settings.readerAdvancedColor.collectAsState()
    val uiController = rememberSystemUiController()
    val activity = with(LocalContext.current) { remember { findActivity<MainActivity>() } }
    val session = remember(activity) { Any() }
    val ownsWindow = activity.readerSessions.lastOrNull() === session
    // Own immersive + session WCG for the whole destination (including page-loader wait).
    // Sibling folder nav replaces this screen; without tracking sessions the exiting
    // instance would show system bars / clear colorMode after the new one already
    // configured them (or while the new one is still loading).
    // Reader wants *reversed* bar icons vs app theme: light mode → white icons,
    // dark mode → dark icons. Nested EhTheme must not own bars (see applySystemBarAppearance).
    val appDarkTheme = isSystemInDarkTheme()
    SideEffect {
        uiController.statusBarDarkContentEnabled = appDarkTheme
    }
    DisposableEffect(uiController, activity) {
        activity.readerSessions.add(session)
        uiController.showTransientSystemBarsBySwipe = true
        if (Settings.fullscreen.value) {
            uiController.isSystemBarsVisible = false
        }
        activity.setReaderColorMode(hdr = false, wideColor = Settings.readerAdvancedColor.value)
        onDispose {
            activity.readerSessions.remove(session)
            if (activity.readerSessions.isEmpty()) {
                uiController.isSystemBarsVisible = true
                uiController.showTransientSystemBarsBySwipe = false
                // Last reader left → DEFAULT (sibling replace keeps count > 0).
                activity.setReaderColorMode(hdr = false, wideColor = false, force = true)
                // Restore *normal* app bar icons from current night mode (not a stale
                // enter-time snapshot). Outer EhTheme SideEffect may not re-run.
                val night = activity.resources.configuration.uiMode and
                    android.content.res.Configuration.UI_MODE_NIGHT_MASK
                val appNight =
                    night == android.content.res.Configuration.UI_MODE_NIGHT_YES
                uiController.statusBarDarkContentEnabled = !appNight
            }
        }
    }
    // Re-apply while this destination is active (covers fullscreen pref + post-nav races)
    LaunchedEffect(fullscreen, uiController) {
        if (fullscreen) {
            uiController.isSystemBarsVisible = false
            uiController.showTransientSystemBarsBySwipe = true
        } else {
            uiController.isSystemBarsVisible = true
        }
    }
    // Clear the outgoing gallery's HDR even while waiting for the next loader.
    LaunchedEffect(ownsWindow, advancedColorEnabled, args) {
        if (activity.readerSessions.lastOrNull() === session) {
            activity.setReaderColorMode(hdr = false, wideColor = advancedColorEnabled)
        }
    }

    val context = LocalContext.current
    var forceGallery by remember(args) { mutableStateOf(false) }
    if (OpenPdfBySettings.shouldRedirect(args) && !forceGallery) {
        LaunchedEffect(args) {
            val outcome = runCatching { OpenPdfBySettings.open(context, args) }
                .getOrElse { e ->
                    snackbar(
                        context.getString(
                            R.string.pdf_reader_open_failed,
                            e.message ?: e.toString(),
                        ),
                    )
                    navigator.popBackStack()
                    return@LaunchedEffect
                }
            when (outcome) {
                is OpenPdfBySettings.Outcome.Gallery -> forceGallery = true
                OpenPdfBySettings.Outcome.Handled -> navigator.popBackStack()
            }
        }
        Background(bgColor) {
            CircularWavyProgressIndicator()
        }
    } else {
        var reload by remember(args) { mutableStateOf<Pair<Int, Int>?>(null) }
        Await(
            block = asyncInVM(args to reload) { alive ->
                suspendCancellableCoroutine { cont ->
                    with(alive) {
                        launchIO {
                            catch {
                                val folder = args.galleryFolder()
                                val ordered = args.orderedGallery(folder, reload?.second)
                                usePageLoader(ordered) { loader ->
                                    cont.resume(Triple(loader, ordered, folder).right())
                                    awaitCancellation()
                                }
                            }.let { left -> cont.resume(left) }
                        }
                    }
                }
            }.value.run {
                { await() }
            },
            placeholder = {
                Background(bgColor) {
                    CircularWavyProgressIndicator()
                }
            },
        ) { result ->
            when (result) {
                is Either.Left -> Background(bgColor) {
                    Text(
                        text = result.value.displayString(),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.titleLarge,
                    )
                }
                is Either.Right -> {
                    val (loader, ordered, folder) = result.value
                    if (loader is PageLoader && readerGallerySupportsPhotoGrid(args)) {
                        loader.pageThumbIdentity = { index ->
                            browseCoverThumbIdentity(
                                readerPageCover(
                                    ordered,
                                    readerPageFileName(ordered, loader, index),
                                    index,
                                ),
                            )
                        }
                    }
                    val info = when (args) {
                        is ReaderScreenArgs.LocalFolder -> args.info
                        is ReaderScreenArgs.LocalImageList -> null
                        is ReaderScreenArgs.LocalZipFolder -> args.info
                        is ReaderScreenArgs.SmbFolder -> args.info
                        is ReaderScreenArgs.WebDavFolder -> args.info
                        is ReaderScreenArgs.SmbStreamArchive -> args.info
                        is ReaderScreenArgs.WebDavStreamArchive -> args.info
                        // Prefer args.info; PageLoader also carries resolved local-archive info.
                        is ReaderScreenArgs.Archive ->
                            args.info
                                ?: loader.info as? BaseGalleryInfo
                    }
                    // Explicit dispose path: system back / pop also abort archive extract so
                    // ArchiveAccess is not held after the reader leaves.
                    DisposableEffect(loader) {
                        onDispose {
                            (loader as? PageLoader)?.pageThumbIdentity = null
                            runCatching { loader.close() }
                        }
                    }
                    key(loader) {
                        ReaderScreen(pageLoader = loader, info = info, args = ordered, session = session, folder = folder) { page ->
                            reload = (reload?.first ?: 0) + 1 to page
                        }
                    }
                }
            }
        }
    }
}

@Composable
context(activity: MainActivity, _: SnackbarHostState, _: DialogState, _: CoroutineScope, nav: DestinationsNavigator)
private fun ReaderScreen(pageLoader: ReaderSession, info: BaseGalleryInfo?, args: ReaderScreenArgs, session: Any, folder: com.hippo.ehviewer.library.BrowseFolderId?, reloadGallery: (Int) -> Unit) {
    val explorer = LocalExplorerPanel.current
    LaunchedEffect(Unit) {
        val orientation = activity.requestedOrientation
        Settings.orientationMode.valueFlow()
            .onCompletion { activity.requestedOrientation = orientation }
            .collect { activity.setOrientation(it) }
    }
    // History for archive / folder-gallery opens (browse also records; upsert is fine).
    LaunchedEffect(args) {
        withIOContext {
            when (args) {
                is ReaderScreenArgs.Archive -> LocalHistory.recordLocalArchive(args.path)
                is ReaderScreenArgs.SmbStreamArchive -> LocalHistory.recordSmbStreamArchive(
                    sourceId = args.sourceId,
                    remotePath = args.remotePath,
                    title = args.info?.title,
                    pages = args.info?.pages ?: 0,
                    info = args.info,
                )
                is ReaderScreenArgs.WebDavStreamArchive -> LocalHistory.recordWebDavStreamArchive(
                    sourceId = args.sourceId,
                    remotePath = args.remotePath,
                    title = args.info?.title,
                    pages = args.info?.pages ?: 0,
                    info = args.info,
                )
                is ReaderScreenArgs.LocalFolder -> LocalHistory.recordLocalFolderReader(
                    path = args.path,
                    info = args.info,
                    pages = args.info?.pages ?: 0,
                )
                is ReaderScreenArgs.LocalZipFolder -> LocalHistory.recordLocalZipFolderReader(
                    zipPath = args.zipPath,
                    innerRel = args.innerRel,
                    info = args.info,
                    pages = args.imageNames.size,
                )
                is ReaderScreenArgs.SmbFolder -> LocalHistory.recordSmbFolderGallery(
                    sourceId = args.sourceId,
                    remoteDir = args.remoteDir,
                    title = args.info?.title
                        ?: args.remoteDir.substringAfterLast('/').ifEmpty { "Share" },
                    thumbKey = args.info?.thumbKey,
                    pages = args.info?.pages ?: 0,
                    info = args.info,
                )
                is ReaderScreenArgs.WebDavFolder -> LocalHistory.recordWebDavFolderGallery(
                    sourceId = args.sourceId,
                    remoteDir = args.remoteDir,
                    title = args.info?.title
                        ?: args.remoteDir.substringAfterLast('/').ifEmpty { "WebDAV" },
                    thumbKey = args.info?.thumbKey,
                    pages = args.info?.pages ?: 0,
                    info = args.info,
                )
                is ReaderScreenArgs.LocalImageList -> Unit
            }
        }
    }
    LaunchedEffect(pageLoader) {
        with(Settings) {
            merge(
                cropBorder.changesFlow(),
                stripExtraneousAds.changesFlow(),
                readerHardwareBitmap.changesFlow(),
                readerLibDirectBitmap.changesFlow(),
                // Decode size (1.5×…origin) — re-decode visible pages.
                readerDecodeSize.changesFlow(),
                readerDecodeScaler.changesFlow(),
                readerHiResOptimize.changesFlow(),
                readerComicRendering.changesFlow(),
                slideshowDecodeSizeOverride.changesFlow().filter { readingMode.value == ReadingModeType.SLIDESHOW.prefValue },
                // Entering/leaving slideshow changes its decode override and comic bypass.
                readingMode.valueFlow()
                    .map { it == ReadingModeType.SLIDESHOW.prefValue }
                    .distinctUntilChanged()
                    .drop(1)
                    .filter { slideshowDecodeSizeOverride.value >= 0 || (readerHiResOptimize.value && readerComicRendering.value) }
                    .map {},
                readerHiResSoftwareDownscale.changesFlow(),
                // Advanced color changes F16 pack / CS for lib-direct — re-decode.
                readerAdvancedColor.changesFlow(),
                readerHdrToneMapper.changesFlow().filter { !readerHdrDisplay.value },
                readerHdrAutoToneCurve.changesFlow().filter { !readerHdrDisplay.value && ReaderToneMapper.fromPreference(readerHdrToneMapper.value).custom },
                readerHdrToneShoulder.changesFlow().filter { !readerHdrDisplay.value && ReaderToneMapper.fromPreference(readerHdrToneMapper.value).custom },
                readerHdrToneRange.changesFlow().filter { !readerHdrDisplay.value && ReaderToneMapper.fromPreference(readerHdrToneMapper.value).custom },
                // ProXDR HEIC → UHDR convert path changes display file.
                readerOppoProxdr.changesFlow(),
                // HDR display changes whether a non-original decode is redone at
                // file resolution. Original size is already full-res, so skip it.
                // RAW, JXL gain maps and color animations can change pixel format or
                // rendition, so they reload at any decode size.
                readerHdrDisplay.changesFlow().filter {
                    readerHdrToneMapper.value != 0 || pageLoader.containsRawStill() || pageLoader.hasHdrDependentDecode() || (
                        !effectiveReaderHiResOptimize() && !effectiveReaderDecodeSize().isOriginal
                        )
                },
                // Camera RAW decode, exposure, white balance, and highlights change the bitmap.
                readerCameraRaw.changesFlow().filter { pageLoader.containsRawStill() },
                readerRawExposure.changesFlow().filter { pageLoader.containsRawStill() },
                readerRawShadows.changesFlow().filter { pageLoader.containsRawStill() },
                readerRawMidtones.changesFlow().filter { pageLoader.containsRawStill() },
                readerRawHighlights.changesFlow().filter { pageLoader.containsRawStill() },
                readerRawWhiteBalance.changesFlow().filter { pageLoader.containsRawStill() },
                readerRawKelvin.changesFlow().filter { pageLoader.containsRawStill() },
                readerRawHighlight.changesFlow().filter { pageLoader.containsRawStill() },
                readerRawCameraLook.changesFlow().filter { pageLoader.containsRawStill() },
                readerRawAutoExposure.changesFlow().filter { pageLoader.containsRawStill() },
                rawAutoExposureProtectHighlights.changesFlow().filter { pageLoader.containsRawStill() },
                readerRawHdrLinear.changesFlow().filter { pageLoader.containsRawStill() },
                readerRawShoulder.changesFlow().filter { pageLoader.containsRawStill() },
                readerRawHdrTargetNits.changesFlow().filter { pageLoader.containsRawStill() },
            ).collect {
                pageLoader.restart()
            }
        }
    }
    LaunchedEffect(pageLoader) {
        merge(
            Settings.preloadImage.changesFlow(),
            Settings.readerDecodeAhead.changesFlow(),
            Settings.disableReaderNetworkCache.changesFlow(),
            Settings.readerAllowNetworkCacheRaw.changesFlow(),
            Settings.readerAllowNetworkCacheArchives.changesFlow(),
            Settings.readerAllowNetworkCacheCloud.changesFlow(),
        ).collect {
            // Lookahead policy changes do not invalidate already decoded images.
            pageLoader.replan()
        }
    }
    // Window color mode: HDR > WCG > default.
    // Session WCG enter/leave is owned by the outer destination + the window session stack
    // (sibling double-tap must not clear colorMode). This scan only upgrades to HDR when
    // composed pages need it, or re-asserts WCG while advanced color stays on.
    val hdrDisplayEnabled by Settings.readerHdrDisplay.collectAsState()
    val advancedColorEnabled by Settings.readerAdvancedColor.collectAsState()
    val webtoon = remember(info) {
        // Tags in database may or may not have the prefix "other:"
        info?.simpleTags?.any { it.endsWith("webtoon") } == true
    }
    val showSeekbar by Settings.showReaderSeekbar.collectAsState()
    val hideFab by Settings.readerHideFab.collectAsState()
    val hideTopBar by Settings.readerHideTopBar.collectAsState()
    val readerPhotoGrid by Settings.readerPhotoGrid.collectAsState()
    val configuredReadingMode by Settings.readingMode.collectAsState {
        when (val mode = ReadingModeType.fromPreference(it)) {
            ReadingModeType.DEFAULT -> if (webtoon) ReadingModeType.WEBTOON else ReadingModeType.RIGHT_TO_LEFT
            else -> mode
        }
    }
    // Single-image galleries / external single images always use default single-page mode
    // without modifying the persisted reading mode preference.
    val readingMode = if (pageLoader.size == 1) ReadingModeType.RIGHT_TO_LEFT else configuredReadingMode
    val volumeKeysMode by Settings.readWithVolumeKeysMode.collectAsState()
    val volumeKeysInverted by Settings.readWithVolumeKeysInverted.collectAsState()
    val fullscreen by Settings.fullscreen.collectAsState()
    val cutoutShort by Settings.cutoutShort.collectAsState()
    val keepScreenOnMode by Settings.keepScreenOnMode.collectAsState { KeepScreenOnMode.fromPreference(it) }
    val twoFingerDoubleTapAction by Settings.readerTwoFingerDoubleTap.collectAsState {
        TwoFingerDoubleTapAction.fromPreference(it)
    }
    val dualPagePref by Settings.dualPageLandscape.collectAsState()
    val dualPageGap by Settings.dualPageGap.collectAsState()
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val slideshow = readingMode == ReadingModeType.SLIDESHOW
    val slideshowKeepScreenOn by Settings.slideshowKeepScreenOn.collectAsState()
    val slideshowDualPages by Settings.slideshowDualPages.collectAsState()
    val slideshowSeconds by Settings.slideshowDisplaySeconds.collectAsState()
    val slideshowAutoScroll by Settings.slideshowAutoScroll.collectAsState()
    val slideshowScrollSpeed by Settings.slideshowAutoScrollSpeed.collectAsState()
    val slideshowRelativeScrollSpeed by Settings.slideshowRelativeScrollSpeed.collectAsState()
    val effectiveSlideshowScrollSpeed = if (slideshowAutoScroll) slideshowScrollSpeed.coerceIn(0, 1000) else 0
    val slideshowPlayback by Settings.slideshowPlaybackMode.collectAsState { SlideshowPlaybackMode.fromPreference(it) }
    val effectiveDualPages = if (slideshow) slideshowDualPages else dualPagePref
    val webtoonLandscapeMode by Settings.webtoonLandscapeMode.collectAsState()
    val webtoonRtl by Settings.webtoonRtl.collectAsState()
    val dualActive = dualPageActive(effectiveDualPages, isLandscape)
    val pagerDual = isPagerDual(dualActive, readingMode)
    val webtoonHorizontal = isWebtoonHorizontalMode(webtoonLandscapeMode, isLandscape, readingMode)
    val webtoonDual = isWebtoonDualMode(webtoonLandscapeMode, isLandscape, readingMode)
    val landscapeCoverMode by Settings.landscapeCover.collectAsState()
    val coverGid = pageLoader.info?.gid ?: 0L
    val coverMark by remember(coverGid) { LandscapeCoverMarks.flow(coverGid) }
        .collectAsState(initial = LandscapeCoverMarks.isLandscape(coverGid))
    // Auto uses the saved mark. On always solos page 0. Off never does.
    // The mark itself is written on thumb / page-0 decode in every mode.
    val landscapeCover = (pagerDual || webtoonDual) && when (landscapeCoverMode) {
        Settings.LANDSCAPE_COVER_ON -> true
        Settings.LANDSCAPE_COVER_OFF -> false
        else -> coverMark
    }
    val landscapeCoverState = rememberUpdatedState(landscapeCover)
    val uiController = rememberSystemUiController()
    // Immersive enter/exit is owned by the outer ReaderScreen destination so loading
    // placeholders and sibling replace do not drop fullscreen. Only sync chrome here.
    val webtoonStripState = rememberWebtoonStripState(
        initialFirstVisibleItemIndex = if (webtoonDual) {
            dualSpreadIndex(pageLoader.startPage, landscapeCover)
        } else {
            pageLoader.startPage
        },
    )
    // Snapshot-backed [PageLoader.size] so pager pageCount tracks solid lazy-list growth.
    // Dual LTR/RTL/Vertical: pager pages are spreads; slider/startPage stay on real page indices.
    val pagerState = rememberPagerState(
        initialPage = if (pagerDual) {
            dualSpreadIndex(pageLoader.startPage, landscapeCover)
        } else {
            pageLoader.startPage
        },
    ) {
        if (pagerDual) {
            dualSpreadCount(pageLoader.size, landscapeCover).coerceAtLeast(1)
        } else {
            pageLoader.size.coerceAtLeast(1)
        }
    }
    val autoScrollState = remember(pagerState, pageLoader, slideshow, slideshowAutoScroll, effectiveSlideshowScrollSpeed, slideshowRelativeScrollSpeed, slideshowPlayback, pagerDual, landscapeCover, isLandscape) {
        SlideshowAutoScrollState(relativeSpeed = slideshowRelativeScrollSpeed)
    }
    val syncState = rememberSliderPagerDoubleSyncState(webtoonStripState, pagerState, pageLoader)
    var appbarVisible by remember { mutableStateOf(false) }
    var photoGridOpen by remember { mutableStateOf(false) }
    val isWebtoon by rememberUpdatedState(ReadingModeType.isWebtoon(readingMode))
    val focusRequester = remember { FocusRequester() }

    // Both viewport states are remembered across recomposition. Re-align the newly active
    // axis from the real-page anchor whenever mode/orientation/dual layout changes, before
    // its page collector can publish a stale index back into [pageLoader.startPage].
    LaunchedEffect(readingMode, pagerDual, webtoonHorizontal, webtoonDual, isLandscape, landscapeCover) {
        syncState.alignToPage(
            webtoon = ReadingModeType.isWebtoon(readingMode),
            pagerDual = pagerDual,
            webtoonDual = webtoonDual,
            landscapeCover = landscapeCover,
        )
    }

    // Single source of loading truth. Pager cache items and individual PagerItems never
    // request work; only real pages intersecting the viewport are interactive demand.
    LaunchedEffect(pageLoader, readingMode, pagerDual, webtoonHorizontal, webtoonDual) {
        snapshotFlow {
            val cover = landscapeCoverState.value
            val count = pageLoader.size
            if (count <= 0) return@snapshotFlow null
            val last = count - 1
            syncState.pendingJumpPage?.takeIf { isWebtoon }?.let { pending ->
                val target = pending.coerceIn(0, last)
                val visible = if (pagerDual || webtoonDual) {
                    val spread = dualSpreadIndex(target, cover)
                    val first = dualFirstPageIndex(spread, cover).coerceIn(0, last)
                    val end = dualLastPageIndex(spread, count, cover).coerceIn(first, last)
                    first..end
                } else {
                    target..target
                }
                return@snapshotFlow ReaderNavigation(
                    anchor = visible.first,
                    visiblePages = visible,
                    kind = NavigationKind.Jump,
                )
            }
            if (isWebtoon) {
                val visibleItems = webtoonStripState.layoutInfo.visibleItemsInfo
                val fallback = (syncState.sliderValue - 1).coerceIn(0, last)
                if (webtoonDual) {
                    val spreadLast = (dualSpreadCount(count, cover) - 1).coerceAtLeast(0)
                    val fallbackSpread = dualSpreadIndex(fallback, cover).coerceIn(0, spreadLast)
                    val firstSlot = visibleItems.minOfOrNull { it.index }?.coerceIn(0, spreadLast) ?: fallbackSpread
                    val endSlot = visibleItems.maxOfOrNull { it.index }?.coerceIn(firstSlot, spreadLast) ?: fallbackSpread
                    val anchorSlot = webtoonStripState.layoutInfo
                        .webtoonReadingIndex(horizontal = false)
                        ?.coerceIn(firstSlot, endSlot)
                        ?: fallbackSpread.coerceIn(firstSlot, endSlot)
                    val first = dualFirstPageIndex(firstSlot, cover).coerceIn(0, last)
                    val end = dualLastPageIndex(endSlot, count, cover).coerceIn(first, last)
                    val anchor = dualFirstPageIndex(anchorSlot, cover).coerceIn(first, end)
                    ReaderNavigation(
                        anchor = anchor,
                        visiblePages = first..end,
                        kind = if (webtoonStripState.isScrollInProgress) NavigationKind.Scroll else NavigationKind.Settled,
                    )
                } else {
                    val first = visibleItems.minOfOrNull { it.index }?.coerceIn(0, last) ?: fallback
                    val end = visibleItems.maxOfOrNull { it.index }?.coerceIn(first, last) ?: fallback
                    val anchor = webtoonStripState.layoutInfo
                        .webtoonReadingIndex(horizontal = webtoonHorizontal)
                        ?.coerceIn(first, end)
                        ?: fallback.coerceIn(first, end)
                    ReaderNavigation(
                        anchor = anchor,
                        visiblePages = first..end,
                        kind = if (webtoonStripState.isScrollInProgress) NavigationKind.Scroll else NavigationKind.Settled,
                    )
                }
            } else {
                val layout = pagerState.layoutInfo
                val visibleSlots = layout.visiblePagesInfo
                    .filter { page ->
                        page.offset + layout.pageSize > layout.viewportStartOffset &&
                            page.offset < layout.viewportEndOffset
                    }
                    .map { it.index }
                val firstSlot = visibleSlots.minOrNull() ?: pagerState.currentPage
                val lastSlot = visibleSlots.maxOrNull() ?: pagerState.currentPage
                if (pagerDual) {
                    val first = dualFirstPageIndex(firstSlot, cover).coerceIn(0, last)
                    val end = dualLastPageIndex(lastSlot, count, cover).coerceIn(first, last)
                    ReaderNavigation(
                        anchor = dualFirstPageIndex(pagerState.currentPage, cover).coerceIn(0, last),
                        visiblePages = first..end,
                        kind = if (pagerState.isScrollInProgress) NavigationKind.Scroll else NavigationKind.Settled,
                    )
                } else {
                    val first = firstSlot.coerceIn(0, last)
                    val end = lastSlot.coerceIn(first, last)
                    ReaderNavigation(
                        anchor = pagerState.currentPage.coerceIn(0, last),
                        visiblePages = first..end,
                        kind = if (pagerState.isScrollInProgress) NavigationKind.Scroll else NavigationKind.Settled,
                    )
                }
            }
        }.distinctUntilChanged().collect { navigation ->
            if (navigation != null) pageLoader.navigate(navigation)
        }
    }

    val configuration = LocalConfiguration.current
    val ownsWindow = activity.readerSessions.lastOrNull() === session
    LaunchedEffect(
        ownsWindow,
        pageLoader,
        hdrDisplayEnabled,
        advancedColorEnabled,
        pagerDual,
        webtoonDual,
        // MainActivity handles orientation itself; Android recreates the surface as SDR
        // while Ready pages emit nothing — re-assert colorMode on size/orientation change.
        configuration.orientation,
        configuration.screenWidthDp,
        configuration.screenHeightDp,
    ) {
        if (!ownsWindow || activity.readerSessions.lastOrNull() !== session) return@LaunchedEffect
        if (!hdrDisplayEnabled && !advancedColorEnabled) {
            activity.setReaderColorMode(hdr = false, wideColor = false, force = true)
            return@LaunchedEffect
        }
        // First write after (re)start must punch through a stale Window.colorMode getter.
        var forceColorMode = true
        fun applyColorMode(anyHdr: Boolean, maxBoost: Float = 1f) {
            if (activity.readerSessions.lastOrNull() !== session) return
            activity.setReaderColorMode(
                hdr = hdrDisplayEnabled && anyHdr,
                contentBoost = maxBoost,
                wideColor = advancedColorEnabled,
                force = forceColorMode,
            )
            forceColorMode = false
        }
        // Option A: raise WCG as soon as the reader opens (advanced on) so platform
        // decode under a WCG window preserves ICC — no forced Coil target ColorSpace.
        if (advancedColorEnabled) {
            applyColorMode(anyHdr = false)
        }
        // Compose range from layout (pager beyondViewport / list visible) with ±1 fallback.
        // Status is Flow-backed — nest collectLatest and re-scan Ready pages in range.
        snapshotFlow {
            val cover = landscapeCoverState.value
            val size = pageLoader.size
            if (size <= 0) return@snapshotFlow IntRange.EMPTY
            val last = size - 1
            fun around(center: Int): IntRange {
                val c = center.coerceIn(0, last)
                return (c - 1).coerceAtLeast(0)..(c + 1).coerceAtMost(last)
            }
            if (isWebtoon) {
                val items = webtoonStripState.layoutInfo.visibleItemsInfo
                if (items.isEmpty()) {
                    around(syncState.sliderValue - 1)
                } else if (webtoonDual) {
                    val firstReal = dualFirstPageIndex(items.first().index, cover).coerceAtLeast(0)
                    val lastReal = dualLastPageIndex(items.last().index, size, cover).coerceAtMost(last)
                    (firstReal - 1).coerceAtLeast(0)..(lastReal + 1).coerceAtMost(last)
                } else {
                    // Prefetch / cache window may keep neighbors composed — keep ±1.
                    val first = items.first().index
                    val end = items.last().index
                    (first - 1).coerceAtLeast(0)..(end + 1).coerceAtMost(last)
                }
            } else if (pagerDual) {
                // Pager indices are spreads — expand to real page indices for HDR scan.
                val pages = pagerState.layoutInfo.visiblePagesInfo
                val spreadRange = if (pages.isEmpty()) {
                    val s = pagerState.currentPage
                    s..s
                } else {
                    pages.first().index..pages.last().index
                }
                val firstReal = dualFirstPageIndex(spreadRange.first, cover).coerceAtLeast(0)
                val lastReal = dualLastPageIndex(spreadRange.last, size, cover).coerceAtMost(last)
                (firstReal - 1).coerceAtLeast(0)..(lastReal + 1).coerceAtMost(last)
            } else {
                val pages = pagerState.layoutInfo.visiblePagesInfo
                if (pages.isEmpty()) {
                    around(pagerState.currentPage)
                } else {
                    // visiblePagesInfo already includes beyondViewportPageCount (=1).
                    pages.first().index..pages.last().index
                }
            }
        }.collectLatest { range ->
            if (range.isEmpty()) {
                applyColorMode(anyHdr = false)
                return@collectLatest
            }
            val statusFlows = range.mapNotNull { idx ->
                pageLoader.pages.getOrNull(idx)?.statusFlow
            }
            if (statusFlows.isEmpty()) {
                applyColorMode(anyHdr = false)
                return@collectLatest
            }
            // Any status emission in the window → re-evaluate HDR (WCG stays session-wide).
            statusFlows.merge().collect {
                var anyHdr = false
                var automaticHeadroom = false
                var directBoost = 1f
                for (idx in range) {
                    val img = (pageLoader.pages.getOrNull(idx)?.status as? PageStatus.Ready)
                        ?.image
                        ?: continue
                    // Gain-map Ultra HDR or lib-direct absolute HDR (F16 / linear extended).
                    if (!img.isHdrContent) continue
                    anyHdr = true
                    if (img.hasGainmap || img.isColorAnimation) {
                        automaticHeadroom = true
                    } else {
                        directBoost = maxOf(directBoost, img.contentHdrBoost)
                    }
                }
                // Gain maps and animations use automatic headroom. Still F16
                // asks for its fitted peak so the highlight tail is inside the panel.
                val headroom = if (automaticHeadroom) 1f else directBoost
                // Option A: advanced → session WCG (not only when isWideGamutContent).
                // HDR still wins the single colorMode slot in setReaderColorMode.
                applyColorMode(anyHdr, headroom)
            }
        }
    }

    // SMB: after app background, pool sockets are closed (ON_STOP). Re-request the
    // current page (and nearby errors) so the reader recovers without a manual retry.
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentArgs by rememberUpdatedState(args)
    val currentLoader by rememberUpdatedState(pageLoader)
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> currentLoader.persistProgress()
                Lifecycle.Event.ON_RESUME -> {
                    val remote = currentArgs is ReaderScreenArgs.SmbFolder ||
                        currentArgs is ReaderScreenArgs.WebDavFolder ||
                        currentArgs is ReaderScreenArgs.SmbStreamArchive ||
                        currentArgs is ReaderScreenArgs.WebDavStreamArchive
                    if (remote) currentLoader.onForeground()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // Same path as double-tap prev/next gallery (folder mode); shared by gesture + FABs + volume keys.
    val folderNavBusy = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    var nextGallery by remember(args) { mutableStateOf<ReaderScreenArgs?>(null) }
    LaunchedEffect(args) {
        nextGallery = withIOContext {
            runCatching { GallerySiblingNavigator.sibling(args, next = true) }.getOrNull()
        }
    }
    suspend fun openSiblingGallery(sibling: ReaderScreenArgs) {
        // Progress FK for sibling gallery + bump History (library gallery or browse path).
        sibling.let { s ->
            withIOContext {
                when (s) {
                    is ReaderScreenArgs.LocalFolder -> LocalHistory.recordLocalFolderReader(
                        path = s.path,
                        info = s.info,
                        pages = s.info?.pages ?: 0,
                    )
                    is ReaderScreenArgs.WebDavFolder -> {
                        LocalHistory.recordWebDavFolderGallery(
                            sourceId = s.sourceId,
                            remoteDir = s.remoteDir,
                            title = s.info?.title
                                ?: s.remoteDir.substringAfterLast('/').ifEmpty { "WebDAV" },
                            thumbKey = s.info?.thumbKey,
                            pages = s.info?.pages ?: 0,
                            info = s.info,
                        )
                    }
                    is ReaderScreenArgs.SmbFolder -> {
                        LocalHistory.recordSmbFolderGallery(
                            sourceId = s.sourceId,
                            remoteDir = s.remoteDir,
                            title = s.info?.title
                                ?: s.remoteDir.substringAfterLast('/').ifEmpty { "Share" },
                            thumbKey = s.info?.thumbKey,
                            pages = s.info?.pages ?: 0,
                            info = s.info,
                        )
                    }
                    is ReaderScreenArgs.SmbStreamArchive -> {
                        s.info?.let { LocalHistory.ensureGalleryForProgress(it) }
                        LocalHistory.recordSmbStreamArchive(
                            sourceId = s.sourceId,
                            remotePath = s.remotePath,
                            title = s.info?.title,
                            pages = s.info?.pages ?: 0,
                            info = s.info,
                        )
                    }
                    is ReaderScreenArgs.WebDavStreamArchive -> {
                        s.info?.let { LocalHistory.ensureGalleryForProgress(it) }
                        LocalHistory.recordWebDavStreamArchive(
                            sourceId = s.sourceId,
                            remotePath = s.remotePath,
                            title = s.info?.title,
                            pages = s.info?.pages ?: 0,
                            info = s.info,
                        )
                    }
                    is ReaderScreenArgs.Archive -> {
                        LocalHistory.recordLocalArchive(s.path)
                    }
                    is ReaderScreenArgs.LocalZipFolder -> LocalHistory.recordLocalZipFolderReader(
                        zipPath = s.zipPath,
                        innerRel = s.innerRel,
                        info = s.info,
                        pages = s.imageNames.size,
                    )
                    is ReaderScreenArgs.LocalImageList -> Unit
                }
            }
        }
        // Stop this archive extract before replace so the next reader can
        // preempt ArchiveAccess without waiting on solid decompress.
        if (OpenPdfBySettings.shouldRedirect(sibling)) {
            val outcome = runCatching { OpenPdfBySettings.open(activity, sibling) }
                .getOrElse { e ->
                    snackbar(
                        activity.getString(
                            R.string.pdf_reader_open_failed,
                            e.message ?: e.toString(),
                        ),
                    )
                    return
                }
            runCatching { pageLoader.close() }
            when (outcome) {
                is OpenPdfBySettings.Outcome.Gallery -> {
                    nav.navigate(ReaderScreenDestination(outcome.args)) {
                        launchSingleTop = true
                        popUpTo(ReaderScreenDestination) { inclusive = true }
                    }
                }
                OpenPdfBySettings.Outcome.Handled -> nav.popBackStack()
            }
        } else {
            runCatching { pageLoader.close() }
            nav.navigate(ReaderScreenDestination(sibling)) {
                launchSingleTop = true
                popUpTo(ReaderScreenDestination) {
                    inclusive = true
                }
            }
        }
    }
    fun goFolder(next: Boolean) {
        if (!folderNavBusy.compareAndSet(false, true)) return
        // Navigate on Main after the gesture/input frame finishes — avoids
        // Compose "Cannot start a writer when a reader is pending" crashes.
        launch {
            try {
                val sibling = nextGallery.takeIf { next } ?: withIOContext {
                    runCatching { GallerySiblingNavigator.sibling(args, next) }.getOrNull()
                } ?: return@launch
                openSiblingGallery(sibling)
            } finally {
                folderNavBusy.set(false)
            }
        }
    }
    suspend fun goFolder(sibling: ReaderScreenArgs) {
        if (!folderNavBusy.compareAndSet(false, true)) return
        try {
            openSiblingGallery(sibling)
        } finally {
            folderNavBusy.set(false)
        }
    }
    val movePreviousPage: () -> Unit = {
        launch {
            when {
                isWebtoon && webtoonHorizontal -> webtoonStripState.scrollLeft()
                isWebtoon -> webtoonStripState.scrollUp()
                else -> pagerState.moveToPrevious()
            }
        }
    }
    val moveNextPage: () -> Unit = {
        launch {
            when {
                isWebtoon && webtoonHorizontal -> webtoonStripState.scrollRight()
                isWebtoon -> webtoonStripState.scrollDown()
                else -> pagerState.moveToNext()
            }
        }
    }
    Box(
        Modifier.keyEventHandler(
            volumeKeysEnabled = { volumeKeysMode != Settings.READER_VOLUME_KEYS_OFF && !appbarVisible },
            volumeKeysInverted = { volumeKeysInverted },
            movePrevious = movePreviousPage,
            moveNext = moveNextPage,
            volumePrevious = {
                if (volumeKeysMode == Settings.READER_VOLUME_KEYS_CHANGE_GALLERIES) {
                    goFolder(next = false)
                } else {
                    movePreviousPage()
                }
            },
            volumeNext = {
                if (volumeKeysMode == Settings.READER_VOLUME_KEYS_CHANGE_GALLERIES) {
                    goFolder(next = true)
                } else {
                    moveNextPage()
                }
            },
        ).focusRequester(focusRequester).focusable().readerKeepScreenOn(
            mode = keepScreenOnMode,
            forceOn = slideshow && slideshowKeepScreenOn,
        ).collapseReaderPlayerOnOutsideInput(appbarVisible),
    ) {
        LaunchedEffect(Unit) {
            focusRequester.requestFocus()
        }
        syncState.Sync(
            webtoon = isWebtoon,
            pagerDual = pagerDual,
            webtoonHorizontal = webtoonHorizontal,
            webtoonDual = webtoonDual,
            landscapeCover = landscapeCover,
        )
        val bgColor by collectBackgroundColorAsState()
        LaunchedEffect(fullscreen) {
            snapshotFlow { appbarVisible }.collect { visible ->
                // Show bars only for in-reader chrome; keep immersive otherwise.
                // Icon contrast is owned by the outer ReaderScreen (reversed app theme).
                uiController.isSystemBarsVisible = visible || !fullscreen
                uiController.showTransientSystemBarsBySwipe = true
            }
        }
        var showNavigationOverlay by remember {
            val showOnStart = Settings.showNavigationOverlayNewUser.value || Settings.showNavigationOverlayOnStart.value
            Settings.showNavigationOverlayNewUser.value = false
            mutableStateOf(showOnStart)
        }
        val onSelectPage = { page: Page ->
            if (Settings.readerLongTapAction.value) {
                launch {
                    val blocked = page.status is PageStatus.Blocked
                    dialog { cont ->
                        // hide() + onDismissRequest can both run; never double-resume.
                        fun dispose() {
                            if (cont.isActive) cont.resume(Unit)
                        }
                        val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                        ModalBottomSheet(
                            onDismissRequest = { dispose() },
                            modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)),
                            sheetState = state,
                            contentWindowInsets = { WindowInsets() },
                        ) {
                            ReaderPageSheetMeta(
                                retry = { pageLoader.retryPage(page.index) },
                                retryOrigin = { pageLoader.retryPage(page.index, true) },
                                share = { launchIO { with(pageLoader) { shareImage(page, info) } } },
                                copy = { launchIO { with(pageLoader) { copy(page) } } },
                                save = { launchIO { with(pageLoader) { save(page) } } },
                                saveTo = { launchIO { with(pageLoader) { saveTo(page) } } },
                                uploadTo = pageLoader.uploadSource(page.index)?.let { source ->
                                    val title = pageLoader.sourceLeafName(page.index) ?: source.path.substringAfterLast('/')
                                    val upload: () -> Unit = {
                                        val file = TransferFile(source, title, directory = false, size = -1, mtime = 0)
                                        val job = UploadTransfers.prepare(listOf(file))
                                        if (job != null) {
                                            UploadTransfers.recordUploadHistory(file)
                                            UploadTransfers.chooseDestination(job, showPanelAfterSelection = false)
                                            explorer.open()
                                        }
                                    }
                                    upload
                                },
                                sourceName = pageLoader.sourceLeafName(page.index),
                                convert = pageLoader.sourceLeafName(page.index)
                                    ?.takeIf { isStillExportFileName(it) }
                                    ?.let {
                                        { target: StillExportTarget ->
                                            launchIO { with(pageLoader) { convertTo(page, target) } }
                                        }
                                    },
                                showAds = { page.unblock() }.takeIf { blocked },
                                // hide() ends with onDismissRequest → dispose once.
                                dismiss = { launch { runCatching { state.hide() }.onFailure { dispose() } } },
                            )
                        }
                    }
                }
            }
        }
        EhTheme(useDarkTheme = bgColor != Color.White, applySystemBarAppearance = false) {
            val insets = if (fullscreen) {
                if (cutoutShort) {
                    WindowInsets()
                } else {
                    WindowInsets.displayCutout
                }
            } else {
                WindowInsets.systemBars
            }
            val chromeVisible by rememberUpdatedState(appbarVisible)
            var suppressPageClick by remember { mutableStateOf(false) }
            GalleryPager(
                type = readingMode,
                pagerState = pagerState,
                webtoonStripState = webtoonStripState,
                pageLoader = pageLoader,
                slideshowAutoScroll = autoScrollState.takeIf { slideshow && slideshowAutoScroll },
                showNavigationOverlay = showNavigationOverlay,
                onNavigationModeChange = { showNavigationOverlay = true },
                onSelectPage = onSelectPage,
                onMenuRegionClick = {
                    if (!suppressPageClick) appbarVisible = !appbarVisible
                },
                onPrevFolder = { goFolder(next = false) },
                onNextFolder = { goFolder(next = true) },
                // Same path as edge-swipe / system back (OnBackPressedDispatcher callbacks).
                onBack = { activity.onBackPressedDispatcher.onBackPressed() },
                dualActive = dualActive,
                webtoonHorizontal = webtoonHorizontal,
                webtoonRtl = webtoonRtl,
                webtoonDual = webtoonDual,
                landscapeCover = landscapeCover,
                modifier = Modifier.background(bgColor)
                    // Finger-down on the page hides chrome without consuming the stream,
                    // so the same gesture can still scroll. Bars sit above this and keep hits.
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                if (event.changes.any { it.changedToDown() }) {
                                    val hide = chromeVisible
                                    suppressPageClick = hide
                                    if (hide) appbarVisible = false
                                }
                            }
                        }
                    }
                    .pointerInput(syncState) {
                        awaitEachGesture {
                            waitForUpOrCancellation()
                            syncState.reset()
                            showNavigationOverlay = false
                        }
                    }
                    .readerTwoFingerDoubleTap(
                        action = twoFingerDoubleTapAction,
                        onGoToFirstPage = { syncState.sliderScrollTo(1) },
                    )
                    .fillMaxSize().windowInsetsPadding(insets),
            )
        }
        ReaderFilterOverlay()
        if (!isWebtoon && !appbarVisible) {
            val widgetPage = if (pagerDual) dualFirstPageIndex(pagerState.settledPage, landscapeCover) else pagerState.settledPage
            // Preference collectors remember their source; recreate them when overrides change.
            key(slideshow) {
                val page = pageLoader.pages.getOrNull(widgetPage)
                ReaderScreenWidget(
                    page = page,
                    slideshow = slideshow,
                    sourceName = page?.let { pageLoader.sourceLeafName(it.index) },
                )
            }
        }
        val generalShowPageNumber by Settings.showPageNumber.collectAsState()
        val slideshowShowPageNumber by Settings.slideshowShowPageNumber.collectAsState()
        val showPageNumber = if (slideshow) slideshowShowPageNumber else generalShowPageNumber
        if (showPageNumber && !appbarVisible) {
            CompositionLocalProvider(LocalTextStyle provides MaterialTheme.typography.bodySmall) {
                PageIndicatorText(
                    currentPage = syncState.sliderValue,
                    totalPages = pageLoader.size,
                    modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding(),
                )
            }
        }
        // Go-to-first FAB: hidden by default; show after scrolling toward earlier pages
        // quickly (jump ≥2) or by more than 3 pages; hide again when scrolling forward.
        // Next-gallery FAB: show on last page (if a sibling exists); hide on page-up.
        var showGoFirstFab by remember { mutableStateOf(false) }
        var showNextGalleryFab by remember { mutableStateOf(false) }
        var lastTrackedPage by remember { mutableIntStateOf(syncState.sliderValue) }
        var peakPageSinceScrollDown by remember { mutableIntStateOf(syncState.sliderValue) }
        LaunchedEffect(pageLoader, slideshow, slideshowPlayback, pagerDual, landscapeCover) {
            pageLoader.setSlideshowShuffle(
                enabled = slideshow && slideshowPlayback == SlideshowPlaybackMode.SHUFFLE,
                pagesPerSlide = if (pagerDual) 2 else 1,
                firstPageAlone = landscapeCover,
            )
        }
        LaunchedEffect(
            pageLoader,
            slideshow,
            slideshowSeconds,
            slideshowAutoScroll,
            effectiveSlideshowScrollSpeed,
            autoScrollState,
            slideshowPlayback,
            pagerDual,
            landscapeCover,
            lifecycleOwner,
        ) {
            if (!slideshow) return@LaunchedEffect
            lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                runSlideshowTimer(
                    viewports = snapshotFlow {
                        SlideshowViewport(
                            page = pagerState.settledPage,
                            blocked = pagerState.isScrollInProgress || PagerTransitionHandlers.isRunning(pagerState) ||
                                (slideshowAutoScroll && autoScrollState.readyPage != pagerState.settledPage),
                            hasPages = pageLoader.size > 0,
                        )
                    },
                    awaitInterval = {
                        val interval = if (slideshowAutoScroll) {
                            autoScrollState.startInterval(pagerState.settledPage, slideshowSeconds, effectiveSlideshowScrollSpeed)
                        } else {
                            null
                        }
                        if (effectiveSlideshowScrollSpeed > 0) {
                            // No photo countdown in speed mode; the active pan releases playback.
                            if (interval == null) awaitCancellation()
                            interval.scrollFinished.await()
                        } else {
                            delay(interval?.durationMillis?.toLong() ?: (slideshowSeconds.coerceIn(3, 200) * 1000L))
                        }
                        val fade = PageTransitionType.resolve(
                            Settings.pageTransition.value,
                            Settings.slideshowPageTransition.value,
                            slideshow = true,
                        ).isFade
                        if (slideshowAutoScroll && fade) {
                            // Hold the final image before fading; page input cancels this pause.
                            delay(700L)
                        }
                    },
                ) { page ->
                    // A queued automatic action must not overtake a manual page turn.
                    if (pagerState.settledPage != page || pagerState.isScrollInProgress || PagerTransitionHandlers.isRunning(pagerState)) {
                        return@runSlideshowTimer
                    }
                    val count = pagerState.pageCount
                    val realPage = if (pagerDual) dualFirstPageIndex(page, landscapeCover) else page
                    val shuffledNext = if (slideshowPlayback == SlideshowPlaybackMode.SHUFFLE) pageLoader.nextSlideshowPage(realPage) else null
                    val atEnd = if (slideshowPlayback == SlideshowPlaybackMode.SHUFFLE) shuffledNext == null else page >= count - 1
                    if (atEnd && slideshowPlayback == SlideshowPlaybackMode.NEXT_GALLERY) {
                        val sibling = try {
                            withIOContext { GallerySiblingNavigator.slideshowNext(args) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // Lookup failure is not an empty hop list: retry after another interval.
                            android.util.Log.w("Slideshow", "Cannot resolve the next gallery", e)
                            return@runSlideshowTimer
                        }
                        // Parent listing may require network I/O. User navigation wins if
                        // the reader moved away from the last page while resolving it.
                        if (pagerState.settledPage != page || pagerState.isScrollInProgress || PagerTransitionHandlers.isRunning(pagerState)) {
                            return@runSlideshowTimer
                        }
                        if (sibling != null) {
                            goFolder(sibling)
                        } else {
                            pagerState.performScrollToPage(0)
                        }
                    } else if (slideshowPlayback == SlideshowPlaybackMode.SHUFFLE) {
                        val target = shuffledNext ?: pageLoader.nextSlideshowPage(realPage, repeat = true)
                        if (target != null) {
                            pagerState.performScrollToPage(if (pagerDual) dualSpreadIndex(target, landscapeCover) else target)
                        }
                    } else if (!atEnd) {
                        pagerState.moveToNext()
                    } else if (slideshowPlayback == SlideshowPlaybackMode.REPEAT) {
                        pagerState.performScrollToPage(0)
                    } else {
                        autoScrollState.finishPlayback(page)
                    }
                }
            }
        }
        LaunchedEffect(Unit) {
            snapshotFlow {
                Triple(syncState.sliderValue, pageLoader.size, nextGallery != null)
            }.collect { (page, total, canNext) ->
                val prev = lastTrackedPage
                lastTrackedPage = page
                val onLast = total > 0 && page >= total
                // Page-up always dismisses next-gallery FAB; landing on last (or sibling
                // check finishing while already there) shows it.
                showNextGalleryFab = when {
                    page < prev -> false
                    onLast && canNext -> true
                    else -> false
                }
                if (page <= 1) {
                    showGoFirstFab = false
                    peakPageSinceScrollDown = 1
                    return@collect
                }
                when {
                    page > prev -> {
                        showGoFirstFab = false
                        peakPageSinceScrollDown = page
                    }
                    page < prev -> {
                        val stepUp = prev - page
                        val climbed = peakPageSinceScrollDown - page
                        if (stepUp >= 2 || climbed > 2) {
                            showGoFirstFab = true
                        }
                    }
                }
            }
        }
        val fabPad = Modifier
            .align(Alignment.BottomEnd)
            .navigationBarsPadding()
            .padding(end = 16.dp, bottom = 16.dp)
        AnimatedVisibility(
            visible = !hideFab && !slideshow && showNextGalleryFab &&
                pageLoader.size > 0 &&
                syncState.sliderValue >= pageLoader.size,
            modifier = fabPad,
            enter = fadeIn() + scaleIn(),
            exit = fadeOut() + scaleOut(),
        ) {
            FloatingActionButton(onClick = { goFolder(next = true) }) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.NavigateNext,
                    contentDescription = stringResource(R.string.go_to_next_gallery),
                )
            }
        }
        AnimatedVisibility(
            visible = !hideFab && !slideshow && showGoFirstFab && syncState.sliderValue > 1 && !showNextGalleryFab,
            modifier = fabPad,
            enter = fadeIn() + scaleIn(),
            exit = fadeOut() + scaleOut(),
        ) {
            FloatingActionButton(
                onClick = {
                    syncState.sliderScrollTo(1)
                    showGoFirstFab = false
                    peakPageSinceScrollDown = 1
                    lastTrackedPage = 1
                },
            ) {
                Icon(
                    imageVector = Icons.Default.VerticalAlignTop,
                    contentDescription = stringResource(R.string.go_to_first_page),
                )
            }
        }
        ReaderAppBars(
            visible = appbarVisible,
            onNavigateUp = { nav.popBackStack() },
            showTopBar = !hideTopBar,
            title = pageLoader.title,
            // Horizontal webtoon strip follows webtoonRtl; seek bar must match scroll direction.
            isRtl = readingMode == ReadingModeType.RIGHT_TO_LEFT || (webtoonHorizontal && webtoonRtl),
            showSeekBar = showSeekbar,
            currentPage = syncState.sliderValue,
            totalPages = pageLoader.size,
            onSliderValueChange = syncState::sliderScrollTo,
            onClickSettings = {
                launch {
                    val previousSort = com.hippo.ehviewer.library.BrowseSortPersist.effective(folder)
                    dialog { cont ->
                        // Sheet dismiss can fire onDismissRequest more than once (animation /
                        // back / mode change under a transparent scrim). Guard the resume.
                        fun dispose() {
                            if (cont.isActive) cont.resume(Unit)
                        }
                        // No dim overlay while settings are open (was BottomSheetDefaults.ScrimColor
                        // with color-filter tab force-undim). Keep reader fully visible underneath.
                        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                        ModalBottomSheet(
                            onDismissRequest = { dispose() },
                            modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)),
                            sheetState = sheetState,
                            scrimColor = Color.Transparent,
                            dragHandle = null,
                            contentWindowInsets = { WindowInsets() },
                        ) {
                            Box(Modifier.readerSettingsSheetBox()) {
                                SettingsPager(
                                    isWebtoon = isWebtoon,
                                    galleryFolder = folder,
                                    rawLoaded = pageLoader.rawLoaded,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                    }
                    if (previousSort != com.hippo.ehviewer.library.BrowseSortPersist.effective(folder)) {
                        reloadGallery(syncState.sliderValue - 1)
                    }
                }
            },
            onClickPhotoGrid = if (readerPhotoGrid && readerGallerySupportsPhotoGrid(args)) {
                { photoGridOpen = true }
            } else {
                null
            },
            showScaleFitCycle = !isWebtoon && (!pagerDual || !dualPageGap),
            showLandscapeCover = pagerDual || webtoonDual,
        )
        if (photoGridOpen) {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = { photoGridOpen = false },
                modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)),
                sheetState = sheetState,
                sheetMaxWidth = readerPhotoGridSheetMaxWidth(),
                scrimColor = Color.Transparent,
                dragHandle = null,
                contentWindowInsets = { WindowInsets() },
            ) {
                ReaderPhotoGridSheet(
                    args = args,
                    pageLoader = pageLoader,
                    currentPage = syncState.sliderValue,
                    galleryFolder = folder,
                    onJumpToPage = { page ->
                        syncState.sliderScrollTo(page)
                        photoGridOpen = false
                    },
                )
            }
        }
    }
}

context(_: Context, _: DialogState, nav: DestinationsNavigator)
suspend inline fun <T> usePageLoader(args: ReaderScreenArgs, crossinline block: suspend (ReaderSession) -> T) = when (args) {
    is ReaderScreenArgs.LocalImageList -> {
        val files = args.paths.ifEmpty { ReaderImageList.paths }.map { it.toPath() }
        check(files.isNotEmpty()) { "All photos list is empty" }
        useFolderPageLoader(
            files = files,
            info = null,
            startPage = args.page,
            title = args.title.ifBlank { files.getOrNull(args.page)?.name ?: files.first().name },
            block = block,
        )
    }
    is ReaderScreenArgs.LocalFolder -> {
        val info = args.info
        val page = when {
            args.page != -1 -> args.page
            info != null -> EhDB.getReadProgress(info.gid)
            else -> 0
        }
        val path = args.path.toPath()
        val zipfile = ZipPaths.parseGallery(args.path)
        val zipPasswd: PasswdProvider = { invalidator ->
            awaitArchivePassword(
                onUserDismiss = { nav.popBackStack() },
                invalidator = invalidator,
            )
        }
        when {
            zipfile != null -> {
                val (zipAbs, inner) = zipfile
                useArchivePageLoader(
                    zipAbs.toPath(),
                    info = info,
                    startPage = page,
                    memberPrefix = inner,
                    passwdProvider = zipPasswd,
                    block = block,
                )
            }
            Settings.browseZipAsDir.value && isZipArchiveFileName(path.name) ->
                useArchivePageLoader(
                    path,
                    info = info,
                    startPage = page,
                    passwdProvider = zipPasswd,
                    block = block,
                )
            else -> {
                val names = args.imageNames.ifEmpty {
                    FolderGalleryIndex.loadLocalForReader(info)
                        ?: MediaStoreFs.imageFileNames(path)
                            .orEmpty()
                }
                useFolderPageLoader(
                    dir = path,
                    info = info,
                    startPage = page,
                    imageNames = names,
                    block = block,
                )
            }
        }
    }
    is ReaderScreenArgs.LocalZipFolder -> {
        val info = args.info
        if (info != null) LocalHistory.ensureGalleryForProgress(info)
        val page = when {
            args.page != -1 -> args.page
            info != null -> EhDB.getReadProgress(info.gid)
            else -> 0
        }
        // On-device zip: mmap + extractToByteBuffer (EhViewer direct access), not
        // extract-to-cache. Network zip-as-dir still uses [useZipFolderPageLoader].
        useArchivePageLoader(
            args.zipPath.toPath(),
            info = info,
            startPage = page,
            memberPrefix = args.innerRel,
            imageNames = args.imageNames,
            passwdProvider = { invalidator ->
                awaitArchivePassword(
                    onUserDismiss = { nav.popBackStack() },
                    invalidator = invalidator,
                )
            },
            block = block,
        )
    }
    is ReaderScreenArgs.SmbFolder -> {
        val source = requireNotNull(SmbRepository.load(args.sourceId)) { "SMB source not found" }
        val info = args.info
        val page = when {
            args.page != -1 -> args.page
            info != null -> EhDB.getReadProgress(info.gid)
            else -> 0
        }
        val names = args.imageNames.ifEmpty {
            // Complete folder index first (same as offline folder open); live list only if missing.
            com.hippo.ehviewer.smb.SmbGateway.listImageFileNames(
                source,
                com.hippo.ehviewer.smb.SmbPasswordStore.get(source.id),
                args.remoteDir,
            )
        }
        val zipSplit = if (Settings.browseZipAsDir.value) {
            ZipAsDirListing.splitZipBrowsePath(args.remoteDir)
        } else {
            null
        }
        if (zipSplit != null) {
            val (zipRel, inner) = zipSplit
            useZipFolderPageLoader(
                zipPath = "smb:${source.id}:$zipRel",
                innerRel = inner,
                imageNames = names,
                info = info,
                startPage = page,
                openSource = {
                    SmbArchiveByteSource(
                        source,
                        SmbPasswordStore.get(source.id),
                        zipRel,
                        pipeline = false,
                        yieldable = false,
                    )
                },
                block = block,
            )
        } else {
            useSmbFolderPageLoader(source, args.remoteDir, names, info, page, block)
        }
    }
    is ReaderScreenArgs.WebDavFolder -> {
        val source = com.hippo.ehviewer.webdav.MediaAccess.grant(
            requireNotNull(WebDavRepository.load(args.sourceId)) { "WebDAV source not found" },
        )
        val info = args.info
        val page = when {
            args.page != -1 -> args.page
            info != null -> EhDB.getReadProgress(info.gid)
            else -> 0
        }
        val names = args.imageNames.ifEmpty {
            WebDavGateway.listImageFileNames(
                source,
                WebDavPasswordStore.get(source.id),
                args.remoteDir,
            )
        }
        val zipSplit = if (Settings.browseZipAsDir.value) {
            ZipAsDirListing.splitZipBrowsePath(args.remoteDir)
        } else {
            null
        }
        if (zipSplit != null) {
            val (zipRel, inner) = zipSplit
            useZipFolderPageLoader(
                zipPath = "webdav:${source.id}:$zipRel",
                isCloudSource = AlistWebDavBridge.isAlistSource(source),
                innerRel = inner,
                imageNames = names,
                info = info,
                startPage = page,
                openSource = {
                    WebDavArchiveByteSource(
                        source,
                        WebDavPasswordStore.get(source.id),
                        zipRel,
                        pipeline = false,
                    )
                },
                block = block,
            )
        } else {
            useWebDavFolderPageLoader(source, args.remoteDir, names, info, page, block)
        }
    }
    is ReaderScreenArgs.Archive -> {
        val path = args.path.toPath()
        // Same progress path as network archives: GalleryInfo on PageLoader → putReadProgress on close.
        val info = args.info
            ?: LocalHistory.galleryInfoForLocalArchive(args.path)
        LocalHistory.ensureGalleryForProgress(info)
        val page = when {
            args.page != -1 -> args.page
            else -> EhDB.getReadProgress(info.gid)
        }
        val leaf = ZipPaths.memberLeafName(args.path) ?: path.name
        if (isDocumentFileName(leaf) || isMobiContainerFileName(leaf)) {
            useLocalDocumentExtractPageLoader(
                path,
                info = info,
                startPage = page,
                block = block,
            )
        } else {
            useArchivePageLoader(
                path,
                info = info,
                startPage = page,
                passwdProvider = { invalidator ->
                    awaitArchivePassword(
                        onUserDismiss = { nav.popBackStack() },
                        invalidator = invalidator,
                    )
                },
                block = block,
            )
        }
    }
    is ReaderScreenArgs.SmbStreamArchive -> {
        val source = requireNotNull(SmbRepository.load(args.sourceId)) { "SMB source not found" }
        val password = SmbPasswordStore.get(source.id)
        val info = args.info
        val page = when {
            args.page != -1 -> args.page
            info != null -> EhDB.getReadProgress(info.gid)
            else -> 0
        }
        val remote = args.remotePath
        val solid = isSolidArchiveFileName(remote)
        val tar = isTarArchiveFileName(remote)
        val document = isDocumentFileName(remote) || isMobiContainerFileName(remote)
        val byteSource = com.hippo.ehviewer.smb.SmbArchiveByteSource(
            source,
            password,
            remote,
            // Archives: sequential windows (RAR-like). Documents (PDF) keep sparse probes.
            preferSequential = !document,
            // PDF/EPUB issue sparse object/member reads. Sequential pipeline would
            // download an unsolicited 8 MiB window after every large page fetch.
            pipeline = !document,
        )
        val cacheKey = "smb:${source.id}:$remote"
        val titleHint = remote.substringAfterLast('/').ifEmpty { source.displayName }
        val passwdProvider: PasswdProvider = { invalidator ->
            awaitArchivePassword(
                onUserDismiss = { nav.popBackStack() },
                invalidator = invalidator,
            )
        }
        if (document) {
            val documentFormat = when {
                isEpubFileName(remote) -> "epub"
                isMobiContainerFileName(remote) -> MobiImageEngine.FORMAT
                else -> "pdf"
            }
            useDocumentExtractPageLoader(
                source = byteSource,
                cacheKey = cacheKey,
                titleHint = titleHint,
                formatHint = documentFormat,
                info = info,
                startPage = page,
                remoteSize = runCatching { byteSource.size }.getOrDefault(0L),
                progressivePdf = documentFormat == "pdf",
                openExtractSource = if (documentFormat == "pdf") {
                    {
                        com.hippo.ehviewer.smb.SmbArchiveByteSource(
                            source,
                            password,
                            remote,
                            preferSequential = false,
                            pipeline = false,
                            readahead = false,
                        )
                    }
                } else {
                    null
                },
                block = block,
            )
        } else if (solid) {
            // RAR/CBR/7z: sequential extract to solid_extract cache (fake stream).
            // On open failure (e.g. awkward 7z), fall back to full download + local open.
            try {
                useSolidExtractPageLoader(
                    source = byteSource,
                    cacheKey = cacheKey,
                    titleHint = titleHint,
                    info = info,
                    startPage = page,
                    passwdProvider = passwdProvider,
                    block = block,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                com.ehviewer.core.util.logcat("SolidExtract", e)
                runCatching { byteSource.close() }
                val local = com.hippo.ehviewer.library.RemoteArchiveOpen.ensureSmbArchive(
                    source = source,
                    password = password,
                    remoteRelativeFile = remote,
                    allowLarge = true,
                )
                useArchivePageLoader(
                    local.path,
                    info = info,
                    startPage = page,
                    passwdProvider = passwdProvider,
                    block = block,
                )
            }
        } else if (tar) {
            // TAR/CBT: fixed-window readahead indexes + extracts from the same bytes.
            useTarChunkPageLoader(
                source = byteSource,
                cacheKey = cacheKey,
                titleHint = titleHint,
                info = info,
                startPage = page,
                block = block,
            )
        } else {
            useStreamArchivePageLoader(
                source = byteSource,
                cacheKey = cacheKey,
                titleHint = titleHint,
                info = info,
                startPage = page,
                passwdProvider = passwdProvider,
                block = block,
            )
        }
    }
    is ReaderScreenArgs.WebDavStreamArchive -> {
        val source = com.hippo.ehviewer.webdav.MediaAccess.grant(
            requireNotNull(WebDavRepository.load(args.sourceId)) { "WebDAV source not found" },
        )
        val password = WebDavPasswordStore.get(source.id)
        val info = args.info
        val page = when {
            args.page != -1 -> args.page
            info != null -> EhDB.getReadProgress(info.gid)
            else -> 0
        }
        val remote = args.remotePath
        val solid = isSolidArchiveFileName(remote)
        val tar = isTarArchiveFileName(remote)
        val document = isDocumentFileName(remote) || isMobiContainerFileName(remote)
        val cacheKey = "webdav:${source.id}:$remote"
        val isCloudSource = AlistWebDavBridge.isAlistSource(source)
        val titleHint = remote.substringAfterLast('/').ifEmpty { source.displayName }
        val passwdProvider: PasswdProvider = { invalidator ->
            awaitArchivePassword(
                onUserDismiss = { nav.popBackStack() },
                invalidator = invalidator,
            )
        }
        // Offline-first: loaders hit disk cache before any HEAD/Range. No proactive probe
        // at entry — that delayed fully-cached opens and failed offline with timeouts.
        val byteSource = com.hippo.ehviewer.webdav.WebDavArchiveByteSource(
            source,
            password,
            remote,
            // Archives: sequential windows (RAR-like). Documents (PDF) keep sparse probes.
            preferSequential = !document,
            // Keep document I/O demand-driven; archive pipelines stay unchanged.
            pipeline = !document,
        )
        if (document) {
            val documentFormat = when {
                isEpubFileName(remote) -> "epub"
                isMobiContainerFileName(remote) -> MobiImageEngine.FORMAT
                else -> "pdf"
            }
            useDocumentExtractPageLoader(
                source = byteSource,
                isCloudSource = isCloudSource,
                cacheKey = cacheKey,
                titleHint = titleHint,
                formatHint = documentFormat,
                info = info,
                startPage = page,
                remoteSize = runCatching { byteSource.size }.getOrDefault(0L),
                progressivePdf = documentFormat == "pdf",
                openExtractSource = if (documentFormat == "pdf") {
                    {
                        com.hippo.ehviewer.webdav.WebDavArchiveByteSource(
                            source,
                            password,
                            remote,
                            preferSequential = false,
                            pipeline = false,
                            readahead = false,
                        )
                    }
                } else {
                    null
                },
                block = block,
            )
        } else if (solid) {
            try {
                useSolidExtractPageLoader(
                    source = byteSource,
                    isCloudSource = isCloudSource,
                    cacheKey = cacheKey,
                    titleHint = titleHint,
                    info = info,
                    startPage = page,
                    passwdProvider = passwdProvider,
                    block = block,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                com.ehviewer.core.util.logcat("SolidExtract", e)
                runCatching { byteSource.close() }
                val local = com.hippo.ehviewer.library.RemoteArchiveOpen.ensureWebDavArchive(
                    source = source,
                    password = password,
                    remoteRelativeFile = remote,
                    allowLarge = true,
                )
                useArchivePageLoader(
                    local.path,
                    info = info,
                    startPage = page,
                    passwdProvider = passwdProvider,
                    block = block,
                )
            }
        } else if (tar) {
            useTarChunkPageLoader(
                source = byteSource,
                cacheKey = cacheKey,
                titleHint = titleHint,
                info = info,
                startPage = page,
                block = block,
            )
        } else {
            useStreamArchivePageLoader(
                source = byteSource,
                isCloudSource = isCloudSource,
                cacheKey = cacheKey,
                titleHint = titleHint,
                info = info,
                startPage = page,
                passwdProvider = passwdProvider,
                block = block,
            )
        }
    }
}

@Composable
internal fun collectBackgroundColorAsState(): State<Color> {
    val grey = colorResource(com.hippo.ehviewer.R.color.reader_background_dark)
    val dark = isSystemInDarkTheme()
    return Settings.readerTheme.collectAsState { theme ->
        when (theme) {
            0 -> Color.White
            2 -> grey
            3 -> if (dark) grey else Color.White
            4 -> Color(SOLARIZED_LIGHT_BACKGROUND)
            5 -> Color(SOLARIZED_DARK_BACKGROUND)
            else -> Color.Black
        }
    }
}
