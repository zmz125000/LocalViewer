package com.hippo.ehviewer.ui.screen

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.ehviewer.core.i18n.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.alist.AlistDriverInfo
import com.hippo.ehviewer.alist.AlistDriverItem
import com.hippo.ehviewer.alist.AlistRuntime
import com.hippo.ehviewer.alist.AlistStorage
import com.hippo.ehviewer.alist.AlistWebDavBridge
import com.hippo.ehviewer.alist.CloudDriveAuthorization
import com.hippo.ehviewer.alist.OPENLIST_TOKEN_PAGE
import com.hippo.ehviewer.alist.automaticAuthorization
import com.hippo.ehviewer.alist.setupFields
import com.hippo.ehviewer.alist.storageSetupGuideUrl
import com.hippo.ehviewer.alist.supportsTokenPage
import com.hippo.ehviewer.ui.theme.DarkSwitchTheme
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private val alistAdditionJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
}

data class AlistEditorState(
    val storage: AlistStorage = AlistStorage(),
) {
    val isNew: Boolean get() = storage.id == 0L
}

private fun parseAdditionObject(rawJson: String): JsonObject = runCatching {
    alistAdditionJson.parseToJsonElement(rawJson).jsonObject
}.getOrDefault(JsonObject(emptyMap()))

internal fun parseAdditionMap(rawJson: String): Map<String, String> = parseAdditionObject(rawJson).mapValues { (_, value) ->
    (value as? JsonPrimitive)?.contentOrNull ?: value.toString()
}

internal fun encodeAdditionJson(
    items: List<AlistDriverItem>,
    values: Map<String, String>,
    originalAddition: String = "",
): String {
    val itemNames = items.mapTo(hashSetOf(), AlistDriverItem::name)
    val original = parseAdditionObject(originalAddition)
    return buildJsonObject {
        for (item in items) {
            val raw = values[item.name] ?: item.default
            val value = when (item.type.lowercase()) {
                "bool" -> JsonPrimitive(raw.equals("true", ignoreCase = true))
                "number", "float" -> {
                    val number = raw.trim().toLongOrNull() ?: raw.trim().toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0
                    JsonPrimitive(number)
                }
                else -> JsonPrimitive(raw)
            }
            put(item.name, value)
        }
        for ((key, value) in values) {
            if (key !in itemNames) put(key, original[key] ?: JsonPrimitive(value))
        }
    }.toString()
}

