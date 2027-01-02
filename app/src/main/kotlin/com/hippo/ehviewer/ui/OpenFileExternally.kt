package com.hippo.ehviewer.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import com.ehviewer.core.database.model.SmbSourceEntity
import com.ehviewer.core.database.model.WebDavSourceEntity
import com.ehviewer.core.files.openFileDescriptor
import com.ehviewer.core.i18n.R
import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.model.GalleryInfo.Companion.NOT_FAVORITED
import com.ehviewer.core.util.logcat
import com.ehviewer.core.util.withIOContext
import com.ehviewer.core.util.withUIContext
import com.hippo.ehviewer.BuildConfig
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.library.ArchiveByteSource
import com.hippo.ehviewer.library.BrowseEntryRemote
import com.hippo.ehviewer.library.BrowseSession
import com.hippo.ehviewer.library.EbookBodyCache
import com.hippo.ehviewer.library.ExplorerWindows
import com.hippo.ehviewer.library.HISTORY_FILE_CATEGORY_OTHER
import com.hippo.ehviewer.library.HistoryThumbKey
import com.hippo.ehviewer.library.LOCAL_FILE_TOKEN
import com.hippo.ehviewer.library.LocalFolderListing
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.LocalLibrary
import com.hippo.ehviewer.library.NetworkFolderIndexCache
import com.hippo.ehviewer.library.OPEN_CACHE_WARN_BYTES
import com.hippo.ehviewer.library.OriginDiskCache
import com.hippo.ehviewer.library.RemoteChild
import com.hippo.ehviewer.library.SMB_FILE_TOKEN
import com.hippo.ehviewer.library.SidecarAudioTracks
import com.hippo.ehviewer.library.SidecarSubtitles
import com.hippo.ehviewer.library.TransferLocation
import com.hippo.ehviewer.library.VideoDirectLinkByteSource
import com.hippo.ehviewer.library.WEBDAV_FILE_TOKEN
import com.hippo.ehviewer.library.ZipAsDirListing
import com.hippo.ehviewer.library.ZipCentralDirectory
import com.hippo.ehviewer.library.ZipMemberByteSource
import com.hippo.ehviewer.library.ZipPaths
import com.hippo.ehviewer.library.document.TextCharset
import com.hippo.ehviewer.library.isBrowseVideoFileName
import com.hippo.ehviewer.library.isEbookFileName
import com.hippo.ehviewer.library.isHtmlFileName
import com.hippo.ehviewer.library.isImageFileName
import com.hippo.ehviewer.library.isPdfFileName
import com.hippo.ehviewer.library.listBrowseChildrenRaw
import com.hippo.ehviewer.library.mimeTypeForFileName
import com.hippo.ehviewer.library.naturalCompare
import com.hippo.ehviewer.library.needsOpenCacheConfirm
import com.hippo.ehviewer.library.openLocalArchiveByteSource
import com.hippo.ehviewer.library.resolveBrowsePath
import com.hippo.ehviewer.library.resolveRelative
import com.hippo.ehviewer.library.stableGalleryId
import com.hippo.ehviewer.library.withLocalZipCentralDirectory
import com.hippo.ehviewer.provider.ExternalHttpStreamServer
import com.hippo.ehviewer.provider.StreamDocumentProvider
import com.hippo.ehviewer.provider.StreamDocumentRegistry
import com.hippo.ehviewer.provider.requestStreamNotificationPermission
import com.hippo.ehviewer.smb.SmbArchiveByteSource
import com.hippo.ehviewer.smb.SmbGateway
import com.hippo.ehviewer.smb.SmbPasswordStore
import com.hippo.ehviewer.smb.SmbRepository
import com.hippo.ehviewer.ui.main.BrowseOriginCache
import com.hippo.ehviewer.ui.main.BrowseSaveTransfers
import com.hippo.ehviewer.ui.main.ByteCounter
import com.hippo.ehviewer.ui.player.DiscPlaylist
import com.hippo.ehviewer.ui.player.InternalVideoPlaylistRegistry
import com.hippo.ehviewer.ui.player.InternalVideoSource
import com.hippo.ehviewer.ui.player.PreparedInternalVideo
import com.hippo.ehviewer.ui.player.ServerSubtitleSource
import com.hippo.ehviewer.ui.player.discPlaylist
import com.hippo.ehviewer.ui.player.orderedVideo
import com.hippo.ehviewer.ui.player.readSubtitleBody
import com.hippo.ehviewer.util.PrivacyLog
import com.hippo.ehviewer.util.addTextToClipboard
import com.hippo.ehviewer.webdav.MediaAccess
import com.hippo.ehviewer.webdav.PLEX_SUBTITLE_PREFIX
import com.hippo.ehviewer.webdav.PlexRoutes
import com.hippo.ehviewer.webdav.WebDavArchiveByteSource
import com.hippo.ehviewer.webdav.WebDavCache
import com.hippo.ehviewer.webdav.WebDavClient
import com.hippo.ehviewer.webdav.WebDavGateway
import com.hippo.ehviewer.webdav.WebDavPasswordStore
import com.hippo.ehviewer.webdav.WebDavRepository
import com.hippo.ehviewer.webdav.isMediaServer
import com.hippo.ehviewer.webdav.isPlex
import com.hippo.ehviewer.webdav.isVideoServer
import com.hippo.ehviewer.webdav.linkedPlexId
import com.hippo.ehviewer.webdav.mediaServer
import com.hippo.ehviewer.webdav.remoteCatalog
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okio.Path
import okio.Path.Companion.toPath

/**
 * Open a non-gallery file (video, regular file, etc.).
 *
 * - **External video** → loopback [ExternalHttpStreamServer]
 *   (`http://127.0.0.1/…/movie.webm`) so players auto-load sibling subs like SMB explorers.
 * - **External PDF** → [StreamDocumentProvider] range I/O (no full download).
 * - **Other external network files** → origin cache, then a real descriptor.
 * - **In-app Media3** ([playLocal]/[playSmb]/[playWebDav]) → streamdoc / StreamDocDataSource.
 */
object OpenFileExternally {
    private val historyScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Record video + parent browse-dir history for playlist next/prev / HTTP loopback
     * playback. Parent dir bump runs inside [LocalHistory] → [com.hippo.ehviewer.EhDB.putHistoryInfo].
     */
    suspend fun recordVideoPlaybackHistory(source: InternalVideoSource, discFolder: Boolean = false) {
        when (source) {
            is InternalVideoSource.Local ->
                LocalHistory.recordLocalFile(source.path, title = source.displayName, confirmedVideo = true, discFolder = discFolder)
            is InternalVideoSource.Smb ->
                LocalHistory.recordSmbFile(
                    sourceId = source.sourceId,
                    remotePath = source.remotePath,
                    title = source.displayName,
                    confirmedVideo = true,
                    discFolder = discFolder,
                )
            is InternalVideoSource.WebDav ->
                LocalHistory.recordWebDavFile(
                    sourceId = source.sourceId,
                    remotePath = source.remotePath,
                    title = source.displayName,
                    confirmedVideo = true,
                    discFolder = discFolder,
                )
        }
    }

    /** Fire-and-forget history write from non-suspend paths (HTTP worker, etc.). */
    fun scheduleRecordVideoPlaybackHistory(source: InternalVideoSource, discFolder: Boolean = false) {
        historyScope.launch {
            runCatching { recordVideoPlaybackHistory(source, discFolder) }
                .onFailure { logcat("OpenFileExternally", it) }
        }
    }

    internal suspend fun cachePlexHistoryPoster(video: InternalVideoSource.WebDav) {
        if (Settings.fetchPlexHistoryPosters.value && Settings.saveHistory.value && Settings.downloadRemoteThumbs.value) {
            videoPoster(video)
        }
    }

