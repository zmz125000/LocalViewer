package com.hippo.ehviewer.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.ehviewer.core.files.toOkioPath
import com.ehviewer.core.i18n.R as Strings
import com.ehviewer.core.ui.util.rememberInVM
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.R
import com.hippo.ehviewer.backup.PortableBackup
import com.hippo.ehviewer.util.ReadableTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
private fun rememberBackupTask(): (suspend () -> Int?) -> Unit {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<Int?>(null) }
    fun runTask(task: suspend () -> Int?) {
        busy = true
        scope.launch {
            try {
                message = task()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = when (e) {
                    is PortableBackup.UnsupportedCloudDatabase -> R.string.backup_cloud_incompatible
                    is PortableBackup.ExistingCloudDatabase -> R.string.backup_cloud_exists
                    is PortableBackup.SourceConflict -> R.string.backup_source_conflict
                    else -> R.string.backup_failed
                }
            } finally {
                busy = false
            }
        }
    }
    if (busy) AlertDialog(onDismissRequest = {}, confirmButton = {}, text = { CircularProgressIndicator() })
    message?.let {
        AlertDialog(onDismissRequest = { message = null }, text = { Text(stringResource(it)) }, confirmButton = {
            TextButton(onClick = { message = null }) { Text(stringResource(android.R.string.ok)) }
        })
    }
    return ::runTask
}

@Composable
internal fun rememberBackupImport(): () -> Unit {
    val runTask = rememberBackupTask()
    var incoming by remember { mutableStateOf<Uri?>(null) }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri -> incoming = uri }
    val importTitle = stringResource(Strings.string.settings_advanced_import_data)
    val cancel = stringResource(android.R.string.cancel)
    val secure = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)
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
                    TextButton(onClick = {
                        incoming = null
                        runTask {
                            withContext(Dispatchers.IO) { EhDB.importDB(uri.toOkioPath()) }
                            Strings.string.settings_advanced_import_data_successfully
                        }
                    }) { Text(stringResource(R.string.backup_legacy)) }
                }
            },
            confirmButton = {
                TextButton(enabled = input.isNotEmpty(), onClick = {
                    incoming = null
                    runTask {
                        PortableBackup.restore(uri, input)
                        R.string.backup_done
                    }
                }) { Text(importTitle) }
            },
            dismissButton = { TextButton(onClick = { incoming = null }) { Text(cancel) } },
        )
    }
    return { restore.launch("*/*") }
}

@Composable
internal fun BackupPreferences() {
    val runTask = rememberBackupTask()
    val restore = rememberBackupImport()
    var choosing by remember { mutableStateOf(false) }
    var selected by rememberInVM { mutableStateOf(emptySet<String>()) }
    var available by remember { mutableStateOf(emptySet<String>()) }
    var key by rememberInVM { mutableStateOf<String?>(null) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) {
            runTask {
                key = PortableBackup.export(uri, selected)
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
                    available.forEach { item ->
                        val checked = item in selected
                        Row(Modifier.fillMaxWidth().toggleable(checked) { selected = if (it) selected + item else selected - item }, verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked, null)
                            Text(
                                when (item) {
                                    "sources" -> stringResource(R.string.backup_sources)
                                    "settings" -> stringResource(Strings.string.settings)
                                    "history" -> stringResource(R.string.backup_records)
                                    "easytier" -> "EasyTier"
                                    "alist" -> "AList"
                                    else -> "OpenList"
                                },
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = selected.isNotEmpty(), onClick = {
                    choosing = false
                    export.launch("LocalViewer-" + ReadableTime.getFilenamableTime() + ".lvbackup")
                }) { Text(exportTitle) }
            },
            dismissButton = { TextButton(onClick = { choosing = false }) { Text(cancel) } },
        )
    }
    key?.let { secret ->
        AlertDialog(
            properties = secure,
            onDismissRequest = {},
            title = { Text(stringResource(R.string.backup_key)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.backup_save_key))
                    SelectionContainer { Text(secret) }
                }
            },
            confirmButton = { TextButton(onClick = { key = null }) { Text(stringResource(R.string.backup_saved)) } },
        )
    }
}
