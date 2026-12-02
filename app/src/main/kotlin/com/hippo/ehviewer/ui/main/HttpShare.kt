package com.hippo.ehviewer.ui.main

import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ehviewer.core.i18n.R
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.asMutableState
import com.hippo.ehviewer.library.ZipAsDirListing
import com.hippo.ehviewer.library.mimeTypeForFileName
import com.hippo.ehviewer.provider.ExternalHttpStreamServer
import com.hippo.ehviewer.provider.HttpShareAccessControl
import com.hippo.ehviewer.provider.HttpShareAccessDecision
import com.hippo.ehviewer.provider.requestStreamNotificationPermission
import com.hippo.ehviewer.smb.SmbPasswordStore
import com.hippo.ehviewer.smb.SmbRepository
import com.hippo.ehviewer.ui.OpenFileExternally
import com.hippo.ehviewer.ui.theme.snackbarContainerColor
import com.hippo.ehviewer.ui.theme.snackbarDismissButtonColors
import com.hippo.ehviewer.ui.theme.snackbarDismissContentColor
import com.hippo.ehviewer.ui.tools.DialogState
import com.hippo.ehviewer.ui.tools.dialog
import com.hippo.ehviewer.util.addTextToClipboard
import com.hippo.ehviewer.webdav.WebDavPasswordStore
import com.hippo.ehviewer.webdav.WebDavRepository
import java.io.IOException
import kotlin.coroutines.resume
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class HttpShareItem(
    val id: String,
    val dirKey: String,
    val title: String,
    val url: String,
    val isFolder: Boolean,
)

/**
 * Files and folders for one selection share. The LAN session root lists them.
 * Duplicate names get a numeric suffix so every link stays distinct.
 */
class HttpSelectionListing {
    internal var network: Boolean = false
        private set
    private val files = LinkedHashMap<String, ExternalHttpStreamServer.FileEntry>()
    private val folders = LinkedHashMap<String, ExternalHttpStreamServer.HttpDirSource>()

    fun addFile(
        name: String,
        network: Boolean,
        entry: (uniqueName: String) -> ExternalHttpStreamServer.FileEntry,
    ) {
        this.network = this.network || network
        val key = uniqueName(name)
        files[key] = entry(key)
    }

    fun addFolder(
        name: String,
        source: ExternalHttpStreamServer.HttpDirSource,
        network: Boolean,
    ) {
        this.network = this.network || network
        folders[uniqueName(name)] = source
    }

    fun isEmpty(): Boolean = files.isEmpty() && folders.isEmpty()

    internal fun toDirSource(): ExternalHttpStreamServer.HttpDirSource = object : ExternalHttpStreamServer.HttpDirSource {
        override fun list(relativeDir: String): ExternalHttpStreamServer.HttpDirIndex {
            val rel = ExternalHttpStreamServer.normalizeRelativePath(relativeDir)
            if (rel.isNotEmpty() && !ExternalHttpStreamServer.isSafeRelativePath(rel)) {
                return ExternalHttpStreamServer.HttpDirIndex()
            }
            if (rel.isEmpty()) {
                return ExternalHttpStreamServer.HttpDirIndex(
                    files = files.keys.toList(),
                    dirs = folders.keys.toList(),
                )
            }
            val slash = rel.indexOf('/')
            val head = if (slash < 0) rel else rel.substring(0, slash)
            val rest = if (slash < 0) "" else rel.substring(slash + 1)
            return folder(head)?.list(rest) ?: ExternalHttpStreamServer.HttpDirIndex()
        }

        override fun open(relativeFile: String): ExternalHttpStreamServer.FileEntry? {
            if (!ExternalHttpStreamServer.isSafeRelativePath(relativeFile)) return null
            val rel = ExternalHttpStreamServer.normalizeRelativePath(relativeFile)
            file(rel)?.let { return it }
            val slash = rel.indexOf('/')
            if (slash < 0) return null
            return folder(rel.substring(0, slash))?.open(rel.substring(slash + 1))
        }

        private fun file(name: String): ExternalHttpStreamServer.FileEntry? = files[name] ?: files.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

        private fun folder(name: String): ExternalHttpStreamServer.HttpDirSource? = folders[name] ?: folders.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
    }

