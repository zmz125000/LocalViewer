package com.hippo.ehviewer.ui.settings

import android.content.ActivityNotFoundException
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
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
import com.ehviewer.core.util.launch
import com.ehviewer.core.util.launchIO
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.alist.AlistRuntime
import com.hippo.ehviewer.alist.AlistServerState
import com.hippo.ehviewer.alist.AlistWebDavBridge
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.library.AddRootResult
import com.hippo.ehviewer.library.DEVICE_MUSIC_URI
import com.hippo.ehviewer.library.LocalLibrary
import com.hippo.ehviewer.library.MediaPermissions
import com.hippo.ehviewer.library.MediaStoreWatch
import com.hippo.ehviewer.library.displayNameForTreeUri
import com.hippo.ehviewer.library.isMediaStoreRootUri
import com.hippo.ehviewer.library.persistLibraryTreePermission
import com.hippo.ehviewer.library.safFolderLabel
import com.hippo.ehviewer.smb.SmbGateway
import com.hippo.ehviewer.smb.SmbRepository
import com.hippo.ehviewer.ui.Screen
import com.hippo.ehviewer.ui.main.BrowseSectionHeader
import com.hippo.ehviewer.ui.main.NavigationIcon
import com.hippo.ehviewer.ui.screen.AlistEditorState
import com.hippo.ehviewer.ui.screen.AlistStorageEditDialog
import com.hippo.ehviewer.ui.screen.BrowseSourceRow
import com.hippo.ehviewer.ui.screen.NetworkSourceChooser
import com.hippo.ehviewer.ui.screen.RemoteSourceEditDialog
import com.hippo.ehviewer.ui.screen.SmbEditDialog
import com.hippo.ehviewer.ui.screen.SmbEditorState
import com.hippo.ehviewer.ui.screen.WebDavEditorState
import com.hippo.ehviewer.ui.screen.adaptiveTopAppBarColors
import com.hippo.ehviewer.ui.screen.rememberDeviceMusicRequest
import com.hippo.ehviewer.ui.screen.rememberMediaFolderRequest
import com.hippo.ehviewer.ui.screen.resolvedDisplayName
import com.hippo.ehviewer.ui.screen.resolvedShareAndPath
import com.hippo.ehviewer.ui.screen.smbSubtitle
import com.hippo.ehviewer.ui.screen.sourceIcon
import com.hippo.ehviewer.ui.screen.toDuplicateEditorState
import com.hippo.ehviewer.ui.screen.toEditorState
import com.hippo.ehviewer.ui.screen.webDavSubtitle
import com.hippo.ehviewer.util.LocalNetworkPermission
import com.hippo.ehviewer.util.displayPath
import com.hippo.ehviewer.util.ensureLocalNetworkPermission
import com.hippo.ehviewer.webdav.WebDavClient
import com.hippo.ehviewer.webdav.WebDavRepository
import com.hippo.ehviewer.webdav.isCatalog
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import kotlin.time.Clock
import moe.tarsin.snackbar
import moe.tarsin.string

/**
 * Manage scanned library roots, browse-only folders, and network sources.
 * Each section has an “Add …” row; Browse top bar can also add sources.
 */
