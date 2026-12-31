package com.hippo.ehviewer.ui.screen

import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PermMedia
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import com.ehviewer.core.database.model.LIBRARY_ROOT_ROLE_FOLDER
import com.ehviewer.core.database.model.LIBRARY_ROOT_ROLE_LIBRARY
import com.ehviewer.core.i18n.R
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.library.MediaPermissions
import com.hippo.ehviewer.library.MediaStoreWatch
import com.hippo.ehviewer.ui.theme.DarkSwitchTheme
import com.hippo.ehviewer.ui.theme.ThemeSelectorRequest
import com.hippo.ehviewer.webdav.MediaServer
import com.hippo.ehviewer.webdav.OPDS_MARKER

/**
 * Access method when adding a library / folder source:
 * - Folder picker (media): SAF tree, listed through MediaStore
 * - Folder picker (files): SAF tree, direct file access including archives
 * - Device media via [READ_MEDIA_IMAGES] / [READ_MEDIA_VIDEO] (Aves-style)
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocalSourceAccessDialog(
    role: Int,
    onDismiss: () -> Unit,
    onChooseFolderMedia: (role: Int) -> Unit,
    onChooseFolderFiles: (role: Int) -> Unit,
    onChooseDeviceMedia: (role: Int) -> Unit,
    onChooseDeviceMusic: (role: Int) -> Unit,
) {
    val isLibrary = role == LIBRARY_ROOT_ROLE_LIBRARY
    var browseOnly by rememberSaveable(role) { mutableStateOf(false) }
    val selectedRole = if (browseOnly) LIBRARY_ROOT_ROLE_FOLDER else role
    // Custom layout: one padding column so title aligns with option cards (default
    // AlertDialog title/text slots use different horizontal insets).
    BasicAlertDialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 3.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 16.dp),
            ) {
                Text(
                    text = stringResource(
                        if (isLibrary) {
                            R.string.library_add_library_source
                        } else {
                            R.string.library_add_folder_source
                        },
                    ),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                )
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .fillMaxWidth()
                        .padding(top = 10.dp),
                ) {
                    SourceAccessOption(
                        icon = Icons.Default.PermMedia,
                        title = stringResource(R.string.source_access_device_media),
                        summary = stringResource(R.string.source_access_device_media_summary),
                        onClick = {
                            onDismiss()
                            onChooseDeviceMedia(selectedRole)
                        },
                    )
                    SourceAccessOption(
                        icon = Icons.Default.MusicNote,
                        title = stringResource(R.string.source_device_music_name),
                        summary = stringResource(R.string.source_access_device_music_summary),
                        onClick = {
                            onDismiss()
                            onChooseDeviceMusic(selectedRole)
                        },
                    )
                    SourceAccessOption(
                        icon = Icons.Default.FolderOpen,
                        title = stringResource(R.string.source_access_folder_media),
                        summary = stringResource(R.string.source_access_folder_media_summary),
                        onClick = {
                            onDismiss()
                            onChooseFolderMedia(selectedRole)
                        },
                    )
                    SourceAccessOption(
                        icon = Icons.Default.Inventory2,
                        title = stringResource(R.string.source_access_folder_files),
                        summary = stringResource(R.string.source_access_folder_files_summary),
                        onClick = {
                            onDismiss()
                            onChooseFolderFiles(selectedRole)
                        },
                    )
                    if (isLibrary) {
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .clickable { browseOnly = !browseOnly }
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                stringResource(R.string.source_add_browse_only),
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            DarkSwitchTheme {
                                Switch(checked = browseOnly, onCheckedChange = { browseOnly = it })
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(android.R.string.cancel))
                    }
                }
            }
        }
    }
}

/** Library empty-state entry point for every media source type. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddMediaSourceDialog(
    onDismiss: () -> Unit,
    onChooseDeviceMedia: () -> Unit,
    onChooseDeviceMusic: () -> Unit,
    onChooseSmb: () -> Unit,
    onChooseWebDav: () -> Unit,
    onChooseCatalog: () -> Unit,
    onChooseAlist: () -> Unit,
    onChooseFolderMedia: () -> Unit,
    onChooseFolderFiles: () -> Unit,
    onImportBackup: () -> Unit,
) {
    val maxHeight = (LocalConfiguration.current.screenHeightDp - 48).coerceAtLeast(240).dp
    BasicAlertDialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth().heightIn(max = maxHeight),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 3.dp,
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 16.dp),
            ) {
                Text(
                    text = stringResource(R.string.add_media_source),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                )
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                ) {
                    SourceAccessOption(
                        icon = Icons.Default.Lan,
                        title = stringResource(R.string.network_add_smb),
                        onClick = {
                            onDismiss()
                            onChooseSmb()
                        },
                    )
                    SourceAccessOption(
                        icon = Icons.Default.Cloud,
                        title = stringResource(R.string.webdav_add),
                        onClick = {
                            onDismiss()
                            onChooseWebDav()
                        },
                    )
                    SourceAccessOption(
                        icon = OpdsSourceIcon,
                        title = stringResource(R.string.catalog_add),
                        onClick = {
                            onDismiss()
                            onChooseCatalog()
                        },
                    )
                    if (com.hippo.ehviewer.Settings.pluginsEnabled.collectAsState().value) {
                        SourceAccessOption(
                            icon = ImageVector.vectorResource(com.hippo.ehviewer.R.drawable.ic_openlist),
                            title = stringResource(R.string.alist_add_storage),
                            onClick = {
                                onDismiss()
                                onChooseAlist()
                            },
                        )
                    }
                    SourceAccessOption(
                        icon = Icons.Default.PermMedia,
                        title = stringResource(R.string.add_device_media),
                        summary = stringResource(R.string.source_access_device_media_summary),
                        onClick = {
                            onDismiss()
                            onChooseDeviceMedia()
                        },
                    )
                    SourceAccessOption(
                        icon = Icons.Default.MusicNote,
                        title = stringResource(R.string.add_device_music),
                        summary = stringResource(R.string.source_access_device_music_summary),
                        onClick = {
                            onDismiss()
                            onChooseDeviceMusic()
                        },
                    )
                    SourceAccessOption(
                        icon = Icons.Default.FolderOpen,
                        title = stringResource(R.string.source_access_folder_media),
                        summary = stringResource(R.string.source_access_folder_media_summary),
                        onClick = {
                            onDismiss()
                            onChooseFolderMedia()
                        },
                    )
                    SourceAccessOption(
                        icon = Icons.Default.Inventory2,
                        title = stringResource(R.string.source_access_folder_files),
                        summary = stringResource(R.string.source_access_folder_files_summary),
                        onClick = {
                            onDismiss()
                            onChooseFolderFiles()
                        },
                    )
                    SourceAccessOption(
                        icon = Icons.Default.FileDownload,
                        title = stringResource(R.string.import_backup),
                        onClick = {
                            onDismiss()
                            onImportBackup()
                        },
                    )
                    SourceAccessOption(
                        icon = Icons.Default.Palette,
                        title = stringResource(R.string.theme_selector),
                        onClick = {
                            onDismiss()
                            ThemeSelectorRequest.open = true
                        },
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(android.R.string.cancel))
                    }
                }
            }
        }
    }
}

@Composable
internal fun NetworkSourceChooser(
    onDismiss: () -> Unit,
    onChooseCatalog: (WebDavEditorState) -> Unit,
    onChooseSmb: (() -> Unit)? = null,
    onChooseWebDav: (() -> Unit)? = null,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.network_add_source)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onChooseSmb != null) {
                    SourceAccessOption(Icons.Default.Lan, stringResource(R.string.network_add_smb)) {
                        onDismiss()
                        onChooseSmb()
                    }
                }
                if (onChooseWebDav != null) {
                    SourceAccessOption(Icons.Default.Cloud, stringResource(R.string.webdav_add)) {
                        onDismiss()
                        onChooseWebDav()
                    }
                }
                SourceAccessOption(OpdsSourceIcon, stringResource(R.string.opds_add)) {
                    onDismiss()
                    onChooseCatalog(WebDavEditorState(baseUrl = OPDS_MARKER))
                }
                SourceAccessOption(PlexSourceIcon, stringResource(R.string.plex_add)) {
                    onDismiss()
                    onChooseCatalog(WebDavEditorState(baseUrl = MediaServer.Plex.marker))
                }
                SourceAccessOption(JellyfinSourceIcon, stringResource(R.string.jellyfin_add)) {
                    onDismiss()
                    onChooseCatalog(WebDavEditorState(baseUrl = MediaServer.Jellyfin.marker))
                }
                SourceAccessOption(EmbySourceIcon, stringResource(R.string.emby_add)) {
                    onDismiss()
                    onChooseCatalog(WebDavEditorState(baseUrl = MediaServer.Emby.marker))
                }
                SourceAccessOption(NavidromeSourceIcon, stringResource(R.string.navidrome_add)) {
                    onDismiss()
                    onChooseCatalog(WebDavEditorState(baseUrl = MediaServer.Navidrome.marker))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}

@Composable
internal fun SourceAccessOption(
    icon: ImageVector,
    title: String,
    summary: String? = null,
    iconBackground: Boolean = true,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(onClick = onClick),
        shape = shape,
        // Slightly different from dialog surface so options read as cards.
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        tonalElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (iconBackground) {
                Surface(
                    modifier = Modifier.size(36.dp),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        modifier = Modifier.padding(7.dp),
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(36.dp).padding(7.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (summary != null) {
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
    }
}

/** The SAF grant still permits folder access if any media permission is declined. */
@Composable
internal fun rememberMediaFolderRequest(openPicker: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (MediaPermissions.hasMediaAccess(context)) MediaStoreWatch.start(context)
        openPicker()
    }
    return {
        val permissions = buildSet {
            if (!MediaPermissions.hasCompleteMediaAccess(context)) addAll(MediaPermissions.required)
            if (!MediaPermissions.hasAudioAccess(context)) add(MediaPermissions.audioPermission)
        }
        if (permissions.isEmpty()) openPicker() else launcher.launch(permissions.toTypedArray())
    }
}

