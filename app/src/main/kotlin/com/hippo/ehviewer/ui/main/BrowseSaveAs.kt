package com.hippo.ehviewer.ui.main

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.SnackbarHostState
import androidx.core.content.FileProvider
import com.ehviewer.core.database.model.SmbSourceEntity
import com.ehviewer.core.database.model.WebDavSourceEntity
import com.ehviewer.core.files.delete
import com.ehviewer.core.files.exists
import com.ehviewer.core.files.isDirectory
import com.ehviewer.core.files.list
import com.ehviewer.core.files.mkdirs
import com.ehviewer.core.files.openFileDescriptor
import com.ehviewer.core.files.toOkioPath
import com.ehviewer.core.files.toUri
import com.ehviewer.core.i18n.R
import com.ehviewer.core.util.withIOContext
import com.ehviewer.core.util.withUIContext
import com.hippo.ehviewer.BuildConfig.APPLICATION_ID
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.download.downloadLocation
import com.hippo.ehviewer.library.GENERIC_FILE_MIME
import com.hippo.ehviewer.library.MediaStorePublish
import com.hippo.ehviewer.library.OriginDiskCache
import com.hippo.ehviewer.library.ZipAsDirListing
import com.hippo.ehviewer.library.ZipCentralDirectory
import com.hippo.ehviewer.library.ZipPaths
import com.hippo.ehviewer.library.isProtectedSystemName
import com.hippo.ehviewer.library.mimeTypeForFileName
import com.hippo.ehviewer.library.needsOpenCacheConfirm
import com.hippo.ehviewer.library.withLocalZipCentralDirectory
import com.hippo.ehviewer.smb.SmbArchiveByteSource
import com.hippo.ehviewer.smb.SmbGateway
import com.hippo.ehviewer.smb.SmbPasswordStore
import com.hippo.ehviewer.smb.SmbRepository
import com.hippo.ehviewer.ui.OpenFileExternally
import com.hippo.ehviewer.ui.keepNoMediaFileStatus
import com.hippo.ehviewer.util.FileUtils
import com.hippo.ehviewer.util.awaitActivityResult
import com.hippo.ehviewer.util.displayPath
import com.hippo.ehviewer.webdav.WebDavArchiveByteSource
import com.hippo.ehviewer.webdav.WebDavClient
import com.hippo.ehviewer.webdav.WebDavGateway
import com.hippo.ehviewer.webdav.WebDavPasswordStore
import com.hippo.ehviewer.webdav.WebDavRepository
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import moe.tarsin.coroutines.runSuspendCatching
import moe.tarsin.snackbar
import moe.tarsin.string
import okio.Path
import okio.Path.Companion.toPath
import splitties.init.appCtx

/**
 * Browse overflow **Save to…** (SAF picker, same as reader long-press [saveTo]) and
 * **Share**. Directories stay a stub — only files.
 *
 * Local files share in place via [OpenFileExternally.shareableLocalUri] (no cache copy).
 * Network / remote zip-member shares land in the origin disk cache via
 * [BrowseOriginCache] (same file and download as Open). A fresh hit skips the
 * download; a size mismatch or remote last-write newer than the cache mtime
 * re-downloads. Then a display-name staging copy under `cache/share_send` is
 * handed to ACTION_SEND.
 * The origin file is pinned so [OriginDiskCache] LRU cannot delete it while the
 * share target still reads.
 *
 * Save to… uses that same origin file: a fresh Open/Share hit is copied to the
 * SAF destination instead of downloading again. Miss / stale size or mtime still
 * streams from the server (and does not populate the origin cache).
 */
object BrowseSaveAs {
    private const val SAVE_EXTRACT_MAX_BYTES = 512L * 1024L * 1024L
    private const val SHARE_PIN_MS = 10 * 60 * 1000L
    private val sharePinScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Parallel converts can pick the same local name before either file exists.
     * The empty file is created under the lock so the next caller sees it.
     */
    private val convertNameLock = Any()
    private const val URI_FLAGS =
        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    context(_: SnackbarHostState, ctx: Context)
    suspend fun saveLocalFile(path: Path, displayName: String) = saveCatching {
        pickCreateFile(displayName)?.let { uri ->
            val ok = string(R.string.browse_saved, uri.displayPath ?: displayName)
            BrowseSaveTransfers.start(displayName, ok) { counter ->
                withIOContext { writeLocalFile(path, uri, counter) }
            }
        }
    }

