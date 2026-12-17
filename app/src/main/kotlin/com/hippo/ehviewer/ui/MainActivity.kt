/*
 * Copyright 2016 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.hippo.ehviewer.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.app.assist.AssistContent
import android.content.ContentResolver.SCHEME_CONTENT
import android.content.ContentResolver.SCHEME_FILE
import android.content.Context
import android.content.Intent
import android.content.pm.verify.domain.DomainVerificationManager
import android.content.pm.verify.domain.DomainVerificationUserState.DOMAIN_STATE_NONE
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.automirrored.outlined.LibraryBooks
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.rememberDrawerState2
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.currentCompositeKeyHashCode
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.zIndex
import androidx.core.net.toUri
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.navigation.NavController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.ehviewer.core.files.isDirectory
import com.ehviewer.core.files.toOkioPath
import com.ehviewer.core.i18n.R
import com.ehviewer.core.ui.component.LabeledCheckbox
import com.ehviewer.core.ui.component.LocalSideSheetState
import com.ehviewer.core.ui.component.MutableSideSheet
import com.ehviewer.core.ui.icons.EhIcons
import com.ehviewer.core.ui.icons.filled.Subscriptions
import com.ehviewer.core.ui.util.LocalSnackBarFabPadding
import com.ehviewer.core.ui.util.LocalWindowSizeClass
import com.ehviewer.core.ui.util.isExpanded
import com.ehviewer.core.ui.util.isMediumWidthOrWider
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.EhApplication.Companion.initialized
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.library.BrowseSession
import com.hippo.ehviewer.library.ExplorerWindows
import com.hippo.ehviewer.library.LocalLibrary
import com.hippo.ehviewer.library.NavTabWindows
import com.hippo.ehviewer.library.buildLocalBrowseStack
import com.hippo.ehviewer.shortcuts.FolderHomeShortcut
import com.hippo.ehviewer.ui.destinations.AboutScreenDestination
import com.hippo.ehviewer.ui.destinations.AdvancedScreenDestination
import com.hippo.ehviewer.ui.destinations.BrowseScreenDestination
import com.hippo.ehviewer.ui.destinations.DownloadScreenDestination
import com.hippo.ehviewer.ui.destinations.EasyTierScreenDestination
import com.hippo.ehviewer.ui.destinations.EhScreenDestination
import com.hippo.ehviewer.ui.destinations.FolderBrowserScreenDestination
import com.hippo.ehviewer.ui.destinations.HistoryScreenDestination
import com.hippo.ehviewer.ui.destinations.LibraryScreenDestination
import com.hippo.ehviewer.ui.destinations.LibrarySettingsScreenDestination
import com.hippo.ehviewer.ui.destinations.LicenseScreenDestination
import com.hippo.ehviewer.ui.destinations.NetworkScreenDestination
import com.hippo.ehviewer.ui.destinations.PrivacyScreenDestination
import com.hippo.ehviewer.ui.destinations.ReaderScreenDestination
import com.hippo.ehviewer.ui.destinations.SettingsScreenDestination
import com.hippo.ehviewer.ui.destinations.SmbBrowserScreenDestination
import com.hippo.ehviewer.ui.destinations.WebDavBrowserScreenDestination
import com.hippo.ehviewer.ui.main.BrowseSaveSnackbars
import com.hippo.ehviewer.ui.main.FolderSelectBars
import com.hippo.ehviewer.ui.main.HttpShareAccessPromptDialog
import com.hippo.ehviewer.ui.main.HttpShareSnackbars
import com.hippo.ehviewer.ui.main.UploadTransferBars
import com.hippo.ehviewer.ui.main.UploadTransfers
import com.hippo.ehviewer.ui.main.UsbDriveHost
import com.hippo.ehviewer.ui.main.awaitHttpShareQr
import com.hippo.ehviewer.ui.main.isUploadShare
import com.hippo.ehviewer.ui.main.sharedUploadFiles
import com.hippo.ehviewer.ui.music.LocalMusicPlayer
import com.hippo.ehviewer.ui.music.LocalOpenMusicFolder
import com.hippo.ehviewer.ui.music.MiniPlayer
import com.hippo.ehviewer.ui.music.MusicFolderOpener
import com.hippo.ehviewer.ui.music.MusicScanSnackbar
import com.hippo.ehviewer.ui.navToReader
import com.hippo.ehviewer.ui.reader.PendingReaderOpen
import com.hippo.ehviewer.ui.screen.ExplorerPanelActions
import com.hippo.ehviewer.ui.screen.ExplorerSidePanelHost
import com.hippo.ehviewer.ui.screen.FolderExitHistoryActions
import com.hippo.ehviewer.ui.screen.LocalExplorerPanel
import com.hippo.ehviewer.ui.screen.LocalFolderExitHistory
import com.hippo.ehviewer.ui.screen.openMusicFolder
import com.hippo.ehviewer.ui.screen.openSelectionPlace
import com.hippo.ehviewer.ui.screen.toggleHistorySection
import com.hippo.ehviewer.ui.screen.toggleLibraryGrouping
import com.hippo.ehviewer.ui.settings.showNewVersion
import com.hippo.ehviewer.ui.theme.ThemeSelectorDialog
import com.hippo.ehviewer.ui.theme.snackbarActionContentColor
import com.hippo.ehviewer.ui.theme.snackbarContainerColor
import com.hippo.ehviewer.ui.theme.snackbarDismissContentColor
import com.hippo.ehviewer.ui.tools.DialogState
import com.hippo.ehviewer.ui.tools.awaitConfirmationOrCancel
import com.hippo.ehviewer.ui.tools.awaitInputText
import com.hippo.ehviewer.updater.AppUpdater
import com.hippo.ehviewer.util.AppConfig
import com.hippo.ehviewer.util.addTextToClipboard
import com.hippo.ehviewer.util.displayName
import com.hippo.ehviewer.util.displayString
import com.hippo.ehviewer.util.ensureLocalNetworkPermission
import com.hippo.ehviewer.util.findActivityOrNull
import com.hippo.ehviewer.util.getParcelableExtraCompat
import com.hippo.ehviewer.util.getUrlFromClipboard
import com.hippo.ehviewer.util.setReaderColorMode
import com.hippo.ehviewer.util.sha1
import com.ramcosta.composedestinations.DestinationsNavHost
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import com.ramcosta.composedestinations.spec.DestinationSpec
import com.ramcosta.composedestinations.spec.Direction
import com.ramcosta.composedestinations.utils.currentDestinationAsState
import com.ramcosta.composedestinations.utils.rememberDestinationsNavigator
import eu.kanade.tachiyomi.util.view.setSecureScreen
import java.lang.ref.WeakReference
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import moe.tarsin.coroutines.runSuspendCatching
import splitties.systemservices.clipboardManager
import splitties.systemservices.connectivityManager

private data class MainNavItem(
    val destination: DestinationSpec,
    val direction: Direction,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
)

/** Primary main-nav destinations (order = bar/rail order). */
private val mainNavItems = listOf(
    MainNavItem(
        LibraryScreenDestination,
        LibraryScreenDestination,
        R.string.library,
        Icons.AutoMirrored.Filled.LibraryBooks,
        Icons.AutoMirrored.Outlined.LibraryBooks,
    ),
    MainNavItem(
        BrowseScreenDestination,
        BrowseScreenDestination,
        R.string.browse,
        Icons.Filled.Explore,
        Icons.Outlined.Explore,
    ),
    MainNavItem(
        HistoryScreenDestination,
        HistoryScreenDestination,
        R.string.history,
        Icons.Filled.History,
        Icons.Outlined.History,
    ),
    MainNavItem(
        SettingsScreenDestination,
        SettingsScreenDestination,
        R.string.settings,
        Icons.Filled.Settings,
        Icons.Outlined.Settings,
    ),
)

