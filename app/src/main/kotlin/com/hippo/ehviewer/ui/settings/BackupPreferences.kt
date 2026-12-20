package com.hippo.ehviewer.ui.settings

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.FileProvider
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.ehviewer.core.i18n.R as Strings
import com.ehviewer.core.ui.util.rememberInVM
import com.ehviewer.core.util.isAtLeastT
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.R
import com.hippo.ehviewer.backup.PortableBackup
import com.hippo.ehviewer.library.DEVICE_MUSIC_URI
import com.hippo.ehviewer.library.LocalLibrary
import com.hippo.ehviewer.library.MediaPermissions
import com.hippo.ehviewer.library.MediaStoreWatch
import com.hippo.ehviewer.library.isMediaStoreRootUri
import com.hippo.ehviewer.ui.OpenFileExternally
import com.hippo.ehviewer.ui.main.BrowseSaveAs
import com.hippo.ehviewer.ui.main.HttpShare
import com.hippo.ehviewer.ui.main.HttpShareItem
import com.hippo.ehviewer.ui.main.awaitHttpShareQr
import com.hippo.ehviewer.ui.main.encodeQrBitmap
import com.hippo.ehviewer.ui.screen.MusicLibrarySession
import com.hippo.ehviewer.ui.tools.LocalGlobalDialogState
import com.hippo.ehviewer.util.ReadableTime
import com.hippo.ehviewer.util.copyTextToClipboard
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun Context.backupLabel(item: String) = when (item) {
    "sources" -> getString(R.string.backup_sources)
    "settings" -> getString(Strings.string.settings)
    "history" -> getString(R.string.backup_records)
    "easytier" -> "EasyTier"
    "alist" -> "AList"
    else -> "OpenList"
}