    private fun uniqueName(raw: String): String {
        val leaf = raw.substringAfterLast('/').substringAfterLast('\\').trim()
        val base = leaf.takeIf { ExternalHttpStreamServer.isSafeFileName(it) } ?: "item"
        if (base !in files && base !in folders) return base
        var i = 2
        while ("$base ($i)" in files || "$base ($i)" in folders) i++
        return "$base ($i)"
    }
}

/**
 * LAN HTTP shares started from folder-view overflow. Each share is a session on
 * the dedicated 0.0.0.0 listener (not the loopback player server).
 */
object HttpShare {
    private val _items = MutableStateFlow<List<HttpShareItem>>(emptyList())
    val items: StateFlow<List<HttpShareItem>> = _items

    /**
     * Zip-as-dir presents archives as folders. HTTP-share the zip file itself —
     * Open / Share already stream that file (members via [ZipAsDirListing.zipMemberPath]).
     */
    fun zipFileRelativeForFolderShare(remoteRelative: String): String? = ZipAsDirListing.splitZipBrowsePath(remoteRelative)?.first

    fun stopAll() {
        val current = _items.value
        if (current.isEmpty()) return
        _items.value = emptyList()
        for (item in current) {
            ExternalHttpStreamServer.removeShareSession(item.id)
        }
    }

    suspend fun startLocalFile(
        context: Context,
        pathStr: String,
        displayName: String,
        mimeType: String = mimeTypeForFileName(displayName),
    ): HttpShareItem = startShare(
        context = context,
        dirKey = "share-local-file:$pathStr",
        title = displayName,
        network = false,
        fileName = displayName,
    ) { session ->
        session.put(OpenFileExternally.localFileEntry(pathStr, displayName, mimeType))
    }

    suspend fun startLocalFolder(
        context: Context,
        dirPathStr: String,
        displayName: String,
        gallery: Boolean = false,
    ): HttpShareItem = startShare(
        context = context,
        dirKey = if (gallery) "share-local-gallery:$dirPathStr" else "share-local-dir:$dirPathStr",
        title = displayName,
        network = false,
        fileName = "",
        gallery = gallery,
    ) { session ->
        val base = OpenFileExternally.localShareDirSource(dirPathStr)
        session.dirSource = if (gallery) OpenFileExternally.galleryOnlyDirSource(base) else base
    }

    suspend fun startSmbFile(
        context: Context,
        sourceId: Long,
        remoteRelativeFile: String,
        displayName: String,
        mimeType: String = mimeTypeForFileName(displayName),
    ): HttpShareItem {
        requestStreamNotificationPermission(context)
        return startShare(
            context = context,
            dirKey = "share-smb-file:$sourceId:$remoteRelativeFile",
            title = displayName,
            network = true,
            fileName = displayName,
        ) { session ->
            val source = SmbRepository.load(sourceId) ?: throw IOException("SMB source missing")
            val password = SmbPasswordStore.get(sourceId)
            session.put(
                OpenFileExternally.smbFileEntry(
                    source,
                    password,
                    remoteRelativeFile,
                    displayName,
                    mimeType,
                    sizeBytes = -1L,
                ),
            )
        }
    }

    suspend fun startSmbFolder(
        context: Context,
        sourceId: Long,
        remoteRelativeDir: String,
        displayName: String,
        gallery: Boolean = false,
    ): HttpShareItem {
        requestStreamNotificationPermission(context)
        return startShare(
            context = context,
            dirKey = if (gallery) "share-smb-gallery:$sourceId:$remoteRelativeDir" else "share-smb-dir:$sourceId:$remoteRelativeDir",
            title = displayName,
            network = true,
            fileName = "",
            gallery = gallery,
        ) { session ->
            val source = SmbRepository.load(sourceId) ?: throw IOException("SMB source missing")
            val password = SmbPasswordStore.get(sourceId)
            val base = OpenFileExternally.smbHtmlDirSource(source, password, remoteRelativeDir)
            session.dirSource = if (gallery) OpenFileExternally.galleryOnlyDirSource(base) else base
        }
    }

    suspend fun startWebDavFile(
        context: Context,
        sourceId: Long,
        remoteRelativeFile: String,
        displayName: String,
        mimeType: String = mimeTypeForFileName(displayName),
    ): HttpShareItem {
        requestStreamNotificationPermission(context)
        return startShare(
            context = context,
            dirKey = "share-dav-file:$sourceId:$remoteRelativeFile",
            title = displayName,
            network = true,
            fileName = displayName,
        ) { session ->
            val source = WebDavRepository.load(sourceId) ?: throw IOException("WebDAV source missing")
            val password = WebDavPasswordStore.get(sourceId)
            session.put(
                OpenFileExternally.webDavFileEntry(
                    source,
                    password,
                    remoteRelativeFile,
                    displayName,
                    mimeType,
                    sizeBytes = -1L,
                ),
            )
        }
    }