private fun formatFieldLabel(name: String): String = name
    .replace('_', ' ')
    .split(' ')
    .filter { it.isNotEmpty() }
    .joinToString(" ") { part ->
        part.replaceFirstChar { ch -> if (ch.isLowerCase()) ch.titlecase() else ch.toString() }
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlistStorageEditDialog(
    state: AlistEditorState,
    onDismiss: () -> Unit,
    onSaved: (storageId: Long) -> Unit,
) {
    val context = LocalContext.current
    val noBrowser = stringResource(R.string.alist_no_browser)
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    fun openInBrowser(url: String) {
        val intent = Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            scope.launch { snackbarHostState.showSnackbar(noBrowser) }
        }
    }
    val drivers by AlistRuntime.drivers.collectAsState()
    val storages by AlistRuntime.storages.collectAsState()

    var loadingDrivers by remember { mutableStateOf(drivers.isEmpty()) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var showAdvanced by remember(state.storage.id) { mutableStateOf(false) }

    var selectedDriver by remember(state.storage.id) { mutableStateOf(state.storage.driver) }
    var mountPath by remember(state.storage.id) { mutableStateOf(state.storage.mountPath) }
    var mediaScanning by remember(state.storage.id) {
        mutableStateOf(!state.isNew && state.storage.id.toString() in Settings.cloudMediaScanning.value)
    }
    var customMountPath by remember(state.storage.id) { mutableStateOf(state.storage.mountPath.isNotBlank()) }
    var remark by remember(state.storage.id) { mutableStateOf(state.storage.remark) }
    var cacheExpiration by remember(state.storage.id) {
        mutableStateOf(state.storage.cacheExpiration.takeIf { it > 0 }?.toString() ?: "30")
    }
    val additionValues = remember(state.storage.id) {
        mutableStateMapOf<String, String>().apply {
            putAll(parseAdditionMap(state.storage.addition))
        }
    }

    fun applyDriverDefaults(driverName: String, info: AlistDriverInfo?) {
        if (selectedDriver == driverName) return
        selectedDriver = driverName
        if (!customMountPath) {
            val basePath = "/" + driverName.filterNot { it.isWhitespace() }
            val usedPaths = storages.mapTo(hashSetOf()) { "/" + it.mountPath.trim('/') }
            mountPath = if (basePath !in usedPaths) {
                basePath
            } else {
                generateSequence(1) { it + 1 }
                    .map { "$basePath-${it.toString().padStart(2, '0')}" }
                    .first { it !in usedPaths }
            }
        }
        additionValues.clear()
        info?.additional?.forEach { item ->
            additionValues[item.name] = item.default
        }
    }

    fun fetchDrivers() {
        scope.launch {
            loadingDrivers = true
            loadError = null
            AlistRuntime.loadDrivers().onSuccess { map ->
                if (additionValues.isEmpty()) {
                    map[selectedDriver]?.additional?.forEach { item ->
                        additionValues[item.name] = item.default
                    }
                }
            }.onFailure { err ->
                loadError = err.message ?: "Failed to start OpenList"
            }
            loadingDrivers = false
        }
    }

    LaunchedEffect(Unit) {
        if (drivers.isEmpty()) {
            fetchDrivers()
        } else {
            loadingDrivers = false
        }
    }

    val driverInfo = drivers[selectedDriver]
    var selectedWebDavPolicy by remember(state.storage.id, selectedDriver) {
        mutableStateOf(
            state.storage.webdavPolicy.takeIf { !state.isNew && selectedDriver == state.storage.driver }
                ?.ifBlank { AlistStorage.WEBDAV_POLICY_NATIVE_PROXY },
        )
    }
    val webdavPolicy = selectedWebDavPolicy ?: driverInfo?.defaultWebDavPolicy ?: AlistStorage.WEBDAV_POLICY_NATIVE_PROXY
    val values = additionValues.toMap()
    val authorization = driverInfo?.automaticAuthorization(values)
    var automaticSignIn by remember(selectedDriver) { mutableStateOf(false) }
    var authorizedFor by remember(selectedDriver) { mutableStateOf<CloudDriveAuthorization?>(null) }
    val activeAuthorization = authorization.takeIf { automaticSignIn }
    val authorized = activeAuthorization != null && activeAuthorization == authorizedFor

    val setupFields = remember(driverInfo, values) { driverInfo?.setupFields(values).orEmpty() }
    val advancedFields = remember(driverInfo, values, setupFields) {
        val extra = driverInfo?.additional.orEmpty()
        val effectiveValues = extra.associate { it.name to it.default } + values
        extra.filter { it !in setupFields && it.isVisibleFor(effectiveValues) }
    }

    val canSave = !saving &&
        !loadingDrivers &&
        selectedDriver.isNotBlank() &&
        mountPath.trim().trim('/').isNotEmpty() &&
        (activeAuthorization == null || authorized)

    fun submit() {
        if (!canSave) return
        scope.launch {
            saving = true
            val normalizedMount = "/" + mountPath.trim().trim('/')
            val encodedAddition = encodeAdditionJson(
                items = driverInfo?.additional.orEmpty(),
                values = additionValues.toMap(),
                originalAddition = state.storage.addition,
            )
            val payload = state.storage.copy(
                driver = selectedDriver,
                mountPath = normalizedMount,
                remark = remark.trim(),
                webdavPolicy = webdavPolicy,
                cacheExpiration = cacheExpiration.trim().toIntOrNull()?.coerceAtLeast(0) ?: 30,
                addition = encodedAddition,
            )
            val result = if (state.isNew) {
                AlistRuntime.createStorage(payload)
            } else {
                AlistRuntime.updateStorage(payload).map { payload.id }
            }
            saving = false
            result.onSuccess { id ->
                AlistWebDavBridge.setMediaScanning(id, mediaScanning)
                onSaved(id)
            }.onFailure { err ->
                snackbarHostState.showSnackbar(err.message ?: "Error")
            }
        }
    }

    NetworkSourceEditDialog(
        title = stringResource(
            if (state.isNew) R.string.alist_add_storage else R.string.alist_edit_storage,
        ),
        onDismissRequest = onDismiss,
        snackbarHostState = snackbarHostState,
        confirmButton = {
            TextButton(
                onClick = { submit() },
                enabled = canSave,
            ) {
                if (saving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                    )
                } else {
                    Text(stringResource(android.R.string.ok))
                }
            }
        },
        dismissButton = {
            if (!state.isNew) {
                TextButton(
                    enabled = !saving,
                    onClick = {
                        scope.launch {
                            saving = true
                            val res = AlistRuntime.deleteStorage(state.storage.id)
                            saving = false
                            res.onSuccess { onDismiss() }.onFailure { err ->
                                snackbarHostState.showSnackbar(err.message ?: "Error")
                            }
                        }
                    },
                ) {
                    Text(stringResource(R.string.delete))
                }
            }
            TextButton(
                onClick = onDismiss,
                enabled = !saving,
            ) {
                Text(stringResource(android.R.string.cancel))
            }
        },
    ) {
        if (loadingDrivers) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                Text(stringResource(R.string.alist_starting))
            }
        } else if (loadError != null && drivers.isEmpty()) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = loadError.orEmpty(),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
                TextButton(onClick = { fetchDrivers() }) {
                    Text(stringResource(R.string.alist_retry))
                }
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AlistSelectField(
                    label = stringResource(R.string.alist_driver),
                    value = selectedDriver,
                    options = drivers.keys.toList(),
                    placeholder = stringResource(R.string.alist_select_driver),
                    searchable = state.isNew,
                    enabled = state.isNew && !saving,
                    onSelect = { applyDriverDefaults(it, drivers[it]) },
                )

                // Mount path
                OutlinedTextField(
                    value = mountPath,
                    onValueChange = {
                        mountPath = it
                        customMountPath = it.isNotBlank()
                    },
                    label = { Text(stringResource(R.string.alist_mount_path)) },
                    placeholder = { Text("/MyDrive") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = mediaScanning,
                            enabled = !saving,
                            role = Role.Switch,
                            onValueChange = { mediaScanning = it },
                        )
                        .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(com.hippo.ehviewer.R.string.cloud_enable_media_scanning))
                    Switch(checked = mediaScanning, onCheckedChange = null, enabled = !saving)
                }

                if (authorization != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .toggleable(
                                value = automaticSignIn,
                                enabled = !saving,
                                role = Role.Switch,
                                onValueChange = {
                                    automaticSignIn = it
                                    authorizedFor = null
                                },
                            )
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.alist_automatic_sign_in))
                        DarkSwitchTheme {
                            Switch(checked = automaticSignIn, onCheckedChange = null, enabled = !saving)
                        }
                    }
                    if (activeAuthorization != null) {
                        CloudDriveQrSignIn(activeAuthorization, authorized) { token ->
                            if (selectedDriver == driverInfo.config.name && automaticSignIn &&
                                activeAuthorization == driverInfo.automaticAuthorization(additionValues)
                            ) {
                                additionValues.putAll(activeAuthorization.credentials(token, driverInfo))
                                authorizedFor = activeAuthorization
                            }
                        }
                    }
                }

                for (item in setupFields.filterNot { activeAuthorization?.managesField(it.name) == true }) {
                    key(item.name) {
                        AlistDriverField(
                            item = item,
                            value = additionValues[item.name] ?: item.default,
                            onValueChange = { additionValues[item.name] = it },
                        )
                    }
                }

                if (selectedDriver.isNotBlank()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (driverInfo?.supportsTokenPage == true) {
                            TextButton(
                                onClick = { openInBrowser(OPENLIST_TOKEN_PAGE) },
                                enabled = !saving,
                            ) {
                                Text(stringResource(R.string.alist_get_token))
                            }
                        }
                        TextButton(
                            onClick = { openInBrowser(storageSetupGuideUrl(selectedDriver)) },
                            enabled = !saving,
                        ) {
                            Text(stringResource(R.string.alist_storage_setup_guide))
                        }
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .toggleable(
                                value = showAdvanced,
                                enabled = !saving,
                                role = Role.Switch,
                                onValueChange = { showAdvanced = it },
                            )
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.settings_advanced))
                        DarkSwitchTheme {
                            Switch(checked = showAdvanced, onCheckedChange = null, enabled = !saving)
                        }
                    }
                }

                if (selectedDriver.isNotBlank() && showAdvanced) {
                    // Optional display name / remark
                    OutlinedTextField(
                        value = remark,
                        onValueChange = { remark = it },
                        label = { Text(stringResource(R.string.network_display_name)) },
                        placeholder = { Text(mountPath.trim().trim('/').ifBlank { selectedDriver }) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    // WebDAV policy selector
                    AlistSelectField(
                        label = stringResource(R.string.alist_webdav_policy),
                        value = webdavPolicy,
                        options = driverInfo?.webDavPolicies ?: listOf(AlistStorage.WEBDAV_POLICY_NATIVE_PROXY),
                        onSelect = { selectedWebDavPolicy = it },
                    )

                    OutlinedTextField(
                        value = cacheExpiration,
                        onValueChange = { cacheExpiration = it.filter(Char::isDigit) },
                        label = { Text(stringResource(R.string.alist_cache_expiration)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    for (item in advancedFields.filterNot { activeAuthorization?.managesField(it.name) == true }) {
                        key(item.name) {
                            AlistDriverField(
                                item = item,
                                value = additionValues[item.name] ?: item.default,
                                onValueChange = { additionValues[item.name] = it },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AlistDriverField(
    item: AlistDriverItem,
    value: String,
    onValueChange: (String) -> Unit,
) {
    val labelText = buildString {
        append(formatFieldLabel(item.name))
        if (item.required) append(" *")
    }
    when (item.type.lowercase()) {
        "bool" -> {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        onValueChange((!value.equals("true", ignoreCase = true)).toString())
                    }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(labelText, style = MaterialTheme.typography.bodyMedium)
                    if (item.help.isNotBlank()) {
                        Text(
                            text = item.help,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                DarkSwitchTheme {
                    Switch(
                        checked = value.equals("true", ignoreCase = true),
                        onCheckedChange = { onValueChange(it.toString()) },
                    )
                }
            }
        }
        "select" -> {
            AlistSelectField(
                label = labelText,
                value = value,
                options = item.optionList(),
                supportingText = item.help.takeIf { it.isNotBlank() },
                onSelect = onValueChange,
            )
        }
        "number", "float" -> {
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                label = { Text(labelText) },
                supportingText = item.help.takeIf { it.isNotBlank() }?.let { { Text(it) } },
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (item.type.equals("float", ignoreCase = true)) KeyboardType.Decimal else KeyboardType.Number,
                ),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        else -> {
            val multiline = item.type.equals("text", ignoreCase = true)
            val isSecret = item.type.equals("password", ignoreCase = true) ||
                listOf("password", "secret", "token", "cookie", "authorization", "passphrase", "key", "credential").any {
                    item.name.contains(it, ignoreCase = true)
                }
            var showSecret by remember(item.name) { mutableStateOf(false) }
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                label = { Text(labelText) },
                supportingText = item.help.takeIf { it.isNotBlank() }?.let { { Text(it) } },
                visualTransformation = if (isSecret && !showSecret) {
                    PasswordVisualTransformation()
                } else {
                    VisualTransformation.None
                },
                trailingIcon = if (isSecret) {
                    {
                        IconButton(onClick = { showSecret = !showSecret }) {
                            Icon(
                                if (showSecret) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = null,
                            )
                        }
                    }
                } else {
                    null
                },
                keyboardOptions = if (isSecret) KeyboardOptions(keyboardType = KeyboardType.Password) else KeyboardOptions.Default,
                singleLine = !multiline,
                minLines = if (multiline) 2 else 1,
                maxLines = if (multiline) 5 else 1,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AlistSelectField(
    label: String,
    value: String,
    options: List<String>,
    supportingText: String? = null,
    placeholder: String? = null,
    searchable: Boolean = false,
    enabled: Boolean = true,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf<String?>(null) }
    fun dismiss() {
        expanded = false
        query = null
    }

    val filtered = remember(options, query) {
        val term = query?.trim().orEmpty()
        if (term.isEmpty()) options else options.filter { it.contains(term, ignoreCase = true) }
    }
    val anchorType = if (searchable) {
        ExposedDropdownMenuAnchorType.PrimaryEditable
    } else {
        ExposedDropdownMenuAnchorType.PrimaryNotEditable
    }
    ExposedDropdownMenuBox(
        expanded = enabled && expanded,
        onExpandedChange = {
            if (it && enabled) expanded = true else dismiss()
        },
    ) {
        OutlinedTextField(
            value = query ?: value,
            onValueChange = {
                if (searchable) {
                    query = it
                    expanded = true
                }
            },
            enabled = enabled,
            readOnly = !searchable,
            label = { Text(label) },
            placeholder = placeholder?.let { { Text(it) } },
            supportingText = supportingText?.let { { Text(it) } },
            trailingIcon = if (enabled) {
                {
                    ExposedDropdownMenuDefaults.TrailingIcon(
                        expanded = expanded,
                        modifier = if (searchable) {
                            Modifier.menuAnchor(ExposedDropdownMenuAnchorType.SecondaryEditable)
                        } else {
                            Modifier
                        },
                    )
                }
            } else {
                null
            },
            singleLine = true,
            modifier = Modifier
                .menuAnchor(anchorType, enabled = enabled)
                .fillMaxWidth(),
        )
        ExposedDropdownMenu(
            expanded = enabled && expanded && (searchable || filtered.isNotEmpty()),
            onDismissRequest = { dismiss() },
            modifier = Modifier.heightIn(max = 320.dp),
        ) {
            if (filtered.isEmpty()) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.alist_no_matching_drivers)) },
                    onClick = {},
                    enabled = false,
                    contentPadding = ExposedDropdownMenuDefaults.ItemContentPadding,
                )
            }
            filtered.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option) },
                    onClick = {
                        dismiss()
                        onSelect(option)
                    },
                    contentPadding = ExposedDropdownMenuDefaults.ItemContentPadding,
                )
            }
        }
    }
}