private val mainTabDestinations: Set<DestinationSpec> = mainNavItems.map { it.destination }.toSet()

// Attach only to tab content so the player and side panel can scroll independently.
@Composable
private fun mainTabMusicScroll(currentDestination: DestinationSpec?): Modifier {
    val musicPlayer = LocalMusicPlayer.current
    if (!musicPlayer.visible || musicPlayer.docked) return Modifier
    val density = LocalDensity.current
    val connection = remember(currentDestination, density) {
        val threshold = with(density) { 24.dp.toPx() }
        object : NestedScrollConnection {
            private var distance = 0f

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                if (consumed.y * distance < 0f) distance = 0f
                distance += consumed.y
                if (available.y > 0f || kotlin.math.abs(distance) >= threshold) {
                    musicPlayer.hiddenByScroll = available.y <= 0f && distance < 0f
                    distance = 0f
                }
                return Offset.Zero
            }
        }
    }
    DisposableEffect(connection) {
        onDispose { musicPlayer.hiddenByScroll = false }
    }
    return Modifier.nestedScroll(connection)
}

/** Destinations that belong under Settings. */
private val settingsNestedDestinations: Set<DestinationSpec> = setOf(
    EhScreenDestination,
    PrivacyScreenDestination,
    AdvancedScreenDestination,
    AboutScreenDestination,
    LicenseScreenDestination,
    DownloadScreenDestination,
    LibrarySettingsScreenDestination,
    EasyTierScreenDestination,
)

/** Folder / SMB / WebDAV / network browse stack (not the main Browse hub). */
private val browseNestedDestinations: Set<DestinationSpec> = setOf(
    FolderBrowserScreenDestination,
    SmbBrowserScreenDestination,
    WebDavBrowserScreenDestination,
    NetworkScreenDestination,
    LibrarySettingsScreenDestination,
)

/**
 * Which main tab should appear selected for [dest].
 * Reader returns null (hide chrome). Nested folder screens map to Browse, History,
 * or Library via [fromHistory] / [fromLibrary].
 */
private fun selectedMainTab(
    dest: DestinationSpec?,
    fromHistory: Boolean,
    fromLibrary: Boolean,
    navController: NavController,
): Direction? {
    if (dest == null) return LibraryScreenDestination
    return when (dest) {
        LibraryScreenDestination -> LibraryScreenDestination
        BrowseScreenDestination -> BrowseScreenDestination
        HistoryScreenDestination -> HistoryScreenDestination
        SettingsScreenDestination -> SettingsScreenDestination
        ReaderScreenDestination -> null
        FolderBrowserScreenDestination, SmbBrowserScreenDestination, WebDavBrowserScreenDestination -> {
            when {
                fromHistory -> HistoryScreenDestination
                fromLibrary -> LibraryScreenDestination
                else -> BrowseScreenDestination
            }
        }
        NetworkScreenDestination -> BrowseScreenDestination
        LibrarySettingsScreenDestination -> {
            // Opened from Settings hub or Browse gear — prefer Settings if still on stack.
            val hasSettings = navController.currentBackStack.value.any {
                it.destination.route?.startsWith(SettingsScreenDestination.baseRoute) == true
            }
            if (hasSettings) SettingsScreenDestination else BrowseScreenDestination
        }
        in settingsNestedDestinations -> SettingsScreenDestination
        else -> null
    }
}

