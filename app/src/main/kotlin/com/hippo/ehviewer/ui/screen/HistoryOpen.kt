package com.hippo.ehviewer.ui.screen

import android.content.Context
import androidx.compose.material3.SnackbarHostState
import com.ehviewer.core.database.model.GalleryEntity
import com.ehviewer.core.database.model.LOCAL_GALLERY_KIND_ARCHIVE
import com.ehviewer.core.database.model.LOCAL_GALLERY_KIND_VIDEO_FILE
import com.ehviewer.core.database.model.LOCAL_GALLERY_KIND_VIDEO_FOLDER
import com.ehviewer.core.files.openFileDescriptor
import com.ehviewer.core.i18n.R
import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.model.GalleryInfo.Companion.NOT_FAVORITED
import com.ehviewer.core.util.launch
import com.ehviewer.core.util.launchIO
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.library.FolderGalleryIndex
import com.hippo.ehviewer.library.HistoryThumbKey
import com.hippo.ehviewer.library.LOCAL_FOLDER_TOKEN
import com.hippo.ehviewer.library.LocalFolderListing
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.LocalHistoryTarget
import com.hippo.ehviewer.library.LocalLibrary
import com.hippo.ehviewer.library.ReaderGalleryPlaylist
import com.hippo.ehviewer.library.SMB_ARCHIVE_TOKEN
import com.hippo.ehviewer.library.SMB_FOLDER_TOKEN
import com.hippo.ehviewer.library.WEBDAV_ARCHIVE_TOKEN
import com.hippo.ehviewer.library.WEBDAV_FOLDER_TOKEN
import com.hippo.ehviewer.library.ZipAsDirListing
import com.hippo.ehviewer.library.ZipPaths
import com.hippo.ehviewer.library.buildLocalBrowseStack
import com.hippo.ehviewer.library.isEbookFileName
import com.hippo.ehviewer.library.isEpubFileName
import com.hippo.ehviewer.library.isPdfFileName
import com.hippo.ehviewer.library.isVideoFileName
import com.hippo.ehviewer.library.libraryBrowseRelative
import com.hippo.ehviewer.library.mimeTypeForFileName
import com.hippo.ehviewer.library.parentRelativeOfFile
import com.hippo.ehviewer.library.resolveRelative
import com.hippo.ehviewer.library.stableGalleryId
import com.hippo.ehviewer.library.toBaseGalleryInfo
import com.hippo.ehviewer.library.withLocalZipCentralDirectory
import com.hippo.ehviewer.smb.SmbGateway
import com.hippo.ehviewer.smb.SmbRepository
import com.hippo.ehviewer.ui.MainActivity
import com.hippo.ehviewer.ui.OpenFileExternally
import com.hippo.ehviewer.ui.OpenPdfExternally
import com.hippo.ehviewer.ui.navToLocalFolderReader
import com.hippo.ehviewer.ui.navToLocalZipFolderReader
import com.hippo.ehviewer.ui.navToReader
import com.hippo.ehviewer.ui.navToSmbFolderReader
import com.hippo.ehviewer.ui.navToSmbStreamArchiveReader
import com.hippo.ehviewer.ui.navToWebDavFolderReader
import com.hippo.ehviewer.ui.navToWebDavStreamArchiveReader
import com.hippo.ehviewer.ui.openLocalBrowseDir
import com.hippo.ehviewer.ui.openLocalFolderPhotoGrid
import com.hippo.ehviewer.ui.openSmbBrowseDir
import com.hippo.ehviewer.ui.openSmbFolderPhotoGrid
import com.hippo.ehviewer.ui.openWebDavBrowseDir
import com.hippo.ehviewer.ui.openWebDavFolderPhotoGrid
import com.hippo.ehviewer.ui.player.DISC_FOLDER_TAG
import com.hippo.ehviewer.ui.player.InternalVideoSource
import com.hippo.ehviewer.ui.player.PLEX_SEASON_TAG
import com.hippo.ehviewer.ui.player.folderPlaylist
import com.hippo.ehviewer.ui.player.plexSeason
import com.hippo.ehviewer.webdav.WebDavGateway
import com.hippo.ehviewer.webdav.WebDavRepository
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import kotlinx.coroutines.CoroutineScope
import moe.tarsin.snackbar
import moe.tarsin.string
import okio.Path.Companion.toPath

context(_: SnackbarHostState)
internal suspend fun readableHistorySource(context: Context, path: String?): String? {
    val available = path != null && withIOContext {
        runCatching {
            val zip = ZipPaths.parse(path)
            if (zip == null) {
                path.toPath().openFileDescriptor("r").use { true }
            } else {
                withLocalZipCentralDirectory(zip.first.toPath()) { it.find(zip.second) != null } == true
            }
        }.getOrDefault(false)
    }
    if (!available) snackbar(context.getString(R.string.history_unavailable))
    return path.takeIf { available }
}

private fun historyFileMimeType(info: GalleryEntity, name: String, isVideo: Boolean): String {
    if (!isVideo) return mimeTypeForFileName(name)
    val videoName = LocalHistory.fileNameOfHistory(info).takeIf(::isVideoFileName)
        ?: name.takeIf(::isVideoFileName)
    return videoName?.let(::mimeTypeForFileName) ?: "video/*"
}

/**
 * Open one history row the same way History does.
 * [filterQuery] records a device search when the list was filtered.
 */
