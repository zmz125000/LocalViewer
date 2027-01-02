package com.hippo.ehviewer.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.ehviewer.core.database.model.WebDavSourceEntity
import com.ehviewer.core.i18n.R
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.ui.openBrowser
import com.hippo.ehviewer.ui.theme.DarkSwitchTheme
import com.hippo.ehviewer.util.alternateWebDavBase
import com.hippo.ehviewer.util.ensureLocalNetworkPermission
import com.hippo.ehviewer.webdav.MediaAccess
import com.hippo.ehviewer.webdav.MediaServer
import com.hippo.ehviewer.webdav.OPDS_MARKER
import com.hippo.ehviewer.webdav.PLEX_MARKER
import com.hippo.ehviewer.webdav.PlexProfile
import com.hippo.ehviewer.webdav.PlexServer
import com.hippo.ehviewer.webdav.PlexUser
import com.hippo.ehviewer.webdav.WebDavClient
import com.hippo.ehviewer.webdav.WebDavPasswordStore
import com.hippo.ehviewer.webdav.finBase
import com.hippo.ehviewer.webdav.finLogin
import com.hippo.ehviewer.webdav.finServerId
import com.hippo.ehviewer.webdav.linkedPlexId
import com.hippo.ehviewer.webdav.linkedPlexUrl
import com.hippo.ehviewer.webdav.mediaServer
import com.hippo.ehviewer.webdav.plexLink
import com.hippo.ehviewer.webdav.validatedSourceUrl
import com.hippo.ehviewer.webdav.verifyFinUser
import com.hippo.ehviewer.webdav.verifyNavidromeAlternate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

data class WebDavEditorState(
    val id: Long = 0,
    val displayName: String = "",
    val baseUrl: String = "",
    /** Optional alternate address for the same source. */
    val easytierHost: String = "",
    val pathPrefix: String = "",
    val username: String = "",
    val password: String = "",
    val alternateServerUrl: String = "",
    val mediaServerId: String = "",
)

fun WebDavEditorState.resolvedDisplayName(): String {
    val name = displayName.trim()
    if (name.isNotEmpty()) return name
    return runCatching {
        java.net.URI(baseUrl.trim().let { if (it.contains("://")) it else "https://$it" }).host
    }.getOrNull().orEmpty().ifBlank { baseUrl.trim() }
}

fun WebDavSourceEntity.toEditorState(includePassword: Boolean = true) = WebDavEditorState(
    id = id,
    displayName = displayName,
    baseUrl = baseUrl,
    easytierHost = easytierHost,
    pathPrefix = pathPrefix,
    username = username,
    password = if (includePassword) WebDavPasswordStore.get(id) else "",
    alternateServerUrl = alternateServerUrl,
    mediaServerId = mediaServerId,
)

fun WebDavSourceEntity.toDuplicateEditorState() = toEditorState(includePassword = true).copy(
    id = 0,
    displayName = "",
)

@Composable
internal fun RemoteSourceEditDialog(
    state: WebDavEditorState,
    onDismiss: () -> Unit,
    onSave: (WebDavEditorState, password: String) -> Unit,
    onTest: (WebDavEditorState, password: String, SnackbarHostState) -> Unit,
) {
    when {
        state.baseUrl.endsWith(PLEX_MARKER) -> PlexEditDialog(state, onDismiss, onSave, onTest)
        state.baseUrl.mediaServer != null -> FinEditDialog(state, onDismiss, onSave, onTest)
        state.baseUrl.endsWith(OPDS_MARKER) -> OpdsEditDialog(state, onDismiss, onSave, onTest)
        else -> WebDavEditDialog(state, onDismiss, onSave, onTest)
    }
}