/** Whether main NavigationBar / NavigationRail should be visible. */
private fun shouldShowMainNav(
    dest: DestinationSpec?,
    persistMainNav: Boolean,
    useRail: Boolean,
): Boolean {
    if (dest == null) return true
    if (dest == ReaderScreenDestination) return false
    if (dest in mainTabDestinations) return true
    // Nested browse / settings: show when user opts in, or always on tablet rail.
    if (dest in browseNestedDestinations || dest in settingsNestedDestinations) {
        return persistMainNav || useRail
    }
    return false
}

private fun ownerTabOf(fromHistory: Boolean, fromLibrary: Boolean): NavTabWindows.Tab = when {
    fromHistory -> NavTabWindows.Tab.History
    fromLibrary -> NavTabWindows.Tab.Library
    else -> NavTabWindows.Tab.Browse
}

private fun navTabOf(direction: Direction): NavTabWindows.Tab? = when (direction) {
    LibraryScreenDestination -> NavTabWindows.Tab.Library
    BrowseScreenDestination -> NavTabWindows.Tab.Browse
    HistoryScreenDestination -> NavTabWindows.Tab.History
    else -> null
}

private fun isFolderNavDestination(dest: DestinationSpec?): Boolean = when (dest) {
    FolderBrowserScreenDestination,
    SmbBrowserScreenDestination,
    WebDavBrowserScreenDestination,
    -> true
    else -> false
}

/** Back from the folder opened on this tab drops the icon's remembered window. */
private fun clearNavTabOnReturn(previous: DestinationSpec?, current: DestinationSpec?) {
    val tab = when (current) {
        LibraryScreenDestination -> NavTabWindows.Tab.Library
        BrowseScreenDestination -> NavTabWindows.Tab.Browse
        HistoryScreenDestination -> NavTabWindows.Tab.History
        else -> return
    }
    if (!isFolderNavDestination(previous)) return
    val saved = NavTabWindows.id(tab) ?: return
    if (saved == ExplorerWindows.activeId) NavTabWindows.clear(tab)
}

private fun showTabRoot(navigator: DestinationsNavigator, direction: Direction) {
    if (navigator.popBackStack(direction, inclusive = false)) return
    // Tabs are peers (no back relationship). saveState=true + restoreState=false leaves
    // DESTROYED entries in NavHost's AnimatedContent transition → ViewModelStore crash.
    navigator.navigate(direction) {
        popUpTo(LibraryScreenDestination) {
            saveState = false
        }
        launchSingleTop = true
        restoreState = false
    }
}

private fun recallNavWindow(
    navigator: DestinationsNavigator,
    window: ExplorerWindows.Window,
    tab: NavTabWindows.Tab,
    currentDestination: DestinationSpec?,
    navBackStackEntry: androidx.navigation.NavBackStackEntry?,
) {
    ExplorerWindows.setOrigin(
        window.id,
        fromHistory = tab == NavTabWindows.Tab.History,
        fromLibrary = tab == NavTabWindows.Tab.Library,
    )
    val shown = ExplorerWindows.activate(window.id) ?: return
    val browserSourceId = when (currentDestination) {
        SmbBrowserScreenDestination ->
            navBackStackEntry?.arguments?.let { SmbBrowserScreenDestination.argsFrom(it).sourceId }
        WebDavBrowserScreenDestination ->
            navBackStackEntry?.arguments?.let { WebDavBrowserScreenDestination.argsFrom(it).sourceId }
        else -> null
    }
    val same = when (shown.kind) {
        ExplorerWindows.Kind.Local -> currentDestination == FolderBrowserScreenDestination
        ExplorerWindows.Kind.Smb ->
            currentDestination == SmbBrowserScreenDestination && browserSourceId == shown.sourceId
        ExplorerWindows.Kind.WebDav ->
            currentDestination == WebDavBrowserScreenDestination && browserSourceId == shown.sourceId
    }
    if (same) return
    with(navigator) {
        // Replace whatever is above Library. Pushing the folder on top of Settings
        // makes the next Settings tap restore that folder.
        // saveState must stay false — same DESTROYED-entry crash as showTabRoot.
        val options: com.ramcosta.composedestinations.navigation.DestinationsNavOptionsBuilder.() -> Unit = {
            popUpTo(LibraryScreenDestination) { saveState = false }
            launchSingleTop = true
            restoreState = false
        }
        when (shown.kind) {
            ExplorerWindows.Kind.Local -> navigate(
                FolderBrowserScreenDestination(
                    fromHistory = shown.fromHistory,
                    fromLibrary = shown.fromLibrary,
                ),
                builder = options,
            )
            ExplorerWindows.Kind.Smb -> navigate(
                SmbBrowserScreenDestination(
                    sourceId = shown.sourceId,
                    initialRelativePath = shown.relativePath,
                    fromHistory = shown.fromHistory,
                    fromLibrary = shown.fromLibrary,
                ),
                builder = options,
            )
            ExplorerWindows.Kind.WebDav -> navigate(
                WebDavBrowserScreenDestination(
                    sourceId = shown.sourceId,
                    initialRelativePath = shown.relativePath,
                    fromHistory = shown.fromHistory,
                    fromLibrary = shown.fromLibrary,
                ),
                builder = options,
            )
        }
    }
}

@Composable
private fun MainNavDestinationIcon(
    item: MainNavItem,
    selected: Boolean,
    onLongClick: (() -> Unit)? = null,
) {
    val haptic = LocalHapticFeedback.current
    Icon(
        imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
        contentDescription = null,
        modifier = if (onLongClick != null) {
            // Observe the press without consuming so short taps stay on the
            // NavigationBarItem/RailItem. After a long-press, consume the rest of
            // the gesture (including up) so the item onClick does not fire.
            Modifier.pointerInput(onLongClick) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var timedOut = true
                    withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                        waitForUpOrCancellation()
                        timedOut = false
                    }
                    if (timedOut) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onLongClick()
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            event.changes.forEach { it.consume() }
                        } while (event.changes.any { it.pressed })
                    }
                }
            }
        } else {
            Modifier
        },
    )
}