    suspend fun startWebDavFolder(
        context: Context,
        sourceId: Long,
        remoteRelativeDir: String,
        displayName: String,
        gallery: Boolean = false,
    ): HttpShareItem {
        requestStreamNotificationPermission(context)
        return startShare(
            context = context,
            dirKey = if (gallery) "share-dav-gallery:$sourceId:$remoteRelativeDir" else "share-dav-dir:$sourceId:$remoteRelativeDir",
            title = displayName,
            network = true,
            fileName = "",
            gallery = gallery,
        ) { session ->
            val source = WebDavRepository.load(sourceId) ?: throw IOException("WebDAV source missing")
            val password = WebDavPasswordStore.get(sourceId)
            val base = OpenFileExternally.webDavHtmlDirSource(source, password, remoteRelativeDir)
            session.dirSource = if (gallery) OpenFileExternally.galleryOnlyDirSource(base) else base
        }
    }

    /**
     * One LAN session whose index lists every file and folder [contribute] adds.
     * Sharing the same [dirKey] again replaces the previous list.
     */
    suspend fun startSelection(
        context: Context,
        title: String,
        dirKey: String,
        contribute: suspend (HttpSelectionListing) -> Unit,
    ): HttpShareItem {
        val listing = HttpSelectionListing()
        withIOContext { contribute(listing) }
        if (listing.isEmpty()) {
            throw IOException(context.getString(R.string.browse_action_not_supported))
        }
        find(dirKey)?.let { stop(it.id) }
        return startShare(
            context = context,
            dirKey = dirKey,
            title = title,
            network = listing.network,
            fileName = "",
        ) { session ->
            session.dirSource = listing.toDirSource()
        }
    }

    fun stop(id: String) {
        ExternalHttpStreamServer.removeShareSession(id)
        _items.update { list -> list.filterNot { it.id == id } }
    }

    fun revokeSessionAccess() {
        HttpShareAccessControl.revokeSessionAccess()
        refreshAllTokens()
    }

    fun revokeAllAccess() {
        HttpShareAccessControl.revokeAllAccess()
        refreshAllTokens()
    }

    private fun refreshAllTokens() {
        val remapped = ExternalHttpStreamServer.refreshShareSessionTokens()
        if (remapped.isEmpty()) return
        _items.update { list ->
            list.map { item ->
                val newId = remapped[item.id] ?: return@map item
                item.copy(
                    id = newId,
                    url = item.url.replace("/s/${item.id}/", "/s/$newId/"),
                )
            }
        }
    }

    fun find(dirKey: String): HttpShareItem? = _items.value.firstOrNull { it.dirKey == dirKey }

    private suspend fun startShare(
        context: Context,
        dirKey: String,
        title: String,
        network: Boolean,
        fileName: String,
        gallery: Boolean = false,
        configure: suspend (ExternalHttpStreamServer.Session) -> Unit,
    ): HttpShareItem {
        requestStreamNotificationPermission(context)
        find(dirKey)?.let { existing ->
            if (ExternalHttpStreamServer.hasShareSession(existing.id)) {
                if (gallery) {
                    ExternalHttpStreamServer.findShareSessionByDirKey(dirKey)?.galleryMode = true
                }
                return existing
            }
            stop(existing.id)
        }
        val item = withIOContext {
            val host = LanAddresses.preferredHost()
                ?: throw IOException(context.getString(R.string.browse_http_share_no_address))
            val (session, reused) = ExternalHttpStreamServer.obtainShareSession(network, dirKey)
            try {
                if (!reused) configure(session)
                if (title.isNotBlank()) session.title = title
                if (gallery) session.galleryMode = true
            } catch (e: Throwable) {
                if (!reused) ExternalHttpStreamServer.removeShareSession(session.id)
                throw e
            }
            val url = ExternalHttpStreamServer.lanUriFor(session.id, fileName, host).toString()
            HttpShareItem(
                id = session.id,
                dirKey = dirKey,
                title = title,
                url = url,
                isFolder = fileName.isEmpty(),
            )
        }
        _items.update { list ->
            list.filterNot { it.id == item.id || it.dirKey == item.dirKey } + item
        }
        return item
    }
}