    context(_: SnackbarHostState, ctx: Context)
    suspend fun saveLocalFolder(dir: Path, displayName: String, relativeName: String) = saveCatching {
        val destRoot = pickSaveDirectory() ?: return@saveCatching
        val dest = uniqueChildDir(destRoot, displayName.ifEmpty { "folder" })
        val name = displayName.ifEmpty { dest.name }
        val ok = string(R.string.browse_saved, dest.toUri().displayPath ?: dest.toString())
        BrowseSaveTransfers.start(name, ok) { counter ->
            withIOContext {
                val zipSeg = ZipAsDirListing.zipFileSegment(relativeName, displayName)
                if (zipSeg != null) {
                    val inner = ZipAsDirListing.zipInnerPrefix(relativeName)
                    val active = coroutineContext
                    withLocalZipCentralDirectory(dir) { cd ->
                        copyZipFolder(cd, inner, dest, counter, active)
                    } ?: error("Cannot read ZIP")
                } else {
                    copyLocalDir(dir, dest, counter)
                }
            }
        }
    }

    context(_: SnackbarHostState, ctx: Context)
    suspend fun saveSmbFile(sourceId: Long, relativeFile: String, displayName: String) = saveCatching {
        val (source, password) = smbCreds(sourceId)
        pickCreateFile(displayName)?.let { uri ->
            val ok = string(R.string.browse_saved, uri.displayPath ?: displayName)
            BrowseSaveTransfers.start(displayName, ok) { counter ->
                withIOContext {
                    ctx.contentResolver.openOutputStream(uri)?.use { out ->
                        writeSmbFile(source, password, relativeFile, CountingOutputStream(out, counter))
                    } ?: error("Cannot write destination")
                }
            }
        }
    }

    context(_: SnackbarHostState, ctx: Context)
    suspend fun saveSmbFolder(
        sourceId: Long,
        relativeDir: String,
        displayName: String,
    ) = saveCatching {
        val (source, password) = smbCreds(sourceId)
        val destRoot = pickSaveDirectory() ?: return@saveCatching
        val dest = uniqueChildDir(destRoot, displayName.ifEmpty { "folder" })
        val ok = string(R.string.browse_saved, dest.toUri().displayPath ?: dest.toString())
        BrowseSaveTransfers.start(displayName.ifEmpty { dest.name }, ok) { counter ->
            withIOContext { copySmbDir(source, password, relativeDir, dest, counter) }
        }
    }

    context(_: SnackbarHostState, ctx: Context)
    suspend fun saveWebDavFile(sourceId: Long, relativeFile: String, displayName: String) = saveCatching {
        val (source, password) = webDavCreds(sourceId)
        pickCreateFile(displayName)?.let { uri ->
            val ok = string(R.string.browse_saved, uri.displayPath ?: displayName)
            BrowseSaveTransfers.start(displayName, ok) { counter ->
                withIOContext {
                    ctx.contentResolver.openOutputStream(uri)?.use { out ->
                        writeWebDavFile(source, password, relativeFile, CountingOutputStream(out, counter))
                    } ?: error("Cannot write destination")
                }
            }
        }
    }

    context(_: SnackbarHostState, ctx: Context)
    suspend fun saveWebDavFolder(
        sourceId: Long,
        relativeDir: String,
        displayName: String,
    ) = saveCatching {
        val (source, password) = webDavCreds(sourceId)
        val destRoot = pickSaveDirectory() ?: return@saveCatching
        val dest = uniqueChildDir(destRoot, displayName.ifEmpty { "folder" })
        val ok = string(R.string.browse_saved, dest.toUri().displayPath ?: dest.toString())
        BrowseSaveTransfers.start(displayName.ifEmpty { dest.name }, ok) { counter ->
            withIOContext { copyWebDavDir(source, password, relativeDir, dest, counter) }
        }
    }

    context(_: SnackbarHostState, ctx: Context)
    suspend fun shareLocalFile(path: Path, displayName: String) = saveCatching {
        val mime = shareMime(displayName)
        val uri = withIOContext {
            OpenFileExternally.shareableLocalUri(path.toString(), displayName, mime)
        }
        withUIContext { sendShareUri(ctx, uri, displayName, mime) }
    }

    context(_: SnackbarHostState, ctx: Context)
    suspend fun shareSmbFile(sourceId: Long, relativeFile: String, displayName: String) = saveCatching {
        val (source, password) = smbCreds(sourceId)
        shareRemote(
            ctx,
            displayName,
            hit = { BrowseOriginCache.smbFreshHit(source, password, relativeFile) },
            size = { BrowseOriginCache.smbSize(source, password, relativeFile) },
            ensure = { counter ->
                BrowseOriginCache.ensureSmb(source, password, relativeFile, displayName, counter)
            },
        )
    }

