package com.hippo.ehviewer.ui.screen

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import com.ehviewer.core.database.model.LIBRARY_ROOT_ACCESS_MEDIA
import com.ehviewer.core.database.model.LIBRARY_ROOT_ACCESS_MEDIA_ARCHIVE
import com.ehviewer.core.database.model.LIBRARY_ROOT_ROLE_LIBRARY
import com.ehviewer.core.database.model.SmbSourceEntity
import com.ehviewer.core.database.model.WebDavSourceEntity
import com.ehviewer.core.files.isDirectory
import com.ehviewer.core.files.toOkioPath
import com.ehviewer.core.i18n.R
import com.ehviewer.core.util.launch
import com.ehviewer.core.util.launchIO
import com.ehviewer.core.util.logcat
import com.ehviewer.core.util.withUIContext
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.library.AddRootResult
import com.hippo.ehviewer.library.BrowseFavorites
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.LocalLibrary
import com.hippo.ehviewer.library.displayNameForTreeUri
import com.hippo.ehviewer.library.persistLibraryTreePermission
import com.hippo.ehviewer.smb.SmbGateway
import com.hippo.ehviewer.smb.SmbRepository
import com.hippo.ehviewer.ui.MainActivity
import com.hippo.ehviewer.ui.settings.PluginConsent
import com.hippo.ehviewer.ui.settings.pluginAction
import com.hippo.ehviewer.ui.settings.rememberBackupImport
import com.hippo.ehviewer.util.LocalNetworkPermission
import com.hippo.ehviewer.util.ensureLocalNetworkPermission
import com.hippo.ehviewer.webdav.WebDavClient
import com.hippo.ehviewer.webdav.WebDavRepository
import kotlinx.coroutines.CoroutineScope
import moe.tarsin.snackbar
import moe.tarsin.string

/** Owns the launchers and editors used by the Library add-source dialog. */
@Composable
context(_: MainActivity, _: SnackbarHostState, _: CoroutineScope)
fun LibraryAddMediaSourceFlow(showDialog: Boolean, onDismiss: () -> Unit, onMusicAdded: () -> Unit) {
    val context = LocalContext.current
    val alreadyAdded = stringResource(R.string.library_root_already_added)
    val cannotGetLocation = stringResource(R.string.settings_download_cant_get_download_location)
    val permissionDenied = stringResource(R.string.source_media_permission_denied)
    val deviceMusicName = stringResource(R.string.source_device_music_name)
    val deviceMediaName = stringResource(R.string.source_device_media_name)
    var pendingSafAccessMode by rememberSaveable { mutableIntStateOf(LIBRARY_ROOT_ACCESS_MEDIA) }
    var mediaDenied by remember { mutableStateOf(false) }
    var smbEditor by remember { mutableStateOf<SmbEditorState?>(null) }
    var webDavEditor by remember { mutableStateOf<WebDavEditorState?>(null) }
    var alistEditor by remember { mutableStateOf<AlistEditorState?>(null) }
    val addCloud = pluginAction(PluginConsent.OpenList) { alistEditor = AlistEditorState() }
    var showNetworkSourceChooser by remember { mutableStateOf(false) }

    LaunchedEffect(mediaDenied) {
        if (mediaDenied) {
            try {
                snackbar(permissionDenied)
            } finally {
                mediaDenied = false
            }
        }
    }

    fun addDeviceSource(role: Int, music: Boolean = false) {
        launchIO {
            val name = if (music) deviceMusicName else deviceMediaName
            val id = when (val res = LocalLibrary.addMediaStoreRoot(name, role, music)) {
                is AddRootResult.Created -> res.id
                is AddRootResult.UpgradedToLibrary -> res.id
                is AddRootResult.AlreadyExists -> {
                    launch { snackbar(alreadyAdded) }
                    return@launchIO
                }
            }
            BrowseFavorites.addLocal(id)
            if (Settings.saveHistory.value) LocalHistory.recordLocalBrowseFolder(id, "", name)
            if (music) withUIContext { onMusicAdded() }
        }
    }

    val requestMusic = rememberDeviceMusicRequest(
        onGranted = { addDeviceSource(it, music = true) },
        onDenied = { mediaDenied = true },
    )

    val pickRoot = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
        treeUri ?: return@rememberLauncherForActivityResult
        val accessMode = pendingSafAccessMode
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
                val id = when (val res = LocalLibrary.addRoot(treeUri.toString(), name, LIBRARY_ROOT_ROLE_LIBRARY, accessMode)) {
                    is AddRootResult.Created -> res.id
                    is AddRootResult.UpgradedToLibrary -> res.id
                    is AddRootResult.AlreadyExists -> {
                        launch { snackbar(alreadyAdded) }
                        return@runCatching
                    }
                }
                BrowseFavorites.addLocal(id)
                if (Settings.saveHistory.value) LocalHistory.recordLocalBrowseFolder(id, "", name)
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
    fun launchFolderPicker(accessMode: Int) {
        pendingSafAccessMode = accessMode
        if (accessMode == LIBRARY_ROOT_ACCESS_MEDIA) requestFolderMedia() else openSafPicker()
    }

    val importBackup = rememberBackupImport()
    if (showDialog) {
        AddMediaSourceDialog(
            onImportBackup = importBackup,
            onDismiss = onDismiss,
            onChooseSmb = { smbEditor = SmbEditorState() },
            onChooseWebDav = { webDavEditor = WebDavEditorState() },
            onChooseCatalog = { showNetworkSourceChooser = true },
            onChooseAlist = addCloud,
            onChooseDeviceMusic = { requestMusic(LIBRARY_ROOT_ROLE_LIBRARY) },
            onChooseDeviceMedia = { mediaPermission.request(LIBRARY_ROOT_ROLE_LIBRARY) },
            onChooseFolderMedia = { launchFolderPicker(LIBRARY_ROOT_ACCESS_MEDIA) },
            onChooseFolderFiles = { launchFolderPicker(LIBRARY_ROOT_ACCESS_MEDIA_ARCHIVE) },
        )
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
                val displayName = saved.resolvedDisplayName()
                launchIO {
                    val id = SmbRepository.add(
                        displayName = displayName,
                        host = saved.host,
                        port = saved.port.toIntOrNull() ?: 445,
                        share = share,
                        pathPrefix = pathPrefix,
                        username = saved.username,
                        domain = saved.domain,
                        password = password,
                        easytierHost = saved.easytierHost,
                    )
                    BrowseFavorites.addSmb(id)
                    if (Settings.saveHistory.value) LocalHistory.recordSmbBrowseFolder(id, "", displayName)
                }
                smbEditor = null
            },
            onDelete = { smbEditor = null },
            onTest = { testState, password, messages -> testSmbSource(testState, password, messages) },
        )
    }

    webDavEditor?.let { state ->
        RemoteSourceEditDialog(
            state = state,
            onDismiss = { webDavEditor = null },
            onSave = { saved, password ->
                val displayName = saved.resolvedDisplayName()
                launchIO {
                    val id = WebDavRepository.add(
                        displayName = displayName,
                        baseUrl = saved.baseUrl,
                        pathPrefix = saved.pathPrefix,
                        username = saved.username,
                        alternateServerUrl = saved.alternateServerUrl,
                        mediaServerId = saved.mediaServerId,
                        password = password,
                        easytierHost = saved.easytierHost,
                    )
                    BrowseFavorites.addWebDav(id)
                    if (Settings.saveHistory.value) LocalHistory.recordWebDavBrowseFolder(id, "", displayName)
                }
                webDavEditor = null
            },
            onTest = { testState, password, messages -> testWebDavSource(testState, password, messages) },
        )
    }

    alistEditor?.let { state ->
        AlistStorageEditDialog(
            state = state,
            onDismiss = { alistEditor = null },
            onSaved = { storageId ->
                launchIO {
                    WebDavRepository.loadAlist(storageId)?.let { BrowseFavorites.addWebDav(it.id) }
                }
                alistEditor = null
            },
        )
    }
}