context(_: DialogState, ctx: Context)
suspend fun awaitHttpShareQr(item: HttpShareItem) = dialog { cont ->
    val liveItems by HttpShare.items.collectAsState()
    val current = liveItems.firstOrNull { it.dirKey == item.dirKey } ?: item
    val qr = remember(current.url) { encodeQrBitmap(current.url).asImageBitmap() }
    var ipAccessControl by Settings.httpShareIpAccessControl.asMutableState()
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { cont.resume(Unit) },
        confirmButton = {
            TextButton(onClick = { cont.resume(Unit) }, shapes = ButtonDefaults.shapes()) {
                Text(text = stringResource(id = android.R.string.ok))
            }
        },
        dismissButton = {
            Row {
                TextButton(
                    onClick = { with(ctx) { addTextToClipboard(current.url) } },
                    shapes = ButtonDefaults.shapes(),
                ) {
                    Text(text = stringResource(R.string.browse_http_share_copy))
                }
                TextButton(
                    onClick = {
                        HttpShare.stop(current.id)
                        cont.resume(Unit)
                    },
                    shapes = ButtonDefaults.shapes(),
                ) {
                    Text(text = stringResource(R.string.browse_http_share_stop))
                }
            }
        },
        title = {
            Text(
                text = current.title.ifBlank { stringResource(R.string.browse_share_via_http) },
                maxLines = 1,
                softWrap = false,
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Image(
                    bitmap = qr,
                    contentDescription = current.url,
                    modifier = Modifier
                        .size(220.dp)
                        .padding(bottom = 16.dp),
                )
                SelectionContainer {
                    Text(
                        text = current.url,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                    )
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { ipAccessControl = !ipAccessControl },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.settings_http_share_ip_access_control),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(
                        checked = ipAccessControl,
                        onCheckedChange = { ipAccessControl = it },
                    )
                }
                if (ipAccessControl) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                scope.launch {
                                    withIOContext { HttpShare.revokeSessionAccess() }
                                }
                            }
                            .padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.settings_http_share_revoke_session),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                scope.launch {
                                    withIOContext { HttpShare.revokeAllAccess() }
                                }
                            }
                            .padding(top = 8.dp),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.settings_http_share_revoke_all),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        },
    )
}

@Composable
fun HttpShareAccessPromptDialog() {
    val prompt by HttpShareAccessControl.pendingPrompt.collectAsState()
    val active = prompt ?: return
    AlertDialog(
        onDismissRequest = { HttpShareAccessControl.dismiss(active.id) },
        title = { Text(text = stringResource(R.string.http_share_access_prompt_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(text = stringResource(R.string.http_share_access_prompt_share, active.shareName))
                SelectionContainer {
                    Text(text = stringResource(R.string.http_share_access_prompt_ip, active.clientIp))
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(
                    onClick = { HttpShareAccessControl.respond(active.id, HttpShareAccessDecision.Block) },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    shapes = ButtonDefaults.shapes(),
                ) {
                    Text(text = stringResource(R.string.http_share_access_block))
                }
                TextButton(
                    onClick = { HttpShareAccessControl.respond(active.id, HttpShareAccessDecision.Session) },
                    shapes = ButtonDefaults.shapes(),
                ) {
                    Text(text = stringResource(R.string.http_share_access_session))
                }
                TextButton(
                    onClick = { HttpShareAccessControl.respond(active.id, HttpShareAccessDecision.Always) },
                    shapes = ButtonDefaults.shapes(),
                ) {
                    Text(text = stringResource(R.string.http_share_access_always))
                }
            }
        },
    )
}

@Composable
fun HttpShareSnackbars(
    onShare: (HttpShareItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val items by HttpShare.items.collectAsState()
    if (items.isEmpty()) return
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items.forEach { item ->
            Snackbar(
                modifier = Modifier.padding(bottom = 8.dp),
                containerColor = snackbarContainerColor(),
                contentColor = snackbarDismissContentColor(),
                dismissAction = {
                    TextButton(
                        onClick = { HttpShare.stop(item.id) },
                        colors = snackbarDismissButtonColors(),
                    ) {
                        Text(stringResource(R.string.browse_http_share_stop))
                    }
                },
            ) {
                Text(
                    text = stringResource(R.string.browse_http_share_snackbar, item.title),
                    modifier = Modifier.fillMaxWidth().clickable { onShare(item) },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