    context(_: SnackbarHostState, ctx: Context)
    suspend fun shareWebDavFile(sourceId: Long, relativeFile: String, displayName: String) = saveCatching {
        val (source, password) = webDavCreds(sourceId)
        shareRemote(
            ctx,
            displayName,
            hit = { BrowseOriginCache.webDavFreshHit(source, password, relativeFile) },
            size = { BrowseOriginCache.webDavSize(source, password, relativeFile) },
            ensure = { counter ->
                BrowseOriginCache.ensureWebDav(source, password, relativeFile, displayName, counter)
            },
        )
    }

    private suspend fun shareRemote(
        ctx: Context,
        displayName: String,
        hit: suspend () -> Path?,
        size: suspend () -> Long?,
        ensure: suspend (ByteCounter) -> Path,
    ) {
        val cached = withIOContext { hit() }
        if (cached != null) {
            shareCachedFile(ctx, cached, displayName)
            return
        }
        val bytes = withIOContext { size() }
        val confirm = if (needsOpenCacheConfirm(bytes)) {
            BrowseSaveTransfers.confirmMessage(bytes!!, R.string.browse_share_large_message)
        } else {
            null
        }
        BrowseSaveTransfers.start(
            displayName,
            confirmMessage = confirm,
            confirmAction = ctx.getString(R.string.share),
        ) { counter ->
            val path = withIOContext { ensure(counter) }
            shareCachedFile(ctx, path, displayName)
        }
    }