@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.LibrarySettingsScreen(navigator: DestinationsNavigator) = Screen(navigator) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val libraryRoots by LocalLibrary.libraryRootsFlow().collectAsState(initial = emptyList())
    val folderRoots by LocalLibrary.folderOnlyRootsFlow().collectAsState(initial = emptyList())
    val smbSources by SmbRepository.sourcesFlow().collectAsState(initial = emptyList())
    val webDavSources by WebDavRepository.allSourcesFlow().collectAsState(initial = emptyList())
    val disabledServicesRaw by Settings.disabledNetworkServices.collectAsState()
    val disabledServices = remember(disabledServicesRaw) { WebDavRepository.parseDisabledIds(disabledServicesRaw) }
    val manualWebDavSources = remember(webDavSources) {
        webDavSources.filterNot { AlistWebDavBridge.isAlistSource(it) }
    }
    val allowCloud = Settings.pluginsEnabled.collectAsState().value && Settings.enableOpenList.collectAsState().value
    val alistState by AlistRuntime.state.collectAsState()
    val alistStorages by AlistRuntime.storages.collectAsState()
    val scanning by LocalLibrary.scanning.collectAsState()
    var smbEditor by remember { mutableStateOf<SmbEditorState?>(null) }
    var webDavEditor by remember { mutableStateOf<WebDavEditorState?>(null) }
    var alistEditor by remember { mutableStateOf<AlistEditorState?>(null) }

    var showNetworkSourceChooser by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val cannotGetLocation = stringResource(id = R.string.settings_download_cant_get_download_location)
    val alreadyAdded = stringResource(id = R.string.library_root_already_added)
    val permissionDenied = stringResource(id = R.string.source_media_permission_denied)
    val deviceMusicName = stringResource(R.string.source_device_music_name)
    val deviceMediaName = stringResource(id = R.string.source_device_media_name)
    var pendingSafRole by rememberSaveable { mutableIntStateOf(LIBRARY_ROOT_ROLE_LIBRARY) }
    var pendingSafAccessMode by rememberSaveable { mutableIntStateOf(LIBRARY_ROOT_ACCESS_MEDIA) }
    var accessChooserRole by remember { mutableStateOf<Int?>(null) }
    var mediaDenied by remember { mutableStateOf(false) }

    /** After media permission grant, switch this SAF root to MediaStore mode. */
    var pendingMediaModeRootId by remember { mutableLongStateOf(-1L) }

    androidx.compose.runtime.LaunchedEffect(mediaDenied) {
        if (!mediaDenied) return@LaunchedEffect
        try {
            snackbar(permissionDenied)
        } finally {
            mediaDenied = false
        }
    }

    fun addDeviceSource(role: Int, music: Boolean = false) {
        // Match SAF: IO job + non-cancellable scan in LocalLibrary (not LaunchedEffect).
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
                context.persistLibraryTreePermission(treeUri)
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

    val mediaPermission = com.hippo.ehviewer.ui.screen.rememberMediaPermissionLauncher(
        onGranted = { role ->
            val pendingRootId = pendingMediaModeRootId
            if (pendingRootId >= 0L) {
                pendingMediaModeRootId = -1L
                launchIO {
                    LocalLibrary.setRootAccessMode(pendingRootId, LIBRARY_ROOT_ACCESS_MEDIA)
                }
            } else {
                addDeviceSource(role)
            }
        },
        onDenied = {
            if (pendingMediaModeRootId >= 0L) {
                pendingMediaModeRootId = -1L
                mediaDenied = true
            } else {
                mediaDenied = true
            }
        },
    )

    fun toggleRootAccessMode(root: LibraryRootEntity) {
        // Pure device-media roots have no SAF tree — always MediaStore.
        if (isMediaStoreRootUri(root.treeUri)) return
        if (root.includesArchives) {
            // Switch to MediaStore — need media permission first.
            if (MediaPermissions.hasCompleteMediaAccess(context)) {
                launchIO {
                    LocalLibrary.setRootAccessMode(root.id, LIBRARY_ROOT_ACCESS_MEDIA)
                }
            } else {
                pendingMediaModeRootId = root.id
                mediaPermission.request(root.role)
            }
        } else {
            launchIO {
                LocalLibrary.setRootAccessMode(root.id, LIBRARY_ROOT_ACCESS_MEDIA_ARCHIVE)
            }
        }
    }

    val requestFolderMedia = rememberMediaFolderRequest { openSafPicker() }
    fun launchFolderPicker(role: Int, accessMode: Int) {
        pendingSafRole = role
        pendingSafAccessMode = accessMode
        if (accessMode == LIBRARY_ROOT_ACCESS_MEDIA) requestFolderMedia() else openSafPicker()
    }

    fun launchAddLocalSource(role: Int) {
        accessChooserRole = role
    }

    accessChooserRole?.let { role ->
        com.hippo.ehviewer.ui.screen.LocalSourceAccessDialog(
            role = role,
            onDismiss = { accessChooserRole = null },
            onChooseFolderMedia = { launchFolderPicker(it, LIBRARY_ROOT_ACCESS_MEDIA) },
            onChooseFolderFiles = { launchFolderPicker(it, LIBRARY_ROOT_ACCESS_MEDIA_ARCHIVE) },
            onChooseDeviceMusic = requestMusic,
            onChooseDeviceMedia = { mediaPermission.request(it) },
        )
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(id = R.string.browse_manage_sources)) },
                windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top),
                colors = adaptiveTopAppBarColors(),
                navigationIcon = { NavigationIcon() },
                actions = {
                    IconButton(
                        onClick = {
                            launchIO {
                                try {
                                    LocalLibrary.rescanAll()
                                } finally {
                                    MediaStoreWatch.resumeAfterManualRefresh()
                                }
                            }
                        },
                        enabled = !scanning && libraryRoots.isNotEmpty(),
                        shapes = IconButtonDefaults.shapes(),
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.library_rescan))
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = paddingValues,
        ) {
            item(key = "hdr-library") {
                BrowseSectionHeader(stringResource(R.string.library))
            }
            items(libraryRoots, key = { "lib-${it.id}" }) { root ->
                BrowseSourceRow(
                    name = root.displayName.safFolderLabel(),
                    details = when {
                        root.treeUri == DEVICE_MUSIC_URI -> stringResource(R.string.source_device_music_name)
                        isMediaStoreRootUri(root.treeUri) -> stringResource(R.string.source_access_device_media)
                        else -> root.treeUri.toUri().displayPath ?: root.treeUri
                    },
                    trailingContent = {
                        LocalRootTrailingActions(
                            root = root,
                            onToggleAccessMode = { toggleRootAccessMode(root) },
                            onDelete = { launchIO { LocalLibrary.removeRoot(root) } },
                        )
                    },
                )
            }
            item(key = "add-library") {
                AddSourceRow(
                    title = stringResource(R.string.library_add_library_source),
                    onClick = { launchAddLocalSource(LIBRARY_ROOT_ROLE_LIBRARY) },
                )
            }

            item(key = "hdr-folder") {
                BrowseSectionHeader(stringResource(R.string.folder))
            }
            items(folderRoots, key = { "fol-${it.id}" }) { root ->
                BrowseSourceRow(
                    name = root.displayName.safFolderLabel(),
                    details = when {
                        root.treeUri == DEVICE_MUSIC_URI -> stringResource(R.string.source_device_music_name)
                        isMediaStoreRootUri(root.treeUri) -> stringResource(R.string.source_access_device_media)
                        else -> root.treeUri.toUri().displayPath ?: root.treeUri
                    },
                    trailingContent = {
                        LocalRootTrailingActions(
                            root = root,
                            onToggleAccessMode = { toggleRootAccessMode(root) },
                            onDelete = { launchIO { LocalLibrary.removeRoot(root) } },
                        )
                    },
                )
            }
            item(key = "add-folder") {
                AddSourceRow(
                    title = stringResource(R.string.library_add_folder_source),
                    onClick = { launchAddLocalSource(LIBRARY_ROOT_ROLE_FOLDER) },
                )
            }

            item(key = "hdr-smb") {
                BrowseSectionHeader(stringResource(R.string.smb_shares))
            }
            items(smbSources, key = { "s-${it.id}" }) { source ->
                BrowseSourceRow(
                    name = source.displayName,
                    details = smbSubtitle(source),
                    trailingContent = {
                        Row {
                            IconButton(
                                onClick = { smbEditor = source.toDuplicateEditorState() },
                                shapes = IconButtonDefaults.shapes(),
                            ) {
                                Icon(
                                    Icons.Default.ContentCopy,
                                    contentDescription = stringResource(R.string.network_duplicate_smb),
                                )
                            }
                            IconButton(
                                onClick = { smbEditor = source.toEditorState() },
                                shapes = IconButtonDefaults.shapes(),
                            ) {
                                Icon(
                                    Icons.Default.Edit,
                                    contentDescription = stringResource(R.string.network_edit_smb),
                                )
                            }
                            IconButton(
                                onClick = { launchIO { SmbRepository.delete(source) } },
                                shapes = IconButtonDefaults.shapes(),
                            ) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = stringResource(R.string.library_remove_root),
                                )
                            }
                        }
                    },
                )
            }
            item(key = "add-smb") {
                AddSourceRow(
                    title = stringResource(R.string.network_add_smb),
                    onClick = { smbEditor = SmbEditorState() },
                )
            }

            item(key = "hdr-webdav") {
                BrowseSectionHeader(stringResource(R.string.webdav))
            }
            items(manualWebDavSources.filterNot { it.isCatalog }, key = { "w-${it.id}" }) { source ->
                ManageWebDavSourceRow(
                    source = source,
                    onDuplicate = { webDavEditor = source.toDuplicateEditorState() },
                    onEdit = { webDavEditor = source.toEditorState() },
                    onDelete = { launchIO { WebDavRepository.delete(source) } },
                )
            }
            item(key = "add-webdav") {
                AddSourceRow(
                    title = stringResource(R.string.webdav_add),
                    onClick = { webDavEditor = WebDavEditorState() },
                )
            }
            item(key = "hdr-catalog") {
                BrowseSectionHeader(stringResource(R.string.network_services))
            }
            items(manualWebDavSources.filter { it.isCatalog }, key = { "w-${it.id}" }) { source ->
                ManageWebDavSourceRow(
                    source = source,
                    enabled = source.id !in disabledServices,
                    onToggleEnabled = { enabled -> launchIO { WebDavRepository.setServiceEnabled(source, enabled) } },
                    onEdit = { webDavEditor = source.toEditorState() },
                    onDelete = { launchIO { WebDavRepository.delete(source) } },
                )
            }
            item(key = "add-catalog") {
                AddSourceRow(
                    title = stringResource(R.string.catalog_add),
                    onClick = { showNetworkSourceChooser = true },
                )
            }

            if (allowCloud) {
                item(key = "hdr-alist") {
                    BrowseSectionHeader(stringResource(R.string.alist))
                }
                item(key = "alist-status") {
                    val statusText = when (val st = alistState) {
                        AlistServerState.Unavailable -> stringResource(R.string.alist_unavailable)
                        AlistServerState.Stopped -> stringResource(R.string.alist_stopped)
                        AlistServerState.Starting -> stringResource(R.string.alist_starting)
                        is AlistServerState.Running -> stringResource(R.string.alist_running, st.port)
                        is AlistServerState.Error -> st.message
                    }
                    val isRunning = alistState is AlistServerState.Running
                    val isStarting = alistState is AlistServerState.Starting
                    val isAvailable = alistState !is AlistServerState.Unavailable
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.alist_server)) },
                        supportingContent = { Text(statusText) },
                        trailingContent = {
                            if (isAvailable) {
                                Row {
                                    if (isRunning) {
                                        IconButton(
                                            onClick = {
                                                launchIO {
                                                    AlistRuntime.reloadStorages().onFailure { err ->
                                                        launch { snackbar(err.message ?: string(R.string.alist_error)) }
                                                    }
                                                }
                                            },
                                            shapes = IconButtonDefaults.shapes(),
                                        ) {
                                            Icon(
                                                Icons.Default.Refresh,
                                                contentDescription = stringResource(R.string.alist_reload),
                                            )
                                        }
                                        IconButton(
                                            onClick = {
                                                launchIO {
                                                    AlistRuntime.stop().onFailure { err ->
                                                        launch { snackbar(err.message ?: string(R.string.alist_error)) }
                                                    }
                                                }
                                            },
                                            shapes = IconButtonDefaults.shapes(),
                                        ) {
                                            Icon(
                                                Icons.Default.Stop,
                                                contentDescription = stringResource(R.string.alist_stop),
                                            )
                                        }
                                    } else {
                                        IconButton(
                                            enabled = !isStarting,
                                            onClick = {
                                                launchIO {
                                                    AlistRuntime.ensureStarted().onFailure { err ->
                                                        launch { snackbar(err.message ?: string(R.string.alist_error)) }
                                                    }
                                                }
                                            },
                                            shapes = IconButtonDefaults.shapes(),
                                        ) {
                                            Icon(
                                                Icons.Default.PlayArrow,
                                                contentDescription = stringResource(R.string.alist_start),
                                            )
                                        }
                                    }
                                }
                            }
                        },
                    )
                }
                items(alistStorages, key = { "alist-${it.id}" }) { storage ->
                    val title = storage.remark.trim().ifBlank { storage.displayLabel }
                    val subtitle = buildString {
                        append(storage.driver)
                        append(" · ")
                        append(storage.mountPath)
                        if (storage.status.isNotBlank()) {
                            append(" · ")
                            append(storage.status)
                        }
                    }
                    ListItem(
                        headlineContent = { Text(title) },
                        supportingContent = { Text(subtitle) },
                        trailingContent = {
                            Row {
                                Switch(
                                    checked = !storage.disabled,
                                    onCheckedChange = { enabled ->
                                        launchIO {
                                            AlistRuntime.setStorageEnabled(storage.id, enabled).onFailure { err ->
                                                launch { snackbar(err.message ?: string(R.string.alist_error)) }
                                            }
                                        }
                                    },
                                )
                                IconButton(
                                    onClick = { alistEditor = AlistEditorState(storage) },
                                    shapes = IconButtonDefaults.shapes(),
                                ) {
                                    Icon(
                                        Icons.Default.Edit,
                                        contentDescription = stringResource(R.string.alist_edit_storage),
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        launchIO {
                                            AlistRuntime.deleteStorage(storage.id).onFailure { err ->
                                                launch { snackbar(err.message ?: string(R.string.alist_error)) }
                                            }
                                        }
                                    },
                                    shapes = IconButtonDefaults.shapes(),
                                ) {
                                    Icon(
                                        Icons.Default.Delete,
                                        contentDescription = stringResource(R.string.library_remove_root),
                                    )
                                }
                            }
                        },
                    )
                }
                if (alistState !is AlistServerState.Unavailable) {
                    item(key = "add-alist") {
                        AddSourceRow(
                            title = stringResource(R.string.alist_add_storage),
                            onClick = { alistEditor = AlistEditorState() },
                        )
                    }
                }
            }
        }
    }

    if (showNetworkSourceChooser) {
        NetworkSourceChooser(
            onDismiss = { showNetworkSourceChooser = false },
            onChooseCatalog = { webDavEditor = it },
        )
    }

    smbEditor?.let { state ->
        SmbEditDialog(
            state = state,
            onDismiss = { smbEditor = null },
            onSave = { saved, password ->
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
            },
            onDelete = { id ->
                launchIO {
                    SmbRepository.load(id)?.let { SmbRepository.delete(it) }
                }
                smbEditor = null
            },
            onTest = { testState, password, messages ->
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
            },
        )
    }

    webDavEditor?.let { state ->
        RemoteSourceEditDialog(
            state = state,
            onDismiss = { webDavEditor = null },
            onSave = { saved, password ->
                launchIO {
                    if (saved.id == 0L) {
                        WebDavRepository.add(
                            displayName = saved.resolvedDisplayName(),
                            baseUrl = saved.baseUrl,
                            pathPrefix = saved.pathPrefix,
                            username = saved.username,
                            alternateServerUrl = saved.alternateServerUrl,
                            mediaServerId = saved.mediaServerId,
                            password = password,
                            easytierHost = saved.easytierHost,
                        )
                    } else {
                        val existing = WebDavRepository.loadStored(saved.id)
                        val addedAsNew = WebDavRepository.update(
                            WebDavSourceEntity(
                                id = saved.id,
                                displayName = saved.resolvedDisplayName(),
                                baseUrl = saved.baseUrl.trim(),
                                easytierHost = saved.easytierHost.trim(),
                                pathPrefix = saved.pathPrefix,
                                username = saved.username,
                                alternateServerUrl = saved.alternateServerUrl,
                                mediaServerId = saved.mediaServerId,
                                addedAt = existing?.addedAt
                                    ?: Clock.System.now().toEpochMilliseconds(),
                                lastOkAt = existing?.lastOkAt,
                                lastError = existing?.lastError,
                            ),
                            password = password,
                        )
                        if (addedAsNew) snackbar(string(R.string.media_server_saved_as_new))
                    }
                }
                webDavEditor = null
            },
            onTest = { testState, password, messages ->
                launch {
                    if (!ensureLocalNetworkPermission()) {
                        messages.showSnackbar(string(R.string.network_test_fail, LocalNetworkPermission.deniedMessage()))
                        return@launch
                    }
                    val entity = WebDavSourceEntity(
                        id = testState.id,
                        displayName = testState.resolvedDisplayName(),
                        baseUrl = testState.baseUrl.trim(),
                        easytierHost = testState.easytierHost.trim(),
                        pathPrefix = testState.pathPrefix,
                        username = testState.username,
                        alternateServerUrl = testState.alternateServerUrl,
                        mediaServerId = testState.mediaServerId,
                        addedAt = 0L,
                    )
                    val result = WebDavClient.testConnection(entity, password)
                    if (result.isSuccess) {
                        if (testState.id != 0L) WebDavRepository.markOk(testState.id)
                        messages.showSnackbar(string(R.string.network_test_ok))
                    } else {
                        val msg = result.exceptionOrNull()?.message ?: "error"
                        if (testState.id != 0L) WebDavRepository.markError(testState.id, msg)
                        messages.showSnackbar(string(R.string.network_test_fail, msg))
                    }
                }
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
private fun LocalRootTrailingActions(
    root: LibraryRootEntity,
    onToggleAccessMode: () -> Unit,
    onDelete: () -> Unit,
) {
    val isDeviceMedia = isMediaStoreRootUri(root.treeUri)
    val mediaMode = root.prefersMediaStore
    Row {
        // Pic = MediaStore only; archive box = file access (images + local archives).
        // Device-media roots have no SAF backup — button shows media icon, disabled.
        IconButton(
            onClick = onToggleAccessMode,
            enabled = !isDeviceMedia,
            shapes = IconButtonDefaults.shapes(),
        ) {
            Icon(
                imageVector = if (mediaMode) Icons.Default.PhotoLibrary else Icons.Default.Inventory2,
                contentDescription = stringResource(
                    if (mediaMode) {
                        R.string.source_access_mode_media
                    } else {
                        R.string.source_access_mode_media_archive
                    },
                ),
            )
        }
        IconButton(
            onClick = onDelete,
            shapes = IconButtonDefaults.shapes(),
        ) {
            Icon(
                Icons.Default.Delete,
                contentDescription = stringResource(R.string.library_remove_root),
            )
        }
    }
}

@Composable
private fun ManageWebDavSourceRow(
    source: WebDavSourceEntity,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onDuplicate: (() -> Unit)? = null,
    enabled: Boolean? = null,
    onToggleEnabled: ((Boolean) -> Unit)? = null,
) {
    BrowseSourceRow(
        name = source.displayName,
        details = webDavSubtitle(source, labelOpds = true),
        leadingContent = if (source.isCatalog) {
            { Icon(source.sourceIcon(), contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
        } else {
            null
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (enabled != null && onToggleEnabled != null) {
                    Switch(
                        checked = enabled,
                        onCheckedChange = onToggleEnabled,
                    )
                }
                if (onDuplicate != null) {
                    IconButton(onClick = onDuplicate, shapes = IconButtonDefaults.shapes()) {
                        Icon(Icons.Default.ContentCopy, contentDescription = stringResource(R.string.network_duplicate_smb))
                    }
                }
                IconButton(onClick = onEdit, shapes = IconButtonDefaults.shapes()) {
                    Icon(Icons.Default.Edit, contentDescription = stringResource(R.string.webdav_edit))
                }
                IconButton(onClick = onDelete, shapes = IconButtonDefaults.shapes()) {
                    Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.library_remove_root))
                }
            }
        },
    )
}

@Composable
private fun AddSourceRow(title: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = {
            Text(
                text = title,
                color = MaterialTheme.colorScheme.primary,
            )
        },
        leadingContent = {
            Icon(
                Icons.Default.Add,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        modifier = Modifier.clickable(onClick = onClick),
    )
}