class MainActivity : AppCompatActivity() {
    // Reader destinations overlap during animated gallery switches.
    internal val readerSessions = mutableStateListOf<Any>()

    internal val musicPlayer get() = (application as com.hippo.ehviewer.EhApplication).musicPlayer

    private var shareUrl: String? = null

    @Composable
    fun ProvideAssistContent(url: String) {
        val urlState by rememberUpdatedState(url)
        DisposableEffect(urlState) {
            shareUrl = urlState
            onDispose {
                shareUrl = null
            }
        }
    }

    override fun onResume() {
        super.onResume()
        musicPlayer.videoChanged(OpenFileExternally, false)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intentChannel.trySend(intent)
    }

    private val tipFlow = MutableSharedFlow<String>(extraBufferCapacity = 1)
    private val intentChannel = Channel<Intent>(capacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val intentFlow = intentChannel.receiveAsFlow()

    @SuppressLint("UnusedMaterial3ScaffoldPaddingParameter")
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen().setKeepOnScreenCondition { !initialized }
        super.onCreate(savedInstanceState)
        currentRef = WeakReference(this)
        musicPlayer.restoreIfOpen()
        // Manifest colorMode=wideColorGamut makes the surface capable of WCG; start in DEFAULT
        // so browse/settings do not pay whole-app WCG cost. Reader requests HDR/WCG on demand.
        setReaderColorMode(hdr = false, wideColor = false)
        enableEdgeToEdge()
        setMD3Content {
            val shareDialogState = this
            val navDrawerState = rememberDrawerState(DrawerValue.Closed)
            val sideSheetState = rememberDrawerState2(DrawerValue.Closed)
            val snackbarState = remember { SnackbarHostState() }
            val scope = rememberCoroutineScope()
            val folderExitHistory = remember(scope) { FolderExitHistoryActions(scope) }
            val navController = rememberNavController()
            val navigator = navController.rememberDestinationsNavigator()
            val explorerPanel = remember { ExplorerPanelActions() }

            val hasNetwork = remember { connectivityManager.activeNetwork != null }
            if (!AppConfig.isBenchmark) {
                val noNetwork = stringResource(R.string.no_network)
                LaunchedEffect(Unit) {
                    // Local viewer: skip EH download-location / app-link checks
                    if (hasNetwork) {
                        runSuspendCatching {
                            withIOContext {
                                AppUpdater.checkForUpdate()?.let { showNewVersion(it) }
                            }
                        }.onFailure {
                            snackbarState.showSnackbar(getString(R.string.update_failed, it.displayString()))
                        }
                    } else {
                        snackbarState.showSnackbar(noNetwork)
                    }
                }
            }

            LaunchedEffect(Unit) {
                Settings.enabledSecurity.valueFlow().collect {
                    window.setSecureScreen(it)
                }
            }
            LaunchedEffect(Unit) {
                while (!initialized) delay(16)
                runCatching {
                    with(this@MainActivity) { ensureLocalNetworkPermission() }
                }
            }
            if (isAuthenticationSupported()) {
                SecurityScreen(onError = { moveTaskToBack(true) }, modifier = Modifier.zIndex(1f))
            }

            val cannotParse = stringResource(R.string.error_cannot_parse_the_url)
            LaunchedEffect(Unit) {
                suspend fun openPendingReader() {
                    val (args, notice) = PendingReaderOpen.take() ?: return
                    navigator.navigate(ReaderScreenDestination(args)) {
                        launchSingleTop = true
                    }
                    if (notice != null) snackbarState.showSnackbar(notice)
                }
                openPendingReader()
                intentFlow.collect { intent ->
                    if (intent.isUploadShare()) {
                        try {
                            val files = withIOContext { sharedUploadFiles(this@MainActivity, intent) }
                            if (files.isEmpty()) {
                                snackbarState.showSnackbar(cannotParse)
                            } else {
                                val job = UploadTransfers.prepare(files) ?: return@collect
                                UploadTransfers.chooseDestination(job)
                                explorerPanel.open()
                            }
                        } catch (error: Exception) {
                            if (error is kotlinx.coroutines.CancellationException) throw error
                            snackbarState.showSnackbar(error.message ?: cannotParse)
                        }
                        return@collect
                    }
                    when (intent.action) {
                        FolderHomeShortcut.ACTION -> openFolderShortcut(navigator, intent, snackbarState)
                        PendingReaderOpen.ACTION -> openPendingReader()
                        Intent.ACTION_VIEW -> with(navigator) {
                            val uri = intent.data ?: return@collect
                            if (uri.scheme != SCHEME_FILE && uri.scheme != SCHEME_CONTENT) {
                                snackbarState.showSnackbar(cannotParse)
                                return@collect
                            }
                            val path = uri.toOkioPath()
                            val (name, image) = withIOContext {
                                val name = path.displayName
                                val mime = intent.type ?: runCatching { contentResolver.getType(uri) }.getOrNull()
                                name to isExternalImageIntent(name, uri.lastPathSegment, mime)
                            }
                            if (image) {
                                when (val target = withIOContext { resolveExternalImageTarget(this@MainActivity, uri, name) }) {
                                    is ExternalImageTarget.FolderGallery -> navToLocalFolderReader(
                                        path = target.dirPath,
                                        page = target.startPage,
                                        imageNames = target.imageNames,
                                    )
                                    is ExternalImageTarget.LargeImageList -> {
                                        com.hippo.ehviewer.library.ReaderImageList.set(target.paths)
                                        navToLocalImageListReader(page = target.startPage, title = target.title)
                                    }
                                    is ExternalImageTarget.SingleImage -> navToLocalImageReader(target.path, target.title)
                                }
                            } else {
                                navToReader(path.toString())
                            }
                        }
                        Intent.ACTION_SEND -> {
                            // Local viewer: only open shared files/archives if content URI present
                            val uri = intent.getParcelableExtraCompat<Uri>(Intent.EXTRA_STREAM)
                            if (uri != null) {
                                with(navigator) { navToReader(uri.toString()) }
                            }
                        }
                    }
                }
            }

            LaunchedEffect(Unit) {
                tipFlow.collectLatest {
                    snackbarState.showSnackbar(it)
                }
            }
            val warning = stringResource(R.string.metered_network_warning)
            val settings = stringResource(R.string.settings)
            val checkMeteredNetwork by Settings.meteredNetworkWarning.collectAsState()
            if (checkMeteredNetwork) {
                LaunchedEffect(Unit) {
                    if (connectivityManager.isActiveNetworkMetered) {
                        val ret = snackbarState.showSnackbar(warning, settings, true)
                        if (ret == SnackbarResult.ActionPerformed) {
                            val panelIntent = Intent(android.provider.Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                            startActivity(panelIntent)
                        }
                    }
                }
            }
            val currentDestination by navController.currentDestinationAsState()
            val navBackStackEntry by navController.currentBackStackEntryAsState()
            // Window switches stay on the same folder route, so the route args keep the
            // first window's origin. The active window is what the tab should follow.
            val browserWindow = when (currentDestination) {
                FolderBrowserScreenDestination,
                SmbBrowserScreenDestination,
                WebDavBrowserScreenDestination,
                -> ExplorerWindows.active()
                else -> null
            }
            val fromHistoryArg = browserWindow?.fromHistory ?: when (currentDestination) {
                FolderBrowserScreenDestination ->
                    navBackStackEntry?.arguments
                        ?.let { FolderBrowserScreenDestination.argsFrom(it).fromHistory }
                        ?: false
                SmbBrowserScreenDestination ->
                    navBackStackEntry?.arguments
                        ?.let { SmbBrowserScreenDestination.argsFrom(it).fromHistory }
                        ?: false
                WebDavBrowserScreenDestination ->
                    navBackStackEntry?.arguments
                        ?.let { WebDavBrowserScreenDestination.argsFrom(it).fromHistory }
                        ?: false
                else -> false
            }
            val fromLibraryArg = browserWindow?.fromLibrary ?: when (currentDestination) {
                FolderBrowserScreenDestination ->
                    navBackStackEntry?.arguments
                        ?.let { FolderBrowserScreenDestination.argsFrom(it).fromLibrary }
                        ?: false
                SmbBrowserScreenDestination ->
                    navBackStackEntry?.arguments
                        ?.let { SmbBrowserScreenDestination.argsFrom(it).fromLibrary }
                        ?: false
                WebDavBrowserScreenDestination ->
                    navBackStackEntry?.arguments
                        ?.let { WebDavBrowserScreenDestination.argsFrom(it).fromLibrary }
                        ?: false
                else -> false
            }
            val drawerHandle = remember { mutableStateListOf<Long>() }
            val explorerGesture = remember { mutableStateListOf<Long>() }
            var snackbarFabPadding by remember { mutableStateOf(0.dp) }
            val drawerEnabled = drawerHandle.isNotEmpty()
            val density = LocalDensity.current
            val adaptiveInfo = currentWindowAdaptiveInfoV2()
            val windowSizeClass = adaptiveInfo.windowSizeClass
            val useRail = windowSizeClass.isMediumWidthOrWider
            val persistMainNav by Settings.persistMainNav.collectAsState()
            val selectedTab = selectedMainTab(
                currentDestination,
                fromHistoryArg,
                fromLibraryArg,
                navController,
            )
            val showMainNav = shouldShowMainNav(currentDestination, persistMainNav, useRail)
            // Shortcut FABs only on compact phones without persistent nav.
            val showNavShortcutFab = !useRail && !persistMainNav
            var previousDestination by remember { mutableStateOf<DestinationSpec?>(null) }
            LaunchedEffect(currentDestination) {
                val previous = previousDestination
                previousDestination = currentDestination
                clearNavTabOnReturn(previous, currentDestination)
            }
            val tabReselectActions = remember { mutableMapOf<DestinationSpec, () -> Unit>() }
            fun onMainNavClick(item: MainNavItem) {
                if (isFolderNavDestination(currentDestination)) folderExitHistory.record()
                val tab = navTabOf(item.direction)
                if (isFolderNavDestination(currentDestination) && tab != ownerTabOf(fromHistoryArg, fromLibraryArg)) {
                    ExplorerWindows.activeId?.let { id ->
                        NavTabWindows.claim(ownerTabOf(fromHistoryArg, fromLibraryArg), id)
                    }
                }
                if (tab != null) {
                    val savedId = NavTabWindows.id(tab)
                    val window = NavTabWindows.window(tab)
                    if (savedId != null && window == null) NavTabWindows.clear(tab)
                    if (window != null) {
                        explorerPanel.close()
                        val showingSaved = isFolderNavDestination(currentDestination) &&
                            ExplorerWindows.activeId == window.id
                        if (showingSaved) {
                            NavTabWindows.clear(tab)
                            showTabRoot(navigator, item.direction)
                        } else {
                            recallNavWindow(navigator, window, tab, currentDestination, navBackStackEntry)
                        }
                        return
                    }
                    when {
                        item.direction == BrowseScreenDestination &&
                            currentDestination == BrowseScreenDestination -> {
                            explorerPanel.toggle()
                            return
                        }
                        item.direction == LibraryScreenDestination &&
                            currentDestination == LibraryScreenDestination -> {
                            tabReselectActions[item.destination]?.invoke()
                            return
                        }
                        item.direction == HistoryScreenDestination &&
                            currentDestination == HistoryScreenDestination -> {
                            tabReselectActions[item.destination]?.invoke()
                            toggleHistorySection()
                            return
                        }
                    }
                    explorerPanel.close()
                    showTabRoot(navigator, item.direction)
                    return
                }
                explorerPanel.close()
                // Settings is not a window tab. restoreState would bring back a folder
                // that was left on top of Settings, and the folder's origin would keep
                // Library selected.
                if (selectedTab == item.direction) {
                    navigator.popBackStack(item.direction, inclusive = false)
                    return
                }
                showTabRoot(navigator, item.direction)
            }
            UsbDriveHost(navigator)
            HttpShareAccessPromptDialog()
            val browserSourceId = when (currentDestination) {
                SmbBrowserScreenDestination ->
                    navBackStackEntry?.arguments
                        ?.let { SmbBrowserScreenDestination.argsFrom(it).sourceId }
                WebDavBrowserScreenDestination ->
                    navBackStackEntry?.arguments
                        ?.let { WebDavBrowserScreenDestination.argsFrom(it).sourceId }
                else -> null
            }
            SideEffect { musicPlayer.forceDock = !useRail && !isFolderNavDestination(currentDestination) }
            CompositionLocalProvider(
                LocalTabReselectActions provides tabReselectActions,
                LocalExplorerPanel provides explorerPanel,
                LocalFolderExitHistory provides folderExitHistory,
                LocalNavDrawerState provides navDrawerState,
                LocalSideSheetState provides sideSheetState,
                LocalDrawerHandle provides drawerHandle,
                LocalExplorerGesture provides explorerGesture,
                LocalSnackBarHostState provides snackbarState,
                LocalSnackBarFabPadding provides animateDpAsState(snackbarFabPadding, label = "SnackbarFabPadding"),
                LocalWindowSizeClass provides windowSizeClass,
                LocalShowNavShortcutFab provides showNavShortcutFab,
                LocalMusicPlayer provides musicPlayer,
                LocalOpenMusicFolder provides MusicFolderOpener { target, backToUpper ->
                    if (musicPlayer.docked) explorerPanel.close()
                    musicPlayer.expanded = false
                    scope.launch {
                        val opened = with(navigator) {
                            openMusicFolder(
                                target,
                                backToUpper = backToUpper,
                                fromHistory = selectedTab == HistoryScreenDestination,
                                fromLibrary = selectedTab == LibraryScreenDestination,
                            )
                        }
                        if (!opened) snackbarState.showSnackbar(getString(R.string.history_unavailable))
                    }
                },
            ) {
                com.hippo.ehviewer.ui.music.UsbHostWarning(musicPlayer)
                // Explorer and its docked player can cover the bottom navigation bar.
                ExplorerSidePanelHost(
                    gesturesEnabled = explorerGesture.isNotEmpty(),
                    navigator = navigator,
                    currentDestination = currentDestination,
                    browserSourceId = browserSourceId,
                    activeFromHistory = fromHistoryArg,
                    activeFromLibrary = fromLibraryArg,
                    navTab = selectedTab?.let(::navTabOf),
                ) {
                    // Do not consume status-bar insets here — each screen TopAppBar already does.
                    // Only reserve space for the bottom nav so we don't double-pad under the notch/status bar.
                    Scaffold(
                        contentWindowInsets = WindowInsets(0, 0, 0, 0),
                        snackbarHost = {
                            Column(
                                modifier = Modifier.onGloballyPositioned {
                                    with(density) {
                                        snackbarFabPadding = it.size.height.toDp()
                                    }
                                },
                            ) {
                                MusicScanSnackbar()
                                BrowseSaveSnackbars()
                                UploadTransferBars()
                                FolderSelectBars(
                                    onOpenFolder = { place ->
                                        openSelectionPlace(
                                            navigator,
                                            place,
                                            currentDestination,
                                            browserSourceId,
                                            fromHistoryArg,
                                            fromLibraryArg,
                                        )
                                    },
                                )
                                HttpShareSnackbars(
                                    onShare = { item ->
                                        scope.launch {
                                            with(shareDialogState) {
                                                with(this@MainActivity) {
                                                    awaitHttpShareQr(item)
                                                }
                                            }
                                        }
                                    },
                                )
                                SnackbarHost(hostState = snackbarState) { data ->
                                    val message = snackbarDismissContentColor()
                                    Snackbar(
                                        snackbarData = data,
                                        containerColor = snackbarContainerColor(),
                                        contentColor = message,
                                        actionContentColor = snackbarActionContentColor(),
                                        dismissActionContentColor = message,
                                    )
                                }
                            }
                        },
                        bottomBar = {
                            AnimatedVisibility(
                                visible = showMainNav && !useRail,
                                enter = slideInVertically { it } + fadeIn(),
                                // exit = slideOutVertically { it } + fadeOut(),
                            ) {
                                NavigationBar {
                                    mainNavItems.forEach { item ->
                                        val selected = selectedTab == item.direction
                                        NavigationBarItem(
                                            selected = selected,
                                            colors = NavigationBarItemDefaults.colors(
                                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                            ),
                                            onClick = { onMainNavClick(item) },
                                            icon = {
                                                MainNavDestinationIcon(
                                                    item = item,
                                                    selected = selected,
                                                    onLongClick = if (item.direction == LibraryScreenDestination) {
                                                        { toggleLibraryGrouping(selected) }
                                                    } else {
                                                        null
                                                    },
                                                )
                                            },
                                            label = {
                                                Text(text = stringResource(id = item.labelRes))
                                            },
                                        )
                                    }
                                }
                            }
                        },
                    ) { paddingValues ->
                        Row(Modifier.fillMaxSize()) {
                            AnimatedVisibility(
                                visible = showMainNav && useRail,
                                enter = slideInHorizontally { -it } + fadeIn(),
                                // exit = slideOutHorizontally { -it } + fadeOut(),
                            ) {
                                // M3 NavigationRail is top-aligned with 4.dp item spacing
                                // (NavigationRailVerticalPadding). No header/FAB → center the
                                // destination cluster for reachability on tall tablet rails.
                                // Medium (phone landscape): keep MD3 4.dp. Expanded (tablet):
                                // open to 12.dp so four labeled destinations aren't a tight stick.
                                NavigationRail(modifier = Modifier.fillMaxHeight()) {
                                    Spacer(Modifier.weight(1f))
                                    val itemSpacing =
                                        if (windowSizeClass.isExpanded) 12.dp else 4.dp
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(itemSpacing),
                                    ) {
                                        mainNavItems.forEach { item ->
                                            val selected = selectedTab == item.direction
                                            NavigationRailItem(
                                                selected = selected,
                                                colors = NavigationRailItemDefaults.colors(
                                                    selectedIconColor = MaterialTheme.colorScheme.primary,
                                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                                ),
                                                onClick = { onMainNavClick(item) },
                                                icon = {
                                                    MainNavDestinationIcon(
                                                        item = item,
                                                        selected = selected,
                                                        onLongClick = if (item.direction == LibraryScreenDestination) {
                                                            { toggleLibraryGrouping(selected) }
                                                        } else {
                                                            null
                                                        },
                                                    )
                                                },
                                                label = {
                                                    Text(text = stringResource(id = item.labelRes))
                                                },
                                            )
                                        }
                                    }
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                            MutableSideSheet(
                                drawerState = sideSheetState,
                                // Only bottom padding for NavigationBar height (not status bar / rail)
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(bottom = paddingValues.calculateBottomPadding()),
                                enabled = drawerEnabled,
                            ) {
                                Box(Modifier.fillMaxSize()) {
                                    val tabScroll = if (!useRail && currentDestination in mainTabDestinations) {
                                        mainTabMusicScroll(currentDestination)
                                    } else {
                                        Modifier
                                    }
                                    SharedTransitionLayout(modifier = tabScroll) {
                                        CompositionLocalProvider(LocalSharedTransitionScope provides this) {
                                            val start = LibraryScreenDestination
                                            DestinationsNavHost(
                                                navGraph = NavGraphs.root,
                                                start = start,
                                                defaultTransitions = rememberEhNavAnim(),
                                                navController = navController,
                                            )
                                        }
                                    }
                                    if (currentDestination != ReaderScreenDestination) {
                                        androidx.compose.runtime.key(musicPlayer.dockSwipeId) {
                                            androidx.compose.animation.AnimatedVisibility(
                                                visible = (!musicPlayer.docked || musicPlayer.previewing) && !musicPlayer.hiddenByScroll,
                                                modifier = Modifier.align(Alignment.BottomEnd),
                                                enter = androidx.compose.animation.slideInVertically { it },
                                                exit = androidx.compose.animation.slideOutVertically { it },
                                            ) {
                                                MiniPlayer(musicPlayer, Modifier, wide = useRail)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                ThemeSelectorDialog()
            }
        }

        if (savedInstanceState == null) {
            if (intent.action != Intent.ACTION_MAIN) {
                onNewIntent(intent)
            }
        }
    }

    private suspend fun DialogState.checkAppLinkVerify() {
        if (!Settings.appLinkVerifyTip) {
            val manager = getSystemService(DomainVerificationManager::class.java)
            val packageName = packageName
            val userState = manager.getDomainVerificationUserState(packageName) ?: return
            val hasUnverified = userState.hostToStateMap.values.any { it == DOMAIN_STATE_NONE }
            if (hasUnverified) {
                var checked by mutableStateOf(false)
                awaitConfirmationOrCancel(
                    confirmText = R.string.open_settings,
                    title = R.string.app_link_not_verified_title,
                    onCancelButtonClick = {
                        if (checked) Settings.appLinkVerifyTip = true
                    },
                ) {
                    Column {
                        Text(
                            text = stringResource(id = R.string.app_link_not_verified_message),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        LabeledCheckbox(
                            modifier = Modifier.fillMaxWidth(),
                            checked = checked,
                            onCheckedChange = { checked = it },
                            label = stringResource(id = R.string.dont_show_again),
                            indication = null,
                        )
                    }
                }
                if (checked) {
                    Settings.appLinkVerifyTip = true
                }
                try {
                    val intent = Intent(
                        android.provider.Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS,
                        "package:$packageName".toUri(),
                    )
                    startActivity(intent)
                } catch (_: Throwable) {
                    val intent = Intent(
                        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        "package:$packageName".toUri(),
                    )
                    startActivity(intent)
                }
            }
        }
    }

    private suspend fun openFolderShortcut(
        navigator: DestinationsNavigator,
        intent: Intent,
        snackbarState: SnackbarHostState,
    ) {
        val kind = intent.getStringExtra(FolderHomeShortcut.EXTRA_KIND).orEmpty()
        val ownerId = intent.getLongExtra(FolderHomeShortcut.EXTRA_OWNER, 0L)
        val path = intent.getStringExtra(FolderHomeShortcut.EXTRA_PATH).orEmpty()
        val epoch = System.nanoTime()
        when (kind) {
            FolderHomeShortcut.KIND_LOCAL -> {
                val root = withIOContext { LocalLibrary.loadRoot(ownerId) }
                val rootPath = root?.let { LocalLibrary.rootPath(it) }
                if (root == null || rootPath == null) {
                    snackbarState.showSnackbar(getString(R.string.browse_open_failed))
                    return
                }
                ExplorerWindows.prepareSpawn()
                BrowseSession.localStack = buildLocalBrowseStack(
                    rootId = root.id,
                    rootDisplayName = root.displayName,
                    rootPath = rootPath,
                    relativePath = path,
                    preferMediaStore = root.prefersMediaStore,
                )
                ExplorerWindows.finishLocalSpawn(root.displayName)
                navigator.navigate(FolderBrowserScreenDestination(shortcutEpoch = epoch)) {
                    launchSingleTop = true
                }
            }
            FolderHomeShortcut.KIND_SMB -> {
                val remote = path.trim('/').let { if (it == ".") "" else it }
                ExplorerWindows.prepareSpawn()
                BrowseSession.setSmbSegments(ownerId, remote.split('/').filter { it.isNotEmpty() })
                BrowseSession.setSmbPhotoGrid(ownerId, null)
                BrowseSession.setSmbExitToOrigin(ownerId, false)
                ExplorerWindows.finishSmbSpawn(ownerId, "")
                navigator.navigate(
                    SmbBrowserScreenDestination(
                        sourceId = ownerId,
                        initialRelativePath = remote,
                        shortcutEpoch = epoch,
                    ),
                ) { launchSingleTop = true }
            }
            FolderHomeShortcut.KIND_WEBDAV -> {
                val remote = path.trim('/').let { if (it == ".") "" else it }
                ExplorerWindows.prepareSpawn()
                BrowseSession.setWebDavSegments(ownerId, remote.split('/').filter { it.isNotEmpty() })
                BrowseSession.setWebDavPhotoGrid(ownerId, null)
                BrowseSession.setWebDavExitToOrigin(ownerId, false)
                ExplorerWindows.finishWebDavSpawn(ownerId, "")
                navigator.navigate(
                    WebDavBrowserScreenDestination(
                        sourceId = ownerId,
                        initialRelativePath = remote,
                        shortcutEpoch = epoch,
                    ),
                ) { launchSingleTop = true }
            }
        }
    }

    fun showTip(message: String, useToast: Boolean = false) {
        if (useToast || !tipFlow.tryEmit(message)) {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onProvideAssistContent(outContent: AssistContent?) {
        super.onProvideAssistContent(outContent)
        shareUrl?.let { outContent?.webUri = it.toUri() }
    }

    override fun onDestroy() {
        if (currentRef?.get() === this) currentRef = null
        super.onDestroy()
    }

    companion object {
        @Volatile
        private var currentRef: WeakReference<MainActivity>? = null

        internal fun readerLaunchActivity(context: Context): Activity? = context.findActivityOrNull()
            ?.takeUnless { it.isFinishing || it.isDestroyed || it.isInPictureInPictureMode }
            ?: currentRef?.get()?.takeUnless { it.isFinishing || it.isDestroyed }
    }
}

/**
 * When true, folder browsers may show the “Back to browse/history” FAB.
 * False on tablets (NavigationRail) and when Settings → General “Keep main navigation” is on.
 */
val LocalShowNavShortcutFab = compositionLocalOf { true }

val LocalNavDrawerState = compositionLocalOf<DrawerState> { error("CompositionLocal LocalNavDrawerState not present!") }

val LocalDrawerHandle = compositionLocalOf<SnapshotStateList<Long>> { error("CompositionLocal LocalDrawerHandle not present!") }

val LocalExplorerGesture = compositionLocalOf<SnapshotStateList<Long>> { error("CompositionLocal LocalExplorerGesture not present!") }
val LocalSnackBarHostState = compositionLocalOf<SnackbarHostState> { error("CompositionLocal LocalSnackBarHostState not present!") }
val LocalSharedTransitionScope = compositionLocalOf<SharedTransitionScope> { error("CompositionLocal LocalSharedTransitionScope not present!") }

private val LocalTabReselectActions = compositionLocalOf<MutableMap<DestinationSpec, () -> Unit>?> { null }

@Composable
internal fun TabReselectHandler(destination: DestinationSpec, onReselect: () -> Unit) {
    val actions = LocalTabReselectActions.current ?: return
    val currentAction by rememberUpdatedState(onReselect)
    DisposableEffect(actions, destination) {
        val action = { currentAction() }
        actions[destination] = action
        onDispose { actions.remove(destination, action) }
    }
}

@Composable
fun DrawerHandle(enabled: Boolean) {
    if (enabled) {
        val current = currentCompositeKeyHashCode
        val handle = LocalDrawerHandle.current
        DisposableEffect(current) {
            handle.add(current)
            onDispose {
                handle.remove(current)
            }
        }
    }
}

/** Swipe-left explorer panel. A screen can opt out by passing false. */
@Composable
fun ExplorerGestureEnabled(enabled: Boolean) {
    if (enabled) {
        val current = currentCompositeKeyHashCode
        val handle = LocalExplorerGesture.current
        DisposableEffect(current) {
            handle.add(current)
            onDispose {
                handle.remove(current)
            }
        }
    }
}