context(_: MainActivity, _: CoroutineScope)
private fun testSmbSource(state: SmbEditorState, password: String, messages: SnackbarHostState) {
    val (share, pathPrefix) = state.resolvedShareAndPath()
    launch {
        if (!ensureLocalNetworkPermission()) {
            messages.showSnackbar(string(R.string.network_test_fail, LocalNetworkPermission.deniedMessage()))
            return@launch
        }
        val entity = SmbSourceEntity(
            id = state.id, displayName = state.resolvedDisplayName(), host = state.host.trim(),
            easytierHost = state.easytierHost.trim(),
            port = state.port.toIntOrNull() ?: 445, share = share, pathPrefix = pathPrefix,
            username = state.username, domain = state.domain, addedAt = 0L,
        )
        val result = SmbGateway.testConnection(entity, password)
        if (result.isSuccess) {
            messages.showSnackbar(string(R.string.network_test_ok))
        } else {
            messages.showSnackbar(string(R.string.network_test_fail, result.exceptionOrNull()?.message ?: "error"))
        }
    }
}

context(_: MainActivity, _: CoroutineScope)
internal fun testWebDavSource(state: WebDavEditorState, password: String, messages: SnackbarHostState) {
    launch {
        if (!ensureLocalNetworkPermission()) {
            messages.showSnackbar(string(R.string.network_test_fail, LocalNetworkPermission.deniedMessage()))
            return@launch
        }
        val entity = WebDavSourceEntity(
            id = state.id,
            displayName = state.resolvedDisplayName(),
            baseUrl = state.baseUrl.trim(),
            easytierHost = state.easytierHost.trim(),
            pathPrefix = state.pathPrefix,
            username = state.username,
            alternateServerUrl = state.alternateServerUrl,
            mediaServerId = state.mediaServerId,
            addedAt = 0L,
        )
        val result = WebDavClient.testConnection(entity, password)
        if (result.isSuccess) {
            messages.showSnackbar(string(R.string.network_test_ok))
        } else {
            messages.showSnackbar(string(R.string.network_test_fail, result.exceptionOrNull()?.message ?: "error"))
        }
    }
}
