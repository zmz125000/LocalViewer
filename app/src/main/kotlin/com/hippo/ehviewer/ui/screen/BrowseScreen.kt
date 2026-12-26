package com.hippo.ehviewer.ui.screen

import android.content.ActivityNotFoundException
import android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
import android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.SdCard
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import com.ehviewer.core.database.model.LIBRARY_ROOT_ACCESS_MEDIA
import com.ehviewer.core.database.model.LIBRARY_ROOT_ACCESS_MEDIA_ARCHIVE
import com.ehviewer.core.database.model.LIBRARY_ROOT_ROLE_FOLDER
import com.ehviewer.core.database.model.LIBRARY_ROOT_ROLE_LIBRARY
import com.ehviewer.core.database.model.LibraryRootEntity
import com.ehviewer.core.database.model.SmbSourceEntity
import com.ehviewer.core.database.model.WebDavSourceEntity
import com.ehviewer.core.files.isDirectory
import com.ehviewer.core.files.toOkioPath
import com.ehviewer.core.i18n.R
import com.ehviewer.core.ui.component.FastScrollLazyVerticalGrid
import com.ehviewer.core.ui.util.rememberInVM
import com.ehviewer.core.util.launch
import com.ehviewer.core.util.launchIO
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.alist.AlistWebDavBridge
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.easytier.EasyTierRuntime
import com.hippo.ehviewer.library.AddRootResult
import com.hippo.ehviewer.library.BrowseFavorites
import com.hippo.ehviewer.library.BrowseSession
import com.hippo.ehviewer.library.DEVICE_MUSIC_URI
import com.hippo.ehviewer.library.ExplorerWindows
import com.hippo.ehviewer.library.ExternalStorageKind
import com.hippo.ehviewer.library.LocalLibrary
import com.hippo.ehviewer.library.NavTabWindows
import com.hippo.ehviewer.library.UsbVolume
import com.hippo.ehviewer.library.UsbVolumes
import com.hippo.ehviewer.library.displayNameForTreeUri
import com.hippo.ehviewer.library.matchUsbRoot
import com.hippo.ehviewer.library.safFolderLabel
import com.hippo.ehviewer.smb.SmbGateway
import com.hippo.ehviewer.smb.SmbRepository
import com.hippo.ehviewer.ui.ExplorerGestureEnabled
import com.hippo.ehviewer.ui.Screen
import com.hippo.ehviewer.ui.destinations.EasyTierScreenDestination
import com.hippo.ehviewer.ui.destinations.FolderBrowserScreenDestination
import com.hippo.ehviewer.ui.destinations.LibrarySettingsScreenDestination
import com.hippo.ehviewer.ui.destinations.SmbBrowserScreenDestination
import com.hippo.ehviewer.ui.destinations.WebDavBrowserScreenDestination
import com.hippo.ehviewer.ui.easytier.EasyTierDialog
import com.hippo.ehviewer.ui.easytier.rememberEasyTierStartButtonAction
import com.hippo.ehviewer.ui.main.BrowseEmptyHint
import com.hippo.ehviewer.ui.main.BrowseFavoriteTitle
import com.hippo.ehviewer.ui.main.BrowseSectionHeader
import com.hippo.ehviewer.ui.main.GalleryGridDefaults
import com.hippo.ehviewer.ui.main.LocalBrowseListHeaderInset
import com.hippo.ehviewer.ui.settings.PluginConsent
import com.hippo.ehviewer.ui.settings.pluginAction
import com.hippo.ehviewer.util.LocalNetworkPermission
import com.hippo.ehviewer.util.ensureLocalNetworkPermission
import com.hippo.ehviewer.webdav.WebDavRepository
import com.hippo.ehviewer.webdav.isOpds
import com.hippo.ehviewer.webdav.mediaServer
import com.hippo.ehviewer.webdav.opdsBaseUrl
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import kotlin.time.Clock
import kotlinx.coroutines.launch
import moe.tarsin.navigate
import moe.tarsin.snackbar
import moe.tarsin.string
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private const val URI_FLAGS = FLAG_GRANT_READ_URI_PERMISSION or FLAG_GRANT_WRITE_URI_PERMISSION