@Composable
private fun WebDavEditDialog(
    state: WebDavEditorState,
    onDismiss: () -> Unit,
    onSave: (WebDavEditorState, password: String) -> Unit,
    onTest: (WebDavEditorState, password: String, SnackbarHostState) -> Unit,
) = UrlSourceEditDialog(
    state = state,
    title = stringResource(if (state.id == 0L) R.string.webdav_add else R.string.webdav_edit),
    urlLabel = stringResource(R.string.webdav_base_url),
    urlHint = stringResource(R.string.webdav_base_url_hint),
    onDismiss = onDismiss,
    onSave = onSave,
    onTest = onTest,
)

@Composable
private fun OpdsEditDialog(
    state: WebDavEditorState,
    onDismiss: () -> Unit,
    onSave: (WebDavEditorState, password: String) -> Unit,
    onTest: (WebDavEditorState, password: String, SnackbarHostState) -> Unit,
) = UrlSourceEditDialog(
    state = state,
    title = stringResource(if (state.id == 0L) R.string.opds_add else R.string.opds_edit),
    urlLabel = "OPDS URL",
    urlHint = "https://example.org/opds",
    onDismiss = onDismiss,
    onSave = onSave,
    onTest = onTest,
    opds = true,
)

@Composable
private fun UrlSourceEditDialog(
    state: WebDavEditorState,
    title: String,
    urlLabel: String,
    urlHint: String,
    onDismiss: () -> Unit,
    onSave: (WebDavEditorState, password: String) -> Unit,
    onTest: (WebDavEditorState, password: String, SnackbarHostState) -> Unit,
    opds: Boolean = false,
) {
    var displayName by remember(state.id) { mutableStateOf(state.displayName) }
    var baseUrl by remember(state.id) { mutableStateOf(state.baseUrl.removeSuffix(OPDS_MARKER)) }
    var alternateUrl by remember(state.id) {
        val saved = state.easytierHost
        val expanded = if (saved.isNotBlank() && "://" !in saved) {
            runCatching { alternateWebDavBase(finBase(state.baseUrl), saved) }.getOrNull()
        } else {
            null
        }
        mutableStateOf(expanded?.toString() ?: saved)
    }
    var pathPrefix by remember(state.id) { mutableStateOf(state.pathPrefix) }
    var username by remember(state.id) { mutableStateOf(state.username) }
    var password by remember(state.id) { mutableStateOf(state.password) }
    // Default off for new adds. For edit, only on if already blank credentials.
    var anonymous by remember(state.id) {
        mutableStateOf(
            state.id != 0L && state.username.isBlank() && state.password.isBlank(),
        )
    }
    val focusManager = LocalFocusManager.current
    val baseFocus = remember { FocusRequester() }
    val easytierHostFocus = remember { FocusRequester() }
    val pathFocus = remember { FocusRequester() }
    val userFocus = remember { FocusRequester() }
    val passFocus = remember { FocusRequester() }

    val base = if (opds) null else runCatching { finBase(baseUrl) }.getOrNull()
    val alternate = if (opds || alternateUrl.isBlank()) null else runCatching { finBase(alternateUrl) }.getOrNull()
    // WebDAV route selection probes host and port, so a path alone cannot distinguish routes.
    val alternateValid = opds || alternateUrl.isBlank() ||
        alternate != null && (base == null || alternate.host != base.host || alternate.port != base.port)

    fun current() = WebDavEditorState(
        id = state.id,
        displayName = displayName,
        baseUrl = if (opds) WebDavClient.normalizeBaseUrl(baseUrl.trim().substringBefore('#') + OPDS_MARKER) else base?.toString().orEmpty(),
        pathPrefix = if (opds) "" else pathPrefix,
        username = if (anonymous) "" else username,
        password = if (anonymous) "" else password,
        easytierHost = alternate?.toString().orEmpty(),
    )

    val validUrl = if (opds) runCatching { validatedSourceUrl(current().baseUrl) }.isSuccess else base != null
    val canSave = baseUrl.isNotBlank() && validUrl && alternateValid
    fun submit() {
        focusManager.clearFocus()
        if (!canSave) return
        val value = current()
        onSave(value, value.password)
    }

    val saveAsNew = opds && state.id != 0L && current().let {
        it.baseUrl != state.baseUrl || it.username != state.username
    }
    RemoteSourceForm(title, canSave, onDismiss, ::submit, { messages ->
        val value = current()
        onTest(value, value.password, messages)
    }, saveAsNew = saveAsNew) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = displayName,
                onValueChange = { displayName = it },
                label = { Text(stringResource(R.string.network_display_name_optional)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                keyboardActions = KeyboardActions(onNext = { baseFocus.requestFocus() }),
            )
            SourceUrlField(
                baseUrl,
                { baseUrl = it },
                urlLabel,
                urlHint,
                modifier = Modifier.focusRequester(baseFocus),
                isError = baseUrl.isNotBlank() && !validUrl,
                done = opds && anonymous,
                actions = KeyboardActions(
                    onNext = { if (opds) userFocus.requestFocus() else easytierHostFocus.requestFocus() },
                    onDone = { submit() },
                ),
            )
            if (!opds) {
                SourceUrlField(
                    alternateUrl,
                    { alternateUrl = it },
                    stringResource(R.string.alternate_server_url),
                    urlHint,
                    modifier = Modifier.focusRequester(easytierHostFocus),
                    isError = !alternateValid,
                    actions = KeyboardActions(onNext = { pathFocus.requestFocus() }),
                )
                OutlinedTextField(
                    value = pathPrefix,
                    onValueChange = { pathPrefix = it },
                    label = { Text(stringResource(R.string.webdav_path_prefix)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().focusRequester(pathFocus),
                    keyboardOptions = KeyboardOptions(
                        imeAction = if (anonymous) ImeAction.Done else ImeAction.Next,
                    ),
                    keyboardActions = KeyboardActions(
                        onNext = { userFocus.requestFocus() },
                        onDone = { submit() },
                    ),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    stringResource(R.string.webdav_anonymous),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                )
                DarkSwitchTheme {
                    Switch(checked = anonymous, onCheckedChange = { anonymous = it })
                }
            }
            if (!anonymous) {
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text(stringResource(R.string.network_username)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().focusRequester(userFocus),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { passFocus.requestFocus() }),
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(stringResource(R.string.network_password)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth().focusRequester(passFocus),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                )
            }
        }
    }
}

@Composable
private fun PlexEditDialog(
    state: WebDavEditorState,
    onDismiss: () -> Unit,
    onSave: (WebDavEditorState, password: String) -> Unit,
    onTest: (WebDavEditorState, password: String, SnackbarHostState) -> Unit,
) {
    var displayName by remember(state.id) { mutableStateOf(state.displayName) }
    var selected by remember(state.id) { mutableStateOf<Pair<PlexProfile, PlexServer>?>(null) }
    val linkedUser = selected?.first?.name ?: state.username
    val canSave = selected != null || (state.baseUrl.linkedPlexId() != null && state.password.isNotBlank())
    val focusManager = LocalFocusManager.current
    fun current() = state.copy(
        displayName = displayName.ifBlank { selected?.second?.name.orEmpty() },
        baseUrl = selected?.second?.id?.let(::linkedPlexUrl) ?: state.baseUrl,
        // Media server sources store the linked account ID in pathPrefix.
        pathPrefix = selected?.first?.userId?.toString() ?: state.pathPrefix,
        easytierHost = "",
        username = linkedUser,
        password = selected?.first?.token ?: state.password,
    )

    val saveAsNew = state.id != 0L && selected?.let { (profile, server) ->
        server.id != state.baseUrl.linkedPlexId() || profile.userId.toString() != state.pathPrefix
    } == true
    RemoteSourceForm(
        title = stringResource(if (state.id == 0L) R.string.plex_add else R.string.plex_edit),
        saveAsNew = saveAsNew,
        enabled = canSave,
        onDismiss = onDismiss,
        onSave = {
            focusManager.clearFocus()
            val value = current()
            onSave(value, value.password)
        },
        onTest = { messages ->
            val value = current()
            onTest(value, value.password, messages)
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = displayName,
                onValueChange = { displayName = it },
                label = { Text(stringResource(R.string.network_display_name_optional)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
            )
            if (linkedUser.isNotBlank()) Text(linkedUser)
            PlexAccountPicker(selected?.second, onReset = { selected = null }) { profile, server -> selected = profile to server }
        }
    }
}

@Composable
private fun RemoteSourceForm(
    title: String,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
    onTest: (SnackbarHostState) -> Unit,
    saveAsNew: Boolean = false,
    content: @Composable () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    NetworkSourceEditDialog(
        title = title,
        onDismissRequest = onDismiss,
        snackbarHostState = snackbarHostState,
        confirmButton = {
            TextButton(onClick = onSave, enabled = enabled) {
                Text(stringResource(if (saveAsNew) R.string.media_server_save_as_new else R.string.network_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
            TextButton(onClick = { onTest(snackbarHostState) }, enabled = enabled) {
                Text(stringResource(R.string.network_test))
            }
        },
    ) { content() }
}

@Composable
private fun PlexAccountPicker(selected: PlexServer?, onReset: () -> Unit, select: (PlexProfile, PlexServer) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var users by remember { mutableStateOf(emptyList<PlexUser>()) }
    var user by remember { mutableStateOf<PlexUser?>(null) }
    var pin by remember { mutableStateOf("") }
    var profileResult by remember { mutableStateOf<PlexProfile?>(null) }

    fun runStep(block: suspend () -> Unit) {
        busy = true
        failed = false
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            } finally {
                code = ""
                busy = false
            }
        }
    }
    fun linkAccount(inBrowser: Boolean) {
        runStep {
            val client = plexLink(context)
            val link = client.start(inBrowser)
            if (inBrowser) {
                context.openBrowser(client.signInUrl(link).toString())
            } else {
                code = link.code
            }
            repeat(link.seconds) {
                delay(1000)
                val account = client.poll(link.id) ?: return@repeat
                val profiles = client.users(account)
                check(profiles.isNotEmpty())
                token = account
                users = profiles
                return@runStep
            }
            error("Expired")
        }
    }

    if (users.isEmpty()) {
        TextButton(enabled = !busy, onClick = { linkAccount(inBrowser = false) }) {
            Text(stringResource(R.string.plex_link_with_code))
        }
        TextButton(enabled = !busy, onClick = { linkAccount(inBrowser = true) }) {
            Text(stringResource(R.string.plex_sign_in))
        }
        if (code.isNotEmpty()) {
            Text(code, style = MaterialTheme.typography.headlineMedium)
            TextButton(onClick = { context.openBrowser("https://plex.tv/link") }) { Text("plex.tv/link") }
        }
    } else {
        Text(stringResource(R.string.plex_user))
        users.forEach { profile ->
            TextButton(enabled = !busy, onClick = {
                onReset()
                user = profile
                profileResult = null
                pin = ""
                failed = false
            }) { Text(if (profile == user) "✓ ${profile.name}" else profile.name) }
        }
        user?.let { profile ->
            if (profileResult == null) {
                val focusManager = LocalFocusManager.current
                fun loadServers() {
                    if (busy || (profile.locked && pin.length != 4)) return
                    focusManager.clearFocus()
                    runStep {
                        val input = pin
                        pin = ""
                        val result = plexLink(context).profile(token, profile, input)
                        check(result.servers.isNotEmpty())
                        profileResult = result
                    }
                }
                if (profile.locked) {
                    OutlinedTextField(
                        value = pin,
                        onValueChange = { if (it.length <= 4 && it.all(Char::isDigit)) pin = it },
                        enabled = !busy,
                        label = { Text("PIN") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.NumberPassword,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                if (!busy && pin.length == 4) loadServers() else focusManager.clearFocus()
                            },
                        ),
                        visualTransformation = PasswordVisualTransformation(),
                    )
                }
                TextButton(enabled = !busy && (!profile.locked || pin.length == 4), onClick = ::loadServers) {
                    Text(stringResource(R.string.plex_servers))
                }
            } else {
                profileResult?.let { result ->
                    result.servers.forEach { server ->
                        TextButton(onClick = { select(result, server) }) {
                            Text((if (selected == server) "✓ " else "") + server.name + if (server.discovered) " · LAN" else "")
                        }
                    }
                }
            }
        }
    }
    if (busy) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
    if (failed) Text(stringResource(R.string.plex_link_failed), color = MaterialTheme.colorScheme.error)
}

@Composable
private fun FinEditDialog(
    state: WebDavEditorState,
    onDismiss: () -> Unit,
    onSave: (WebDavEditorState, String) -> Unit,
    onTest: (WebDavEditorState, String, SnackbarHostState) -> Unit,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val urlFocus = remember { FocusRequester() }
    val alternateFocus = remember { FocusRequester() }
    val userFocus = remember { FocusRequester() }
    val passFocus = remember { FocusRequester() }
    val server = requireNotNull(state.baseUrl.mediaServer)
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(state.displayName) }
    val savedUrl = state.baseUrl.substringBefore('#')
    var url by remember { mutableStateOf(savedUrl) }
    var alternateUrl by remember { mutableStateOf(state.alternateServerUrl) }
    var user by remember { mutableStateOf(state.username) }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf(false) }
    fun parseAddress(input: String, saved: String) = runCatching {
        val port = 8096.takeIf { server != MediaServer.Navidrome && (state.id == 0L || input.trim() != saved) }
        finBase(input, defaultHttpPort = port)
    }.getOrNull()
    val addressHint = when {
        server == MediaServer.Navidrome -> "https://server:4533/"
        WebDavClient.isExplicitHttp(url) -> "http://server:8096/"
        else -> "https://server:8920/"
    }
    val base = parseAddress(url, savedUrl)
    val alternate = alternateUrl.takeIf { it.isNotBlank() }?.let { parseAddress(it, state.alternateServerUrl) }?.takeUnless { it == base }
    var testBeforeSave by remember { mutableStateOf(false) }
    val alternateValid = alternateUrl.isBlank() || alternate != null
    val error = stringResource(R.string.network_test_fail, server.name)
    fun submit(messages: SnackbarHostState?) {
        focusManager.clearFocus()
        val root = base ?: return
        if (busy || !alternateValid) return
        val test = messages != null || testBeforeSave
        busy = true
        failure = false
        scope.launch {
            try {
                val address = root.toString() + server.marker
                val username = user.trim()
                val reuseCredentials = address == state.baseUrl && username == state.username && password.isEmpty() && state.password.isNotBlank()
                val needsLogin = server != MediaServer.Navidrome && !reuseCredentials
                if ((test || needsLogin) && !with(context) { ensureLocalNetworkPermission() }) {
                    failure = true
                    return@launch
                }
                val login = if (needsLogin) finLogin(root, username, password) else null
                val id = login?.userId ?: state.pathPrefix
                val token = login?.token ?: if (reuseCredentials) state.password else password
                val alternateAddress = alternate?.toString().orEmpty()
                var serverId = login?.serverId.orEmpty().ifEmpty {
                    state.mediaServerId.takeIf { address == state.baseUrl }.orEmpty()
                }
                if (test && alternate != null) {
                    if (server == MediaServer.Navidrome) {
                        verifyNavidromeAlternate(root, alternate, username, token)
                    } else {
                        if (serverId.isBlank()) serverId = finServerId(root)
                        require(finServerId(alternate) == serverId)
                        verifyFinUser(alternate, id, token)
                    }
                }
                val value = state.copy(
                    displayName = name,
                    baseUrl = address,
                    pathPrefix = id,
                    username = username,
                    password = token,
                    alternateServerUrl = alternateAddress,
                    mediaServerId = serverId.takeIf { alternate != null }.orEmpty(),
                )
                if (messages != null) {
                    onTest(value.copy(alternateServerUrl = "", mediaServerId = ""), token, messages)
                } else {
                    if (test) {
                        val primary = WebDavSourceEntity(
                            id = value.id,
                            displayName = value.resolvedDisplayName(),
                            baseUrl = address,
                            pathPrefix = id,
                            username = username,
                            addedAt = 0L,
                        )
                        WebDavClient.testConnection(primary, token).getOrThrow()
                    }
                    if (alternate != null) {
                        withIOContext {
                            MediaAccess.setApproval(address, alternateAddress, username, id, true)
                        }
                    }
                    onSave(value, token)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failure = true
            } finally {
                busy = false
            }
        }
    }
    val canSave = !busy && base != null && alternateValid && user.isNotBlank()
    val userChanged = if (server == MediaServer.Navidrome) user.trim() != state.username else !user.trim().equals(state.username, ignoreCase = true)
    val saveAsNew = state.id != 0L &&
        (base?.let { it.toString() + server.marker } != state.baseUrl || userChanged)
    RemoteSourceForm(server.name, canSave, onDismiss, { submit(null) }, ::submit, saveAsNew = saveAsNew) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                name,
                { name = it },
                Modifier.fillMaxWidth(),
                enabled = !busy,
                singleLine = true,
                label = { Text(stringResource(R.string.network_display_name_optional)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                keyboardActions = KeyboardActions(onNext = { urlFocus.requestFocus() }),
            )
            SourceUrlField(
                url,
                { url = it },
                stringResource(R.string.webdav_base_url),
                addressHint,
                modifier = Modifier.focusRequester(urlFocus),
                enabled = !busy,
                isError = url.isNotBlank() && base == null,
                actions = KeyboardActions(onNext = { alternateFocus.requestFocus() }),
            )
            SourceUrlField(
                alternateUrl,
                { alternateUrl = it },
                stringResource(R.string.alternate_server_url),
                addressHint,
                modifier = Modifier.focusRequester(alternateFocus),
                enabled = !busy,
                isError = !alternateValid,
                actions = KeyboardActions(onNext = { userFocus.requestFocus() }),
            )
            if (base?.isHttps == false || alternate?.isHttps == false) {
                Text(stringResource(R.string.media_http_warning), color = MaterialTheme.colorScheme.error)
            }
            if (alternate != null) {
                Text(stringResource(R.string.media_alternate_credentials), style = MaterialTheme.typography.bodySmall)
            }
            OutlinedTextField(
                user,
                { user = it },
                Modifier.fillMaxWidth().focusRequester(userFocus),
                enabled = !busy,
                singleLine = true,
                label = { Text(stringResource(R.string.network_username)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                keyboardActions = KeyboardActions(onNext = { passFocus.requestFocus() }),
            )
            OutlinedTextField(
                password,
                { password = it },
                Modifier.fillMaxWidth().focusRequester(passFocus),
                enabled = !busy,
                singleLine = true,
                label = { Text(stringResource(R.string.network_password)) },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(
                    onDone = {
                        if (canSave) submit(null) else focusManager.clearFocus()
                    },
                ),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.network_test), Modifier.weight(1f))
                DarkSwitchTheme {
                    Switch(checked = testBeforeSave, onCheckedChange = { testBeforeSave = it }, enabled = !busy)
                }
            }
            if (busy) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
            if (failure) Text(error, color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun SourceUrlField(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    hint: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isError: Boolean = false,
    done: Boolean = false,
    actions: KeyboardActions = KeyboardActions.Default,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        placeholder = { Text(hint) },
        enabled = enabled,
        isError = isError,
        singleLine = true,
        modifier = modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Uri,
            imeAction = if (done) ImeAction.Done else ImeAction.Next,
        ),
        keyboardActions = actions,
        supportingText = if (WebDavClient.isExplicitHttp(value)) {
            { Text(stringResource(R.string.webdav_http_hint), color = MaterialTheme.colorScheme.tertiary) }
        } else {
            null
        },
    )
}