@Composable
private fun BackupItems(available: Set<String>, selected: Set<String>, update: (Set<String>) -> Unit) {
    val context = LocalContext.current
    if ("openlist" in available) Text(stringResource(R.string.backup_openlist_warning))
    available.forEach { item ->
        val checked = item in selected
        val label = context.backupLabel(item)
        ListItem(
            modifier = Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox) {
                update(if (it) selected + item else selected - item)
            },
            headlineContent = { Text(label) },
            leadingContent = { Checkbox(checked, onCheckedChange = null) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
}

private fun Context.backupError(e: Exception) = getString(
    when (e) {
        is PortableBackup.HistoryExportFailed -> R.string.backup_history_export_failed
        is PortableBackup.UnsupportedCloudDatabase -> R.string.backup_cloud_incompatible
        is PortableBackup.ExistingCloudDatabase -> R.string.backup_cloud_exists
        is PortableBackup.SourceConflict -> R.string.backup_source_conflict
        else -> R.string.backup_failed
    },
)

@Composable
private fun rememberBackupTask(showProgress: Boolean = true): (suspend () -> String?) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    fun runTask(task: suspend () -> String?) {
        busy = true
        scope.launch {
            try {
                message = task()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat("PortableBackup", e)
                message = context.backupError(e)
            } finally {
                busy = false
            }
        }
    }
    if (busy && showProgress) AlertDialog(onDismissRequest = {}, confirmButton = {}, text = { CircularProgressIndicator() })
    message?.let {
        AlertDialog(onDismissRequest = { message = null }, text = { Text(it, Modifier.verticalScroll(rememberScrollState())) }, confirmButton = {
            TextButton(onClick = { message = null }) { Text(stringResource(android.R.string.ok)) }
        })
    }
    return ::runTask
}

@Composable
internal fun rememberBackupImport(): () -> Unit {
    var selection by remember { mutableStateOf<CompletableDeferred<Set<String>>?>(null) }
    var available by remember { mutableStateOf(emptySet<String>()) }
    val runTask = rememberBackupTask(showProgress = selection == null)
    val context = LocalContext.current
    var pendingRoots by rememberSaveable { mutableStateOf(longArrayOf()) }
    fun scanImportedRoots() {
        val ids = pendingRoots
        pendingRoots = longArrayOf()
        if (ids.isEmpty()) return
        val media = MediaPermissions.hasMediaAccess(context)
        val audio = MediaPermissions.hasAudioAccess(context)
        if (media || audio) MediaStoreWatch.start(context)
        ProcessLifecycleOwner.get().lifecycleScope.launch(Dispatchers.IO) {
            val roots = LocalLibrary.listRoots()
            val imported = roots.filter { it.id in ids && it.isLibraryRole }
            if (imported.any { !isMediaStoreRootUri(it.treeUri) || (it.treeUri == DEVICE_MUSIC_URI && audio) }) {
                withContext(Dispatchers.Main) { MusicLibrarySession.rescanAfterImport(roots) }
            }
            for (root in imported) {
                if (root.treeUri == DEVICE_MUSIC_URI || (!media && isMediaStoreRootUri(root.treeUri))) continue
                runCatching { LocalLibrary.scanRoot(root.id) }.onFailure { logcat("BackupImport", it) }
            }
        }
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        scanImportedRoots()
    }
    var incoming by remember { mutableStateOf<Uri?>(null) }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri -> incoming = uri }
    val importTitle = stringResource(Strings.string.settings_advanced_import_data)
    val cancel = stringResource(android.R.string.cancel)
    val secure = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)
    selection?.let { request ->
        var selected by remember(request) { mutableStateOf(available) }
        AlertDialog(
            properties = secure,
            onDismissRequest = { request.complete(emptySet()) },
            title = { Text(importTitle) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.backup_select))
                    BackupItems(available, selected) { selected = it }
                }
            },
            confirmButton = {
                TextButton(enabled = selected.isNotEmpty(), onClick = { request.complete(selected) }) { Text(importTitle) }
            },
            dismissButton = { TextButton(onClick = { request.complete(emptySet()) }) { Text(cancel) } },
        )
    }
    incoming?.let { uri ->
        var input by remember(uri) { mutableStateOf("") }
        AlertDialog(
            properties = secure,
            onDismissRequest = { incoming = null },
            title = { Text(importTitle) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.backup_restore_notice))
                    OutlinedTextField(input, { input = it.trim() }, label = { Text(stringResource(R.string.backup_key)) }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(enabled = input.isNotEmpty(), onClick = {
                    incoming = null
                    runTask {
                        val result = PortableBackup.restore(uri, input) { parts ->
                            available = parts
                            val request = CompletableDeferred<Set<String>>()
                            selection = request
                            try {
                                request.await()
                            } finally {
                                selection = null
                            }
                        } ?: return@runTask null
                        val roots = result.roots
                        val mediaFolder = roots.any { it.prefersMediaStore && !isMediaStoreRootUri(it.treeUri) }
                        val visual = mediaFolder || roots.any { isMediaStoreRootUri(it.treeUri) && it.treeUri != DEVICE_MUSIC_URI }
                        val audio = mediaFolder || roots.any { it.treeUri == DEVICE_MUSIC_URI }
                        val missing = buildSet {
                            if (visual && !MediaPermissions.hasCompleteMediaAccess(context)) addAll(MediaPermissions.required)
                            if (audio && !MediaPermissions.hasAudioAccess(context)) add(MediaPermissions.audioPermission)
                        }
                        pendingRoots = roots.filter { it.isLibraryRole }.map { it.id }.toLongArray()
                        if (missing.isNotEmpty()) permissions.launch(missing.toTypedArray()) else scanImportedRoots()
                        buildList {
                            if (result.failures.isEmpty()) {
                                add(context.getString(R.string.backup_done))
                            } else {
                                if (result.succeeded > 0) add(context.getString(R.string.backup_partial, result.succeeded))
                                result.failures.forEach { (item, error) ->
                                    add(context.backupLabel(item) + "\n" + context.backupError(error))
                                }
                            }
                            if (result.skippedHistory > 0) add(context.getString(R.string.backup_history_skipped, result.skippedHistory))
                        }.joinToString("\n\n")
                    }
                }) { Text(stringResource(android.R.string.ok)) }
            },
            dismissButton = { TextButton(onClick = { incoming = null }) { Text(cancel) } },
        )
    }
    return { restore.launch("*/*") }
}

private const val BACKUP_MIME = "application/octet-stream"