context(_: DestinationsNavigator, _: CoroutineScope, _: SnackbarHostState, activity: MainActivity)
fun openHistoryRecord(
    context: Context,
    info: GalleryEntity,
    filterQuery: String = "",
    appendMusic: Boolean = false,
) {
    if (filterQuery.isNotEmpty()) {
        launch { withIOContext { recordDeviceSearchHistory(filterQuery) } }
    }
    launch {
        if (info.category == com.hippo.ehviewer.library.HISTORY_FILE_CATEGORY_MUSIC) {
            val tracks = withIOContext { runCatching { com.hippo.ehviewer.ui.music.MusicHistory.reopen(info) }.getOrNull() }
            if (tracks.isNullOrEmpty()) {
                snackbar(string(R.string.history_unavailable))
            } else if (appendMusic) {
                activity.musicPlayer.appendTracks(tracks)
            } else {
                activity.musicPlayer.playFromBrowser(tracks, 0, resumeAlbum = true)
            }
            return@launch
        }
        // A folder or library playlist describes the previous browse view. History
        // opens resolve the actual parent in the reader, independently of opening.
        ReaderGalleryPlaylist.clear()
        val target = LocalHistory.parse(info)
        if (target is LocalHistoryTarget.WebDavFile && PLEX_SEASON_TAG in info.simpleTags.orEmpty()) {
            try {
                val season = InternalVideoSource.WebDav(target.sourceId, target.remotePath).plexSeason()
                OpenFileExternally.launchPlexSeason(context, season)
            } catch (error: java.util.concurrent.CancellationException) {
                throw error
            } catch (_: Exception) {
                snackbar(string(R.string.history_unavailable))
            }
            return@launch
        }
        if (DISC_FOLDER_TAG in info.simpleTags.orEmpty()) {
            val source = when (target) {
                is LocalHistoryTarget.LocalFile -> InternalVideoSource.Local(target.path)
                is LocalHistoryTarget.SmbFile -> InternalVideoSource.Smb(target.sourceId, target.remotePath)
                is LocalHistoryTarget.WebDavFile -> InternalVideoSource.WebDav(target.sourceId, target.remotePath)
                else -> return@launch
            }
            try {
                val playlist = source.folderPlaylist()
                OpenFileExternally.launchInternalVideo(context, source, emptyList(), source.displayName, source.mimeType, playlist)
                OpenFileExternally.scheduleRecordVideoPlaybackHistory(source, true)
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (_: Exception) {
                snackbar(string(R.string.history_unavailable))
            }
            return@launch
        }
        when (target) {
            is LocalHistoryTarget.LibraryGallery -> {
                val local = withIOContext { LocalLibrary.loadGallery(target.galleryId) }
                if (local == null) {
                    snackbar(string(R.string.history_unavailable))
                    withIOContext { EhDB.deleteHistoryInfo(info) }
                    return@launch
                }
                if (local.kind == LOCAL_GALLERY_KIND_VIDEO_FILE) {
                    val path = local.contentPath
                    val name = local.title
                    val mime = mimeTypeForFileName(name)
                    val inApp = libraryVideoFileUsesMedia3(
                        media3 = Settings.useMedia3Player.value,
                        media3ForLibrary = Settings.useMedia3PlayerForLibrary.value,
                        videoMode = LibraryVideoMode.Files,
                        skipUnsupported = shouldSkipMedia3UnsupportedVideo(name),
                    )
                    if (inApp) {
                        OpenFileExternally.playLocal(context, path, displayName = name, mimeType = mime)
                    } else {
                        readableHistorySource(context, path) ?: return@launch
                        OpenFileExternally.openLocal(context, path, displayName = name, mimeType = mime)
                    }
                    return@launch
                }
                if (local.kind == LOCAL_GALLERY_KIND_VIDEO_FOLDER) {
                    val root = withIOContext { LocalLibrary.loadRoot(local.rootId) }
                    val rootPath = root?.let { LocalLibrary.rootPath(it) }
                    if (root == null || rootPath == null) {
                        snackbar(string(R.string.history_unavailable))
                        withIOContext { EhDB.deleteHistoryInfo(info) }
                        return@launch
                    }
                    openLocalBrowseDir(
                        rootId = root.id,
                        rootDisplayName = root.displayName,
                        rootPath = rootPath,
                        relativePath = libraryBrowseRelative(local.relativePath),
                        preferMediaStore = root.prefersMediaStore,
                        fromHistory = true,
                    )
                    return@launch
                }
                if (local.kind == LOCAL_GALLERY_KIND_ARCHIVE) {
                    navToReader(local.contentPath)
                } else {
                    val zipOpen = ZipPaths.parseGallery(local.contentPath)
                    if (zipOpen != null) {
                        val (zipAbs, inner) = zipOpen
                        val names = withIOContext {
                            withLocalZipCentralDirectory(zipAbs.toPath()) { cd ->
                                ZipAsDirListing.directImageNames(cd, inner)
                            }.orEmpty()
                        }
                        if (names.isEmpty()) {
                            snackbar(string(R.string.browse_open_failed))
                            return@launch
                        }
                        val gi = local.toBaseGalleryInfo()
                        navToLocalZipFolderReader(zipAbs, inner, names, gi)
                        return@launch
                    }
                    if (Settings.photoGridMode.value) {
                        val root = withIOContext { LocalLibrary.loadRoot(local.rootId) }
                        val rootPath = root?.let { LocalLibrary.rootPath(it) }
                        if (root == null || rootPath == null) {
                            navToLocalFolderReader(local.contentPath, local.toBaseGalleryInfo())
                        } else {
                            withIOContext { EhDB.putHistoryInfo(info) }
                            openLocalFolderPhotoGrid(
                                rootId = root.id,
                                rootDisplayName = root.displayName,
                                rootPath = rootPath,
                                relativePath = local.relativePath,
                                preferMediaStore = root.prefersMediaStore,
                                title = local.title,
                                fromHistory = true,
                            )
                        }
                    } else {
                        navToLocalFolderReader(local.contentPath, local.toBaseGalleryInfo())
                    }
                }
            }
            is LocalHistoryTarget.LocalBrowseFolder -> {
                val root = withIOContext { LocalLibrary.loadRoot(target.rootId) }
                val rootPath = root?.let { LocalLibrary.rootPath(it) }
                if (root == null || rootPath == null) {
                    snackbar(string(R.string.history_unavailable))
                    withIOContext { EhDB.deleteHistoryInfo(info) }
                    return@launch
                }
                // Re-open → bump this dir pin to the top of Directories.
                withIOContext {
                    LocalHistory.recordLocalBrowseFolder(
                        rootId = root.id,
                        relativePath = target.relativePath,
                        title = info.title ?: root.displayName,
                        thumbKey = info.thumbKey,
                    )
                }
                openLocalBrowseDir(
                    rootId = root.id,
                    rootDisplayName = root.displayName,
                    rootPath = rootPath,
                    relativePath = target.relativePath,
                    preferMediaStore = root.prefersMediaStore,
                    fromHistory = true,
                )
            }
            is LocalHistoryTarget.SmbBrowseFolder -> {
                val source = withIOContext { SmbRepository.load(target.sourceId) }
                if (source == null) {
                    snackbar(string(R.string.history_unavailable))
                    withIOContext { EhDB.deleteHistoryInfo(info) }
                    return@launch
                }
                withIOContext {
                    LocalHistory.recordSmbBrowseFolder(
                        sourceId = source.id,
                        relativePath = target.relativePath,
                        title = info.title ?: source.displayName,
                        thumbKey = info.thumbKey,
                    )
                }
                openSmbBrowseDir(
                    sourceId = source.id,
                    remoteDir = target.relativePath,
                    fromHistory = true,
                )
            }
            is LocalHistoryTarget.WebDavBrowseFolder -> {
                val source = withIOContext { WebDavRepository.load(target.sourceId) }
                if (source == null) {
                    snackbar(string(R.string.history_unavailable))
                    withIOContext {
                        if (!WebDavRepository.hasStoredSource(target.sourceId)) EhDB.deleteHistoryInfo(info)
                    }
                    return@launch
                }
                com.hippo.ehviewer.webdav.MediaAccess.open(source)
                withIOContext {
                    LocalHistory.recordWebDavBrowseFolder(
                        sourceId = source.id,
                        relativePath = target.relativePath,
                        title = info.title ?: source.displayName,
                        thumbKey = info.thumbKey,
                    )
                }
                openWebDavBrowseDir(
                    sourceId = source.id,
                    remoteDir = target.relativePath,
                    fromHistory = true,
                )
            }
            is LocalHistoryTarget.LocalFolderGallery -> {
                // Photo-grid mode: tap opens image grid. Else reader (+ optional parent stack).
                val root = withIOContext { LocalLibrary.loadRoot(target.rootId) }
                val rootPath = root?.let { LocalLibrary.rootPath(it) }
                if (root == null || rootPath == null) {
                    snackbar(string(R.string.history_unavailable))
                    withIOContext { EhDB.deleteHistoryInfo(info) }
                    return@launch
                }
                val zipGallery = ZipAsDirListing.recoverZipGalleryRelative(
                    rootAbsolutePath = rootPath.toString(),
                    relativePath = target.relativePath,
                    coverPath = info.thumbKey,
                )
                if (zipGallery != null) {
                    val (zipRel, inner) = zipGallery
                    val zipAbs = rootPath.resolveRelative(zipRel).toString()
                    val galleryDir = ZipAsDirListing.virtualRelativeDir(zipRel, inner)
                    val names = withIOContext {
                        FolderGalleryIndex.loadLocal(
                            target.rootId,
                            LocalFolderListing.rootConfigKey(
                                rootPath,
                                root.prefersMediaStore,
                            ),
                            galleryDir,
                        ) ?: withLocalZipCentralDirectory(zipAbs.toPath()) { cd ->
                            ZipAsDirListing.directImageNames(cd, inner)
                        }.orEmpty()
                    }
                    val gi = BaseGalleryInfo(
                        gid = info.gid,
                        token = LOCAL_FOLDER_TOKEN,
                        title = info.title ?: zipRel.substringAfterLast('/'),
                        pages = names.size,
                        favoriteSlot = NOT_FAVORITED,
                        rating = -1f,
                        thumbKey = info.thumbKey,
                        uploader = "${target.rootId}\u0000${target.relativePath.trim('/')}",
                        category = 0,
                    )
                    navToLocalZipFolderReader(zipAbs, inner, names, gi)
                    return@launch
                }
                val fullStack = buildLocalBrowseStack(
                    rootId = root.id,
                    rootDisplayName = root.displayName,
                    rootPath = rootPath,
                    relativePath = target.relativePath,
                    preferMediaStore = root.prefersMediaStore,
                )
                val galleryPath = fullStack.last().path
                // Same identity as browse openFolderGallery so progress stubs keep path.
                val rel = target.relativePath.trim('/')
                val title = info.title ?: rel.substringAfterLast('/').ifEmpty { "Folder" }
                if (Settings.photoGridMode.value) {
                    withIOContext { EhDB.putHistoryInfo(info) }
                    openLocalFolderPhotoGrid(
                        rootId = root.id,
                        rootDisplayName = root.displayName,
                        rootPath = rootPath,
                        relativePath = target.relativePath,
                        preferMediaStore = root.prefersMediaStore,
                        title = title,
                        fromHistory = true,
                    )
                    return@launch
                }
                val gi = BaseGalleryInfo(
                    gid = info.gid,
                    token = LOCAL_FOLDER_TOKEN,
                    title = title,
                    pages = info.pages,
                    favoriteSlot = NOT_FAVORITED,
                    rating = -1f,
                    thumbKey = info.thumbKey,
                    uploader = "${target.rootId}\u0000$rel",
                    category = 0,
                )
                navToLocalFolderReader(galleryPath, gi)
            }
            is LocalHistoryTarget.SmbFolderGallery -> {
                val source = withIOContext { SmbRepository.load(target.sourceId) }
                if (source == null) {
                    snackbar(string(R.string.history_unavailable))
                    withIOContext { EhDB.deleteHistoryInfo(info) }
                    return@launch
                }
                val remote = target.remoteDir.trim('/')
                if (Settings.photoGridMode.value) {
                    openSmbFolderPhotoGrid(
                        sourceId = source.id,
                        remoteDir = remote,
                        fromHistory = true,
                    )
                    return@launch
                }
                val gi = BaseGalleryInfo(
                    gid = info.gid,
                    token = SMB_FOLDER_TOKEN,
                    title = info.title ?: remote.substringAfterLast('/').ifEmpty { "Share" },
                    pages = info.pages,
                    favoriteSlot = NOT_FAVORITED,
                    rating = -1f,
                    thumbKey = info.thumbKey,
                    uploader = "${source.id}\u0000$remote",
                    category = 2,
                )
                val names = FolderGalleryIndex.loadSmb(
                    source.id,
                    SmbGateway.sourceConfigKey(source),
                    remote,
                ).orEmpty()
                // Same names the folder view would pass; empty → reader uses index again.
                navToSmbFolderReader(source.id, remote, names, gi)
            }
            is LocalHistoryTarget.WebDavFolderGallery -> {
                val source = withIOContext { WebDavRepository.load(target.sourceId) }
                if (source == null) {
                    snackbar(string(R.string.history_unavailable))
                    withIOContext {
                        if (!WebDavRepository.hasStoredSource(target.sourceId)) EhDB.deleteHistoryInfo(info)
                    }
                    return@launch
                }
                com.hippo.ehviewer.webdav.MediaAccess.grant(source)
                val remote = target.remoteDir.trim('/')
                if (Settings.photoGridMode.value) {
                    com.hippo.ehviewer.webdav.MediaAccess.open(source)
                    openWebDavFolderPhotoGrid(
                        sourceId = source.id,
                        remoteDir = remote,
                        fromHistory = true,
                    )
                    return@launch
                }
                val gi = BaseGalleryInfo(
                    gid = info.gid,
                    token = WEBDAV_FOLDER_TOKEN,
                    title = info.title ?: remote.substringAfterLast('/').ifEmpty { "WebDAV" },
                    pages = info.pages,
                    favoriteSlot = NOT_FAVORITED,
                    rating = -1f,
                    thumbKey = info.thumbKey,
                    uploader = "${source.id}\u0000$remote",
                    category = 3,
                )
                val names = FolderGalleryIndex.loadWebDav(
                    source.id,
                    WebDavGateway.sourceConfigKey(source),
                    remote,
                ).orEmpty()
                navToWebDavFolderReader(source.id, remote, names, gi)
            }
            is LocalHistoryTarget.LocalArchive -> {
                val ebookName = info.title
                    ?: target.path.substringAfterLast('/').substringAfterLast('\\')
                if (isEbookFileName(ebookName) || isEbookFileName(target.path)) {
                    withIOContext {
                        LocalHistory.recordLocalArchive(
                            target.path,
                            title = ebookName,
                            coverPath = info.thumbKey,
                            pages = info.pages,
                        )
                    }
                }
                navToReader(target.path)
            }
            is LocalHistoryTarget.SmbStreamArchive -> {
                val source = withIOContext { SmbRepository.load(target.sourceId) }
                if (source == null) {
                    snackbar(string(R.string.history_unavailable))
                    withIOContext { EhDB.deleteHistoryInfo(info) }
                    return@launch
                }
                val remote = target.remotePath.trim('/')
                // Always smba: (progress gid). Drop legacy smb-archive: history row if present.
                val progressGid = stableGalleryId(source.id, "smba:$remote")
                if (info.gid != progressGid) {
                    withIOContext { EhDB.deleteHistoryInfo(info) }
                }
                val gi = BaseGalleryInfo(
                    gid = progressGid,
                    token = SMB_ARCHIVE_TOKEN,
                    title = info.title ?: remote.substringAfterLast('/'),
                    pages = info.pages,
                    favoriteSlot = NOT_FAVORITED,
                    rating = -1f,
                    thumbKey = info.thumbKey ?: HistoryThumbKey.smbArchive(source.id, remote),
                    uploader = "${source.id}\u0000$remote",
                    category = 1,
                )
                if (isEbookFileName(gi.title.orEmpty()) || isEbookFileName(remote)) {
                    withIOContext {
                        LocalHistory.recordSmbStreamArchive(
                            source.id,
                            remote,
                            title = gi.title,
                            pages = gi.pages,
                            info = gi,
                            thumbKey = gi.thumbKey,
                        )
                    }
                }
                navToSmbStreamArchiveReader(source.id, remote, gi)
            }
            is LocalHistoryTarget.WebDavStreamArchive -> {
                val source = withIOContext { WebDavRepository.load(target.sourceId) }
                if (source == null) {
                    snackbar(string(R.string.history_unavailable))
                    withIOContext {
                        if (!WebDavRepository.hasStoredSource(target.sourceId)) EhDB.deleteHistoryInfo(info)
                    }
                    return@launch
                }
                com.hippo.ehviewer.webdav.MediaAccess.grant(source)
                val remote = target.remotePath.trim('/')
                val progressGid = stableGalleryId(source.id, "dava:$remote")
                if (info.gid != progressGid) {
                    withIOContext { EhDB.deleteHistoryInfo(info) }
                }
                val gi = BaseGalleryInfo(
                    gid = progressGid,
                    token = WEBDAV_ARCHIVE_TOKEN,
                    title = info.title ?: remote.substringAfterLast('/'),
                    pages = info.pages,
                    favoriteSlot = NOT_FAVORITED,
                    rating = -1f,
                    thumbKey = info.thumbKey ?: HistoryThumbKey.webdavArchive(source.id, remote),
                    uploader = "${source.id}\u0000$remote",
                    category = 1,
                )
                if (isEbookFileName(gi.title.orEmpty()) || isEbookFileName(remote)) {
                    withIOContext {
                        LocalHistory.recordWebDavStreamArchive(
                            source.id,
                            remote,
                            title = gi.title,
                            pages = gi.pages,
                            info = gi,
                            thumbKey = gi.thumbKey,
                        )
                    }
                }
                navToWebDavStreamArchiveReader(source.id, remote, gi)
            }
            // Videos / regular files: open or play in place; stay on History so
            // leaving the external app returns here (no helper browse stack).
            is LocalHistoryTarget.LocalFile -> {
                val path = target.path
                val name = info.title
                    ?: path.substringAfterLast('/').substringAfterLast('\\')
                if (isPdfFileName(name) || isPdfFileName(path) ||
                    isEpubFileName(name) || isEpubFileName(path)
                ) {
                    if (isEbookFileName(name) || isEbookFileName(path)) {
                        withIOContext {
                            LocalHistory.recordLocalFile(path, title = name, thumbKey = info.thumbKey)
                        }
                    }
                    navToReader(path)
                    return@launch
                }
                if (OpenFileExternally.shouldOpenHtmlInBrowser(name) ||
                    OpenFileExternally.shouldOpenHtmlInBrowser(path)
                ) {
                    readableHistorySource(context, path) ?: return@launch
                    withIOContext {
                        LocalHistory.recordLocalFile(path, title = name, thumbKey = info.thumbKey)
                        try {
                            OpenFileExternally.openLocalHtml(
                                context,
                                path,
                                displayName = name,
                                mimeType = mimeTypeForFileName(name),
                                incognito = Settings.openHtmlInIncognito.value,
                            )
                        } catch (e: Throwable) {
                            snackbar(
                                context.getString(R.string.browse_open_failed) +
                                    " " + (e.message ?: e.toString()),
                            )
                        }
                    }
                    return@launch
                }
                if (isEbookFileName(name) || isEbookFileName(path)) {
                    val gid = stableGalleryId(0L, "local-file:$path")
                    val page = withIOContext {
                        runCatching { EhDB.getReadProgress(gid) }.getOrDefault(0)
                    }
                    withIOContext {
                        LocalHistory.recordLocalFile(path, title = name, thumbKey = info.thumbKey)
                        try {
                            OpenPdfExternally.openInternalLocal(
                                context,
                                path,
                                displayName = name,
                                progressGid = gid,
                                startPage = page,
                            )
                        } catch (e: Throwable) {
                            snackbar(
                                context.getString(
                                    R.string.pdf_reader_open_failed,
                                    e.message ?: e.toString(),
                                ),
                            )
                        }
                    }
                    return@launch
                }
                val isVideo = LocalHistory.isHistoryVideo(info)
                val mime = historyFileMimeType(info, name, isVideo)
                val inApp = isVideo && localFolderVideoUsesMedia3(
                    media3 = Settings.useMedia3Player.value,
                    media3ForLocalFiles = Settings.useMedia3PlayerForLocalFiles.value,
                    skipUnsupported = shouldSkipMedia3UnsupportedVideo(name) || shouldSkipMedia3UnsupportedVideo(path),
                )
                if (!inApp) readableHistorySource(context, path) ?: return@launch
                launchIO {
                    LocalHistory.recordLocalFile(path, title = name, thumbKey = info.thumbKey, confirmedVideo = isVideo)
                }
                withIOContext {
                    try {
                        if (inApp) {
                            OpenFileExternally.playLocal(context, path, displayName = name, mimeType = mime)
                        } else {
                            OpenFileExternally.openLocal(context, path, displayName = name, mimeType = mime)
                        }
                    } catch (e: Throwable) {
                        snackbar(
                            context.getString(R.string.browse_open_failed) +
                                " " + (e.message ?: e.toString()),
                        )
                    }
                }
            }
            is LocalHistoryTarget.SmbFile -> {
                val source = withIOContext { SmbRepository.load(target.sourceId) }
                if (source == null) {
                    snackbar(string(R.string.history_unavailable))
                    withIOContext { EhDB.deleteHistoryInfo(info) }
                    return@launch
                }
                val remote = target.remotePath.trim('/')
                val name = info.title
                    ?: remote.substringAfterLast('/').substringAfterLast('\\')
                if (isPdfFileName(name) || isPdfFileName(remote) ||
                    isEpubFileName(name) || isEpubFileName(remote)
                ) {
                    if (isEbookFileName(name) || isEbookFileName(remote)) {
                        withIOContext {
                            LocalHistory.recordSmbFile(
                                source.id,
                                remote,
                                title = name,
                                thumbKey = info.thumbKey,
                            )
                        }
                    }
                    navToSmbStreamArchiveReader(source.id, remote)
                    return@launch
                }
                if (OpenFileExternally.shouldOpenHtmlInBrowser(name) ||
                    OpenFileExternally.shouldOpenHtmlInBrowser(remote)
                ) {
                    withIOContext {
                        LocalHistory.recordSmbFile(
                            source.id,
                            remote,
                            title = name,
                            thumbKey = info.thumbKey,
                        )
                        try {
                            OpenFileExternally.openSmbHtml(
                                context,
                                source.id,
                                remote,
                                displayName = name,
                                mimeType = mimeTypeForFileName(name),
                                incognito = Settings.openHtmlInIncognito.value,
                            )
                        } catch (e: Throwable) {
                            snackbar(
                                context.getString(R.string.browse_open_failed) +
                                    " " + (e.message ?: e.toString()),
                            )
                        }
                    }
                    return@launch
                }
                if (isEbookFileName(name) || isEbookFileName(remote)) {
                    val gid = stableGalleryId(source.id, "smbf:$remote")
                    val page = withIOContext {
                        runCatching { EhDB.getReadProgress(gid) }.getOrDefault(0)
                    }
                    withIOContext {
                        LocalHistory.recordSmbFile(
                            source.id,
                            remote,
                            title = name,
                            thumbKey = info.thumbKey,
                        )
                        try {
                            OpenPdfExternally.openInternalSmb(
                                context,
                                source.id,
                                remote,
                                displayName = name,
                                progressGid = gid,
                                startPage = page,
                            )
                        } catch (e: Throwable) {
                            snackbar(
                                context.getString(R.string.browse_open_failed) +
                                    " " + (e.message ?: e.toString()),
                            )
                        }
                    }
                    return@launch
                }
                val isVideo = LocalHistory.isHistoryVideo(info)
                val mime = historyFileMimeType(info, name, isVideo)
                launchIO {
                    LocalHistory.recordSmbFile(
                        source.id,
                        remote,
                        title = name,
                        thumbKey = info.thumbKey,
                        confirmedVideo = isVideo,
                    )
                }
                withIOContext {
                    try {
                        if (isVideo && remoteFolderVideoUsesMedia3(
                                media3 = Settings.useMedia3Player.value,
                                skipUnsupported = shouldSkipMedia3UnsupportedVideo(name) || shouldSkipMedia3UnsupportedVideo(remote),
                            )
                        ) {
                            OpenFileExternally.playSmb(
                                context,
                                source.id,
                                remote,
                                displayName = name,
                                mimeType = mime,
                            )
                        } else {
                            OpenFileExternally.openSmb(
                                context,
                                source.id,
                                remote,
                                displayName = name,
                                mimeType = mime,
                            )
                        }
                    } catch (e: Throwable) {
                        snackbar(
                            context.getString(R.string.browse_open_failed) +
                                " " + (e.message ?: e.toString()),
                        )
                    }
                }
            }
            is LocalHistoryTarget.WebDavFile -> {
                val source = withIOContext { WebDavRepository.load(target.sourceId) }
                if (source == null) {
                    snackbar(string(R.string.history_unavailable))
                    withIOContext {
                        if (!WebDavRepository.hasStoredSource(target.sourceId)) EhDB.deleteHistoryInfo(info)
                    }
                    return@launch
                }
                com.hippo.ehviewer.webdav.MediaAccess.grant(source)
                val remote = target.remotePath.trim('/')
                val name = info.title
                    ?: remote.substringAfterLast('/').substringAfterLast('\\')
                if (isPdfFileName(name) || isPdfFileName(remote) ||
                    isEpubFileName(name) || isEpubFileName(remote)
                ) {
                    if (isEbookFileName(name) || isEbookFileName(remote)) {
                        withIOContext {
                            LocalHistory.recordWebDavFile(
                                source.id,
                                remote,
                                title = name,
                                thumbKey = info.thumbKey,
                            )
                        }
                    }
                    navToWebDavStreamArchiveReader(source.id, remote)
                    return@launch
                }
                if (OpenFileExternally.shouldOpenHtmlInBrowser(name) ||
                    OpenFileExternally.shouldOpenHtmlInBrowser(remote)
                ) {
                    withIOContext {
                        LocalHistory.recordWebDavFile(
                            source.id,
                            remote,
                            title = name,
                            thumbKey = info.thumbKey,
                        )
                        try {
                            OpenFileExternally.openWebDavHtml(
                                context,
                                source.id,
                                remote,
                                displayName = name,
                                mimeType = mimeTypeForFileName(name),
                                incognito = Settings.openHtmlInIncognito.value,
                            )
                        } catch (e: Throwable) {
                            snackbar(
                                context.getString(R.string.browse_open_failed) +
                                    " " + (e.message ?: e.toString()),
                            )
                        }
                    }
                    return@launch
                }
                if (isEbookFileName(name) || isEbookFileName(remote)) {
                    val gid = stableGalleryId(source.id, "davf:$remote")
                    val page = withIOContext {
                        runCatching { EhDB.getReadProgress(gid) }.getOrDefault(0)
                    }
                    withIOContext {
                        LocalHistory.recordWebDavFile(
                            source.id,
                            remote,
                            title = name,
                            thumbKey = info.thumbKey,
                        )
                        try {
                            OpenPdfExternally.openInternalWebDav(
                                context,
                                source.id,
                                remote,
                                displayName = name,
                                progressGid = gid,
                                startPage = page,
                            )
                        } catch (e: Throwable) {
                            snackbar(
                                context.getString(R.string.browse_open_failed) +
                                    " " + (e.message ?: e.toString()),
                            )
                        }
                    }
                    return@launch
                }
                val isVideo = LocalHistory.isHistoryVideo(info)
                val mime = historyFileMimeType(info, name, isVideo)
                launchIO {
                    LocalHistory.recordWebDavFile(
                        source.id,
                        remote,
                        title = name,
                        thumbKey = info.thumbKey,
                        confirmedVideo = isVideo,
                    )
                }
                withIOContext {
                    try {
                        if (isVideo && remoteFolderVideoUsesMedia3(
                                media3 = Settings.useMedia3Player.value,
                                skipUnsupported = shouldSkipMedia3UnsupportedVideo(name) || shouldSkipMedia3UnsupportedVideo(remote),
                            )
                        ) {
                            OpenFileExternally.playWebDav(
                                context,
                                source.id,
                                remote,
                                displayName = name,
                                mimeType = mime,
                            )
                        } else {
                            OpenFileExternally.openWebDav(
                                context,
                                source.id,
                                remote,
                                displayName = name,
                                mimeType = mime,
                            )
                        }
                    } catch (e: Throwable) {
                        snackbar(
                            context.getString(R.string.browse_open_failed) +
                                " " + (e.message ?: e.toString()),
                        )
                    }
                }
            }
            is LocalHistoryTarget.Orphan -> {
                // Legacy "local" browse rows without path metadata, or foreign EH history.
                val local = withIOContext { LocalLibrary.loadGallery(target.gid) }
                if (local != null) {
                    if (local.kind == LOCAL_GALLERY_KIND_ARCHIVE) {
                        navToReader(local.contentPath)
                    } else if (Settings.photoGridMode.value) {
                        val root = withIOContext { LocalLibrary.loadRoot(local.rootId) }
                        val rootPath = root?.let { LocalLibrary.rootPath(it) }
                        if (root == null || rootPath == null) {
                            navToLocalFolderReader(local.contentPath, local.toBaseGalleryInfo())
                        } else {
                            withIOContext { EhDB.putHistoryInfo(info) }
                            openLocalFolderPhotoGrid(
                                rootId = root.id,
                                rootDisplayName = root.displayName,
                                rootPath = rootPath,
                                relativePath = local.relativePath,
                                preferMediaStore = root.prefersMediaStore,
                                title = local.title,
                                fromHistory = true,
                            )
                        }
                    } else {
                        navToLocalFolderReader(local.contentPath, local.toBaseGalleryInfo())
                    }
                } else {
                    snackbar(string(R.string.history_unavailable))
                    withIOContext { EhDB.deleteHistoryInfo(info) }
                }
            }
        }
    }
}

context(_: DestinationsNavigator)
internal suspend fun openMusicFolder(
    target: LocalHistoryTarget,
    fromHistory: Boolean,
    fromLibrary: Boolean,
    backToUpper: Boolean = false,
): Boolean {
    when (target) {
        is LocalHistoryTarget.LocalBrowseFolder -> {
            val root = withIOContext { LocalLibrary.loadRoot(target.rootId) } ?: return false
            val path = LocalLibrary.rootPath(root) ?: return false
            openLocalBrowseDir(root.id, root.displayName, path, target.relativePath, root.prefersMediaStore, fromHistory, fromLibrary, backToUpper = backToUpper)
        }
        is LocalHistoryTarget.SmbBrowseFolder -> {
            val source = withIOContext { SmbRepository.load(target.sourceId) } ?: return false
            openSmbBrowseDir(source.id, target.relativePath, fromHistory, fromLibrary, backToUpper = backToUpper)
        }
        is LocalHistoryTarget.WebDavBrowseFolder -> {
            val source = withIOContext { WebDavRepository.load(target.sourceId) } ?: return false
            com.hippo.ehviewer.webdav.MediaAccess.open(source)
            openWebDavBrowseDir(source.id, target.relativePath, fromHistory, fromLibrary, backToUpper = backToUpper)
        }
        else -> return openFileParent(target, fromHistory, fromLibrary, backToUpper = backToUpper)
    }
    return true
}

context(_: DestinationsNavigator)
internal suspend fun openFileParent(
    target: LocalHistoryTarget,
    fromHistory: Boolean,
    fromLibrary: Boolean,
    backToUpper: Boolean = false,
): Boolean {
    when (target) {
        is LocalHistoryTarget.LocalFile -> {
            val parent = withIOContext { LocalLibrary.resolveArchiveBrowseParent(target.path) } ?: return false
            val prefers = withIOContext { LocalLibrary.loadRoot(parent.rootId)?.prefersMediaStore } ?: false
            openLocalBrowseDir(
                rootId = parent.rootId,
                rootDisplayName = parent.rootDisplayName,
                rootPath = parent.rootPath,
                relativePath = parent.parentRelativePath,
                preferMediaStore = prefers,
                fromHistory = fromHistory,
                fromLibrary = fromLibrary,
                backToUpper = backToUpper,
            )
        }
        is LocalHistoryTarget.SmbFile -> {
            val source = withIOContext { SmbRepository.load(target.sourceId) } ?: return false
            openSmbBrowseDir(source.id, parentRelativeOfFile(target.remotePath), fromHistory, fromLibrary, backToUpper = backToUpper)
        }
        is LocalHistoryTarget.WebDavFile -> {
            val source = withIOContext { WebDavRepository.load(target.sourceId) } ?: return false
            com.hippo.ehviewer.webdav.MediaAccess.open(source)
            openWebDavBrowseDir(source.id, parentRelativeOfFile(target.remotePath), fromHistory, fromLibrary, backToUpper = backToUpper)
        }
        else -> return false
    }
    return true
}

/** The Open folder overflow action, also used by Library Recent long presses. */
context(_: DestinationsNavigator, _: CoroutineScope, _: SnackbarHostState, _: MainActivity)
internal fun openFolderFromHistory(
    context: Context,
    info: GalleryEntity,
    filterQuery: String = "",
    fromLibrary: Boolean = false,
) {
    launch {
        when (val target = LocalHistory.parse(info)) {
            is LocalHistoryTarget.LocalBrowseFolder,
            is LocalHistoryTarget.SmbBrowseFolder,
            is LocalHistoryTarget.WebDavBrowseFolder,
            -> openHistoryRecord(context, info, filterQuery)
            is LocalHistoryTarget.LocalFolderGallery -> {
                val root = withIOContext { LocalLibrary.loadRoot(target.rootId) }
                val rootPath = root?.let { LocalLibrary.rootPath(it) }
                if (root == null || rootPath == null) {
                    snackbar(string(R.string.history_unavailable))
                    return@launch
                }
                openLocalBrowseDir(
                    rootId = root.id,
                    rootDisplayName = root.displayName,
                    rootPath = rootPath,
                    relativePath = target.relativePath,
                    preferMediaStore = root.prefersMediaStore,
                    fromHistory = !fromLibrary,
                    fromLibrary = fromLibrary,
                )
            }
            is LocalHistoryTarget.SmbFolderGallery -> {
                val source = withIOContext { SmbRepository.load(target.sourceId) }
                if (source == null) {
                    snackbar(string(R.string.history_unavailable))
                    return@launch
                }
                openSmbBrowseDir(
                    sourceId = source.id,
                    remoteDir = target.remoteDir.trim('/'),
                    fromHistory = !fromLibrary,
                    fromLibrary = fromLibrary,
                )
            }
            is LocalHistoryTarget.WebDavFolderGallery -> {
                val source = withIOContext { WebDavRepository.load(target.sourceId) }
                if (source == null) {
                    snackbar(string(R.string.history_unavailable))
                    return@launch
                }
                com.hippo.ehviewer.webdav.MediaAccess.open(source)
                openWebDavBrowseDir(
                    sourceId = source.id,
                    remoteDir = target.remoteDir.trim('/'),
                    fromHistory = !fromLibrary,
                    fromLibrary = fromLibrary,
                )
            }
            is LocalHistoryTarget.LocalArchive,
            is LocalHistoryTarget.SmbStreamArchive,
            is LocalHistoryTarget.WebDavStreamArchive,
            is LocalHistoryTarget.LocalFile,
            is LocalHistoryTarget.SmbFile,
            is LocalHistoryTarget.WebDavFile,
            -> {
                val file = when (target) {
                    is LocalHistoryTarget.LocalArchive -> LocalHistoryTarget.LocalFile(target.path)
                    is LocalHistoryTarget.SmbStreamArchive -> LocalHistoryTarget.SmbFile(target.sourceId, target.remotePath)
                    is LocalHistoryTarget.WebDavStreamArchive -> LocalHistoryTarget.WebDavFile(target.sourceId, target.remotePath)
                    else -> target
                }
                if (!openFileParent(file, fromHistory = !fromLibrary, fromLibrary = fromLibrary)) {
                    snackbar(string(R.string.history_unavailable))
                }
            }
            is LocalHistoryTarget.LibraryGallery -> {
                val local = withIOContext { LocalLibrary.loadGallery(target.galleryId) }
                if (local == null) {
                    snackbar(string(R.string.history_unavailable))
                    return@launch
                }
                val root = withIOContext { LocalLibrary.loadRoot(local.rootId) }
                val rootPath = root?.let { LocalLibrary.rootPath(it) }
                if (root == null || rootPath == null) {
                    snackbar(string(R.string.history_unavailable))
                    return@launch
                }
                val rel = if (local.kind == LOCAL_GALLERY_KIND_ARCHIVE) {
                    parentRelativeOfFile(local.relativePath)
                } else {
                    libraryBrowseRelative(local.relativePath)
                }
                openLocalBrowseDir(
                    rootId = root.id,
                    rootDisplayName = root.displayName,
                    rootPath = rootPath,
                    relativePath = rel,
                    preferMediaStore = root.prefersMediaStore,
                    fromHistory = !fromLibrary,
                    fromLibrary = fromLibrary,
                )
            }
            is LocalHistoryTarget.Orphan -> {
                snackbar(string(R.string.browse_action_not_supported))
            }
        }
    }
}