    context(_: SnackbarHostState, _: Context)
    private suspend inline fun saveCatching(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            snackbar(string(R.string.browse_save_failed) + " " + (e.message ?: e.toString()))
        }
    }

    context(_: SnackbarHostState, ctx: Context)
    private suspend fun pickCreateFile(displayName: String): Uri? {
        val filename = FileUtils.sanitizeFilename(displayName)
        if (!Settings.askWhereToSave.value) return createDefaultSaveFile(filename).toUri()
        val mime = createDocumentMime(displayName)
        return runSuspendCatching {
            awaitActivityResult(ActivityResultContracts.CreateDocument(mime), filename)
        }.onFailure {
            snackbar(string(R.string.error_cant_find_activity))
        }.getOrNull()
    }

    context(_: SnackbarHostState, ctx: Context)
    private suspend fun pickTreeDir(): Path? = pickTreeDir { snackbar(string(it)) }

    context(ctx: Context)
    private suspend fun pickTreeDir(onError: suspend (Int) -> Unit): Path? {
        val treeUri = runSuspendCatching {
            awaitActivityResult(ActivityResultContracts.OpenDocumentTree(), null)
        }.onFailure {
            if (it is CancellationException) throw it
            onError(R.string.error_cant_find_activity)
        }.getOrNull() ?: return null
        val path = runCatching {
            withIOContext {
                ctx.contentResolver.takePersistableUriPermission(treeUri, URI_FLAGS)
                val doc = DocumentsContract.buildDocumentUriUsingTree(
                    treeUri,
                    DocumentsContract.getTreeDocumentId(treeUri),
                )
                doc.toOkioPath().also { check(it.isDirectory) { "$it is not a directory" } }
            }
        }.getOrElse {
            if (it is CancellationException) throw it
            onError(R.string.browse_save_failed)
            return null
        }
        return path
    }

    /** Use the configured conversion folder or ask for a destination. */
    context(_: SnackbarHostState, _: Context)
    internal suspend fun pickConvertDirectory(): Path? = pickConvertDirectory { snackbar(string(it)) }

    context(_: Context)
    internal suspend fun pickConvertDirectory(onError: suspend (Int) -> Unit): Path? = if (!Settings.browseAskWhereToSave.value) {
        configuredConvertDirectory() ?: pickTreeDir(onError)
    } else {
        pickTreeDir(onError)
    }

    internal suspend fun configuredConvertDirectory(): Path? = withIOContext {
        Settings.imageConversionLocation.value
            ?.let { saved ->
                runCatching {
                    val treeUri = Uri.parse(saved)
                    DocumentsContract.buildDocumentUriUsingTree(
                        treeUri,
                        DocumentsContract.getTreeDocumentId(treeUri),
                    ).toOkioPath()
                }.getOrNull()
            }
            ?.takeIf { runCatching { it.isDirectory }.getOrDefault(false) }
    }

    /** Disabling prompts requires a usable default folder; cancellation keeps prompts enabled. */
    context(_: SnackbarHostState, _: Context)
    internal suspend fun updateAskWhereToSave(ask: Boolean) {
        if (!ask && configuredConvertDirectory() == null) {
            val directory = pickTreeDir() ?: return
            withIOContext { keepNoMediaFileStatus(directory) }
            val documentUri = directory.toUri()
            val treeUri = DocumentsContract.buildTreeDocumentUri(
                documentUri.authority!!,
                DocumentsContract.getTreeDocumentId(documentUri),
            )
            Settings.imageConversionLocation.value = treeUri.toString()
        }
        Settings.browseAskWhereToSave.value = ask
    }

    /** Like conversion prompts, keep Save to… prompts enabled until a default folder is usable. */
    context(_: SnackbarHostState, _: Context)
    internal suspend fun updateAskForSaveDestination(ask: Boolean) {
        if (!ask) {
            val configured = try {
                configuredSaveDirectory()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
            if (configured == null) {
                val directory = pickTreeDir() ?: return
                withIOContext { keepNoMediaFileStatus(directory) }
                downloadLocation = directory
            }
        }
        Settings.askWhereToSave.value = ask
    }

    /** Same tree picker as Save to… for a folder destination. */
    context(_: SnackbarHostState, _: Context)
    internal suspend fun pickSaveDirectory(): Path? = if (Settings.askWhereToSave.value) {
        pickTreeDir()
    } else {
        try {
            configuredSaveDirectory()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            snackbar(string(R.string.invalid_download_location))
            null
        }
    }

    /** The same persisted folder as Download settings; app-private defaults are created lazily. */
    internal suspend fun configuredSaveDirectory(): Path = withIOContext {
        val directory = downloadLocation
        if (directory.toString().startsWith('/')) File(directory.toString()).mkdirs()
        check(directory.isDirectory) { "Download location is unavailable" }
        directory
    }

    /** Reserve a new document without truncating an existing local file. */
    internal suspend fun createDefaultSaveFile(displayName: String): Path = withIOContext {
        val directory = configuredSaveDirectory()
        val safe = FileUtils.sanitizeFilename(displayName)
        if (directory.toString().startsWith('/')) {
            synchronized(convertNameLock) {
                var destination = directory / uniqueConvertName(directory, safe)
                while (!destination.toFile().createNewFile()) destination = directory / uniqueConvertName(directory, safe)
                destination
            }
        } else {
            directory.createSafChild(safe, createDocumentMime(safe))
        }
    }

    /** Batch Save to…: write one local file under [dir]. */
    internal suspend fun saveLocalFileInto(dir: Path, path: Path, displayName: String): Boolean = saveIntoCatching {
        withIOContext {
            dir.createChildFile(uniqueConvertName(dir, displayName)).use { out ->
                writeLocalBytes(path, out)
            }
        }
    }

    /** Batch Save to…: copy one local folder under [dir]. */
    internal suspend fun saveLocalFolderInto(
        dir: Path,
        src: Path,
        displayName: String,
        relativeName: String,
    ): Boolean = saveIntoCatching {
        withIOContext {
            val dest = uniqueChildDir(dir, displayName.ifEmpty { "folder" })
            val zipSeg = ZipAsDirListing.zipFileSegment(relativeName, displayName)
            if (zipSeg != null) {
                val inner = ZipAsDirListing.zipInnerPrefix(relativeName)
                val active = coroutineContext
                withLocalZipCentralDirectory(src) { cd ->
                    copyZipFolder(cd, inner, dest, ByteCounter(), active)
                } ?: error("Cannot read ZIP")
            } else {
                copyLocalDir(src, dest, ByteCounter())
            }
        }
    }

    /** Batch Save to…: write one SMB file under [dir]. */
    internal suspend fun saveSmbFileInto(
        dir: Path,
        sourceId: Long,
        relativeFile: String,
        displayName: String,
    ): Boolean = saveIntoCatching {
        val (source, password) = smbCreds(sourceId)
        withIOContext {
            dir.createChildFile(uniqueConvertName(dir, displayName)).use { out ->
                writeSmbFile(source, password, relativeFile, out)
            }
        }
    }

    /** Batch Save to…: copy one SMB folder under [dir]. */
    internal suspend fun saveSmbFolderInto(
        dir: Path,
        sourceId: Long,
        relativeDir: String,
        displayName: String,
    ): Boolean = saveIntoCatching {
        val (source, password) = smbCreds(sourceId)
        withIOContext {
            val dest = uniqueChildDir(dir, displayName.ifEmpty { "folder" })
            copySmbDir(source, password, relativeDir, dest, ByteCounter())
        }
    }

    /** Batch Save to…: write one WebDAV file under [dir]. */
    internal suspend fun saveWebDavFileInto(
        dir: Path,
        sourceId: Long,
        relativeFile: String,
        displayName: String,
    ): Boolean = saveIntoCatching {
        val (source, password) = webDavCreds(sourceId)
        withIOContext {
            dir.createChildFile(uniqueConvertName(dir, displayName)).use { out ->
                writeWebDavFile(source, password, relativeFile, out)
            }
        }
    }

    /** Batch Save to…: copy one WebDAV folder under [dir]. */
    internal suspend fun saveWebDavFolderInto(
        dir: Path,
        sourceId: Long,
        relativeDir: String,
        displayName: String,
    ): Boolean = saveIntoCatching {
        val (source, password) = webDavCreds(sourceId)
        withIOContext {
            val dest = uniqueChildDir(dir, displayName.ifEmpty { "folder" })
            copyWebDavDir(source, password, relativeDir, dest, ByteCounter())
        }
    }

    private suspend fun saveIntoCatching(block: suspend () -> Unit): Boolean = try {
        block()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        false
    }

    /** Writes [source] into [dir] as [displayName]. A local name that already exists gets a suffix. */
    internal fun writeConvertFile(dir: Path, displayName: String, source: File): Path {
        val safe = FileUtils.sanitizeFilename(displayName)
        if (dir.toString().startsWith('/')) {
            val dest = synchronized(convertNameLock) {
                val reserved = dir / uniqueConvertName(dir, safe)
                reserved.sink().close()
                reserved
            }
            try {
                source.inputStream().use { input -> dest.sink().use { input.copyTo(it) } }
            } catch (t: Throwable) {
                runCatching { dest.delete() }
                throw t
            }
            MediaStorePublish.indexConvertedFile(dest)
            return dest
        }
        val name = safe
        val child = dir.createSafChild(name, createDocumentMime(name))
        MediaStorePublish.holdConvertedDocument(child)
        try {
            child.toUri().openOutputStream().use { out ->
                source.inputStream().use { it.copyTo(out) }
            }
        } catch (t: Throwable) {
            MediaStorePublish.discardConvertedDocument(child)
            throw t
        }
        MediaStorePublish.indexConvertedFile(child)
        return child
    }

    private fun uniqueConvertName(dir: Path, name: String): String {
        if (!dir.toString().startsWith('/')) return name
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var candidate = name
        var i = 2
        while ((dir / candidate).exists()) {
            candidate = "$stem ($i)$ext"
            i++
        }
        return candidate
    }

    private suspend fun writeLocalFile(path: Path, dest: Uri, counter: ByteCounter) {
        dest.openOutputStream().use { writeLocalBytes(path, CountingOutputStream(it, counter)) }
    }

    private suspend fun writeLocalBytes(path: Path, out: OutputStream) {
        ZipPaths.parse(path)?.let { (zipAbs, member) ->
            val extracted = withLocalZipCentralDirectory(zipAbs.toPath()) { cd ->
                val entry = cd.find(member) ?: error("Missing ZIP member $member")
                cd.extractToStream(entry, out, SAVE_EXTRACT_MAX_BYTES)
            } ?: error("Cannot read ZIP")
            check(extracted) { "Cannot extract $member" }
            return
        }
        copyCounted(path, out)
    }

    internal suspend fun stageLocalForConvert(path: Path): File = stageForConvert { writeLocalBytes(path, it) }

    internal suspend fun stageBytesForConvert(bytes: ByteArray): File = stageForConvert { it.write(bytes) }

    internal suspend fun stageSmbForConvert(sourceId: Long, relativeFile: String): File {
        val (source, password) = smbCreds(sourceId)
        return stageForConvert { writeSmbFile(source, password, relativeFile, it) }
    }

    internal suspend fun stageWebDavForConvert(sourceId: Long, relativeFile: String): File {
        val (source, password) = webDavCreds(sourceId)
        return stageForConvert { writeWebDavFile(source, password, relativeFile, it) }
    }

    private suspend fun stageForConvert(write: suspend (OutputStream) -> Unit): File {
        val tmp = File.createTempFile("still-src", null, appCtx.cacheDir)
        try {
            FileOutputStream(tmp).use { write(it) }
            check(tmp.length() > 0L) { "Empty source" }
            return tmp
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    private fun shareCachedFile(ctx: Context, origin: Path, displayName: String) {
        val originFile = File(origin.toString())
        check(originFile.isFile && originFile.length() > 0L) { "Share cache missing" }
        val pathStr = originFile.absolutePath
        if (pathStr.contains("/cache/share_send/") || pathStr.contains("/temp/")) {
            sendShare(ctx, origin, displayName)
            return
        }
        OriginDiskCache.pinOriginFile(originFile)
        val staged = try {
            stageShareSendFile(originFile, displayName)
        } catch (e: Throwable) {
            OriginDiskCache.unpinOriginFile(originFile)
            throw e
        }
        OriginDiskCache.pinOriginFile(staged)
        try {
            sendShare(ctx, staged.absolutePath.toPath(), displayName)
        } catch (e: Throwable) {
            OriginDiskCache.unpinOriginFile(originFile)
            OriginDiskCache.unpinOriginFile(staged)
            staged.delete()
            throw e
        }
        sharePinScope.launch {
            delay(SHARE_PIN_MS)
            OriginDiskCache.unpinOriginFile(originFile)
            OriginDiskCache.unpinOriginFile(staged)
            staged.delete()
            staged.parentFile?.takeIf { it.name != "share_send" }?.delete()
        }
    }

    private fun stageShareSendFile(origin: File, displayName: String): File {
        val root = File(splitties.init.appCtx.applicationInfo.dataDir, "cache/share_send")
        val key = Integer.toHexString(origin.absolutePath.hashCode())
        val dir = File(root, key).apply { mkdirs() }
        val dest = File(dir, FileUtils.sanitizeFilename(displayName).ifEmpty { "share" })
        if (dest.exists()) dest.delete()
        try {
            java.nio.file.Files.createLink(dest.toPath(), origin.toPath())
        } catch (_: Throwable) {
            origin.copyTo(dest, overwrite = true)
        }
        check(dest.isFile && dest.length() > 0L) { "Share staging failed" }
        return dest
    }

    private fun sendShare(ctx: Context, file: Path, displayName: String) {
        val uri = FileProvider.getUriForFile(ctx, "$APPLICATION_ID.fileprovider", file.toFile())
        sendShareUri(ctx, uri, displayName, shareMime(displayName))
    }

    private fun sendShareUri(ctx: Context, uri: Uri, displayName: String, mime: String) {
        val send = Intent(Intent.ACTION_SEND).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(ctx.contentResolver, displayName, uri)
            type = mime
        }
        try {
            ctx.startActivity(
                Intent.createChooser(send, ctx.getString(R.string.share)).apply {
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                },
            )
        } catch (_: ActivityNotFoundException) {
            error(ctx.getString(R.string.error_cant_find_activity))
        }
    }

    private fun shareMime(displayName: String): String {
        val type = mimeTypeForFileName(displayName)
        return if (type == GENERIC_FILE_MIME || type == "*/*") "application/octet-stream" else type
    }

    private suspend fun copyLocalDir(src: Path, dest: Path, counter: ByteCounter) {
        for (child in src.list()) {
            coroutineContext.ensureActive()
            val name = child.name
            if (skipChildName(name)) continue
            if (child.isDirectory) {
                copyLocalDir(child, dest.createChildDir(name), counter)
            } else {
                dest.createChildFile(name).use { out ->
                    copyCounted(child, out, counter)
                }
            }
        }
    }

    private suspend fun copyCounted(src: Path, dest: Path, counter: ByteCounter) {
        dest.sink().use { output -> copyCounted(src, output, counter) }
    }

    private suspend fun copyCounted(src: Path, dest: OutputStream, counter: ByteCounter? = null) {
        ParcelFileDescriptor.AutoCloseInputStream(src.openFileDescriptor("r")).use { input ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                coroutineContext.ensureActive()
                val n = input.read(buf)
                if (n <= 0) break
                dest.write(buf, 0, n)
                counter?.add(n)
            }
        }
    }

    private suspend fun writeSmbFile(
        source: SmbSourceEntity,
        password: String,
        relativeFile: String,
        out: OutputStream,
    ) {
        if (writeFromOriginCacheIfFresh(
                cheapHit = BrowseOriginCache.smbHit(source.id, relativeFile),
                freshHit = { BrowseOriginCache.smbFreshHit(source, password, relativeFile) },
                out,
            )
        ) {
            return
        }
        ZipAsDirListing.zipMemberPath(relativeFile)?.let { (zipRel, member) ->
            extractRemoteZipMember(
                { SmbArchiveByteSource(source, password, zipRel, pipeline = false, yieldable = true) },
                member,
                out,
            )
            return
        }
        SmbGateway.downloadFile(source, password, relativeFile, out)
    }

    private suspend fun copySmbDir(
        source: SmbSourceEntity,
        password: String,
        relativeDir: String,
        dest: Path,
        counter: ByteCounter,
    ) {
        coroutineContext.ensureActive()
        ZipAsDirListing.splitZipBrowsePath(relativeDir)?.let { (zipRel, inner) ->
            SmbArchiveByteSource(source, password, zipRel, pipeline = false, yieldable = true).use { src ->
                val cd = ZipCentralDirectory.open(src) ?: error("Cannot read ZIP")
                copyZipFolder(cd, inner, dest, counter, coroutineContext)
            }
            return
        }
        val (files, dirs) = SmbGateway.listChildFilesAndDirs(source, password, relativeDir)
        for (name in files) {
            coroutineContext.ensureActive()
            if (skipChildName(name)) continue
            val remote = SmbGateway.joinRelativePath(relativeDir, name)
            dest.createChildFile(name).use { out ->
                writeSmbFile(source, password, remote, CountingOutputStream(out, counter))
            }
        }
        for (name in dirs) {
            coroutineContext.ensureActive()
            if (skipChildName(name)) continue
            copySmbDir(
                source,
                password,
                SmbGateway.joinRelativePath(relativeDir, name),
                dest.createChildDir(name),
                counter,
            )
        }
    }

    private suspend fun writeWebDavFile(
        source: WebDavSourceEntity,
        password: String,
        relativeFile: String,
        out: OutputStream,
    ) {
        if (writeFromOriginCacheIfFresh(
                cheapHit = BrowseOriginCache.webDavHit(source.id, relativeFile),
                freshHit = { BrowseOriginCache.webDavFreshHit(source, password, relativeFile) },
                out,
            )
        ) {
            return
        }
        ZipAsDirListing.zipMemberPath(relativeFile)?.let { (zipRel, member) ->
            extractRemoteZipMember(
                { WebDavArchiveByteSource(source, password, zipRel, pipeline = false) },
                member,
                out,
            )
            return
        }
        WebDavClient.downloadFile(source, password, relativeFile, out)
    }

    /**
     * Copy an Open/Share origin-cache file to [out] when present and still
     * matching remote size + mtime. Cheap disk check first so a miss does not
     * query remote stats. Pin the origin file for the copy so LRU cannot
     * delete it mid-write.
     */
    private suspend fun writeFromOriginCacheIfFresh(
        cheapHit: Path?,
        freshHit: suspend () -> Path?,
        out: OutputStream,
    ): Boolean {
        if (cheapHit == null) return false
        val path = freshHit() ?: return false
        val file = File(path.toString())
        OriginDiskCache.pinOriginFile(file)
        try {
            copyCounted(path, out)
        } finally {
            OriginDiskCache.unpinOriginFile(file)
        }
        return true
    }

    private suspend fun copyWebDavDir(
        source: WebDavSourceEntity,
        password: String,
        relativeDir: String,
        dest: Path,
        counter: ByteCounter,
    ) {
        coroutineContext.ensureActive()
        ZipAsDirListing.splitZipBrowsePath(relativeDir)?.let { (zipRel, inner) ->
            WebDavArchiveByteSource(source, password, zipRel, pipeline = false).use { src ->
                val cd = ZipCentralDirectory.open(src) ?: error("Cannot read ZIP")
                copyZipFolder(cd, inner, dest, counter, coroutineContext)
            }
            return
        }
        val (files, dirs) = WebDavGateway.listChildFilesAndDirs(source, password, relativeDir)
        for (name in files) {
            coroutineContext.ensureActive()
            if (skipChildName(name)) continue
            val remote = WebDavGateway.joinRelative(relativeDir, name)
            dest.createChildFile(name).use { out ->
                writeWebDavFile(source, password, remote, CountingOutputStream(out, counter))
            }
        }
        for (name in dirs) {
            coroutineContext.ensureActive()
            if (skipChildName(name)) continue
            copyWebDavDir(
                source,
                password,
                WebDavGateway.joinRelative(relativeDir, name),
                dest.createChildDir(name),
                counter,
            )
        }
    }

    private fun extractRemoteZipMember(
        openSource: () -> com.hippo.ehviewer.library.ArchiveByteSource,
        member: String,
        out: OutputStream,
    ) {
        openSource().use { src ->
            val cd = ZipCentralDirectory.open(src) ?: error("Cannot read ZIP")
            val entry = cd.find(member) ?: error("Missing ZIP member $member")
            check(cd.extractToStream(entry, out, SAVE_EXTRACT_MAX_BYTES)) { "Cannot extract $member" }
        }
    }

    private fun copyZipFolder(
        cd: ZipCentralDirectory,
        innerPrefix: String,
        dest: Path,
        counter: ByteCounter,
        active: CoroutineContext,
    ) {
        val prefix = ZipAsDirListing.normalizePrefix(innerPrefix)
        val prefixSlash = if (prefix.isEmpty()) "" else "$prefix/"
        val dirs = HashMap<String, Path>()
        dirs[""] = dest
        for (entry in cd.entries) {
            active.ensureActive()
            if (entry.isEncrypted || entry.isDirectory) continue
            val name = entry.name.replace('\\', '/').trimStart('/')
            if (name.isEmpty() || name == "." || name == ".." ||
                name.startsWith("../") || name.contains("/../")
            ) {
                continue
            }
            val rel = if (prefixSlash.isEmpty()) {
                name
            } else if (name.startsWith(prefixSlash)) {
                name.removePrefix(prefixSlash)
            } else {
                continue
            }
            if (rel.isEmpty()) continue
            val first = rel.substringBefore('/')
            if (skipChildName(first)) continue
            val segs = rel.split('/').map { FileUtils.sanitizeFilename(it) }.filter { it.isNotEmpty() }
            if (segs.isEmpty()) continue
            var dir = dest
            var prefixKey = ""
            for (seg in segs.dropLast(1)) {
                prefixKey = if (prefixKey.isEmpty()) seg else "$prefixKey/$seg"
                dir = dirs.getOrPut(prefixKey) { dir.createChildDir(seg) }
            }
            val bytes = cd.extract(entry, SAVE_EXTRACT_MAX_BYTES)
                ?: error("Cannot extract $rel")
            dir.createChildFile(segs.last()).use { it.write(bytes) }
            counter.add(bytes.size)
        }
    }

    private fun uniqueChildDir(parent: Path, name: String): Path {
        val base = FileUtils.sanitizeFilename(name)
        if (parent.toString().startsWith('/')) {
            var dest = parent / base
            if (dest.exists()) {
                var i = 2
                while (true) {
                    dest = parent / FileUtils.sanitizeFilename("$base ($i)")
                    if (!dest.exists()) break
                    i++
                }
            }
            dest.mkdirs()
            return dest
        }
        return parent.createChildDir(base)
    }

    private fun Path.createChildDir(name: String): Path {
        val dirname = FileUtils.sanitizeFilename(name)
        if (toString().startsWith('/')) {
            val child = this / dirname
            child.mkdirs()
            return child
        }
        return createSafChild(dirname, Document.MIME_TYPE_DIR)
    }

    private fun Path.createChildFile(name: String): OutputStream {
        val filename = FileUtils.sanitizeFilename(name)
        if (toString().startsWith('/')) {
            return (this / filename).sink()
        }
        return createSafChild(filename, createDocumentMime(filename)).toUri().openOutputStream()
    }

    /** MediaStore document IDs are opaque; use the Uri createDocument returns. */
    private fun Path.createSafChild(displayName: String, mimeType: String): Path {
        val resolver = splitties.init.appCtx.contentResolver
        val parentUri = toUri()
        val created = DocumentsContract.createDocument(resolver, parentUri, mimeType, displayName)
            ?: error("Cannot create $displayName")
        val child = runCatching {
            DocumentsContract.buildDocumentUriUsingTree(parentUri, DocumentsContract.getDocumentId(created))
        }.getOrElse { created }
        return child.toOkioPath()
    }

    private fun Path.sink(): OutputStream = ParcelFileDescriptor.AutoCloseOutputStream(openFileDescriptor("wt"))

    private fun Uri.openOutputStream(): OutputStream {
        val resolver = splitties.init.appCtx.contentResolver
        return resolver.openOutputStream(this) ?: error("Cannot write $this")
    }

    private fun skipChildName(name: String): Boolean = name.startsWith('.') || isProtectedSystemName(name)

    private fun createDocumentMime(name: String): String {
        val mime = mimeTypeForFileName(name)
        return if (mime == GENERIC_FILE_MIME || mime == "*/*") {
            "application/octet-stream"
        } else {
            mime
        }
    }

    private suspend fun smbCreds(sourceId: Long): Pair<SmbSourceEntity, String> {
        val source = requireNotNull(SmbRepository.load(sourceId)) { "SMB source not found" }
        return source to SmbPasswordStore.get(source.id)
    }

    private suspend fun webDavCreds(sourceId: Long): Pair<WebDavSourceEntity, String> {
        val source = requireNotNull(WebDavRepository.load(sourceId)) { "WebDAV source not found" }
        return source to WebDavPasswordStore.get(source.id)
    }
}