@Composable
internal fun BackupPreferences() {
    val context = LocalContext.current
    val dialogs = LocalGlobalDialogState.current
    var shareHttp by rememberSaveable { mutableStateOf(false) }
    var shareDirect by rememberSaveable { mutableStateOf(false) }
    var qr by rememberInVM { mutableStateOf<HttpShareItem?>(null) }
    val runTask = rememberBackupTask()
    val restore = rememberBackupImport()
    var choosing by remember { mutableStateOf(false) }
    var selected by rememberInVM { mutableStateOf(emptySet<String>()) }
    var available by remember { mutableStateOf(emptySet<String>()) }
    var key by rememberInVM { mutableStateOf<String?>(null) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(BACKUP_MIME)) { uri ->
        if (uri != null) {
            runTask {
                key = PortableBackup.export(uri, selected)
                try {
                    BrowseSaveAs.sendShareUri(context, uri, "LocalViewer.lvbackup", BACKUP_MIME)
                } catch (_: Exception) {
                    Toast.makeText(context, Strings.string.error_cant_find_activity, Toast.LENGTH_SHORT).show()
                }
                null
            }
        }
    }
    val exportTitle = stringResource(Strings.string.settings_advanced_export_data)
    val importTitle = stringResource(Strings.string.settings_advanced_import_data)
    val cancel = stringResource(android.R.string.cancel)
    val secure = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)
    Preference(exportTitle, stringResource(R.string.backup_export_summary)) {
        runTask {
            available = withContext(Dispatchers.IO) { PortableBackup.available() }
            selected = available
            choosing = true
            null
        }
    }
    Preference(importTitle, stringResource(R.string.backup_import_summary)) { restore() }
    if (choosing) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text(exportTitle) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.backup_warning))
                    BackupItems(available, selected) { selected = it }
                    ListItem(
                        modifier = Modifier.fillMaxWidth().toggleable(shareHttp, role = Role.Switch) {
                            shareHttp = it
                            if (it) shareDirect = false
                        },
                        headlineContent = { Text(stringResource(Strings.string.browse_share_via_http)) },
                        trailingContent = { Switch(shareHttp, onCheckedChange = null) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                    ListItem(
                        modifier = Modifier.fillMaxWidth().toggleable(shareDirect, role = Role.Switch) {
                            shareDirect = it
                            if (it) shareHttp = false
                        },
                        headlineContent = { Text(stringResource(R.string.backup_share_direct)) },
                        trailingContent = { Switch(shareDirect, onCheckedChange = null) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                }
            },
            confirmButton = {
                TextButton(enabled = selected.isNotEmpty(), onClick = {
                    choosing = false
                    val name = "LocalViewer-" + ReadableTime.getFilenamableTime() + ".lvbackup"
                    val viaHttp = shareHttp
                    if (viaHttp || shareDirect) {
                        val parts = selected
                        runTask {
                            val file = withContext(Dispatchers.IO) {
                                File.createTempFile("backup-", ".lvbackup", context.cacheDir)
                            }
                            try {
                                val secret = PortableBackup.export(Uri.fromFile(file), parts)
                                val cleanupScope = ProcessLifecycleOwner.get().lifecycleScope
                                if (viaHttp) {
                                    val share = try {
                                        HttpShare.startSelection(context, name, "share-backup:${file.absolutePath}") { listing ->
                                            listing.addFile(name, network = false) { uniqueName ->
                                                OpenFileExternally.localFileEntry(file.absolutePath, uniqueName, BACKUP_MIME)
                                            }
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        logcat("PortableBackup", e)
                                        file.delete()
                                        return@runTask context.getString(Strings.string.browse_http_share_failed)
                                    }
                                    // The link stays active after the QR dialog closes, including after token rotation.
                                    cleanupScope.launch(Dispatchers.IO) {
                                        HttpShare.items.first { items -> items.none { it.dirKey == share.dirKey } }
                                        file.delete()
                                    }
                                    qr = share
                                } else {
                                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file, name)
                                    BrowseSaveAs.sendShareUri(context, uri, name, BACKUP_MIME)
                                    cleanupScope.launch(Dispatchers.IO) {
                                        delay(10 * 60 * 1000L)
                                        file.delete()
                                    }
                                }
                                key = secret
                            } catch (e: Exception) {
                                file.delete()
                                throw e
                            }
                            null
                        }
                    } else {
                        export.launch(name)
                    }
                }) { Text(exportTitle) }
            },
            dismissButton = { TextButton(onClick = { choosing = false }) { Text(cancel) } },
        )
    }
    val item = qr
    if (item != null) {
        LaunchedEffect(item) {
            with(context) { with(dialogs) { awaitHttpShareQr(item) } }
            qr = null
        }
        return
    }
    key?.let { secret ->
        var showQr by remember(secret) { mutableStateOf(false) }
        AlertDialog(
            properties = secure,
            onDismissRequest = {},
            title = { Text(stringResource(R.string.backup_key)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(stringResource(R.string.backup_save_key))
                    if (showQr) {
                        Image(
                            bitmap = remember(secret) { encodeQrBitmap(secret).asImageBitmap() },
                            contentDescription = stringResource(R.string.backup_qr_code),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        Text(
                            secret,
                            Modifier.fillMaxWidth().clickable(onClickLabel = stringResource(android.R.string.copy)) {
                                copyTextToClipboard(secret, isSensitive = true)
                                if (!isAtLeastT) Toast.makeText(context, Strings.string.copied_to_clipboard, Toast.LENGTH_SHORT).show()
                            },
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showQr = !showQr }) {
                    Text(stringResource(if (showQr) R.string.backup_key else R.string.backup_qr_code))
                }
            },
            confirmButton = { TextButton(onClick = { key = null }) { Text(stringResource(R.string.backup_saved)) } },
        )
    }
}
