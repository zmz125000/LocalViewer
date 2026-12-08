package com.hippo.ehviewer.ui.screen

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.ehviewer.core.i18n.R
import com.hippo.ehviewer.alist.AlistDriverInfo
import com.hippo.ehviewer.alist.AlistDriverItem
import com.hippo.ehviewer.alist.AlistRuntime
import com.hippo.ehviewer.alist.AlistStorage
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

internal fun parseAdditionMap(rawJson: String): Map<String, String> {
    if (rawJson.isBlank()) return emptyMap()
    return runCatching {
        val obj = alistAdditionJson.parseToJsonElement(rawJson).jsonObject
        obj.mapValues { (_, v) ->
            runCatching { v.jsonPrimitive.contentOrNull ?: v.toString() }.getOrDefault(v.toString())
        }
    }.getOrDefault(emptyMap())
}

internal fun encodeAdditionJson(
    items: List<AlistDriverItem>,
    values: Map<String, String>,
): String {
    val itemByName = items.associateBy { it.name }
    val obj: JsonObject = buildJsonObject {
        for (item in items) {
            val raw = values[item.name] ?: item.default
            when (item.type.lowercase()) {
                "bool" -> put(item.name, JsonPrimitive(raw.equals("true", ignoreCase = true)))
                "number" -> {
                    val asLong = raw.trim().toLongOrNull()
                    val asDouble = raw.trim().toDoubleOrNull()
                    when {
                        asLong != null -> put(item.name, JsonPrimitive(asLong))
                        asDouble != null -> put(item.name, JsonPrimitive(asDouble))
                        else -> put(item.name, JsonPrimitive(0))
                    }
                }
                else -> put(item.name, JsonPrimitive(raw))
            }
        }
        // Preserve any extra keys present in existing storage addition JSON.
        for ((k, v) in values) {
            if (k !in itemByName) {
                put(k, JsonPrimitive(v))
            }
        }
    }
    return obj.toString()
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
    onSaved: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val drivers by AlistRuntime.drivers.collectAsState()

    var loadingDrivers by remember { mutableStateOf(drivers.isEmpty()) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var showDriverPicker by remember { mutableStateOf(false) }

    var selectedDriver by remember(state.storage.id) { mutableStateOf(state.storage.driver) }
    var mountPath by remember(state.storage.id) { mutableStateOf(state.storage.mountPath) }
    var remark by remember(state.storage.id) { mutableStateOf(state.storage.remark) }
    var webdavPolicy by remember(state.storage.id) {
        mutableStateOf(
            state.storage.webdavPolicy.ifBlank { AlistStorage.WEBDAV_POLICY_NATIVE_PROXY },
        )
    }
    var cacheExpiration by remember(state.storage.id) {
        mutableStateOf(state.storage.cacheExpiration.takeIf { it > 0 }?.toString() ?: "30")
    }
    val additionValues = remember(state.storage.id) {
        mutableStateMapOf<String, String>().apply {
            putAll(parseAdditionMap(state.storage.addition))
        }
    }

    fun applyDriverDefaults(driverName: String, info: AlistDriverInfo?) {
        selectedDriver = driverName
        if (state.isNew && mountPath.isBlank()) {
            mountPath = "/$driverName"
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
                if (selectedDriver.isBlank() && map.isNotEmpty()) {
                    // Leave blank so user explicitly picks their cloud provider.
                } else if (selectedDriver.isNotBlank() && additionValues.isEmpty()) {
                    map[selectedDriver]?.additional?.forEach { item ->
                        if (item.name !in additionValues) {
                            additionValues[item.name] = item.default
                        }
                    }
                }
            }.onFailure { err ->
                loadError = err.message ?: "Failed to start AList"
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
    val visibleAdditional = remember(driverInfo, additionValues.toMap()) {
        driverInfo?.additional.orEmpty().filter { it.isVisibleFor(additionValues) }
    }

    val canSave = !saving &&
        !loadingDrivers &&
        selectedDriver.isNotBlank() &&
        mountPath.trim().trim('/').isNotEmpty()

    fun submit() {
        if (!canSave) return
        scope.launch {
            saving = true
            val normalizedMount = "/" + mountPath.trim().trim('/')
            val encodedAddition = encodeAdditionJson(
                items = driverInfo?.additional.orEmpty(),
                values = additionValues.toMap(),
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
                AlistRuntime.createStorage(payload).map { Unit }
            } else {
                AlistRuntime.updateStorage(payload)
            }
            saving = false
            result.onSuccess {
                onSaved()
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
                            res.onSuccess { onSaved() }.onFailure { err ->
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
                // Driver selector
                Box(modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = selectedDriver,
                        onValueChange = {},
                        readOnly = true,
                        enabled = state.isNew,
                        label = { Text(stringResource(R.string.alist_driver)) },
                        placeholder = { Text(stringResource(R.string.alist_select_driver)) },
                        trailingIcon = {
                            if (state.isNew) {
                                Icon(Icons.Default.ArrowDropDown, contentDescription = null)
                            }
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (state.isNew) {
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .clickable { showDriverPicker = true },
                        )
                    }
                }

                // Mount path
                OutlinedTextField(
                    value = mountPath,
                    onValueChange = { mountPath = it },
                    label = { Text(stringResource(R.string.alist_mount_path)) },
                    placeholder = { Text("/MyDrive") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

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
                    options = listOf(
                        AlistStorage.WEBDAV_POLICY_NATIVE_PROXY,
                        AlistStorage.WEBDAV_POLICY_302_REDIRECT,
                        AlistStorage.WEBDAV_POLICY_USE_PROXY_URL,
                    ),
                    onSelect = { webdavPolicy = it },
                )

                OutlinedTextField(
                    value = cacheExpiration,
                    onValueChange = { cacheExpiration = it.filter(Char::isDigit) },
                    label = { Text(stringResource(R.string.alist_cache_expiration)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                if (visibleAdditional.isNotEmpty()) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    for (item in visibleAdditional) {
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

    if (showDriverPicker) {
        AlistDriverPickerDialog(
            driverNames = drivers.keys.toList(),
            selected = selectedDriver,
            onDismiss = { showDriverPicker = false },
            onSelect = { name ->
                applyDriverDefaults(name, drivers[name])
                showDriverPicker = false
            },
        )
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
                Switch(
                    checked = value.equals("true", ignoreCase = true),
                    onCheckedChange = { onValueChange(it.toString()) },
                )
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
        "text" -> {
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                label = { Text(labelText) },
                supportingText = item.help.takeIf { it.isNotBlank() }?.let { { Text(it) } },
                minLines = 2,
                maxLines = 5,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        "number" -> {
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                label = { Text(labelText) },
                supportingText = item.help.takeIf { it.isNotBlank() }?.let { { Text(it) } },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        else -> {
            val isSecret = item.name.contains("password", ignoreCase = true) ||
                item.name.contains("secret", ignoreCase = true)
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
                singleLine = true,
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
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = !expanded },
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            supportingText = supportingText?.let { { Text(it) } },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            singleLine = true,
            modifier = Modifier
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                .fillMaxWidth(),
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            options.forEach { opt ->
                DropdownMenuItem(
                    text = { Text(opt) },
                    onClick = {
                        onSelect(opt)
                        expanded = false
                    },
                )
            }
        }
    }
}

@Composable
private fun AlistDriverPickerDialog(
    driverNames: List<String>,
    selected: String,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(driverNames, query) {
        val q = query.trim()
        if (q.isEmpty()) {
            driverNames
        } else {
            driverNames.filter { it.contains(q, ignoreCase = true) }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.alist_select_driver)) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    placeholder = { Text(stringResource(R.string.alist_search_driver)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp),
                ) {
                    items(filtered, key = { it }) { name ->
                        ListItem(
                            headlineContent = {
                                Text(
                                    text = name,
                                    color = if (name == selected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                )
                            },
                            modifier = Modifier.clickable { onSelect(name) },
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
        },
    )
}