/**
 * Hub for library/folder SAF roots and SMB / WebDAV network sources.
 * Top bar: EasyTier, add library, add network source, add cloud storage, manage sources.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.BrowseScreen(navigator: DestinationsNavigator) = Screen(navigator) {
    ExplorerGestureEnabled(true)
    // Survive NavHost dispose/restore (enter a source → back).
    // collectAsState(initial=empty) remounted empty lists for one frame and
    // coerced LazyList scroll to top; VM-held state keeps last data + scroll.
    val listState = rememberInVM { LazyGridState() }
    val gridState = rememberInVM { LazyGridState() }
    val roots by rememberInVM {
        mutableStateOf(emptyList<LibraryRootEntity>()).also { state ->
            viewModelScope.launch {
                LocalLibrary.rootsFlow().collect { state.value = it }
            }
        }
    }
    val smbSources by rememberInVM {
        mutableStateOf(emptyList<SmbSourceEntity>()).also { state ->
            viewModelScope.launch {
                SmbRepository.sourcesFlow().collect { state.value = it }
            }
        }
    }
    val allDavSources by rememberInVM {
        mutableStateOf(emptyList<WebDavSourceEntity>()).also { state ->
            viewModelScope.launch {
                WebDavRepository.sourcesFlow().collect { sources ->
                    state.value = sources.sortedBy { source ->
                        if (source.isOpds) Int.MAX_VALUE else source.baseUrl.mediaServer?.ordinal ?: -1
                    }
                }
            }
        }
    }
    val favoriteKeys by Settings.favoriteBrowseSources.collectAsState()
    val mountedStorage by UsbVolumes.mounted.collectAsState()
    val storageVolumes = remember(mountedStorage) {
        mountedStorage.filter { it.kind == ExternalStorageKind.UsbDrive }.sortedWith(
            compareBy(String.CASE_INSENSITIVE_ORDER) { it.label },
        )
    }
    val gridView by Settings.gridView.collectAsState()
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val context = LocalContext.current
    val cannotGetLocation = stringResource(id = R.string.settings_download_cant_get_download_location)
    val alreadyAdded = stringResource(id = R.string.library_root_already_added)
    val addedToFavourites = stringResource(id = R.string.add_to_favourites)
    val removedFromFavourites = stringResource(id = R.string.remove_from_favourites)

    fun notifyFavoriteToggle(nowFavorite: Boolean) {
        // launch {
        //    snackbar(if (nowFavorite) addedToFavourites else removedFromFavourites)
        // }
    }

    var smbEditor by remember { mutableStateOf<SmbEditorState?>(null) }
    var webDavEditor by remember { mutableStateOf<WebDavEditorState?>(null) }
    var showNetworkSourceChooser by remember { mutableStateOf(false) }
    var showEasyTierDialog by remember { mutableStateOf(false) }
    val easyTierState by EasyTierRuntime.state.collectAsState()
    val plugins by Settings.pluginsEnabled.collectAsState()
    val webDavSources = if (plugins) allDavSources else allDavSources.filterNot { it.alistStorageId != null }
    val startProxy = pluginAction(PluginConsent.EasyTier, rememberEasyTierStartButtonAction())
    val configureProxy = pluginAction(PluginConsent.EasyTier) { showEasyTierDialog = true }
    val haptic = LocalHapticFeedback.current
    var alistEditor by remember { mutableStateOf<AlistEditorState?>(null) }
    // Pending role and access mode for the next OpenDocumentTree result.
    var pendingSafRole by rememberSaveable { mutableIntStateOf(LIBRARY_ROOT_ROLE_LIBRARY) }
    var pendingSafAccessMode by rememberSaveable { mutableIntStateOf(LIBRARY_ROOT_ACCESS_MEDIA) }
    var accessChooserRole by remember { mutableStateOf<Int?>(null) }
    var mediaDenied by remember { mutableStateOf(false) }

    val permissionDenied = stringResource(id = R.string.source_media_permission_denied)
    val deviceMusicName = stringResource(R.string.source_device_music_name)
    val deviceMediaName = stringResource(id = R.string.source_device_media_name)

    androidx.compose.runtime.LaunchedEffect(mediaDenied) {
        if (!mediaDenied) return@LaunchedEffect
        try {
            snackbar(permissionDenied)
        } finally {
            mediaDenied = false
        }
    }

    fun addDeviceSource(role: Int, music: Boolean = false) {
        // Same launchIO path as SAF: never tie the MediaStore scan to LaunchedEffect keys
        // (composition cancel left an empty library until manual rescan).
        launchIO {
            when (LocalLibrary.addMediaStoreRoot(if (music) deviceMusicName else deviceMediaName, role, music)) {
                is AddRootResult.Created, is AddRootResult.UpgradedToLibrary -> Unit
                is AddRootResult.AlreadyExists -> launch { snackbar(alreadyAdded) }
            }
        }
    }

    val requestMusic = rememberDeviceMusicRequest(
        onGranted = { addDeviceSource(it, music = true) },
        onDenied = { mediaDenied = true },
    )

    val pickRoot = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
        treeUri ?: return@rememberLauncherForActivityResult
        val role = pendingSafRole
        launchIO {
            runCatching {
                context.contentResolver.takePersistableUriPermission(treeUri, URI_FLAGS)
                val documentUri = DocumentsContract.buildDocumentUriUsingTree(
                    treeUri,
                    DocumentsContract.getTreeDocumentId(treeUri),
                )
                val path = documentUri.toOkioPath()
                check(path.isDirectory) { "$path is not a directory" }
                val name = context.displayNameForTreeUri(treeUri.toString())
                when (LocalLibrary.addRoot(treeUri.toString(), name, role, pendingSafAccessMode)) {
                    is AddRootResult.Created, is AddRootResult.UpgradedToLibrary -> Unit
                    is AddRootResult.AlreadyExists -> launch { snackbar(alreadyAdded) }
                }
            }.onFailure {
                logcat(it)
                launch { snackbar(cannotGetLocation) }
            }
        }
    }

    fun openSafPicker() {
        try {
            pickRoot.launch(null)
        } catch (_: ActivityNotFoundException) {
            launch { snackbar(string(R.string.error_cant_find_activity)) }
        }
    }

    val mediaPermission = rememberMediaPermissionLauncher(
        onGranted = { addDeviceSource(it) },
        onDenied = { mediaDenied = true },
    )

    val requestFolderMedia = rememberMediaFolderRequest { openSafPicker() }
    fun launchFolderPicker(role: Int, accessMode: Int) {
        pendingSafRole = role
        pendingSafAccessMode = accessMode
        if (accessMode == LIBRARY_ROOT_ACCESS_MEDIA) requestFolderMedia() else openSafPicker()
    }

    fun launchAddLocalSource(role: Int) {
        accessChooserRole = role
    }

    fun openLocalRoot(root: LibraryRootEntity) {
        val path = LocalLibrary.rootPath(root) ?: return
        ExplorerWindows.prepareSpawn()
        BrowseSession.localStack = listOf(
            BrowseSession.LocalFrame(
                rootId = root.id,
                path = path.toString(),
                title = root.displayName.safFolderLabel(),
                relativePath = "",
                preferMediaStore = root.prefersMediaStore,
            ),
        )
        ExplorerWindows.finishLocalSpawn(root.displayName.safFolderLabel())
        ExplorerWindows.activeId?.let { NavTabWindows.remember(NavTabWindows.Tab.Browse, it) }
        navigate(FolderBrowserScreenDestination())
    }

    fun openSmb(source: SmbSourceEntity) {
        ExplorerWindows.prepareSpawn()
        BrowseSession.setSmbSegments(source.id, emptyList())
        BrowseSession.setSmbPhotoGrid(source.id, null)
        BrowseSession.setSmbExitToOrigin(source.id, false)
        ExplorerWindows.finishSmbSpawn(source.id, source.displayName)
        ExplorerWindows.activeId?.let { NavTabWindows.remember(NavTabWindows.Tab.Browse, it) }
        navigate(SmbBrowserScreenDestination(source.id, ""))
    }

    fun enterWebDav(source: com.ehviewer.core.database.model.WebDavSourceEntity) {
        com.hippo.ehviewer.webdav.MediaAccess.open(source)
        ExplorerWindows.prepareSpawn()
        BrowseSession.setWebDavSegments(source.id, emptyList())
        BrowseSession.setWebDavPhotoGrid(source.id, null)
        BrowseSession.setWebDavExitToOrigin(source.id, false)
        ExplorerWindows.finishWebDavSpawn(source.id, source.displayName)
        ExplorerWindows.activeId?.let { NavTabWindows.remember(NavTabWindows.Tab.Browse, it) }
        navigate(WebDavBrowserScreenDestination(source.id, ""))
    }

    var pendingCloud by remember { mutableStateOf<com.ehviewer.core.database.model.WebDavSourceEntity?>(null) }
    val openCloud = pluginAction(PluginConsent.OpenList) { pendingCloud?.let { enterWebDav(it) } }
    fun openWebDav(source: com.ehviewer.core.database.model.WebDavSourceEntity) {
        if (source.alistStorageId == null) {
            enterWebDav(source)
        } else {
            pendingCloud = source
            openCloud()
        }
    }

    fun saveSmb(saved: SmbEditorState, password: String) {
        val (share, pathPrefix) = saved.resolvedShareAndPath()
        launchIO {
            if (saved.id == 0L) {
                SmbRepository.add(
                    displayName = saved.resolvedDisplayName(),
                    host = saved.host,
                    port = saved.port.toIntOrNull() ?: 445,
                    share = share,
                    pathPrefix = pathPrefix,
                    username = saved.username,
                    domain = saved.domain,
                    password = password,
                    easytierHost = saved.easytierHost,
                )
            } else {
                val existing = SmbRepository.load(saved.id)
                SmbRepository.update(
                    SmbSourceEntity(
                        id = saved.id,
                        displayName = saved.resolvedDisplayName(),
                        host = saved.host.trim(),
                        port = saved.port.toIntOrNull() ?: 445,
                        easytierHost = saved.easytierHost.trim(),
                        share = share,
                        pathPrefix = pathPrefix,
                        username = saved.username,
                        domain = saved.domain,
                        addedAt = existing?.addedAt
                            ?: Clock.System.now().toEpochMilliseconds(),
                        lastOkAt = existing?.lastOkAt,
                        lastError = existing?.lastError,
                    ),
                    password = password,
                )
            }
        }
        smbEditor = null
    }

    fun testSmb(testState: SmbEditorState, password: String, messages: SnackbarHostState) {
        val (share, pathPrefix) = testState.resolvedShareAndPath()
        launch {
            if (!ensureLocalNetworkPermission()) {
                messages.showSnackbar(string(R.string.network_test_fail, LocalNetworkPermission.deniedMessage()))
                return@launch
            }
            val entity = SmbSourceEntity(
                id = testState.id,
                displayName = testState.resolvedDisplayName(),
                host = testState.host.trim(),
                port = testState.port.toIntOrNull() ?: 445,
                easytierHost = testState.easytierHost.trim(),
                share = share,
                pathPrefix = pathPrefix,
                username = testState.username,
                domain = testState.domain,
                addedAt = 0L,
            )
            val result = SmbGateway.testConnection(entity, password)
            if (result.isSuccess) {
                if (testState.id != 0L) SmbRepository.markOk(testState.id)
                messages.showSnackbar(string(R.string.network_test_ok))
            } else {
                val msg = result.exceptionOrNull()?.message ?: "error"
                if (testState.id != 0L) SmbRepository.markError(testState.id, msg)
                messages.showSnackbar(string(R.string.network_test_fail, msg))
            }
        }
    }

    accessChooserRole?.let { role ->
        LocalSourceAccessDialog(
            role = role,
            onDismiss = { accessChooserRole = null },
            onChooseFolderMedia = { launchFolderPicker(it, LIBRARY_ROOT_ACCESS_MEDIA) },
            onChooseFolderFiles = { launchFolderPicker(it, LIBRARY_ROOT_ACCESS_MEDIA_ARCHIVE) },
            onChooseDeviceMusic = requestMusic,
            onChooseDeviceMedia = { mediaPermission.request(it) },
        )
    }

    // Zero content insets: NavigationRail already sits in a sibling Row, so default
    // Scaffold safeDrawing would re-apply the start system inset as a huge left gap.
    // Library/History (SearchBarScreen) already use contentWindowInsets = 0.
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.browse)) },
                // Only status-bar top; start/end are handled by the rail / content edge.
                windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top),
                colors = adaptiveTopAppBarColors(),
                actions = {
                    if (plugins) {
                        Box(
                            modifier = Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .combinedClickable(
                                    onClick = startProxy,
                                    onLongClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        configureProxy()
                                    },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Default.Hub,
                                contentDescription = stringResource(R.string.settings_easytier),
                                tint = if (easyTierState.connectingOrRunning) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    LocalContentColor.current
                                },
                            )
                        }
                    }
                    IconButton(
                        onClick = { launchAddLocalSource(LIBRARY_ROOT_ROLE_LIBRARY) },
                        shapes = IconButtonDefaults.shapes(),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.LibraryBooks,
                            contentDescription = stringResource(R.string.library_add_library_source),
                        )
                    }
                    if (!plugins) {
                        IconButton(onClick = { launchAddLocalSource(LIBRARY_ROOT_ROLE_FOLDER) }, shapes = IconButtonDefaults.shapes()) {
                            Icon(Icons.Default.CreateNewFolder, stringResource(R.string.library_add_folder_source))
                        }
                    }
                    IconButton(
                        onClick = { showNetworkSourceChooser = true },
                        shapes = IconButtonDefaults.shapes(),
                    ) {
                        Icon(
                            Icons.Default.Lan,
                            contentDescription = stringResource(R.string.network_add_source),
                        )
                    }
                    if (!plugins) {
                        IconButton(onClick = { webDavEditor = WebDavEditorState() }, shapes = IconButtonDefaults.shapes()) {
                            Icon(Icons.Default.Cloud, stringResource(R.string.webdav_add))
                        }
                    } else {
                        IconButton(
                            onClick = pluginAction(PluginConsent.OpenList) { alistEditor = AlistEditorState() },
                            shapes = IconButtonDefaults.shapes(),
                        ) {
                            Icon(
                                painter = painterResource(com.hippo.ehviewer.R.drawable.ic_openlist),
                                contentDescription = stringResource(R.string.alist_add_storage),
                            )
                        }
                    }
                    IconButton(
                        onClick = { navigate(LibrarySettingsScreenDestination) },
                        shapes = IconButtonDefaults.shapes(),
                    ) {
                        Icon(
                            Icons.Default.Settings,
                            contentDescription = stringResource(R.string.browse_manage_sources),
                        )
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        val empty = roots.isEmpty() && smbSources.isEmpty() && webDavSources.isEmpty()
        val gridInset = 12.dp
        if (gridView) {
            FastScrollLazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 140.dp),
                state = gridState,
                modifier = Modifier
                    .padding(padding)
                    .nestedScroll(scrollBehavior.nestedScrollConnection)
                    .fillMaxSize(),
                contentPadding = PaddingValues(gridInset),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (storageVolumes.isNotEmpty()) {
                    item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }, key = "hdr-storage") {
                        BrowseSectionHeader(stringResource(R.string.storage))
                    }
                    items(storageVolumes, key = { "vol-${it.uuid}" }) { volume ->
                        val matched = matchUsbRoot(roots, volume.uuid)
                        val favorited = matched != null && BrowseFavorites.localKey(matched.id) in favoriteKeys
                        BrowseRootCard(
                            title = volume.label,
                            subtitle = storageKindLabel(volume),
                            favorited = favorited,
                            icon = { Icon(storageKindIcon(volume), contentDescription = null) },
                            onClick = { UsbVolumes.requestOpen(volume) },
                            onLongClick = {
                                if (matched != null) {
                                    notifyFavoriteToggle(BrowseFavorites.toggleLocal(matched.id))
                                }
                            },
                        )
                    }
                }
                if (smbSources.isNotEmpty() || webDavSources.isNotEmpty()) {
                    item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }, key = "hdr-net") {
                        BrowseSectionHeader(stringResource(R.string.network))
                    }
                    items(smbSources, key = { "s-${it.id}" }) { source ->
                        val favorited = BrowseFavorites.smbKey(source.id) in favoriteKeys
                        BrowseRootCard(
                            title = source.displayName,
                            subtitle = smbSubtitle(source),
                            favorited = favorited,
                            icon = { Icon(Icons.Default.Lan, contentDescription = null) },
                            onClick = { openSmb(source) },
                            onLongClick = {
                                notifyFavoriteToggle(BrowseFavorites.toggleSmb(source.id))
                            },
                        )
                    }
                    items(webDavSources, key = { "w-${it.id}" }) { source ->
                        val favorited = BrowseFavorites.webDavKey(source.id) in favoriteKeys
                        val isAlist = AlistWebDavBridge.isAlistSource(source)
                        BrowseRootCard(
                            title = source.displayName,
                            subtitle = webDavSubtitle(source),
                            favorited = favorited,
                            icon = {
                                if (isAlist) {
                                    Icon(
                                        painter = painterResource(com.hippo.ehviewer.R.drawable.ic_openlist),
                                        contentDescription = null,
                                    )
                                } else {
                                    Icon(source.sourceIcon(), contentDescription = null)
                                }
                            },
                            onClick = { openWebDav(source) },
                            onLongClick = {
                                notifyFavoriteToggle(BrowseFavorites.toggleWebDav(source.id))
                            },
                        )
                    }
                }
                if (roots.isNotEmpty()) {
                    item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }, key = "hdr-fol") {
                        BrowseSectionHeader(stringResource(R.string.folder))
                    }
                    items(roots, key = { "r-${it.id}" }) { root ->
                        val favorited = BrowseFavorites.localKey(root.id) in favoriteKeys
                        BrowseRootCard(
                            title = root.displayName.safFolderLabel(),
                            subtitle = stringResource(
                                if (root.isLibraryRole) {
                                    R.string.library
                                } else {
                                    R.string.folder
                                },
                            ),
                            favorited = favorited,
                            icon = {
                                Icon(
                                    when {
                                        root.treeUri == DEVICE_MUSIC_URI -> Icons.Default.MusicNote
                                        root.isLibraryRole -> Icons.AutoMirrored.Filled.LibraryBooks
                                        else -> Icons.Default.Folder
                                    },
                                    contentDescription = null,
                                )
                            },
                            onClick = { openLocalRoot(root) },
                            onLongClick = {
                                notifyFavoriteToggle(BrowseFavorites.toggleLocal(root.id))
                            },
                        )
                    }
                }
            }
        } else {
            CompositionLocalProvider(LocalBrowseListHeaderInset provides gridInset) {
                FastScrollLazyVerticalGrid(
                    columns = GalleryGridDefaults.listColumns(),
                    state = listState,
                    modifier = Modifier
                        .padding(padding)
                        .nestedScroll(scrollBehavior.nestedScrollConnection)
                        .fillMaxSize(),
                    contentPadding = PaddingValues(top = gridInset, bottom = gridInset),
                ) {
                    if (storageVolumes.isNotEmpty()) {
                        item(
                            key = "hdr-storage",
                            span = { GridItemSpan(maxLineSpan) },
                        ) {
                            BrowseSectionHeader(stringResource(R.string.storage))
                        }
                        items(storageVolumes, key = { "vol-${it.uuid}" }) { volume ->
                            val matched = matchUsbRoot(roots, volume.uuid)
                            val favorited = matched != null && BrowseFavorites.localKey(matched.id) in favoriteKeys
                            BrowseSourceRow(
                                name = volume.label,
                                details = storageKindLabel(volume),
                                favorited = favorited,
                                leadingContent = {
                                    Icon(
                                        storageKindIcon(volume),
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .combinedClickable(
                                        onClick = { UsbVolumes.requestOpen(volume) },
                                        onLongClick = {
                                            if (matched != null) {
                                                notifyFavoriteToggle(BrowseFavorites.toggleLocal(matched.id))
                                            }
                                        },
                                    ),
                            )
                        }
                    }
                    if (smbSources.isNotEmpty() || webDavSources.isNotEmpty()) {
                        item(
                            key = "hdr-net",
                            span = { GridItemSpan(maxLineSpan) },
                        ) {
                            BrowseSectionHeader(stringResource(R.string.network))
                        }
                        items(smbSources, key = { "s-${it.id}" }) { source ->
                            val favorited = BrowseFavorites.smbKey(source.id) in favoriteKeys
                            BrowseSourceRow(
                                name = source.displayName,
                                details = smbSubtitle(source),
                                favorited = favorited,
                                leadingContent = {
                                    Icon(Icons.Default.Lan, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .combinedClickable(
                                        onClick = { openSmb(source) },
                                        onLongClick = {
                                            notifyFavoriteToggle(BrowseFavorites.toggleSmb(source.id))
                                        },
                                    ),
                            )
                        }
                        items(webDavSources, key = { "w-${it.id}" }) { source ->
                            val favorited = BrowseFavorites.webDavKey(source.id) in favoriteKeys
                            val isAlist = AlistWebDavBridge.isAlistSource(source)
                            BrowseSourceRow(
                                name = source.displayName,
                                details = webDavSubtitle(source),
                                favorited = favorited,
                                leadingContent = {
                                    if (isAlist) {
                                        Icon(
                                            painter = painterResource(com.hippo.ehviewer.R.drawable.ic_openlist),
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                    } else {
                                        Icon(source.sourceIcon(), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .combinedClickable(
                                        onClick = { openWebDav(source) },
                                        onLongClick = {
                                            notifyFavoriteToggle(BrowseFavorites.toggleWebDav(source.id))
                                        },
                                    ),
                            )
                        }
                    }
                    if (roots.isNotEmpty()) {
                        item(
                            key = "hdr-fol",
                            span = { GridItemSpan(maxLineSpan) },
                        ) {
                            BrowseSectionHeader(stringResource(R.string.folder))
                        }
                        items(roots, key = { "r-${it.id}" }) { root ->
                            val favorited = BrowseFavorites.localKey(root.id) in favoriteKeys
                            BrowseSourceRow(
                                name = root.displayName.safFolderLabel(),
                                details = stringResource(if (root.isLibraryRole) R.string.library else R.string.folder),
                                favorited = favorited,
                                leadingContent = {
                                    Icon(
                                        when {
                                            root.treeUri == DEVICE_MUSIC_URI -> Icons.Default.MusicNote
                                            root.isLibraryRole -> Icons.AutoMirrored.Filled.LibraryBooks
                                            else -> Icons.Default.Folder
                                        },
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .combinedClickable(
                                        onClick = { openLocalRoot(root) },
                                        onLongClick = {
                                            notifyFavoriteToggle(BrowseFavorites.toggleLocal(root.id))
                                        },
                                    ),
                            )
                        }
                    }
                }
            }
        }
    }

    if (showNetworkSourceChooser) {
        NetworkSourceChooser(
            onDismiss = { showNetworkSourceChooser = false },
            onChooseCatalog = { webDavEditor = it },
            onChooseSmb = { smbEditor = SmbEditorState() },
            onChooseWebDav = if (plugins) ({ webDavEditor = WebDavEditorState() }) else null,
        )
    }

    smbEditor?.let { state ->
        SmbEditDialog(
            state = state,
            onDismiss = { smbEditor = null },
            onSave = { saved, password -> saveSmb(saved, password) },
            onDelete = { id ->
                launchIO {
                    SmbRepository.load(id)?.let { SmbRepository.delete(it) }
                }
                smbEditor = null
            },
            onTest = { testState, password, messages -> testSmb(testState, password, messages) },
        )
    }

    webDavEditor?.let { state ->
        RemoteSourceEditDialog(
            state = state,
            onDismiss = { webDavEditor = null },
            onSave = { saved, password ->
                launchIO {
                    WebDavRepository.add(
                        displayName = saved.resolvedDisplayName(),
                        baseUrl = saved.baseUrl,
                        pathPrefix = saved.pathPrefix,
                        username = saved.username,
                        password = password,
                        easytierHost = saved.easytierHost,
                        alternateServerUrl = saved.alternateServerUrl,
                        mediaServerId = saved.mediaServerId,
                    )
                }
                webDavEditor = null
            },
            onTest = { testState, password, messages -> testWebDavSource(testState, password, messages) },
        )
    }

    if (showEasyTierDialog) {
        EasyTierDialog(
            onDismiss = { showEasyTierDialog = false },
            onOpenFullSettings = {
                showEasyTierDialog = false
                navigate(EasyTierScreenDestination)
            },
        )
    }
    alistEditor?.let { state ->
        AlistStorageEditDialog(
            state = state,
            onDismiss = { alistEditor = null },
            onSaved = { alistEditor = null },
        )
    }
}

@Composable
internal fun BrowseSourceRow(
    name: String,
    details: String,
    favorited: Boolean = false,
    leadingContent: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
    trailingContent: (@Composable () -> Unit)? = null,
) {
    var titleLines by remember { mutableIntStateOf(1) }
    var detailLines by remember(details) { mutableIntStateOf(0) }
    val iconAlignment = Alignment.Vertical { iconHeight, rowHeight ->
        if (titleLines + detailLines > 2) 0 else (rowHeight - iconHeight) / 2
    }
    Row(
        modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingContent != null) Box(Modifier.align(iconAlignment)) { leadingContent() }
        Column(Modifier.weight(1f)) {
            BrowseFavoriteTitle(
                name = name,
                favorited = favorited,
                style = MaterialTheme.typography.bodyLarge,
                onTextLayout = { titleLines = it.lineCount },
            )
            if (details.isNotBlank()) {
                Text(
                    details,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    onTextLayout = { detailLines = it.lineCount },
                )
            }
        }
        if (trailingContent != null) Box(Modifier.align(iconAlignment)) { trailingContent() }
    }
}

@Composable
private fun storageKindLabel(volume: UsbVolume): String = stringResource(
    if (volume.kind == ExternalStorageKind.SdCard) {
        R.string.storage_sd_card
    } else {
        R.string.storage_usb_drive
    },
)

internal fun storageKindIcon(volume: UsbVolume) = when (volume.kind) {
    ExternalStorageKind.SdCard -> Icons.Default.SdCard
    ExternalStorageKind.UsbDrive -> Icons.Default.Usb
}

internal fun webDavSubtitle(source: WebDavSourceEntity, labelOpds: Boolean = false): String = buildString {
    if (AlistWebDavBridge.isAlistSource(source)) {
        val mount = source.pathPrefix.trim().trim('/')
        append(if (mount.isEmpty()) "OpenList" else "OpenList · /$mount")
        return@buildString
    }
    if (source.isOpds) {
        if (labelOpds) append("OPDS · ")
        append(source.opdsBaseUrl.toHttpUrlOrNull()?.host.orEmpty())
        return@buildString
    }
    if (source.baseUrl.mediaServer != null) {
        append(source.baseUrl.mediaServer?.name)
        if (source.username.isNotBlank()) append(" · ").append(source.username)
        return@buildString
    }
    append(source.baseUrl.substringBefore('#').trimEnd('/'))
    if (source.pathPrefix.isNotBlank()) {
        append('/')
        append(source.pathPrefix.trim('/'))
    }
}

internal fun smbSubtitle(source: SmbSourceEntity): String = buildString {
    append("\\\\")
    append(source.host)
    if (source.share.isNotBlank()) {
        append("\\")
        append(source.share)
        if (source.pathPrefix.isNotBlank()) {
            append("\\")
            append(source.pathPrefix.replace('/', '\\'))
        }
    }
}

@Composable
internal fun BrowseRootCard(
    title: String,
    subtitle: String,
    favorited: Boolean,
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    com.ehviewer.core.ui.component.ElevatedCard(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = Modifier.fillMaxWidth().height(120.dp),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            icon()
            BrowseFavoriteTitle(name = title, favorited = favorited)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, maxLines = 2)
        }
    }
}