/**
 * Permission launcher for device-media access. [onGranted] runs after permission is OK
 * (caller should call LocalLibrary.addMediaStoreRoot on IO).
 */
@Composable
fun rememberMediaPermissionLauncher(
    onGranted: (role: Int) -> Unit,
    onDenied: () -> Unit,
): MediaPermissionLauncher {
    val context = LocalContext.current
    var pendingRole by rememberSaveable { mutableIntStateOf(LIBRARY_ROOT_ROLE_LIBRARY) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        val granted = result.values.any { it } || MediaPermissions.hasMediaAccess(context)
        if (granted) {
            MediaStoreWatch.start(context)
            onGranted(pendingRole)
        } else {
            onDenied()
        }
    }
    return remember(launcher, onGranted, onDenied, context) {
        MediaPermissionLauncher(
            launcher = launcher,
            setPendingRole = { pendingRole = it },
            // Re-prompt when only images were granted (pre-video) so video is requested.
            hasAccess = { MediaPermissions.hasCompleteMediaAccess(context) },
            onAlreadyGranted = onGranted,
        )
    }
}

class MediaPermissionLauncher(
    private val launcher: ManagedActivityResultLauncher<Array<String>, Map<String, @JvmSuppressWildcards Boolean>>,
    private val setPendingRole: (Int) -> Unit,
    private val hasAccess: () -> Boolean,
    private val onAlreadyGranted: (role: Int) -> Unit,
) {
    fun request(role: Int) {
        setPendingRole(role)
        if (hasAccess()) {
            onAlreadyGranted(role)
        } else {
            launcher.launch(MediaPermissions.required)
        }
    }
}

@Composable
internal fun rememberDeviceMusicRequest(onGranted: (Int) -> Unit, onDenied: () -> Unit): (Int) -> Unit {
    val context = LocalContext.current
    var role by rememberSaveable { mutableIntStateOf(LIBRARY_ROOT_ROLE_LIBRARY) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) onGranted(role) else onDenied()
    }
    return { requestedRole ->
        role = requestedRole
        if (MediaPermissions.hasAudioAccess(context)) onGranted(role) else launcher.launch(MediaPermissions.audioPermission)
    }
}