    internal suspend fun videoPoster(video: InternalVideoSource.WebDav): Path? = withIOContext {
        try {
            val poster = HistoryThumbKey.plexPosterPath(video.remotePath)
            WebDavCache.cachedThumbIfPresent(video.sourceId, poster)?.let { return@withIOContext it }
            if (!Settings.downloadRemoteThumbs.value) return@withIOContext null
            val source = WebDavRepository.load(video.sourceId)?.takeIf { it.isMediaServer }?.let(MediaAccess::grant) ?: return@withIOContext null
            val password = WebDavPasswordStore.get(source.id)
            WebDavCache.ensureBrowseThumb(source.id, poster) { out ->
                WebDavClient.downloadFile(source, password, poster, out)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }

    suspend fun openLocal(
        context: Context,
        pathStr: String,
        displayName: String = File(pathStr).name,
        mimeType: String = mimeTypeForFileName(displayName),
        asFile: Boolean = false,
        usePreferredPlayer: Boolean = true,
    ) {
        if (!asFile && shouldOpenHtmlInBrowser(displayName)) {
            openLocalHtml(
                context,
                pathStr,
                displayName,
                mimeType,
                incognito = Settings.openHtmlInIncognito.value,
            )
            return
        }
        if (!asFile && shouldOpenInBuiltinPdfReader(displayName)) {
            playEbookLocal(context, pathStr, displayName)
            return
        }
        if (DefaultVideoPlayer.isVideoMime(mimeType)) {
            openLocalVideoHttp(context, pathStr, displayName, mimeType, usePreferredPlayer)
            return
        }
        val token = registerLocalStreamdoc(pathStr, displayName, mimeType)
        launchStreamdoc(
            context = context,
            token = token,
            displayName = displayName,
            mimeType = mimeType,
            networkStream = false,
            internalPlayer = false,
            usePreferredPlayer = usePreferredPlayer,
        )
    }

    /**
     * RegularFile PDF/ebook → built-in PDF reader (file gid). Image reader is not used.
     * EPUB archives that still have images stay ArchiveGallery and keep the image path.
     */
    suspend fun playDocumentLocal(
        context: Context,
        pathStr: String,
        displayName: String = File(pathStr).name,
    ) {
        playEbookLocal(context, pathStr, displayName)
    }

    suspend fun playDocumentSmb(
        context: Context,
        sourceId: Long,
        remoteRelativeFile: String,
        displayName: String = remoteRelativeFile.substringAfterLast('/').substringAfterLast('\\'),
    ) {
        playEbookSmb(context, sourceId, remoteRelativeFile, displayName)
    }

    suspend fun playDocumentWebDav(
        context: Context,
        sourceId: Long,
        remoteRelativeFile: String,
        displayName: String = remoteRelativeFile.substringAfterLast('/').substringAfterLast('\\'),
    ) {
        playEbookWebDav(context, sourceId, remoteRelativeFile, displayName)
    }

    /** Tap HTML follows Settings → General. Overflow browser items ignore this. */
    fun shouldOpenHtmlInBrowser(displayName: String): Boolean = isHtmlFileName(displayName) && Settings.openHtmlWithBrowser.value

    private fun shouldOpenInBuiltinPdfReader(displayName: String): Boolean {
        if (isEbookFileName(displayName)) return true
        return isPdfFileName(displayName) && Settings.pdfReaderMode.value != PdfReaderMode.EXTERNAL
    }

    private suspend fun playEbookLocal(
        context: Context,
        pathStr: String,
        displayName: String,
    ) {
        val gid = stableGalleryId(0L, "local-file:$pathStr")
        val info = BaseGalleryInfo(
            gid = gid,
            token = LOCAL_FILE_TOKEN,
            title = displayName,
            pages = 0,
            favoriteSlot = NOT_FAVORITED,
            rating = -1f,
            uploader = pathStr,
            category = HISTORY_FILE_CATEGORY_OTHER,
        )
        LocalHistory.ensureGalleryForProgress(info)
        val page = runCatching { EhDB.getReadProgress(gid) }.getOrDefault(0)
        playPdfLocal(context, pathStr, displayName, gid, page)
    }

    private suspend fun playEbookSmb(
        context: Context,
        sourceId: Long,
        remoteRelativeFile: String,
        displayName: String,
    ) {
        val rel = remoteRelativeFile.trim('/')
        val gid = stableGalleryId(sourceId, "smbf:$rel")
        val info = BaseGalleryInfo(
            gid = gid,
            token = SMB_FILE_TOKEN,
            title = displayName,
            pages = 0,
            favoriteSlot = NOT_FAVORITED,
            rating = -1f,
            uploader = "$sourceId\u0000$rel",
            category = HISTORY_FILE_CATEGORY_OTHER,
        )
        LocalHistory.ensureGalleryForProgress(info)
        val page = runCatching { EhDB.getReadProgress(gid) }.getOrDefault(0)
        playPdfSmb(context, sourceId, remoteRelativeFile, displayName, gid, page)
    }

    private suspend fun playEbookWebDav(
        context: Context,
        sourceId: Long,
        remoteRelativeFile: String,
        displayName: String,
    ) {
        val rel = remoteRelativeFile.trim('/')
        val gid = stableGalleryId(sourceId, "davf:$rel")
        val info = BaseGalleryInfo(
            gid = gid,
            token = WEBDAV_FILE_TOKEN,
            title = displayName,
            pages = 0,
            favoriteSlot = NOT_FAVORITED,
            rating = -1f,
            uploader = "$sourceId\u0000$rel",
            category = HISTORY_FILE_CATEGORY_OTHER,
        )
        LocalHistory.ensureGalleryForProgress(info)
        val page = runCatching { EhDB.getReadProgress(gid) }.getOrDefault(0)
        playPdfWebDav(context, sourceId, remoteRelativeFile, displayName, gid, page)
    }

    internal suspend fun openAsText(context: Context, file: TransferLocation, name: String) {
        val intent = when (file.kind) {
            ExplorerWindows.Kind.Local -> preparePdfReaderIntentLocal(context, file.path, name, 0L, 0)
            ExplorerWindows.Kind.Smb -> preparePdfReaderIntentSmb(context, file.sourceId, file.path, name, 0L, 0)
            ExplorerWindows.Kind.WebDav -> preparePdfReaderIntentWebDav(context, file.sourceId, file.path, name, 0L, 0)
        }
        intent.putExtra(PdfReaderActivity.EXTRA_PLAIN_TEXT, true)
        launchPreparedPdfReader(context, intent)
    }

    suspend fun playPdfLocal(
        context: Context,
        pathStr: String,
        displayName: String = File(pathStr).name,
        progressGid: Long = 0L,
        startPage: Int = 0,
    ) {
        val intent = preparePdfReaderIntentLocal(context, pathStr, displayName, progressGid, startPage)
        launchPreparedPdfReader(context, intent)
    }

    suspend fun preparePdfReaderIntentLocal(
        context: Context,
        pathStr: String,
        displayName: String,
        progressGid: Long,
        startPage: Int,
    ): Intent {
        val token = registerLocalStreamdoc(pathStr, displayName, DefaultPdfReader.MIME_TYPE)
        return pdfReaderIntent(
            context = context,
            token = token,
            displayName = displayName,
            progressGid = progressGid,
            startPage = startPage,
            pdfKind = PdfReaderActivity.KIND_LOCAL,
            pdfLocalPath = pathStr,
        )
    }

    suspend fun playLocal(
        context: Context,
        pathStr: String,
        displayName: String = File(pathStr).name,
        mimeType: String = mimeTypeForFileName(displayName),
        playlistPaths: List<String> = emptyList(),
    ) {
        val current = InternalVideoSource.Local(pathStr)
        val candidates = playlistPaths.map { InternalVideoSource.Local(it) }
        launchInternalVideo(context, current, candidates, displayName, mimeType)
    }

    suspend fun openSmb(
        context: Context,
        sourceId: Long,
        remoteRelativeFile: String,
        displayName: String = remoteRelativeFile.substringAfterLast('/').substringAfterLast('\\'),
        mimeType: String = mimeTypeForFileName(displayName),
        asFile: Boolean = false,
        usePreferredPlayer: Boolean = true,
    ) {
        if (!asFile && shouldOpenHtmlInBrowser(displayName)) {
            openSmbHtml(
                context,
                sourceId,
                remoteRelativeFile,
                displayName,
                mimeType,
                incognito = Settings.openHtmlInIncognito.value,
            )
            return
        }
        if (isPdfFileName(displayName)) {
            // Open with other app sets asFile, which used to fall through to a full
            // origin-cache download. External PDF viewers read the streamdoc instead.
            if (!asFile && Settings.pdfReaderMode.value != PdfReaderMode.EXTERNAL) {
                playEbookSmb(context, sourceId, remoteRelativeFile, displayName)
            } else {
                openExternalPdfSmb(
                    context,
                    sourceId,
                    remoteRelativeFile,
                    displayName,
                    usePreferredReader = usePreferredPlayer,
                )
            }
            return
        }
        if (!asFile && shouldOpenInBuiltinPdfReader(displayName)) {
            playEbookSmb(context, sourceId, remoteRelativeFile, displayName)
            return
        }
        if (DefaultVideoPlayer.isVideoMime(mimeType)) {
            openSmbVideoHttp(
                context,
                sourceId,
                remoteRelativeFile,
                displayName,
                mimeType,
                usePreferredPlayer,
            )
            return
        }
        val source = withIOContext {
            SmbRepository.load(sourceId) ?: throw IOException("SMB source missing")
        }
        val password = SmbPasswordStore.get(sourceId)
        openRemoteCached(
            context = context,
            displayName = displayName,
            mimeType = mimeType,
            hit = { BrowseOriginCache.smbFreshHit(source, password, remoteRelativeFile) },
            size = { BrowseOriginCache.smbSize(source, password, remoteRelativeFile) },
            ensure = { counter ->
                BrowseOriginCache.ensureSmb(
                    source,
                    password,
                    remoteRelativeFile,
                    displayName,
                    counter,
                )
            },
            usePreferredPlayer = usePreferredPlayer,
        )
    }

    suspend fun playSmb(
        context: Context,
        sourceId: Long,
        remoteRelativeFile: String,
        displayName: String = remoteRelativeFile.substringAfterLast('/').substringAfterLast('\\'),
        mimeType: String = mimeTypeForFileName(displayName),
        playlistRemoteFiles: List<String> = emptyList(),
    ) {
        val current = InternalVideoSource.Smb(sourceId, remoteRelativeFile)
        val candidates = playlistRemoteFiles.map { InternalVideoSource.Smb(sourceId, it) }
        launchInternalVideo(context, current, candidates, displayName, mimeType)
    }

    suspend fun openWebDav(
        context: Context,
        sourceId: Long,
        remoteRelativeFile: String,
        displayName: String = remoteRelativeFile.substringAfterLast('/').substringAfterLast('\\'),
        mimeType: String = mimeTypeForFileName(displayName),
        asFile: Boolean = false,
        usePreferredPlayer: Boolean = true,
    ) {
        if (!asFile && shouldOpenHtmlInBrowser(displayName)) {
            openWebDavHtml(
                context,
                sourceId,
                remoteRelativeFile,
                displayName,
                mimeType,
                incognito = Settings.openHtmlInIncognito.value,
            )
            return
        }
        if (isPdfFileName(displayName)) {
            if (!asFile && Settings.pdfReaderMode.value != PdfReaderMode.EXTERNAL) {
                playEbookWebDav(context, sourceId, remoteRelativeFile, displayName)
            } else {
                openExternalPdfWebDav(
                    context,
                    sourceId,
                    remoteRelativeFile,
                    displayName,
                    usePreferredReader = usePreferredPlayer,
                )
            }
            return
        }
        if (!asFile && shouldOpenInBuiltinPdfReader(displayName)) {
            playEbookWebDav(context, sourceId, remoteRelativeFile, displayName)
            return
        }
        if (DefaultVideoPlayer.isVideoMime(mimeType)) {
            openWebDavVideoHttp(
                context,
                sourceId,
                remoteRelativeFile,
                displayName,
                mimeType,
                usePreferredPlayer,
            )
            return
        }
        val source = withIOContext {
            MediaAccess.grant(WebDavRepository.load(sourceId) ?: throw IOException("WebDAV source missing"))
        }
        val password = WebDavPasswordStore.get(sourceId)
        openRemoteCached(
            context = context,
            displayName = displayName,
            mimeType = mimeType,
            hit = { BrowseOriginCache.webDavFreshHit(source, password, remoteRelativeFile) },
            size = { BrowseOriginCache.webDavSize(source, password, remoteRelativeFile) },
            ensure = { counter ->
                BrowseOriginCache.ensureWebDav(
                    source,
                    password,
                    remoteRelativeFile,
                    displayName,
                    counter,
                )
            },
            usePreferredPlayer = usePreferredPlayer,
        )
    }

    suspend fun playWebDav(
        context: Context,
        sourceId: Long,
        remoteRelativeFile: String,
        displayName: String = remoteRelativeFile.substringAfterLast('/').substringAfterLast('\\'),
        mimeType: String = mimeTypeForFileName(displayName),
        playlistRemoteFiles: List<String> = emptyList(),
    ) {
        val current = InternalVideoSource.WebDav(sourceId, remoteRelativeFile)
        val candidates = playlistRemoteFiles.map { InternalVideoSource.WebDav(sourceId, it) }
        launchInternalVideo(context, current, candidates, displayName, mimeType)
    }

    suspend fun playPdfSmb(
        context: Context,
        sourceId: Long,
        remoteRelativeFile: String,
        displayName: String = remoteRelativeFile.substringAfterLast('/').substringAfterLast('\\'),
        progressGid: Long = 0L,
        startPage: Int = 0,
    ) {
        val intent = preparePdfReaderIntentSmb(
            context,
            sourceId,
            remoteRelativeFile,
            displayName,
            progressGid,
            startPage,
        )
        launchPreparedPdfReader(context, intent)
    }

    suspend fun preparePdfReaderIntentSmb(
        context: Context,
        sourceId: Long,
        remoteRelativeFile: String,
        displayName: String,
        progressGid: Long,
        startPage: Int,
    ): Intent {
        val token = registerSmbStreamdoc(
            sourceId,
            remoteRelativeFile,
            displayName,
            DefaultPdfReader.MIME_TYPE,
        )
        return pdfReaderIntent(
            context = context,
            token = token,
            displayName = displayName,
            progressGid = progressGid,
            startPage = startPage,
            pdfKind = PdfReaderActivity.KIND_SMB,
            pdfSourceId = sourceId,
            pdfRemotePath = remoteRelativeFile,
        )
    }

    /**
     * External PDF viewer over streamdoc. Same SMB registration as [playPdfSmb]
     * (sticky range I/O, zip-as-dir members included). Does not download the file
     * into the origin cache.
     */
    suspend fun openExternalPdfSmb(
        context: Context,
        sourceId: Long,
        remoteRelativeFile: String,
        displayName: String = remoteRelativeFile.substringAfterLast('/').substringAfterLast('\\'),
        usePreferredReader: Boolean = true,
    ) {
        val token = registerSmbStreamdoc(
            sourceId,
            remoteRelativeFile,
            displayName,
            DefaultPdfReader.MIME_TYPE,
        )
        launchStreamdoc(
            context = context,
            token = token,
            displayName = displayName,
            mimeType = DefaultPdfReader.MIME_TYPE,
            networkStream = true,
            internalPlayer = false,
            usePreferredPlayer = usePreferredReader,
        )
    }

    /**
     * External PDF viewer over streamdoc. Same WebDAV registration as [playPdfWebDav].
     */
    suspend fun openExternalPdfWebDav(
        context: Context,
        sourceId: Long,
        remoteRelativeFile: String,
        displayName: String = remoteRelativeFile.substringAfterLast('/').substringAfterLast('\\'),
        usePreferredReader: Boolean = true,
    ) {
        val token = registerWebDavStreamdoc(
            sourceId,
            remoteRelativeFile,
            displayName,
            DefaultPdfReader.MIME_TYPE,
        )
        launchStreamdoc(
            context = context,
            token = token,
            displayName = displayName,
            mimeType = DefaultPdfReader.MIME_TYPE,
            networkStream = true,
            internalPlayer = false,
            usePreferredPlayer = usePreferredReader,
        )
    }

    suspend fun playPdfWebDav(
        context: Context,
        sourceId: Long,
        remoteRelativeFile: String,
        displayName: String = remoteRelativeFile.substringAfterLast('/').substringAfterLast('\\'),
        progressGid: Long = 0L,
        startPage: Int = 0,
    ) {
        val intent = preparePdfReaderIntentWebDav(
            context,
            sourceId,
            remoteRelativeFile,
            displayName,
            progressGid,
            startPage,
        )
        launchPreparedPdfReader(context, intent)
    }

    suspend fun preparePdfReaderIntentWebDav(
        context: Context,
        sourceId: Long,
        remoteRelativeFile: String,
        displayName: String,
        progressGid: Long,
        startPage: Int,
    ): Intent {
        val token = registerWebDavStreamdoc(
            sourceId,
            remoteRelativeFile,
            displayName,
            DefaultPdfReader.MIME_TYPE,
        )
        return pdfReaderIntent(
            context = context,
            token = token,
            displayName = displayName,
            progressGid = progressGid,
            startPage = startPage,
            pdfKind = PdfReaderActivity.KIND_WEBDAV,
            pdfSourceId = sourceId,
            pdfRemotePath = remoteRelativeFile,
        )
    }

    private fun pdfReaderIntent(
        context: Context,
        token: String,
        displayName: String,
        progressGid: Long,
        startPage: Int,
        pdfKind: String?,
        pdfLocalPath: String? = null,
        pdfSourceId: Long = 0L,
        pdfRemotePath: String? = null,
    ): Intent {
        val uri = StreamDocumentProvider.uriFor(token, displayName)
        return PdfReaderActivity.intent(
            context = context,
            uri = uri,
            title = displayName,
            streamToken = token,
            progressGid = progressGid,
            startPage = startPage,
            sourceKind = pdfKind,
            localPath = pdfLocalPath,
            sourceId = pdfSourceId,
            remotePath = pdfRemotePath,
        )
    }

    internal suspend fun launchPreparedPdfReader(context: Context, intent: Intent) {
        withUIContext {
            // Keep the reader in the caller's task so Android cannot reuse the player's PiP task.
            val activity = MainActivity.readerLaunchActivity(context)
            if (activity == null) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            (activity ?: context).startActivity(intent)
        }
    }

    internal suspend fun launchPlexSeason(context: Context, season: com.hippo.ehviewer.ui.player.PlexSeason) {
        val current = season.current
        launchInternalVideo(context, current, emptyList(), current.displayName, current.mimeType, plexSeason = season)
    }

    internal suspend fun launchInternalVideo(
        context: Context,
        current: InternalVideoSource,
        candidates: List<InternalVideoSource>,
        displayName: String,
        mimeType: String,
        scannedDisc: com.hippo.ehviewer.ui.player.DiscPlaylist? = null,
        plexSeason: com.hippo.ehviewer.ui.player.PlexSeason? = null,
    ) {
        val disc = scannedDisc ?: if (plexSeason == null) current.discPlaylist() else null
        val created = when {
            plexSeason != null -> InternalVideoPlaylistRegistry.createSeason(plexSeason)
            disc != null -> InternalVideoPlaylistRegistry.createDisc(current, disc)
            else -> InternalVideoPlaylistRegistry.create(current, candidates)
        }
        try {
            if (current !is InternalVideoSource.Local) {
                SmbGateway.beginVideoPlay("prepare:${current.javaClass.simpleName}")
            }
            if (disc == null) {
                val intent = Intent(context, VideoPlayerActivity::class.java).apply {
                    type = mimeType
                    putExtra(VideoPlayerActivity.EXTRA_TITLE, displayName)
                    putExtra(VideoPlayerActivity.EXTRA_PLAYLIST_SESSION, created.session.id)
                    putExtra(VideoPlayerActivity.EXTRA_PLAYLIST_INDEX, created.initialIndex)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                withUIContext { context.startActivity(intent) }
                return
            }
            val prepared = disc.prepare(created.initialIndex)
            launchStreamdoc(
                context = context,
                token = prepared.token,
                displayName = prepared.displayName,
                mimeType = prepared.mimeType,
                networkStream = prepared.network,
                internalPlayer = true,
                playlistSessionId = created.session.id,
                playlistIndex = created.initialIndex,
                subtitleTokens = prepared.subtitleTokens,
                clip = prepared.clip,
            )
        } catch (e: Throwable) {
            InternalVideoPlaylistRegistry.remove(created.session.id)
            throw e
        }
    }

    internal suspend fun loadServerEpisodeSiblings(current: InternalVideoSource.WebDav): List<InternalVideoSource.WebDav> = withIOContext {
        val source = WebDavRepository.load(current.sourceId)?.takeIf { it.isVideoServer }?.let(MediaAccess::grant) ?: return@withIOContext emptyList()
        val password = WebDavPasswordStore.get(source.id)
        WebDavGateway.seasonEpisodePaths(source, password, current.remotePath).map { current.copy(remotePath = it) }
    }

    internal suspend fun loadInternalVideoSiblings(current: InternalVideoSource): List<InternalVideoSource> = withIOContext {
        fun List<String>.videoNames() = asSequence()
            .mapNotNull(::directChildName)
            .filter(::isBrowseVideoFileName)

        when (current) {
            is InternalVideoSource.Local -> findLocalSiblingNames(current.path).videoNames()
                .mapNotNull { name -> siblingPath(current.path, name)?.let { InternalVideoSource.Local(it) } }
                .toList()
            is InternalVideoSource.Smb -> {
                val source = SmbRepository.load(current.sourceId) ?: return@withIOContext emptyList()
                val parent = parentRelative(current.remotePath)
                listSmbDirChildNames(source.id, source, SmbPasswordStore.get(source.id), parent).videoNames()
                    .map { current.copy(remotePath = SmbGateway.joinRelativePath(parent, it)) }.toList()
            }
            is InternalVideoSource.WebDav -> {
                val source = WebDavRepository.load(current.sourceId)?.let(MediaAccess::grant) ?: return@withIOContext emptyList()
                val parent = parentRelative(current.remotePath)
                listWebDavDirChildNames(source.id, source, WebDavPasswordStore.get(source.id), parent).videoNames()
                    .map { current.copy(remotePath = WebDavGateway.joinRelative(parent, it)) }.toList()
            }
        }
    }

    internal suspend fun prepareInternalVideo(
        source: InternalVideoSource,
        displayName: String = source.displayName,
        mimeType: String = source.mimeType,
    ): PreparedInternalVideo {
        var markers: com.hippo.ehviewer.ui.player.MatroskaChapters? = null
        if (displayName.endsWith(".mkv", true)) source.orderedVideo { markers = it }?.let { return it }
        val smbAccess = (source as? InternalVideoSource.Smb)?.let { loadSmbAccess(it.sourceId) }
        val davAccess = (source as? InternalVideoSource.WebDav)?.let { loadWebDavAccess(it.sourceId) }
        val token = when (source) {
            is InternalVideoSource.Local ->
                registerLocalStreamdoc(source.path, displayName, mimeType)
            is InternalVideoSource.Smb ->
                registerSmbStreamdoc(source.sourceId, source.remotePath, displayName, mimeType, access = smbAccess)
            is InternalVideoSource.WebDav ->
                registerWebDavStreamdoc(source.sourceId, source.remotePath, displayName, mimeType, access = davAccess, negotiatePlexPlayback = true)
        }
        StreamDocumentRegistry.get(token)?.videoChapters = markers
        val subtitleTokens = ArrayList<String>()
        try {
            val plex = source is InternalVideoSource.WebDav && davAccess?.first?.isMediaServer == true
            if (plex) {
                val access = requireNotNull(davAccess)
                try {
                    val subtitles = remoteCatalog.plexSubtitles(access.first, access.second, source.remotePath)
                    for ((index, subtitle) in subtitles.take(MAX_INTERNAL_SUBTITLES).withIndex()) {
                        val language = subtitle.language.takeIf { it.matches(Regex("[a-zA-Z]{2,3}(-[a-zA-Z0-9]+)*")) } ?: "und"
                        val title = subtitle.title.filterNot { it.isISOControl() || it == '/' || it == '\\' }.trim().take(80)
                        val label = "${displayName.substringBeforeLast('.')}.$language ${title.ifBlank { "Subtitle" }} (${index + 1}).${subtitle.extension}"
                        subtitleTokens += registerWebDavStreamdoc(
                            source.sourceId,
                            "${source.remotePath}/$PLEX_SUBTITLE_PREFIX${subtitle.selector(index)}",
                            label,
                            SidecarSubtitles.mimeTypeForSubtitle(label),
                            probeSize = false,
                            access = access,
                        )
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logcat("OpenFileExternally", e)
                }
            }
            val names = if (plex) {
                emptyList()
            } else {
                when (source) {
                    is InternalVideoSource.Local -> withIOContext {
                        SidecarSubtitles.matchSiblings(displayName, findLocalSiblingNames(source.path))
                    }
                    is InternalVideoSource.Smb -> {
                        val (smb, password) = requireNotNull(smbAccess)
                        findSmbSidecarNames(source.sourceId, smb, password, source.remotePath, displayName)
                            .filter(SidecarSubtitles::isSubtitleFileName)
                    }
                    is InternalVideoSource.WebDav -> {
                        val (dav, password) = requireNotNull(davAccess)
                        findWebDavSidecarNames(source.sourceId, dav, password, source.remotePath, displayName)
                            .filter(SidecarSubtitles::isSubtitleFileName)
                    }
                }.filter { SidecarSubtitles.mimeTypeForSubtitle(it) in INTERNAL_SUBTITLE_MIMES }
                    .take(MAX_INTERNAL_SUBTITLES)
            }
            for (name in names) {
                val subToken = try {
                    val subMime = SidecarSubtitles.mimeTypeForSubtitle(name)
                    when (source) {
                        is InternalVideoSource.Local -> {
                            val subPath = siblingPath(source.path, name) ?: continue
                            registerLocalStreamdoc(subPath, name, subMime)
                        }
                        is InternalVideoSource.Smb -> registerSmbStreamdoc(
                            source.sourceId,
                            SmbGateway.joinRelativePath(parentRelative(source.remotePath), name),
                            name,
                            subMime,
                            access = smbAccess,
                            probeSize = false,
                        )
                        is InternalVideoSource.WebDav -> registerWebDavStreamdoc(
                            source.sourceId,
                            WebDavGateway.joinRelative(parentRelative(source.remotePath), name),
                            name,
                            subMime,
                            access = davAccess,
                            probeSize = false,
                        )
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    logcat("OpenFileExternally", e)
                    continue
                }
                subtitleTokens += subToken
            }
            val zipLocal = source is InternalVideoSource.Local && ZipPaths.isZipPath(source.path)
            return PreparedInternalVideo(
                token = token,
                uri = StreamDocumentProvider.uriFor(token, displayName),
                displayName = displayName,
                mimeType = mimeType,
                network = zipLocal || source !is InternalVideoSource.Local,
                subtitleTokens = subtitleTokens,
            )
        } catch (e: Throwable) {
            subtitleTokens.forEach(StreamDocumentRegistry::remove)
            StreamDocumentRegistry.remove(token)
            throw e
        }
    }

    // region HTTP external video

    private data class PreparedHttpVideo(
        val session: ExternalHttpStreamServer.Session,
        val reused: Boolean,
        val videoUri: Uri,
        val displayName: String,
        val mimeType: String,
        val accessDir: Boolean,
    )

    /**
     * Start (or reuse) the loopback HTTP session used by external video playback and
     * return the file URL (`http://127.0.0.1:{port}/s/{sessionId}/{fileName}`).
     * The session stays alive so a copied URL can be pasted into a player.
     */
    suspend fun ensureLocalVideoHttpUri(
        pathStr: String,
        displayName: String = File(pathStr).name,
        mimeType: String = mimeTypeForFileName(displayName),
    ): Uri = prepareLocalVideoHttp(pathStr, displayName, mimeType).videoUri

    suspend fun ensureSmbVideoHttpUri(
        context: Context,
        sourceId: Long,
        remoteRelativeFile: String,
        displayName: String = remoteRelativeFile.substringAfterLast('/').substringAfterLast('\\'),
        mimeType: String = mimeTypeForFileName(displayName),
    ): Uri = prepareSmbVideoHttp(context, sourceId, remoteRelativeFile, displayName, mimeType).videoUri

    suspend fun ensureWebDavVideoHttpUri(
        context: Context,
        sourceId: Long,
        remoteRelativeFile: String,
        displayName: String = remoteRelativeFile.substringAfterLast('/').substringAfterLast('\\'),
        mimeType: String = mimeTypeForFileName(displayName),
    ): Uri = prepareWebDavVideoHttp(context, sourceId, remoteRelativeFile, displayName, mimeType).videoUri

    suspend fun ensureLocalHtmlHttpUri(
        pathStr: String,
        displayName: String = File(pathStr).name,
        mimeType: String = mimeTypeForFileName(displayName),
    ): Uri = prepareLocalHtmlHttp(pathStr, displayName, mimeType).uri

    suspend fun ensureSmbHtmlHttpUri(
        context: Context,
        sourceId: Long,
        remoteRelativeFile: String,
        displayName: String = remoteRelativeFile.substringAfterLast('/').substringAfterLast('\\'),
        mimeType: String = mimeTypeForFileName(displayName),
    ): Uri = prepareSmbHtmlHttp(context, sourceId, remoteRelativeFile, displayName, mimeType).uri

    suspend fun ensureWebDavHtmlHttpUri(
        context: Context,
        sourceId: Long,
        remoteRelativeFile: String,
        displayName: String = remoteRelativeFile.substringAfterLast('/').substringAfterLast('\\'),
        mimeType: String = mimeTypeForFileName(displayName),
    ): Uri = prepareWebDavHtmlHttp(context, sourceId, remoteRelativeFile, displayName, mimeType).uri

    suspend fun openLocalHtml(
        context: Context,
        pathStr: String,
        displayName: String = File(pathStr).name,
        mimeType: String = mimeTypeForFileName(displayName),
        incognito: Boolean = false,
    ) {
        val prepared = prepareLocalHtmlHttp(pathStr, displayName, mimeType)
        try {
            launchHtmlBrowser(context, prepared.uri, incognito)
        } catch (e: Throwable) {
            if (!prepared.reused) ExternalHttpStreamServer.removeSession(prepared.session.id)
            throw e
        }
    }

    suspend fun openSmbHtml(
        context: Context,
        sourceId: Long,
        remoteRelativeFile: String,
        displayName: String = remoteRelativeFile.substringAfterLast('/').substringAfterLast('\\'),
        mimeType: String = mimeTypeForFileName(displayName),
        incognito: Boolean = false,
    ) {
        val prepared = prepareSmbHtmlHttp(context, sourceId, remoteRelativeFile, displayName, mimeType)
        try {
            launchHtmlBrowser(context, prepared.uri, incognito)
        } catch (e: Throwable) {
            if (!prepared.reused) ExternalHttpStreamServer.removeSession(prepared.session.id)
            throw e
        }
    }

    suspend fun openWebDavHtml(
        context: Context,
        sourceId: Long,
        remoteRelativeFile: String,
        displayName: String = remoteRelativeFile.substringAfterLast('/').substringAfterLast('\\'),
        mimeType: String = mimeTypeForFileName(displayName),
        incognito: Boolean = false,
    ) {
        val prepared = prepareWebDavHtmlHttp(context, sourceId, remoteRelativeFile, displayName, mimeType)
        try {
            launchHtmlBrowser(context, prepared.uri, incognito)
        } catch (e: Throwable) {
            if (!prepared.reused) ExternalHttpStreamServer.removeSession(prepared.session.id)
            throw e
        }
    }

    /**
     * Off: opened video + matching subtitle/audio sidecars only.
     * On: every video, subtitle and audio file in the same directory.
     */
    private fun accessDirEnabled(): Boolean = Settings.externalVideoAccessDir.value

    /**
     * When [accessDirEnabled] and this are on: intent data is a generated m3u8 of folder
     * videos (current first) instead of the single file URI + multi-file extras.
     */
    private fun passFolderPlaylistEnabled(): Boolean = accessDirEnabled() && Settings.externalVideoPassFolderPlaylist.value

    private fun isHttpExposedMediaName(name: String): Boolean = isBrowseVideoFileName(name) || SidecarSubtitles.isSubtitleFileName(name) || SidecarAudioTracks.isAudioFileName(name)

    private fun mediaMimeForName(name: String): String = when {
        SidecarSubtitles.isSubtitleFileName(name) -> SidecarSubtitles.mimeTypeForSubtitle(name)
        else -> mimeTypeForFileName(name)
    }

    /**
     * Obtain or reuse the HTTP session for [dirKey], then register media.
     * Reused sessions keep the same id so folder playlist / next-file opens stay on one token.
     */
    private suspend fun withDirHttpSession(
        network: Boolean,
        dirKey: String,
        configure: suspend (ExternalHttpStreamServer.Session, reused: Boolean) -> Unit,
    ): Pair<ExternalHttpStreamServer.Session, Boolean> {
        val (session, reused) = ExternalHttpStreamServer.obtainSession(network, dirKey)
        return try {
            configure(session, reused)
            session to reused
        } catch (e: Throwable) {
            if (!reused) ExternalHttpStreamServer.removeSession(session.id)
            throw e
        }
    }

    private fun localDirKey(videoPathStr: String): String {
        ZipPaths.parse(videoPathStr)?.let { (zip, member) ->
            val parent = member.substringBeforeLast('/', missingDelimiterValue = "")
            return "localzip:$zip!$parent"
        }
        val parent = if (videoPathStr.startsWith('/')) {
            File(videoPathStr).parent ?: videoPathStr
        } else {
            runCatching { videoPathStr.toPath().parent?.toString() }.getOrNull() ?: videoPathStr
        }
        return "local:${parent.trimEnd('/')}"
    }

    private fun smbDirKey(sourceId: Long, parentDir: String): String = "smb:$sourceId:${parentDir.trim().trimEnd('/')}"

    private fun webDavDirKey(sourceId: Long, parentDir: String): String = "dav:$sourceId:${parentDir.trim().trimEnd('/')}"

    /** Folder access shares one token; restricted access keeps one token per opened video. */
    private fun httpSessionKey(dirKey: String, accessDir: Boolean, displayName: String): String = if (accessDir) "$dirKey|folder" else "$dirKey|file:${displayName.length}:$displayName"

    private suspend fun prepareDiscHttp(source: InternalVideoSource, playlist: DiscPlaylist): PreparedHttpVideo = withIOContext {
        val index = playlist.initialIndex
        val title = playlist.titles[index]
        val dvd = title.name.endsWith(".vob", true)
        val name = source.displayName.substringBeforeLast('.') + if (dvd) ".vob" else ".m2ts"
        val mime = if (dvd) "video/mpeg" else "video/mp2t"
        val network = source !is InternalVideoSource.Local
        val (session, reused) = withDirHttpSession(network, "disc:${source.identity}:$index") { session, _ ->
            session.put(
                ExternalHttpStreamServer.FileEntry(
                    displayName = name,
                    mimeType = mime,
                    sizeBytes = title.byteSize,
                    onPlaybackStart = { scheduleRecordVideoPlaybackHistory(source, playlist.folderBundle) },
                    open = { ExternalHttpStreamServer.ArchiveBody(playlist.openTitle(index)) },
                ),
            )
        }
        PreparedHttpVideo(session, reused, ExternalHttpStreamServer.uriFor(session.id, name), name, mime, accessDir = false)
    }

    internal suspend fun externalDisc(context: Context, source: InternalVideoSource, playlist: DiscPlaylist, copyUrl: Boolean) {
        if (source !is InternalVideoSource.Local) requestStreamNotificationPermission(context)
        val prepared = prepareDiscHttp(source, playlist)
        try {
            if (copyUrl) {
                withUIContext { with(context) { addTextToClipboard(prepared.videoUri.toString()) } }
            } else {
                launchHttpView(context, prepared.videoUri, prepared.displayName, prepared.mimeType, prepared.session, prepared.accessDir)
            }
        } catch (e: Throwable) {
            if (!prepared.reused) ExternalHttpStreamServer.removeSession(prepared.session.id)
            throw e
        }
    }

    private suspend fun prepareLocalVideoHttp(
        pathStr: String,
        displayName: String,
        mimeType: String,
    ): PreparedHttpVideo {
        val video = InternalVideoSource.Local(pathStr)
        video.discPlaylist()?.let { return prepareDiscHttp(video, it) }
        val accessDir = accessDirEnabled()
        val dirKey = httpSessionKey(localDirKey(pathStr), accessDir, displayName)
        val (session, reused) = withIOContext {
            withDirHttpSession(network = false, dirKey = dirKey) { session, wasReused ->
                // Skip a live folder list when the HTTP session already has a playlist,
                // or when BrowseSession / folder-index already named the siblings.
                val skipLiveList = accessDir && sessionHasFolderPlaylist(session)
                session.put(localFileEntry(pathStr, displayName, mimeType))
                val extras = if (accessDir) {
                    val cached = siblingMediaNamesFromCacheLocal(pathStr)
                        .filterNot { it.equals(displayName, ignoreCase = true) }
                    val usedListing = skipLiveList || cached.isNotEmpty()
                    val live = if (usedListing) {
                        emptyList()
                    } else {
                        listLocalDirMediaNames(pathStr)
                            .filterNot { it.equals(displayName, ignoreCase = true) }
                    }
                    (cached + live).distinct()
                } else {
                    findLocalSidecarNames(pathStr, displayName)
                }
                // Names only — do not stat / open PFD here. localFileEntry used to
                // openFileDescriptor+statSize every sibling (SAF/MediaStore ≈ 10s for 400 videos).
                for (name in extras) {
                    if (session.files.containsKey(ExternalHttpStreamServer.pathKey(name))) continue
                    val subPath = siblingPath(pathStr, name) ?: continue
                    session.put(localFileEntry(subPath, name, mediaMimeForName(name)))
                }
                logcat("OpenFileExternally") {
                    "HTTP local video session=${session.id} file=${PrivacyLog.file(displayName)} " +
                        "files=${session.files.size} accessDir=$accessDir reused=$wasReused " +
                        "skipLive=${skipLiveList || extras.isNotEmpty()} extras=${extras.size}"
                }
            }
        }
        val videoUri = ExternalHttpStreamServer.uriFor(session.id, displayName)
        return PreparedHttpVideo(session, reused, videoUri, displayName, mimeType, accessDir)
    }

    private suspend fun openLocalVideoHttp(
        context: Context,
        pathStr: String,
        displayName: String,
        mimeType: String,
        usePreferredPlayer: Boolean = true,
    ) {
        val prepared = prepareLocalVideoHttp(pathStr, displayName, mimeType)
        try {
            launchHttpView(
                context,
                prepared.videoUri,
                prepared.displayName,
                prepared.mimeType,
                prepared.session,
                prepared.accessDir,
                usePreferredPlayer,
            )
        } catch (e: Throwable) {
            if (!prepared.reused) ExternalHttpStreamServer.removeSession(prepared.session.id)
            throw e
        }
    }

    private suspend fun prepareSmbVideoHttp(
        context: Context,
        sourceId: Long,
        remoteRelativeFile: String,
        displayName: String,
        mimeType: String,
    ): PreparedHttpVideo {
        requestStreamNotificationPermission(context)
        val video = InternalVideoSource.Smb(sourceId, remoteRelativeFile)
        video.discPlaylist()?.let { return prepareDiscHttp(video, it) }
        val accessDir = accessDirEnabled()
        val (session, reused) = withIOContext {
            val source = SmbRepository.load(sourceId) ?: throw IOException("SMB source missing")
            val password = SmbPasswordStore.get(sourceId)
            // Size comes from the sticky open on first GET — do not queue behind
            // browse-pool thumbs on the data NIO group.
            val parentDir = parentRelative(remoteRelativeFile)
            val dirKey = httpSessionKey(smbDirKey(sourceId, parentDir), accessDir, displayName)
            withDirHttpSession(network = true, dirKey = dirKey) { session, wasReused ->
                // Skip live SMB list only when session already looks like a folder playlist.
                // Always merge BrowseSession / folder-index names so a 1-file failed list
                // cannot freeze next/prev after reuse (90056f / 6b204af regression).
                val skipLiveList = accessDir && sessionHasFolderPlaylist(session)
                session.put(
                    smbFileEntry(source, password, remoteRelativeFile, displayName, mimeType, sizeBytes = -1L),
                )
                val extras = if (accessDir) {
                    val cached = siblingMediaNamesFromCacheSmb(sourceId, source, parentDir)
                        .filterNot { it.equals(displayName, ignoreCase = true) }
                    val live = if (skipLiveList) {
                        emptyList()
                    } else {
                        listSmbDirMediaNames(sourceId, source, password, parentDir)
                            .filterNot { it.equals(displayName, ignoreCase = true) }
                    }
                    (cached + live).distinct()
                } else {
                    findSmbSidecarNames(sourceId, source, password, remoteRelativeFile, displayName)
                }
                for (name in extras) {
                    if (session.files.containsKey(ExternalHttpStreamServer.pathKey(name))) continue
                    val remote = SmbGateway.joinRelativePath(parentDir, name)
                    session.put(
                        smbFileEntry(
                            source,
                            password,
                            remote,
                            name,
                            mediaMimeForName(name),
                            sizeBytes = -1L,
                        ),
                    )
                }
                logcat("OpenFileExternally") {
                    "HTTP SMB session ${session.id} files=${session.files.size} " +
                        "accessDir=$accessDir reused=$wasReused skipLive=$skipLiveList " +
                        "dirKey=${PrivacyLog.dirKey(dirKey)} extras=${extras.size}"
                }
            }
        }
        val videoUri = ExternalHttpStreamServer.uriFor(session.id, displayName)
        return PreparedHttpVideo(session, reused, videoUri, displayName, mimeType, accessDir)
    }

    private suspend fun openSmbVideoHttp(
        context: Context,
        sourceId: Long,
        remoteRelativeFile: String,
        displayName: String,
        mimeType: String,
        usePreferredPlayer: Boolean = true,
    ) {
        val prepared = prepareSmbVideoHttp(context, sourceId, remoteRelativeFile, displayName, mimeType)
        // No player GET yet. Leave the current sticky file open; the next Range multiplexes.
        SmbGateway.beginVideoPlay("http-open:${PrivacyLog.file(displayName)}")
        try {
            launchHttpView(
                context,
                prepared.videoUri,
                prepared.displayName,
                prepared.mimeType,
                prepared.session,
                prepared.accessDir,
                usePreferredPlayer,
            )
        } catch (e: Throwable) {
            if (!prepared.reused) ExternalHttpStreamServer.removeSession(prepared.session.id)
            throw e
        }
    }

    private suspend fun prepareWebDavVideoHttp(
        context: Context,
        sourceId: Long,
        remoteRelativeFile: String,
        displayName: String,
        mimeType: String,
    ): PreparedHttpVideo {
        requestStreamNotificationPermission(context)
        val video = InternalVideoSource.WebDav(sourceId, remoteRelativeFile)
        video.discPlaylist()?.let { return prepareDiscHttp(video, it) }
        val accessDir = accessDirEnabled()
        val (session, reused) = withIOContext {
            val source = MediaAccess.grant(WebDavRepository.load(sourceId) ?: throw IOException("WebDAV source missing"))
            val password = WebDavPasswordStore.get(sourceId)
            val sizeBytes = WebDavClient.fileSizeOrNull(source, password, remoteRelativeFile, sticky = true, playback = true)
                ?.takeIf { it > 0L }
                ?: error("empty or unreachable file")
            val parentDir = parentRelative(remoteRelativeFile)
            val dirKey = httpSessionKey(webDavDirKey(sourceId, parentDir), accessDir, displayName)
            withDirHttpSession(network = true, dirKey = dirKey) { session, wasReused ->
                val skipLiveList = accessDir && sessionHasFolderPlaylist(session)
                session.put(
                    webDavFileEntry(source, password, remoteRelativeFile, displayName, mimeType, sizeBytes),
                )
                val extras = if (accessDir) {
                    val cached = siblingMediaNamesFromCacheWebDav(sourceId, source, parentDir)
                        .filterNot { it.equals(displayName, ignoreCase = true) }
                    val live = if (skipLiveList) {
                        emptyList()
                    } else {
                        listWebDavDirMediaNames(sourceId, source, password, parentDir)
                            .filterNot { it.equals(displayName, ignoreCase = true) }
                    }
                    (cached + live).distinct()
                } else {
                    findWebDavSidecarNames(sourceId, source, password, remoteRelativeFile, displayName)
                }
                for (name in extras) {
                    if (session.files.containsKey(ExternalHttpStreamServer.pathKey(name))) continue
                    val remote = WebDavGateway.joinRelative(parentDir, name)
                    session.put(
                        webDavFileEntry(
                            source,
                            password,
                            remote,
                            name,
                            mediaMimeForName(name),
                            sizeBytes = -1L,
                        ),
                    )
                }
                logcat("OpenFileExternally") {
                    "HTTP WebDAV session ${session.id} files=${session.files.size} " +
                        "accessDir=$accessDir reused=$wasReused skipLive=$skipLiveList " +
                        "dirKey=${PrivacyLog.dirKey(dirKey)} extras=${extras.size}"
                }
            }
        }
        val videoUri = ExternalHttpStreamServer.uriFor(session.id, displayName)
        return PreparedHttpVideo(session, reused, videoUri, displayName, mimeType, accessDir)
    }

    private suspend fun openWebDavVideoHttp(
        context: Context,
        sourceId: Long,
        remoteRelativeFile: String,
        displayName: String,
        mimeType: String,
        usePreferredPlayer: Boolean = true,
    ) {
        val prepared = prepareWebDavVideoHttp(context, sourceId, remoteRelativeFile, displayName, mimeType)
        try {
            launchHttpView(
                context,
                prepared.videoUri,
                prepared.displayName,
                prepared.mimeType,
                prepared.session,
                prepared.accessDir,
                usePreferredPlayer,
            )
        } catch (e: Throwable) {
            if (!prepared.reused) ExternalHttpStreamServer.removeSession(prepared.session.id)
            throw e
        }
    }

    /**
     * @param sizeBytes known length, or **−1** (resolved on first HTTP GET). Never stat or
     *   open a PFD here — folder access registers every sibling before launch.
     */
    internal fun localFileEntry(
        pathStr: String,
        displayName: String,
        mimeType: String,
        sizeBytes: Long = -1L,
    ): ExternalHttpStreamServer.FileEntry {
        val video = DefaultVideoPlayer.isVideoMime(mimeType) || isBrowseVideoFileName(displayName)
        val onPlay = if (video) {
            {
                scheduleRecordVideoPlaybackHistory(InternalVideoSource.Local(pathStr))
            }
        } else {
            null
        }
        ZipPaths.parse(pathStr)?.let { (zipAbs, member) ->
            val zipPath = zipAbs.toPath()
            return ExternalHttpStreamServer.FileEntry(
                displayName = displayName,
                mimeType = mimeType,
                sizeBytes = sizeBytes,
                cacheBody = video,
                onPlaybackStart = onPlay,
                open = {
                    val openMember = {
                        val zip = openLocalArchiveByteSource(zipPath)
                            ?: error("ZIP missing: $zipAbs")
                        ZipMemberByteSource.open(zip, member, ownsZip = true)
                            ?: run {
                                runCatching { zip.close() }
                                error("Cannot stream ZIP video member $member")
                            }
                    }
                    ExternalHttpStreamServer.ArchiveBody(
                        if (video) {
                            VideoDirectLinkByteSource.open(openMember, sizeBytes)
                        } else {
                            openMember()
                        },
                    )
                },
            )
        }
        if (pathStr.startsWith('/')) {
            val file = File(pathStr)
            return ExternalHttpStreamServer.FileEntry(
                displayName = displayName,
                mimeType = mimeType,
                sizeBytes = sizeBytes,
                onPlaybackStart = onPlay,
                open = { ExternalHttpStreamServer.LocalFileBody(file) },
            )
        }
        return ExternalHttpStreamServer.FileEntry(
            displayName = displayName,
            mimeType = mimeType,
            sizeBytes = sizeBytes,
            onPlaybackStart = onPlay,
            open = {
                ExternalHttpStreamServer.PfdBody(pathStr.toPath().openFileDescriptor("r"))
            },
        )
    }

    internal fun smbFileEntry(
        source: SmbSourceEntity,
        password: String,
        remoteRelativeFile: String,
        displayName: String,
        mimeType: String,
        sizeBytes: Long,
    ): ExternalHttpStreamServer.FileEntry {
        val video = DefaultVideoPlayer.isVideoMime(mimeType) || isBrowseVideoFileName(displayName)
        return ExternalHttpStreamServer.FileEntry(
            displayName = displayName,
            mimeType = mimeType,
            sizeBytes = sizeBytes,
            // Warm one-lane sticky across Ranges; 60s inactive. Cap is the HTTP sticky pool.
            cacheBody = video,
            evictOnSmbPoolPressure = video,
            onPlaybackStart = if (video) {
                {
                    scheduleRecordVideoPlaybackHistory(
                        InternalVideoSource.Smb(source.id, remoteRelativeFile),
                    )
                }
            } else {
                null
            },
            open = {
                val openLane = {
                    SmbArchiveByteSource(
                        source = source,
                        password = password,
                        remoteRelativeFile = remoteRelativeFile,
                        preferSequential = false,
                        pipeline = false,
                        stickySession = true,
                        // Video: HTTP sticky pool; the next file multiplexes on this session.
                        // HTML/CSS/subs: dedicated sticky TCP, not the video generation.
                        httpStickyPool = video,
                        knownSize = sizeBytes.takeIf { it > 0L } ?: -1L,
                        readahead = false,
                        videoPlay = video,
                    )
                }
                ExternalHttpStreamServer.ArchiveBody(
                    if (video) {
                        VideoDirectLinkByteSource.open(
                            openLane = openLane,
                            knownSize = sizeBytes,
                        )
                    } else {
                        openLane()
                    },
                )
            },
        )
    }

    internal fun webDavFileEntry(
        source: WebDavSourceEntity,
        password: String,
        remoteRelativeFile: String,
        displayName: String,
        mimeType: String,
        sizeBytes: Long,
    ): ExternalHttpStreamServer.FileEntry {
        val video = DefaultVideoPlayer.isVideoMime(mimeType) || isBrowseVideoFileName(displayName)
        return ExternalHttpStreamServer.FileEntry(
            displayName = displayName,
            mimeType = mimeType,
            sizeBytes = sizeBytes,
            // Warm one-lane sticky + 60s inactive.
            cacheBody = video,
            onPlaybackStart = if (video) {
                {
                    val videoSource = InternalVideoSource.WebDav(source.id, remoteRelativeFile)
                    scheduleRecordVideoPlaybackHistory(videoSource)
                    if (source.isMediaServer) historyScope.launch { cachePlexHistoryPoster(videoSource) }
                }
            } else {
                null
            },
            open = {
                val openLane = {
                    WebDavArchiveByteSource(
                        source = source,
                        password = password,
                        remoteRelativeFile = remoteRelativeFile,
                        preferSequential = false,
                        pipeline = false,
                        stickySession = true,
                        knownSize = sizeBytes.takeIf { it > 0L } ?: -1L,
                        readahead = false,
                        playback = video,
                    )
                }
                ExternalHttpStreamServer.ArchiveBody(
                    if (video) {
                        VideoDirectLinkByteSource.open(
                            openLane = openLane,
                            knownSize = sizeBytes,
                        )
                    } else {
                        openLane()
                    },
                )
            },
        )
    }

    private fun findLocalSidecarNames(videoPathStr: String, videoName: String): List<String> {
        val siblings = findLocalSiblingNames(videoPathStr)
        val safeSiblings = siblings.filter(ExternalHttpStreamServer::isSafeFileName)
        val audio = SidecarAudioTracks.matchSiblings(videoName, safeSiblings)
        val subtitles = SidecarSubtitles.matchSiblings(videoName, safeSiblings)
        if (subtitles.isNotEmpty()) return subtitles + audio
        // Video-folder overlay listings are video-only; probe sidecars without File.list().
        val probed = SidecarSubtitles.probeCandidateNames(videoName).filter { name ->
            val path = siblingPath(videoPathStr, name) ?: return@filter false
            runCatching { localFileEntry(path, name, mediaMimeForName(name)) }.isSuccess
        }
        return SidecarSubtitles.matchSiblings(
            videoName,
            probed.filter(ExternalHttpStreamServer::isSafeFileName),
        ) + audio
    }

    /** All browse videos, subtitles and audio files in the local parent directory. */
    private fun listLocalDirMediaNames(videoPathStr: String): List<String> = findLocalSiblingNames(videoPathStr)
        .filter { ExternalHttpStreamServer.isSafeFileName(it) && isHttpExposedMediaName(it) }
        .distinct()
        .sorted()
        .take(MAX_DIR_MEDIA_FILES)

    /**
     * BrowseSession classified rows + raw folder children + disk folder index.
     * Folder view already listed these files; do not [File.list] again.
     */
    private suspend fun siblingMediaNamesFromCacheLocal(videoPathStr: String): List<String> {
        val names = LinkedHashSet<String>()
        siblingNamesFromLocalRam(videoPathStr).forEach { names += it }
        if (ZipPaths.parse(videoPathStr) == null) {
            siblingNamesFromLocalFolderIndex(videoPathStr).forEach { names += it }
        }
        return names.filter { isHttpExposedMediaName(it) }
    }

    private fun siblingNamesFromLocalRam(videoPathStr: String): List<String> {
        val names = LinkedHashSet<String>()
        siblingNamesFromLocalZipRam(videoPathStr).forEach { names += it }
        for (key in localParentListingKeys(videoPathStr)) {
            siblingNamesFromListing(BrowseSession.getLocalCachedListing(key)?.entries)
                .forEach { names += it }
            BrowseSession.peekLocalRawChildren(key)?.forEach { child ->
                if (!child.isDirectory) {
                    directChildName(child.name)?.let { names += it }
                }
            }
        }
        return names.toList()
    }

    private fun siblingNamesFromLocalZipRam(videoPathStr: String): List<String> {
        val (zipAbs, member) = ZipPaths.parse(videoPathStr) ?: return emptyList()
        val prefix = member.substringBeforeLast('/', missingDelimiterValue = "")
        val frame = BrowseSession.localStack.lastOrNull() ?: return emptyList()
        if (!frame.isZipBrowse || frame.path != zipAbs) return emptyList()
        val inner = frame.zipInnerRel.orEmpty()
        if (BrowseSession.normalizeBrowseRelativeDir(inner) !=
            BrowseSession.normalizeBrowseRelativeDir(prefix)
        ) {
            return emptyList()
        }
        val virtualDir = ZipAsDirListing.virtualRelativeDir(frame.relativePath, inner)
        return siblingNamesFromListing(
            BrowseSession.getLocalCachedListing(
                BrowseSession.localZipListingKey(frame.rootId, virtualDir),
            )?.entries,
        )
    }

    private suspend fun siblingNamesFromLocalFolderIndex(videoPathStr: String): List<String> {
        val parent = localParentPath(videoPathStr) ?: return emptyList()
        val frame = matchingLocalFrame(parent) ?: return emptyList()
        val root = LocalLibrary.loadRoot(frame.rootId) ?: return emptyList()
        val rootPath = LocalLibrary.rootPath(root) ?: return emptyList()
        return siblingNamesFromListing(
            BrowseSession.getLocalFolderCachedListing(frame.rootId, frame.relativePath)?.entries
                ?: NetworkFolderIndexCache.loadLocal(
                    frame.rootId,
                    LocalFolderListing.rootConfigKey(rootPath, frame.preferMediaStore),
                    frame.relativePath,
                ),
        )
    }

    private fun localParentPath(videoPathStr: String): Path? {
        if (ZipPaths.parse(videoPathStr) != null) return null
        if (videoPathStr.startsWith('/')) {
            return File(videoPathStr).parentFile?.path?.toPath()
        }
        return runCatching { videoPathStr.toPath().parent }.getOrNull()
    }

    private fun localParentListingKeys(videoPathStr: String): List<String> {
        val parent = localParentPath(videoPathStr) ?: return emptyList()
        return localListingKeysForDir(parent)
    }

    private fun localListingKeysForDir(dir: Path): List<String> {
        val keys = LinkedHashSet<String>()
        fun add(path: Path) {
            keys += BrowseSession.pathKey(path)
        }
        add(dir)
        runCatching { add(resolveBrowsePath(dir, preferMediaStore = true)) }
        runCatching { add(resolveBrowsePath(dir, preferMediaStore = false)) }
        val frame = matchingLocalFrame(dir)
        if (frame != null) {
            keys += BrowseSession.localFolderListingKey(frame.rootId, frame.relativePath)
            add(frame.path.toPath())
            runCatching {
                add(resolveBrowsePath(frame.path.toPath(), preferMediaStore = frame.preferMediaStore))
            }
        }
        return keys.toList()
    }

    private fun matchingLocalFrame(parent: Path): BrowseSession.LocalFrame? {
        val frame = BrowseSession.localStack.lastOrNull() ?: return null
        if (frame.isZipBrowse) return null
        val framePath = frame.path.toPath()
        val resolved = runCatching {
            resolveBrowsePath(framePath, preferMediaStore = frame.preferMediaStore)
        }.getOrNull()
        val parentKey = BrowseSession.pathKey(parent)
        val parentResolved = runCatching {
            resolveBrowsePath(parent, preferMediaStore = frame.preferMediaStore)
        }.getOrNull()
        val matches = parentKey == BrowseSession.pathKey(framePath) ||
            parent.toString() == frame.path ||
            (resolved != null && parentKey == BrowseSession.pathKey(resolved)) ||
            (parentResolved != null && BrowseSession.pathKey(parentResolved) == BrowseSession.pathKey(framePath)) ||
            (
                parentResolved != null && resolved != null &&
                    BrowseSession.pathKey(parentResolved) == BrowseSession.pathKey(resolved)
                )
        return frame.takeIf { matches }
    }

    private suspend fun findSmbSidecarNames(
        sourceId: Long,
        source: SmbSourceEntity,
        password: String,
        remoteRelativeFile: String,
        videoName: String,
    ): List<String> {
        val parentDir = parentRelative(remoteRelativeFile)
        // One directory list — never probeCandidateNames × fileSize (hundreds of NOT_FOUND opens).
        val names = listSmbDirChildNames(sourceId, source, password, parentDir)
        return SidecarSubtitles.matchSiblings(videoName, names) +
            SidecarAudioTracks.matchSiblings(videoName, names)
    }

    /**
     * Full media basenames for HTTP access-dir.
     * Prefer BrowseSession / folder-index cache first (works when browse pool was closed
     * by app background / video sticky). Union with a best-effort live share.list.
     */
    private suspend fun listSmbDirMediaNames(
        sourceId: Long,
        source: SmbSourceEntity,
        password: String,
        parentDir: String,
    ): List<String> {
        val cached = siblingMediaNamesFromCacheSmb(sourceId, source, parentDir)
        val live = runCatching {
            SmbGateway.listChildFileNames(source, password, parentDir)
        }.onFailure {
            logcat("OpenFileExternally", it)
        }.getOrDefault(emptyList())
        val names = when {
            live.isNotEmpty() && cached.isNotEmpty() -> cached + live
            live.isNotEmpty() -> live
            cached.isNotEmpty() -> cached
            else -> listSmbDirChildNames(sourceId, source, password, parentDir)
        }
        return names
            .filter { ExternalHttpStreamServer.isSafeFileName(it) && isHttpExposedMediaName(it) }
            .distinct()
            .sorted()
            .take(MAX_DIR_MEDIA_FILES)
    }

    private suspend fun listSmbDirChildNames(
        sourceId: Long,
        source: SmbSourceEntity,
        password: String,
        parentDir: String,
    ): List<String> {
        val cached = siblingNamesFromListing(
            BrowseSession.getSmbListing(sourceId, parentDir)
                ?: NetworkFolderIndexCache.loadSmb(sourceId, SmbGateway.sourceConfigKey(source), parentDir),
        )
        if (cached.isNotEmpty()) return cached
        val live = runCatching {
            SmbGateway.listChildFileNames(source, password, parentDir)
        }.getOrDefault(emptyList())
        if (live.isNotEmpty()) return live
        return runCatching {
            SmbGateway.listDirectory(source, password, parentDir, useCache = true)
                .mapNotNull { e ->
                    when (e) {
                        is BrowseEntryRemote.RegularFile -> directChildName(e.fileName)
                        is BrowseEntryRemote.VideoFile -> directChildName(e.fileName)
                        else -> null
                    }
                }
        }.getOrDefault(emptyList())
    }

    private suspend fun findWebDavSidecarNames(
        sourceId: Long,
        source: WebDavSourceEntity,
        password: String,
        remoteRelativeFile: String,
        videoName: String,
    ): List<String> {
        val parentDir = parentRelative(remoteRelativeFile)
        val names = listWebDavDirChildNames(sourceId, source, password, parentDir)
        return SidecarSubtitles.matchSiblings(videoName, names) +
            SidecarAudioTracks.matchSiblings(videoName, names)
    }

    private suspend fun listWebDavDirChildNames(
        sourceId: Long,
        source: WebDavSourceEntity,
        password: String,
        parentDir: String,
    ): List<String> {
        val cached = siblingNamesFromListing(
            BrowseSession.getWebDavListing(sourceId, parentDir)
                ?: NetworkFolderIndexCache.loadWebDav(sourceId, WebDavGateway.sourceConfigKey(source), parentDir),
        )
        if (cached.isNotEmpty()) return cached
        val live = runCatching {
            WebDavGateway.listChildFileNames(source, password, parentDir)
        }.getOrDefault(emptyList())
        if (live.isNotEmpty()) return live
        return runCatching {
            WebDavGateway.listDirectory(source, password, parentDir)
                .mapNotNull { e ->
                    when (e) {
                        is BrowseEntryRemote.RegularFile -> directChildName(e.fileName)
                        is BrowseEntryRemote.VideoFile -> directChildName(e.fileName)
                        else -> null
                    }
                }
        }.getOrDefault(emptyList())
    }

    private suspend fun listWebDavDirMediaNames(
        sourceId: Long,
        source: WebDavSourceEntity,
        password: String,
        parentDir: String,
    ): List<String> {
        val cached = siblingMediaNamesFromCacheWebDav(sourceId, source, parentDir)
        val live = runCatching {
            WebDavGateway.listChildFileNames(source, password, parentDir)
        }.onFailure {
            logcat("OpenFileExternally", it)
        }.getOrDefault(emptyList())
        val names = when {
            live.isNotEmpty() && cached.isNotEmpty() -> cached + live
            live.isNotEmpty() -> live
            cached.isNotEmpty() -> cached
            else -> listWebDavDirChildNames(sourceId, source, password, parentDir)
        }
        return names
            .filter { ExternalHttpStreamServer.isSafeFileName(it) && isHttpExposedMediaName(it) }
            .distinct()
            .sorted()
            .take(MAX_DIR_MEDIA_FILES)
    }

    private suspend fun launchHttpView(
        context: Context,
        videoUri: Uri,
        displayName: String,
        mimeType: String,
        session: ExternalHttpStreamServer.Session,
        accessDir: Boolean,
        usePreferredPlayer: Boolean = true,
    ) {
        // Sidecars for the opened video (matching stem) — always attach when present.
        val subUris = session.files.values
            .filter { SidecarSubtitles.isSidecarFor(displayName, it.displayName) }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.displayName })
            .map { ExternalHttpStreamServer.uriFor(session.id, it.displayName) }
        val subNames = subUris.mapNotNull { it.lastPathSegment?.let { s -> Uri.decode(s) } }.toTypedArray()
        // Full folder video list when access-dir is on.
        val playlistName = playlistNameFor(session.id)
        val videoNames = if (accessDir) {
            session.files.values
                .filter {
                    DefaultVideoPlayer.isVideoMime(it.mimeType) &&
                        !it.displayName.equals(playlistName, ignoreCase = true)
                }
                .map { it.displayName }
                .distinct()
                .sortedWith(String.CASE_INSENSITIVE_ORDER)
        } else {
            emptyList()
        }
        val videoUris = videoNames.map { ExternalHttpStreamServer.uriFor(session.id, it) }

        // Optional: hand the whole folder as one m3u8 (VLC / mpv / etc.).
        val passPlaylist = accessDir && passFolderPlaylistEnabled() && videoNames.isNotEmpty()
        val openUri: Uri
        val openMime: String
        val openTitle: String
        if (passPlaylist) {
            val body = buildM3u8Playlist(session.id, videoNames, displayName)
            session.put(
                ExternalHttpStreamServer.FileEntry(
                    displayName = playlistName,
                    mimeType = PLAYLIST_MIME,
                    sizeBytes = body.size.toLong(),
                    open = { ExternalHttpStreamServer.BytesBody(body) },
                ),
            )
            openUri = ExternalHttpStreamServer.uriFor(session.id, playlistName)
            openMime = PLAYLIST_MIME
            openTitle = displayName
            logcat("OpenFileExternally") {
                "HTTP folder m3u8 $openUri videos=${videoNames.size} start=$displayName"
            }
        } else {
            openUri = videoUri
            openMime = mimeType
            openTitle = displayName
        }

        val view = DefaultVideoPlayer.videoViewIntent(openUri, openMime).apply {
            putExtra(Intent.EXTRA_TITLE, openTitle)
            val clip = ClipData.newRawUri(openTitle, openUri)
            for (i in subUris.indices) {
                clip.addItem(ClipData.Item(subNames.getOrNull(i), null, subUris[i]))
            }
            // Multi-URI clip only when not using m3u8 (playlist file is the handoff).
            if (accessDir && !passPlaylist) {
                for (u in videoUris) {
                    if (u != openUri) clip.addItem(ClipData.Item(u))
                }
            }
            if (clip.itemCount > 1) clipData = clip
            if (subUris.isNotEmpty()) {
                attachSubtitleExtras(subUris, subNames)
            }
            if (!passPlaylist && videoUris.size > 1) {
                attachPlaylistExtras(videoUris, displayName)
            }
        }
        val preferred = if (usePreferredPlayer) {
            DefaultVideoPlayer.preferredComponentOrNull(context)
        } else {
            null
        }
        if (preferred != null) {
            // Avoid UnsafeIntentLaunchViolation: only set full component when filters match.
            DefaultVideoPlayer.bindPreferredPlayer(context, view, preferred)
            val launched = withUIContext {
                try {
                    context.startActivity(view)
                    (context.applicationContext as com.hippo.ehviewer.EhApplication).musicPlayer.videoChanged(this@OpenFileExternally, true)
                    true
                } catch (e: ActivityNotFoundException) {
                    logcat("OpenFileExternally", e)
                    view.component = null
                    view.setPackage(null)
                    false
                }
            }
            if (launched) return
        }
        val title = context.getString(R.string.open_in_other_app)
        val chooser = Intent.createChooser(view, title).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        withUIContext {
            try {
                context.startActivity(chooser)
                (context.applicationContext as com.hippo.ehviewer.EhApplication).musicPlayer.videoChanged(this@OpenFileExternally, true)
            } catch (e: ActivityNotFoundException) {
                logcat("OpenFileExternally", e)
                error(context.getString(R.string.browse_open_failed))
            }
        }
    }

    /**
     * Simple progressive m3u8 (not HLS segments): absolute HTTP URLs per video.
     * Current file is listed first so players start there; remaining stay A–Z.
     */
    internal fun orderM3u8PlaylistNames(
        videoNames: List<String>,
        startName: String,
        includePrevious: Boolean,
    ): List<String> {
        val startIdx = videoNames.indexOfFirst { it.equals(startName, ignoreCase = true) }
        if (startIdx < 0) return videoNames
        if (!includePrevious) {
            return videoNames.subList(startIdx, videoNames.size)
        }
        return buildList(videoNames.size) {
            val start = videoNames[startIdx]
            add(start)
            for (n in videoNames) {
                if (!n.equals(start, ignoreCase = true)) add(n)
            }
        }
    }

    private fun buildM3u8Playlist(
        sessionId: String,
        videoNames: List<String>,
        startName: String,
    ): ByteArray {
        val ordered = orderM3u8PlaylistNames(
            videoNames = videoNames,
            startName = startName,
            includePrevious = Settings.externalVideoPlaylistIncludePrevious.value,
        )
        val text = buildString(ordered.size * 96) {
            append("#EXTM3U\n")
            for (name in ordered) {
                val title = name.replace('\r', ' ').replace('\n', ' ')
                append("#EXTINF:-1,").append(title).append('\n')
                append(ExternalHttpStreamServer.uriFor(sessionId, name)).append('\n')
            }
        }
        return text.toByteArray(Charsets.UTF_8)
    }

    private data class PreparedHttpHtml(
        val session: ExternalHttpStreamServer.Session,
        val reused: Boolean,
        val uri: Uri,
    )

    private fun htmlSessionKey(dirKey: String): String = "$dirKey|html"

    private suspend fun prepareLocalHtmlHttp(
        pathStr: String,
        displayName: String,
        mimeType: String,
    ): PreparedHttpHtml {
        val zip = ZipPaths.parse(pathStr)
        val parent = if (zip == null) localFilesystemParent(pathStr) else null
        val dirKey = htmlSessionKey(localDirKey(pathStr))
        val (session, reused) = withIOContext {
            withDirHttpSession(network = false, dirKey = dirKey) { session, _ ->
                session.dirSource = if (zip != null) {
                    val (zipAbs, member) = zip
                    zipHtmlDirSource(
                        innerPrefix = member.substringBeforeLast('/', ""),
                        openZip = {
                            openLocalArchiveByteSource(zipAbs.toPath()) ?: error("ZIP missing: $zipAbs")
                        },
                        openMember = { memberRel, displayRel ->
                            localFileEntry(
                                ZipPaths.encode(zipAbs, memberRel),
                                displayRel,
                                mimeTypeForFileName(displayRel),
                            )
                        },
                    )
                } else {
                    parent?.let { localHtmlDirSource(it) }
                }
                session.put(localFileEntry(pathStr, displayName, mimeType))
            }
        }
        val uri = ExternalHttpStreamServer.uriFor(session.id, displayName)
        logcat("OpenFileExternally") {
            "HTTP local HTML session=${session.id} file=${PrivacyLog.file(displayName)} " +
                "dirSource=${session.dirSource != null} reused=$reused"
        }
        return PreparedHttpHtml(session, reused, uri)
    }

    private suspend fun prepareSmbHtmlHttp(
        context: Context,
        sourceId: Long,
        remoteRelativeFile: String,
        displayName: String,
        mimeType: String,
    ): PreparedHttpHtml {
        requestStreamNotificationPermission(context)
        val (session, reused) = withIOContext {
            val source = SmbRepository.load(sourceId) ?: throw IOException("SMB source missing")
            val password = SmbPasswordStore.get(sourceId)
            val zip = ZipAsDirListing.zipMemberPath(remoteRelativeFile)
            val parentDir = parentRelative(remoteRelativeFile)
            val dirKey = htmlSessionKey(smbDirKey(sourceId, parentDir))
            withDirHttpSession(network = true, dirKey = dirKey) { session, _ ->
                session.dirSource = if (zip != null) {
                    val (zipRel, member) = zip
                    zipHtmlDirSource(
                        innerPrefix = member.substringBeforeLast('/', ""),
                        openZip = {
                            SmbArchiveByteSource(
                                source,
                                password,
                                zipRel,
                                pipeline = false,
                                yieldable = true,
                                readahead = false,
                            )
                        },
                        openMember = { memberRel, displayRel ->
                            smbFileEntry(
                                source,
                                password,
                                ZipAsDirListing.joinPrefix(zipRel, memberRel),
                                displayRel,
                                mimeTypeForFileName(displayRel),
                                sizeBytes = -1L,
                            )
                        },
                    )
                } else {
                    smbHtmlDirSource(source, password, parentDir)
                }
                session.put(
                    smbFileEntry(source, password, remoteRelativeFile, displayName, mimeType, sizeBytes = -1L),
                )
            }
        }
        return PreparedHttpHtml(
            session,
            reused,
            ExternalHttpStreamServer.uriFor(session.id, displayName),
        )
    }

    private suspend fun prepareWebDavHtmlHttp(
        context: Context,
        sourceId: Long,
        remoteRelativeFile: String,
        displayName: String,
        mimeType: String,
    ): PreparedHttpHtml {
        requestStreamNotificationPermission(context)
        val (session, reused) = withIOContext {
            val source = MediaAccess.grant(WebDavRepository.load(sourceId) ?: throw IOException("WebDAV source missing"))
            val password = WebDavPasswordStore.get(sourceId)
            val zip = ZipAsDirListing.zipMemberPath(remoteRelativeFile)
            val parentDir = parentRelative(remoteRelativeFile)
            val dirKey = htmlSessionKey(webDavDirKey(sourceId, parentDir))
            withDirHttpSession(network = true, dirKey = dirKey) { session, _ ->
                session.dirSource = if (zip != null) {
                    val (zipRel, member) = zip
                    zipHtmlDirSource(
                        innerPrefix = member.substringBeforeLast('/', ""),
                        openZip = {
                            WebDavArchiveByteSource(
                                source,
                                password,
                                zipRel,
                                pipeline = false,
                                readahead = false,
                            )
                        },
                        openMember = { memberRel, displayRel ->
                            webDavFileEntry(
                                source,
                                password,
                                ZipAsDirListing.joinPrefix(zipRel, memberRel),
                                displayRel,
                                mimeTypeForFileName(displayRel),
                                sizeBytes = -1L,
                            )
                        },
                    )
                } else {
                    webDavHtmlDirSource(source, password, parentDir)
                }
                session.put(
                    webDavFileEntry(source, password, remoteRelativeFile, displayName, mimeType, sizeBytes = -1L),
                )
            }
        }
        return PreparedHttpHtml(
            session,
            reused,
            ExternalHttpStreamServer.uriFor(session.id, displayName),
        )
    }

    /**
     * HTML site root inside a zip. [innerPrefix] is the directory of the opened page.
     * Relative CSS, images, and links resolve there without extracting the zip.
     */
    private fun zipHtmlDirSource(
        innerPrefix: String,
        openZip: () -> ArchiveByteSource,
        openMember: (memberRel: String, displayRel: String) -> ExternalHttpStreamServer.FileEntry,
    ): ExternalHttpStreamServer.HttpDirSource {
        val lock = Any()
        var cached: ZipCentralDirectory? = null
        fun directory(): ZipCentralDirectory? {
            synchronized(lock) {
                cached?.let { return it }
                val source = runCatching { openZip() }.getOrNull() ?: return null
                return try {
                    ZipCentralDirectory.open(source)?.also { cached = it }
                } finally {
                    runCatching { source.close() }
                }
            }
        }
        return object : ExternalHttpStreamServer.HttpDirSource {
            override fun list(relativeDir: String): ExternalHttpStreamServer.HttpDirIndex {
                val cd = directory() ?: return ExternalHttpStreamServer.HttpDirIndex()
                val prefix = ZipAsDirListing.joinPrefix(innerPrefix, relativeDir)
                val children = ZipAsDirListing.listChildren(cd, prefix)
                val files = ArrayList<String>()
                val dirs = ArrayList<String>()
                for (child in children) {
                    if (!ExternalHttpStreamServer.isSafeFileName(child.name)) continue
                    if (child.isDirectory) dirs += child.name else files += child.name
                }
                return ExternalHttpStreamServer.HttpDirIndex(files, dirs)
            }

            override fun open(relativeFile: String): ExternalHttpStreamServer.FileEntry? {
                if (!ExternalHttpStreamServer.isSafeRelativePath(relativeFile)) return null
                val member = ZipAsDirListing.joinPrefix(innerPrefix, relativeFile)
                return runCatching { openMember(member, relativeFile) }.getOrNull()
            }
        }
    }

    private fun localFilesystemParent(pathStr: String): String? {
        if (ZipPaths.parse(pathStr) != null) return null
        if (pathStr.startsWith('/')) return File(pathStr).parent
        return runCatching { pathStr.toPath().parent?.toString() }.getOrNull()
    }

    internal fun localHtmlDirSource(parentPathStr: String): ExternalHttpStreamServer.HttpDirSource {
        val parentFile = File(parentPathStr)
        val parentCanonical = runCatching { parentFile.canonicalFile }.getOrNull()
        return object : ExternalHttpStreamServer.HttpDirSource {
            override fun list(relativeDir: String): ExternalHttpStreamServer.HttpDirIndex {
                val dir = if (relativeDir.isEmpty()) {
                    parentFile
                } else {
                    File(parentFile, relativeDir.replace('/', File.separatorChar))
                }
                if (!isUnderParent(dir) || !dir.isDirectory) {
                    return ExternalHttpStreamServer.HttpDirIndex()
                }
                val files = ArrayList<String>()
                val dirs = ArrayList<String>()
                dir.listFiles()?.forEach { child ->
                    val name = child.name
                    if (!ExternalHttpStreamServer.isSafeFileName(name)) return@forEach
                    if (child.isDirectory) {
                        dirs += name
                    } else if (child.isFile) {
                        files += name
                    }
                }
                return ExternalHttpStreamServer.HttpDirIndex(
                    files = files.sortedWith { a, b -> naturalCompare(a, b) },
                    dirs = dirs.sortedWith { a, b -> naturalCompare(a, b) },
                )
            }

            override fun open(relativeFile: String): ExternalHttpStreamServer.FileEntry? {
                if (!ExternalHttpStreamServer.isSafeRelativePath(relativeFile)) return null
                val file = File(parentFile, relativeFile.replace('/', File.separatorChar))
                if (!isUnderParent(file) || !file.isFile) return null
                return runCatching {
                    localFileEntry(file.path, relativeFile, mimeTypeForFileName(relativeFile))
                }.getOrNull()
            }

            private fun isUnderParent(file: File): Boolean {
                val root = parentCanonical ?: return false
                val child = runCatching { file.canonicalFile }.getOrNull() ?: return false
                return child == root || child.path.startsWith(root.path + File.separator)
            }
        }
    }

    /**
     * Gallery-only view over a folder [delegate]: exposes only direct image files
     * (matching app gallery collection) and never traverses subdirectories or non-image files.
     */
    internal fun galleryOnlyDirSource(
        delegate: ExternalHttpStreamServer.HttpDirSource,
    ): ExternalHttpStreamServer.HttpDirSource = object : ExternalHttpStreamServer.HttpDirSource {
        override fun list(relativeDir: String): ExternalHttpStreamServer.HttpDirIndex {
            if (ExternalHttpStreamServer.normalizeRelativePath(relativeDir).isNotEmpty()) {
                return ExternalHttpStreamServer.HttpDirIndex()
            }
            val images = delegate.list("").files
                .filter { isImageFileName(it) }
                .sortedWith { a, b -> naturalCompare(a, b) }
            return ExternalHttpStreamServer.HttpDirIndex(files = images, dirs = emptyList())
        }

        override fun open(relativeFile: String): ExternalHttpStreamServer.FileEntry? {
            val rel = ExternalHttpStreamServer.normalizeRelativePath(relativeFile)
            if (rel.isEmpty() || '/' in rel || !isImageFileName(rel)) return null
            return delegate.open(rel)
        }
    }

    /** Folder share root (MediaStore / SAF / File) — not the parent of an HTML file. */
    internal fun localShareDirSource(rootPathStr: String): ExternalHttpStreamServer.HttpDirSource {
        val root = rootPathStr.toPath()
        val rootFile = File(rootPathStr)
        val rootCanonical = runCatching { rootFile.canonicalFile }.getOrNull()
        return object : ExternalHttpStreamServer.HttpDirSource {
            override fun list(relativeDir: String): ExternalHttpStreamServer.HttpDirIndex {
                val dir = if (relativeDir.isEmpty()) root else root.resolveRelative(relativeDir)
                if (!isUnderRoot(dir)) return ExternalHttpStreamServer.HttpDirIndex()
                val children = runCatching { dir.listBrowseChildrenRaw(lightSafMeta = true) }
                    .getOrDefault(emptyList())
                val files = ArrayList<String>()
                val dirs = ArrayList<String>()
                for (child in children) {
                    val name = child.name
                    if (!ExternalHttpStreamServer.isSafeFileName(name)) continue
                    if (child.isDirectory) dirs += name else files += name
                }
                return ExternalHttpStreamServer.HttpDirIndex(
                    files = files.sortedWith { a, b -> naturalCompare(a, b) },
                    dirs = dirs.sortedWith { a, b -> naturalCompare(a, b) },
                )
            }

            override fun open(relativeFile: String): ExternalHttpStreamServer.FileEntry? {
                if (!ExternalHttpStreamServer.isSafeRelativePath(relativeFile)) return null
                val path = root.resolveRelative(relativeFile)
                if (!isUnderRoot(path)) return null
                return runCatching {
                    localFileEntry(path.toString(), relativeFile, mimeTypeForFileName(relativeFile))
                }.getOrNull()
            }

            private fun isUnderRoot(path: okio.Path): Boolean {
                val childStr = path.toString()
                val rootStr = root.toString()
                if (childStr == rootStr || childStr.startsWith("$rootStr/")) return true
                val canon = rootCanonical ?: return false
                val child = runCatching { File(childStr).canonicalFile }.getOrNull() ?: return false
                return child == canon || child.path.startsWith(canon.path + File.separator)
            }
        }
    }

    internal fun smbHtmlDirSource(
        source: SmbSourceEntity,
        password: String,
        parentDir: String,
    ): ExternalHttpStreamServer.HttpDirSource = object : ExternalHttpStreamServer.HttpDirSource {
        override fun list(relativeDir: String): ExternalHttpStreamServer.HttpDirIndex = runCatching {
            val remote = if (relativeDir.isEmpty()) parentDir else SmbGateway.joinRelativePath(parentDir, relativeDir)
            val (files, dirs) = runBlocking {
                SmbGateway.listChildFilesAndDirs(source, password, remote)
            }
            ExternalHttpStreamServer.HttpDirIndex(files, dirs)
        }.getOrDefault(ExternalHttpStreamServer.HttpDirIndex())

        override fun open(relativeFile: String): ExternalHttpStreamServer.FileEntry? {
            if (!ExternalHttpStreamServer.isSafeRelativePath(relativeFile)) return null
            val remote = SmbGateway.joinRelativePath(parentDir, relativeFile)
            return smbFileEntry(
                source,
                password,
                remote,
                relativeFile,
                mimeTypeForFileName(relativeFile),
                sizeBytes = -1L,
            )
        }
    }

    internal fun webDavHtmlDirSource(
        source: WebDavSourceEntity,
        password: String,
        parentDir: String,
    ): ExternalHttpStreamServer.HttpDirSource = object : ExternalHttpStreamServer.HttpDirSource {
        override fun list(relativeDir: String): ExternalHttpStreamServer.HttpDirIndex = runCatching {
            val remote = if (relativeDir.isEmpty()) parentDir else WebDavGateway.joinRelative(parentDir, relativeDir)
            val (files, dirs) = runBlocking {
                WebDavGateway.listChildFilesAndDirs(source, password, remote)
            }
            ExternalHttpStreamServer.HttpDirIndex(files, dirs)
        }.getOrDefault(ExternalHttpStreamServer.HttpDirIndex())

        override fun open(relativeFile: String): ExternalHttpStreamServer.FileEntry? {
            if (!ExternalHttpStreamServer.isSafeRelativePath(relativeFile)) return null
            val remote = WebDavGateway.joinRelative(parentDir, relativeFile)
            return webDavFileEntry(
                source,
                password,
                remote,
                relativeFile,
                mimeTypeForFileName(relativeFile),
                sizeBytes = -1L,
            )
        }
    }

    private suspend fun launchHtmlBrowser(context: Context, uri: Uri, incognito: Boolean) {
        withUIContext {
            if (incognito) {
                launchChromeIncognito(context, uri)
            } else {
                launchDefaultBrowser(context, uri)
            }
        }
    }

    private fun launchDefaultBrowser(context: Context, uri: Uri) {
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            logcat("OpenFileExternally", e)
            error(context.getString(R.string.browse_open_failed))
        }
    }

    /**
     * Chrome ignores third-party `EXTRA_OPEN_NEW_INCOGNITO_TAB`. The supported
     * path is an Ephemeral Custom Tab (Chrome 136+): isolated cookies/cache, and
     * the overflow “Open in Chrome” action opens a real Incognito tab.
     */
    private fun launchChromeIncognito(context: Context, uri: Uri) {
        val pkg = ephemeralChromePackage(context)
            ?: error(context.getString(R.string.browse_chrome_incognito_failed))
        val tabs = CustomTabsIntent.Builder()
            .setEphemeralBrowsingEnabled(true)
            .setShareState(CustomTabsIntent.SHARE_STATE_OFF)
            .setUrlBarHidingEnabled(false)
            .build()
        tabs.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        tabs.intent.setPackage(pkg)
        try {
            tabs.launchUrl(context, uri)
        } catch (e: ActivityNotFoundException) {
            logcat("OpenFileExternally", e)
            error(context.getString(R.string.browse_chrome_incognito_failed))
        }
    }

    private fun ephemeralChromePackage(context: Context): String? {
        for (pkg in CHROME_PACKAGES) {
            if (CustomTabsClient.isEphemeralBrowsingSupported(context, pkg)) return pkg
        }
        return CHROME_PACKAGES.firstOrNull { chromeInstalled(context, it) }
    }

    private fun chromeInstalled(context: Context, pkg: String): Boolean = try {
        context.packageManager.getPackageInfo(pkg, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    // endregion

    // region streamdoc (in-app Media3 + non-video external)

    /**
     * Grantable `content://` URI for a local file, SAF document, or zip member.
     * Hands through the real descriptor — no copy into app cache.
     */
    suspend fun shareableLocalUri(
        pathStr: String,
        displayName: String,
        mimeType: String,
    ): Uri {
        val token = registerLocalStreamdoc(pathStr, displayName, mimeType)
        return StreamDocumentProvider.uriFor(token, displayName)
    }

    private suspend fun registerLocalStreamdoc(
        pathStr: String,
        displayName: String,
        mimeType: String,
    ): String {
        ZipPaths.parse(pathStr)?.let { (zipAbs, member) ->
            return withIOContext {
                val zipPath = zipAbs.toPath()
                val sizeBytes = openLocalArchiveByteSource(zipPath)?.use { zip ->
                    ZipMemberByteSource.uncompressedSize(zip, member)
                }?.takeIf { it > 0L } ?: error("empty zip member")
                StreamDocumentRegistry.register(
                    displayName = displayName,
                    mimeType = mimeType,
                    sizeBytes = sizeBytes,
                    openSource = {
                        val zip = openLocalArchiveByteSource(zipPath)
                            ?: error("ZIP missing: $zipAbs")
                        ZipMemberByteSource.open(zip, member, ownsZip = true)
                            ?: run {
                                runCatching { zip.close() }
                                error("Cannot stream ZIP video member $member")
                            }
                    },
                )
            }
        }
        val openPfd: () -> ParcelFileDescriptor = {
            val file = File(pathStr)
            if (pathStr.startsWith('/') && file.isFile) {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            } else {
                pathStr.toPath().openFileDescriptor("r")
            }
        }
        return withIOContext {
            val sizeBytes = openPfd().use { pfd ->
                pfd.statSize.takeIf { it > 0L } ?: error("empty file")
            }
            StreamDocumentRegistry.registerDirect(
                displayName = displayName,
                mimeType = mimeType,
                sizeBytes = sizeBytes,
                openFileDescriptor = openPfd,
            )
        }
    }

    /**
     * Saved network text book with file-change checks off: skip the remote stat
     * and let the reader open the saved body. Null means probe as usual.
     */
    private suspend fun cachedNetworkEbookSize(displayName: String, cacheKey: String): Long? {
        if (Settings.ebookCheckFileChange.value) return null
        if (!isEbookFileName(displayName)) return null
        val charset = TextCharset.cacheLabel(Settings.ebookCharset.value)
        val hit = withIOContext { EbookBodyCache.hasLast(cacheKey, charset) }
        return if (hit) -1L else null
    }

    /**
     * A positive size opens the file. A missing size opens a saved ebook body.
     * Empty or unreachable with no saved body throws, so the browser snackbar
     * runs and the reader stays closed.
     */
    private fun streamSizeOrCachedEbook(probed: Long?, displayName: String, cacheKey: String): Long {
        if (probed != null && probed > 0L) return probed
        if (probed == null && isEbookFileName(displayName)) {
            val charset = TextCharset.cacheLabel(Settings.ebookCharset.value)
            if (!EbookBodyCache.loadLast(cacheKey, charset).isNullOrEmpty()) return -1L
        }
        error("empty or unreachable file")
    }

    private suspend fun loadSmbAccess(sourceId: Long) = withIOContext {
        val source =
            SmbRepository.load(sourceId) ?: throw IOException("SMB source missing")
        val password = SmbPasswordStore.get(sourceId)
        source to password
    }

    private suspend fun registerSmbStreamdoc(
        sourceId: Long,
        remoteRelativeFile: String,
        displayName: String,
        mimeType: String,
        probeSize: Boolean = true,
        access: Pair<SmbSourceEntity, String>? = null,
    ): String {
        val (source, password) = access ?: loadSmbAccess(sourceId)
        val isVideo = DefaultVideoPlayer.isVideoMime(mimeType) || isBrowseVideoFileName(displayName)
        // Video size is taken from the sticky open. A browse-pool STAT waits behind thumbs
        // and the data NIO group; PDF/archives still probe so viewers get Content-Length.
        val ebookCacheKey = "smb:$sourceId:${remoteRelativeFile.trim('/')}"
        val sizeBytes = if (isVideo || !probeSize) {
            -1L
        } else {
            cachedNetworkEbookSize(displayName, ebookCacheKey) ?: withIOContext {
                val probed = SmbGateway.fileSizeOrNull(source, password, remoteRelativeFile)
                streamSizeOrCachedEbook(probed, displayName, ebookCacheKey)
            }
        }
        return StreamDocumentRegistry.register(
            displayName = displayName,
            mimeType = mimeType,
            sizeBytes = sizeBytes,
            openSource = {
                SmbArchiveByteSource(
                    source = source,
                    password = password,
                    remoteRelativeFile = remoteRelativeFile,
                    preferSequential = false,
                    pipeline = false,
                    stickySession = true,
                    httpStickyPool = isVideo,
                    knownSize = sizeBytes,
                    readahead = false,
                    videoPlay = isVideo,
                )
            },
        )
    }

    private suspend fun loadWebDavAccess(sourceId: Long) = withIOContext {
        val source =
            MediaAccess.grant(WebDavRepository.load(sourceId) ?: throw IOException("WebDAV source missing"))
        val password = WebDavPasswordStore.get(sourceId)
        source to password
    }

    private suspend fun registerWebDavStreamdoc(
        sourceId: Long,
        remoteRelativeFile: String,
        displayName: String,
        mimeType: String,
        probeSize: Boolean = true,
        access: Pair<WebDavSourceEntity, String>? = null,
        negotiatePlexPlayback: Boolean = false,
    ): String {
        val (source, password) = access ?: loadWebDavAccess(sourceId)
        val isVideo = DefaultVideoPlayer.isVideoMime(mimeType) || isBrowseVideoFileName(displayName)
        val ebookCacheKey = "webdav:$sourceId:${remoteRelativeFile.trim('/')}"
        val sizeBytes = if (isVideo || !probeSize) {
            -1L
        } else {
            cachedNetworkEbookSize(displayName, ebookCacheKey) ?: withIOContext {
                val probed = WebDavClient.fileSizeOrNull(
                    source,
                    password,
                    remoteRelativeFile,
                    sticky = true,
                )
                streamSizeOrCachedEbook(probed, displayName, ebookCacheKey)
            }
        }
        val openRange = {
            WebDavArchiveByteSource(
                source = source,
                password = password,
                remoteRelativeFile = remoteRelativeFile,
                preferSequential = false,
                pipeline = false,
                stickySession = true,
                knownSize = sizeBytes,
                readahead = false,
                playback = isVideo,
                negotiatePlexPlayback = negotiatePlexPlayback,
            )
        }
        val openSource = if (source.isPlex && remoteRelativeFile.substringAfterLast('/').startsWith(PLEX_SUBTITLE_PREFIX)) {
            ServerSubtitleSource(
                load = {
                    runBlocking {
                        WebDavClient.transferRead(source, password, remoteRelativeFile) { readSubtitleBody(it) }
                    }
                },
                fallback = openRange,
            )
        } else {
            openRange
        }
        val token = StreamDocumentRegistry.register(displayName, mimeType, sizeBytes, openSource)
        if (isVideo || negotiatePlexPlayback) {
            val serverId = source.baseUrl.linkedPlexId()
            StreamDocumentRegistry.get(token)?.videoSourceLabel = {
                when {
                    source.alistStorageId != null -> if (BuildConfig.RELEASE_CHANNEL == "alist") "AList" else "OpenList"
                    serverId != null -> when (PlexRoutes.cachedLocal(serverId, password)) {
                        true -> "Local"
                        false -> "Remote"
                        null -> "Plex"
                    }
                    else -> source.baseUrl.mediaServer?.name ?: "WebDAV"
                }
            }
        }
        return token
    }

    private fun findLocalSiblingNames(videoPathStr: String): List<String> {
        val fromListing = siblingNamesFromLocalRam(videoPathStr)
        if (fromListing.isNotEmpty()) {
            return fromListing.filter { isHttpExposedMediaName(it) }
        }
        ZipPaths.parse(videoPathStr)?.let { (zipAbs, member) ->
            val prefix = member.substringBeforeLast('/', missingDelimiterValue = "")
            return withLocalZipCentralDirectory(zipAbs.toPath()) { cd ->
                cd.entries.mapNotNull { entry ->
                    if (entry.isDirectory) return@mapNotNull null
                    val name = entry.name.replace('\\', '/').trimStart('/')
                    val parent = name.substringBeforeLast('/', missingDelimiterValue = "")
                    if (parent != prefix) return@mapNotNull null
                    val leaf = name.substringAfterLast('/')
                    leaf.takeIf { isHttpExposedMediaName(it) }
                }
            }.orEmpty()
        }
        return listLocalFolderChildren(videoPathStr)
    }

    /** Same child list folder browse uses ([listBrowseChildrenRaw]), cached on the session. */
    private fun listLocalFolderChildren(videoPathStr: String): List<String> {
        val parent = localParentPath(videoPathStr) ?: return emptyList()
        val frame = matchingLocalFrame(parent)
        val preferMs = frame?.preferMediaStore ?: true
        val effective = runCatching {
            resolveBrowsePath(parent, preferMediaStore = preferMs)
        }.getOrDefault(parent)
        val key = BrowseSession.pathKey(effective)
        return runCatching {
            BrowseSession.rememberLocalRawChildren(key) {
                effective.listBrowseChildrenRaw(lightSafMeta = true).map { child ->
                    RemoteChild(
                        name = child.name,
                        isDirectory = child.isDirectory,
                        path = child.name,
                        size = child.size,
                        lastModifiedMs = child.lastModifiedMs,
                        hidden = child.hidden,
                        readOnly = child.readOnly,
                        mimeType = child.mimeType,
                    )
                }
            }.mapNotNull { child ->
                if (child.isDirectory) null else child.name.takeIf { isHttpExposedMediaName(it) }
            }
        }.getOrDefault(emptyList())
    }

    private fun siblingPath(videoPathStr: String, siblingName: String): String? {
        ZipPaths.parse(videoPathStr)?.let { (zipAbs, member) ->
            val parent = member.substringBeforeLast('/', missingDelimiterValue = "")
            val rel = if (parent.isEmpty()) siblingName else "$parent/$siblingName"
            return ZipPaths.encode(zipAbs, rel)
        }
        if (videoPathStr.startsWith('/')) {
            val parent = File(videoPathStr).parentFile ?: return null
            return File(parent, siblingName).path
        }
        return runCatching {
            val path = videoPathStr.toPath()
            val parent = path.parent ?: return@runCatching null
            (parent / siblingName).toString()
        }.getOrNull()
    }

    /** True when the HTTP session already has a usable folder playlist (not a lone current file). */
    private fun sessionHasFolderPlaylist(session: ExternalHttpStreamServer.Session): Boolean {
        var media = 0
        for (entry in session.files.values) {
            if (!DefaultVideoPlayer.isVideoMime(entry.mimeType)) continue
            media++
            if (media >= 2) return true
        }
        return false
    }

    private suspend fun siblingMediaNamesFromCacheSmb(
        sourceId: Long,
        source: SmbSourceEntity,
        parentDir: String,
    ): List<String> = siblingNamesFromListing(
        BrowseSession.getSmbListing(sourceId, parentDir)
            ?: NetworkFolderIndexCache.loadSmb(sourceId, SmbGateway.sourceConfigKey(source), parentDir),
    ).filter { isHttpExposedMediaName(it) }

    private suspend fun siblingMediaNamesFromCacheWebDav(
        sourceId: Long,
        source: WebDavSourceEntity,
        parentDir: String,
    ): List<String> = siblingNamesFromListing(
        BrowseSession.getWebDavListing(sourceId, parentDir)
            ?: NetworkFolderIndexCache.loadWebDav(sourceId, WebDavGateway.sourceConfigKey(source), parentDir),
    ).filter { isHttpExposedMediaName(it) }

    private fun siblingNamesFromListing(listing: List<BrowseEntryRemote>?): List<String> {
        if (listing.isNullOrEmpty()) return emptyList()
        return listing.mapNotNull { entry ->
            when (entry) {
                is BrowseEntryRemote.RegularFile -> directChildName(entry.fileName)
                is BrowseEntryRemote.VideoFile -> directChildName(entry.fileName)
                else -> null
            }
        }
    }

    /** Reject promoted descendants; HTTP folder access is limited to the video's directory. */
    private fun directChildName(relativeName: String): String? {
        val normalized = relativeName.replace('\\', '/')
        if ('/' in normalized) return null
        return normalized.takeIf(ExternalHttpStreamServer::isSafeFileName)
    }

    private fun parentRelative(remoteRelativeFile: String): String {
        val normalized = remoteRelativeFile.replace('\\', '/').trim('/')
        val slash = normalized.lastIndexOf('/')
        return if (slash <= 0) "" else normalized.substring(0, slash)
    }

    /**
     * Network Open (non-video): same origin cache and download as Share
     * ([BrowseOriginCache]). Fresh hit skips the download. Stale remote
     * last-write (mtime newer than the cache file) re-downloads. Miss shows
     * the transfer snackbar (and a confirm snackbar when the file is over
     * [OPEN_CACHE_WARN_BYTES]). Local files never go through here.
     */
    private suspend fun openRemoteCached(
        context: Context,
        displayName: String,
        mimeType: String,
        hit: suspend () -> Path?,
        size: suspend () -> Long?,
        ensure: suspend (ByteCounter) -> Path,
        usePreferredPlayer: Boolean = true,
    ) {
        val cached = withIOContext { hit() }
        if (cached != null) {
            openCachedOrigin(context, cached, displayName, mimeType, usePreferredPlayer)
            return
        }
        val bytes = withIOContext { size() }
        val confirm = if (needsOpenCacheConfirm(bytes)) {
            BrowseSaveTransfers.confirmMessage(bytes!!, R.string.browse_open_large_message)
        } else {
            null
        }
        BrowseSaveTransfers.start(displayName, confirmMessage = confirm) { counter ->
            val path = withIOContext { ensure(counter) }
            openCachedOrigin(context, path, displayName, mimeType, usePreferredPlayer)
        }
    }

    private suspend fun openCachedOrigin(
        context: Context,
        path: Path,
        displayName: String,
        mimeType: String,
        usePreferredPlayer: Boolean = true,
    ) {
        val file = File(path.toString())
        check(file.isFile && file.length() > 0L) { "Open cache missing" }
        OriginDiskCache.pinOriginFileTemporarily(file)
        val token = withIOContext {
            StreamDocumentRegistry.registerDirect(
                displayName = displayName,
                mimeType = mimeType,
                sizeBytes = file.length(),
                openFileDescriptor = {
                    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                },
            )
        }
        launchStreamdoc(
            context = context,
            token = token,
            displayName = displayName,
            mimeType = mimeType,
            networkStream = false,
            internalPlayer = false,
            usePreferredPlayer = usePreferredPlayer,
        )
    }

    private suspend fun launchStreamdoc(
        context: Context,
        token: String,
        displayName: String,
        mimeType: String,
        networkStream: Boolean,
        internalPlayer: Boolean,
        playlistSessionId: String? = null,
        playlistIndex: Int = 0,
        subtitleTokens: List<String> = emptyList(),
        usePreferredPlayer: Boolean = true,
        clip: LongRange? = null,
    ) {
        val uri = StreamDocumentProvider.uriFor(token, displayName)
        try {
            if (networkStream && !internalPlayer) {
                requestStreamNotificationPermission(context)
            }
            if (internalPlayer) {
                val intent = VideoPlayerActivity.intent(
                    context = context,
                    uri = uri,
                    title = displayName,
                    mimeType = mimeType,
                    streamToken = token,
                    playlistSessionId = playlistSessionId,
                    playlistIndex = playlistIndex,
                    subtitleTokens = subtitleTokens,
                ).apply {
                    if (clip != null) putExtra(VideoPlayerActivity.EXTRA_DISC_CLIP, longArrayOf(clip.first, clip.last + 1))
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                withUIContext { context.startActivity(intent) }
            } else if (DefaultPdfReader.isPdfMime(mimeType)) {
                DefaultPdfReader.startView(context, uri, displayName, usePreferredPlayer)
            } else {
                val view = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, mimeType)
                    addCategory(Intent.CATEGORY_DEFAULT)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra(Intent.EXTRA_TITLE, displayName)
                    clipData = ClipData.newRawUri(displayName, uri)
                }
                val title = context.getString(R.string.open_in_other_app)
                val chooser = Intent.createChooser(view, title).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                withUIContext {
                    try {
                        context.startActivity(chooser)
                    } catch (e: ActivityNotFoundException) {
                        logcat("OpenFileExternally", e)
                        error(context.getString(R.string.browse_open_failed))
                    }
                }
            }
        } catch (e: Throwable) {
            subtitleTokens.forEach(StreamDocumentRegistry::remove)
            StreamDocumentRegistry.remove(token)
            throw e
        }
    }

    // endregion

    private fun Intent.attachSubtitleExtras(subUris: List<Uri>, subNames: Array<String>) {
        putExtra("subs", subUris.toTypedArray())
        // MX Player / Just Player use this separately from "subs" to select a track.
        // Just Player also stops probing same-stem HTTP subtitles once "subs" is set.
        putExtra("subs.enable", arrayOf(subUris.first()))
        if (subNames.size == subUris.size) {
            putExtra("subs.name", subNames)
        }
        // VLC's external-player API reads a URL string from this extra.
        putExtra("subtitles_location", subUris.first().toString())
        putExtra("subtitle", subUris.first().toString())
        putExtra("subtitle_uri", subUris.first())
    }

    /**
     * Best-effort playlist extras for players that support multi-file open
     * (folder access-dir mode). Intent [data] remains the opened video.
     */
    private fun Intent.attachPlaylistExtras(videoUris: List<Uri>, currentName: String) {
        putExtra("video_list", videoUris.toTypedArray())
        putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(videoUris))
        // Some players want the index of the current item in the list.
        val idx = videoUris.indexOfFirst {
            Uri.decode(it.lastPathSegment.orEmpty()) == currentName
        }
        if (idx >= 0) putExtra("playlist_index", idx)
    }

    /**
     * Cap directory publish for HTTP access-dir / playlist extras.
     * High enough for large video folders (300+) without unbounded multi-GB intent clips.
     */
    private const val MAX_DIR_MEDIA_FILES = 2000

    // Two adjacent playlist items may coexist briefly; stay below the streamdoc token cap.
    private const val MAX_INTERNAL_SUBTITLES = 8
    private val INTERNAL_SUBTITLE_MIMES = setOf("application/x-subrip", "text/x-ssa", "text/vtt", "application/ttml+xml")

    private val CHROME_PACKAGES = arrayOf(
        "com.android.chrome",
        "com.chrome.beta",
        "com.chrome.dev",
        "com.chrome.canary",
    )

    /** Virtual playlist basename served from the HTTP session (not a real on-disk file). */
    private fun playlistNameFor(sessionId: String): String = ".localviewer-$sessionId.m3u8"

    private const val PLAYLIST_MIME = "video/x-mpegurl"
}
