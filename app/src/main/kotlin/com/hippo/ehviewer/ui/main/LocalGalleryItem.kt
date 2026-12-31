package com.hippo.ehviewer.ui.main

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Badge
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ShapeDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.ehviewer.core.database.model.LOCAL_GALLERY_KIND_ARCHIVE
import com.ehviewer.core.database.model.LOCAL_GALLERY_KIND_IMAGE_FILE
import com.ehviewer.core.database.model.LOCAL_GALLERY_KIND_VIDEO_FILE
import com.ehviewer.core.database.model.LOCAL_GALLERY_KIND_VIDEO_FOLDER
import com.ehviewer.core.database.model.LocalGalleryEntity
import com.ehviewer.core.database.model.isLibraryGalleryKind
import com.ehviewer.core.i18n.R
import com.ehviewer.core.model.GalleryInfo
import com.ehviewer.core.ui.component.ElevatedCard
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.coil.CoverThumb
import com.hippo.ehviewer.coil.coverThumbRequest
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.library.ArchiveCoverCache
import com.hippo.ehviewer.library.CoverEnsureResult
import com.hippo.ehviewer.library.HistoryThumbKey
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.LocalHistoryTarget
import com.hippo.ehviewer.library.LocalLibrary
import com.hippo.ehviewer.library.SMB_BROWSE_TOKEN
import com.hippo.ehviewer.library.VideoThumbnailSource
import com.hippo.ehviewer.library.WEBDAV_BROWSE_TOKEN
import com.hippo.ehviewer.library.ZipPaths
import com.hippo.ehviewer.library.isVideoFileName
import com.hippo.ehviewer.library.safFolderLabel
import com.hippo.ehviewer.library.serverDisplayPath
import com.hippo.ehviewer.ui.music.MusicCoverBadge
import com.hippo.ehviewer.ui.music.isMusicHistoryItem
import com.hippo.ehviewer.ui.music.musicDiscBadge
import com.hippo.ehviewer.ui.player.PLEX_SEASON_TAG
import com.hippo.ehviewer.ui.player.isHiddenForFrameGrab
import com.hippo.ehviewer.ui.screen.HistorySection
import com.hippo.ehviewer.ui.screen.OpdsSourceIcon
import com.hippo.ehviewer.ui.screen.PlexSourceIcon
import com.hippo.ehviewer.ui.screen.historyWebDavSourceId
import okio.Path.Companion.toPath

@Composable
private fun historyCaptionMaxLines(info: GalleryInfo, aspectRatio: Float) = libraryCaptionOverride(aspectRatio) ?: gridCaptionMaxLines(
    LocalHistory.isGallery(info),
    aspectRatio,
    book = LocalHistory.isHistoryGalleryEbook(info) || LocalHistory.isHistoryEbook(info),
    music = info.category == com.hippo.ehviewer.library.HISTORY_FILE_CATEGORY_MUSIC,
)

internal fun historyIcon(
    info: GalleryInfo,
    catalog: HistorySection? = null,
    kind: LocalHistory.KindLabel = LocalHistory.kindLabelKey(info),
): ImageVector {
    when (catalog) {
        HistorySection.Opds -> return OpdsSourceIcon
        HistorySection.Plex -> return PlexSourceIcon
        else -> Unit
    }
    return when (kind) {
        LocalHistory.KindLabel.Archive -> Icons.Default.Inventory2
        LocalHistory.KindLabel.Smb -> Icons.Default.Lan
        LocalHistory.KindLabel.WebDav -> Icons.Default.Cloud
        LocalHistory.KindLabel.Library -> Icons.AutoMirrored.Filled.InsertDriveFile
        LocalHistory.KindLabel.File -> if (info.isMusicHistoryItem()) Icons.Default.MusicNote else browseFileIcon(LocalHistory.fileNameOfHistory(info))
        LocalHistory.KindLabel.Video -> Icons.Default.Movie
        else -> Icons.Default.Folder
    }
}

@Composable
internal fun rememberHistoryCoverKey(info: GalleryInfo, catalog: HistorySection? = null): String? {
    val stored = remember(info.gid, info.thumbKey, info.token, info.uploader, catalog) { historyCoverKey(info, catalog) }
    if (stored != null && catalog != HistorySection.Plex && catalog != HistorySection.Opds &&
        Settings.fetchNetworkHistoryCovers.collectAsState().value && Settings.saveHistory.collectAsState().value &&
        (!LocalHistory.isBrowseDirectory(info) || Settings.browseFolderThumbs.collectAsState().value)
    ) {
        val cover = remember(stored) { HistoryThumbKey.networkCover(stored) }
        if (cover != null && (!LocalHistory.isBrowseDirectory(info) || !HistoryThumbKey.isVideoThumbKey(stored) || Settings.videoFolderCover.collectAsState().value)) {
            val context = androidx.compose.ui.platform.LocalContext.current
            return androidx.compose.runtime.key(info.gid, stored) {
                androidx.compose.runtime.produceState(stored) {
                    value = withIOContext { cover.resolve(context, info, stored) ?: stored }
                }.value
            }
        }
    }
    if (catalog == HistorySection.Plex && stored != null && Settings.fetchPlexHistoryPosters.collectAsState().value &&
        Settings.saveHistory.collectAsState().value && Settings.downloadRemoteThumbs.collectAsState().value
    ) {
        val poster = remember(stored) { HistoryThumbKey.serverPosterTarget(stored) }
        if (poster != null && poster.sourceId == info.historyWebDavSourceId() &&
            (!LocalHistory.isBrowseDirectory(info) || Settings.browseFolderThumbs.collectAsState().value)
        ) {
            return androidx.compose.runtime.key(stored) {
                androidx.compose.runtime.produceState(stored) {
                    value = withIOContext {
                        if (com.hippo.ehviewer.util.LocalNetworkPermission.isGranted() && !poster.isHiddenForFrameGrab() && !EhDB.isHistoryHidden(info.gid)) {
                            com.hippo.ehviewer.ui.OpenFileExternally.cachePlexHistoryPoster(poster)
                        }
                        HistoryThumbKey.resolveReadablePath(stored) ?: stored
                    }
                }.value
            }
        }
    }
    if (info.category != com.hippo.ehviewer.library.HISTORY_FILE_CATEGORY_MUSIC) return stored
    return androidx.compose.runtime.key(info.gid, stored, info.uploader) {
        androidx.compose.runtime.produceState(stored) {
            value = withIOContext {
                HistoryThumbKey.resolveReadablePath(stored) ?: runCatching {
                    com.hippo.ehviewer.ui.music.MusicHistory.recoverCover(info)
                }.getOrNull() ?: stored
            }
        }.value
    }
}

/** Prefer stored [GalleryInfo.thumbKey]; for network archives / videos derive the logical cover key. */
private fun historyCoverKey(info: GalleryInfo, catalog: HistorySection?): String? {
    val stored = info.thumbKey?.takeIf { it.isNotBlank() }?.let(HistoryThumbKey::coerceVideoCoverKey)
        ?.let { if (catalog == HistorySection.Plex) HistoryThumbKey.coercePlexPhotoCoverKey(it) else it }
    if (catalog == HistorySection.Plex && LocalHistory.isHistoryVideo(info) && (stored == null || HistoryThumbKey.isVideoThumbKey(stored))) {
        val video = LocalHistory.parse(info) as? LocalHistoryTarget.WebDavFile
        if (video != null) return HistoryThumbKey.plexPoster(video.sourceId, video.remotePath)
    }
    if (stored != null) return stored
    if (catalog == HistorySection.Plex && info.category == com.hippo.ehviewer.library.HISTORY_FILE_CATEGORY_MUSIC) {
        val file = LocalHistory.parse(info) as? LocalHistoryTarget.WebDavFile
        if (file != null && com.hippo.ehviewer.library.ServerLocation.parse(file.remotePath)?.service in setOf("p", "j", "e", "n")) {
            return HistoryThumbKey.plexPoster(file.sourceId, file.remotePath)
        }
    }
    if (catalog == HistorySection.Plex && LocalHistory.isBrowseDirectory(info)) {
        val folder = LocalHistory.parse(info) as? LocalHistoryTarget.WebDavBrowseFolder
        if (folder != null && com.hippo.ehviewer.library.ServerLocation.parse(folder.relativePath)?.service in setOf("p", "j", "e")) {
            return HistoryThumbKey.plexPoster(folder.sourceId, folder.relativePath)
        }
    }
    return when (val target = LocalHistory.parse(info)) {
        is LocalHistoryTarget.SmbStreamArchive ->
            HistoryThumbKey.smbArchive(target.sourceId, target.remotePath)
        is LocalHistoryTarget.WebDavStreamArchive ->
            HistoryThumbKey.webdavArchive(target.sourceId, target.remotePath)
        is LocalHistoryTarget.LocalFile ->
            target.path.takeIf { isVideoFileName(it) }?.let { HistoryThumbKey.videoLocal(it) }
        is LocalHistoryTarget.SmbFile ->
            target.remotePath.takeIf { isVideoFileName(it) || com.hippo.ehviewer.library.isThumbnailImageFileName(it) }?.let { HistoryThumbKey.looseRemoteCoverKey(true, target.sourceId, it) }
        is LocalHistoryTarget.WebDavFile ->
            target.remotePath.takeIf { isVideoFileName(it) || com.hippo.ehviewer.library.isThumbnailImageFileName(it) }?.let { HistoryThumbKey.looseRemoteCoverKey(false, target.sourceId, it) }
        else -> null
    }
}

/**
 * Browse-directory cover for paint. Stored video keys stay in history; when
 * [videoFolderCoverEnabled] is off they are not passed to [CoverImage] / resolve.
 */
private fun directoryFolderDisplayCoverKey(
    info: GalleryInfo,
    coverKey: String?,
    videoFolderCoverEnabled: Boolean,
): String? {
    if (!LocalHistory.isBrowseDirectory(info)) return coverKey
    if (!videoFolderCoverEnabled && coverKey != null && HistoryThumbKey.isVideoThumbKey(coverKey)) {
        return null
    }
    return coverKey
}

private fun historyRelativePath(path: String): String = "/${path.trim('/')}"

private fun historyListPath(target: LocalHistoryTarget): String? = when (target) {
    is LocalHistoryTarget.LocalArchive -> target.path
    is LocalHistoryTarget.LocalFile -> target.path
    is LocalHistoryTarget.LocalBrowseFolder -> historyRelativePath(target.relativePath)
    is LocalHistoryTarget.LocalFolderGallery -> historyRelativePath(target.relativePath)
    is LocalHistoryTarget.SmbBrowseFolder -> historyRelativePath(target.relativePath)
    is LocalHistoryTarget.SmbFolderGallery -> historyRelativePath(target.remoteDir)
    is LocalHistoryTarget.SmbStreamArchive -> historyRelativePath(target.remotePath)
    is LocalHistoryTarget.SmbFile -> historyRelativePath(target.remotePath)
    is LocalHistoryTarget.WebDavBrowseFolder -> historyRelativePath(target.relativePath.serverDisplayPath())
    is LocalHistoryTarget.WebDavFolderGallery -> historyRelativePath(target.remoteDir.serverDisplayPath())
    is LocalHistoryTarget.WebDavStreamArchive -> historyRelativePath(target.remotePath.serverDisplayPath())
    is LocalHistoryTarget.WebDavFile -> historyRelativePath(target.remotePath.serverDisplayPath())
    is LocalHistoryTarget.LibraryGallery, is LocalHistoryTarget.Orphan -> null
}

@Composable
private fun coverRequest(coverPath: String?, sizePx: Int): ImageRequest? {
    val context = LocalContext.current
    // Pass path string only — CoverPathFetcher resolves MediaStore/SAF URI off-main.
    // Do not call path.toUri() here (sync ContentResolver.query freezes tab switches).
    return remember(coverPath, sizePx) {
        coverPath?.let { path ->
            with(context) {
                coverThumbRequest(
                    path = path,
                    sizePx = sizePx,
                    memoryKey = path,
                )
            }
        }
    }
}

@Composable
internal fun CoverImage(
    coverPath: String?,
    sizePx: Int,
    placeholder: ImageVector,
    modifier: Modifier = Modifier,
    /** Read-progress gid. When set, a real cover decode records landscape-cover. */
    progressGid: Long = 0L,
    /**
     * When set, extract first page if [coverPath] is empty **or** points at a missing
     * file (evicted `archive_thumb` after cache trim / clear).
     */
    archiveContentPath: String? = null,
    placeholderSize: Dp = BrowseListLeadingIconSize,
    loaded: MutableState<Boolean>? = null,
) {
    // Do not paint a DB/history path until IO verifies it still exists — stale
    // archive_thumb keys cause CoverPathFetcher ENOENT spam. Logical HistoryThumbKey
    // values (smb-thumb: / dav-thumb:) resolve to smb/webdav_thumb_cache only on hit.
    var resolvedCover by remember(coverPath, archiveContentPath) {
        mutableStateOf<String?>(null)
    }
    LaunchedEffect(coverPath, archiveContentPath) {
        val stored = coverPath?.takeIf { it.isNotBlank() }
        if (stored != null) {
            if (ZipPaths.isZipPath(stored)) {
                resolvedCover = stored
                return@LaunchedEffect
            }
            val resolved = withIOContext { HistoryThumbKey.resolveReadablePath(stored) }
            if (resolved != null) {
                resolvedCover = resolved
                return@LaunchedEffect
            }
            // Evicted / deleted thumb — drop optimistic paint; re-extract if archive.
            resolvedCover = null
        }
        val arch = archiveContentPath ?: return@LaunchedEffect
        if (ZipPaths.isZipPath(arch)) return@LaunchedEffect
        when (val result = withIOContext { ArchiveCoverCache.ensureCover(arch.toPath()) }) {
            is CoverEnsureResult.Hit -> {
                val pathStr = result.path.toString()
                resolvedCover = pathStr
                withIOContext {
                    LocalLibrary.updateGalleryPageAndCoverByContentPath(
                        arch,
                        0,
                        pathStr,
                    )
                }
            }
            CoverEnsureResult.NoImages -> {
                // Confirmed empty (native "Found 0 images") — drop from library listing.
                withIOContext { LocalLibrary.hideEmptyArchive(arch) }
            }
            CoverEnsureResult.Skip -> Unit
        }
    }
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        if (loaded == null) {
            Icon(
                imageVector = placeholder,
                contentDescription = null,
                modifier = Modifier.size(placeholderSize),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
        val cover = resolvedCover
        if (progressGid != 0L && !cover.isNullOrBlank()) {
            com.hippo.ehviewer.library.LandscapeCoverMarks.bindPath(cover, progressGid)
        }
        val request = coverRequest(cover, sizePx)
        if (request != null) {
            // Override the loader's broken-image drawable. The type icon beneath remains visible.
            val missingCover = remember { ColorPainter(Color.Transparent) }
            AsyncImage(
                model = request,
                onSuccess = { loaded?.value = true },
                onError = { loaded?.value = false },
                error = missingCover,
                fallback = missingCover,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        }
    }
}

data class LocalGalleryCaptionMenu(
    val isHidden: Boolean,
    val tapToOpen: Boolean = false,
    val onToggleHide: () -> Unit,
    val onUpload: (() -> Unit)? = null,
    val onShare: (() -> Unit)? = null,
    val onShareViaHttp: (() -> Unit)? = null,
    val onOpenFolder: () -> Unit,
)

@Composable
private fun LocalGalleryCaptionDropdown(
    expanded: Boolean,
    onDismiss: () -> Unit,
    menu: LocalGalleryCaptionMenu,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
    ) {
        DropdownMenuItem(
            text = {
                Text(
                    stringResource(
                        if (menu.isHidden) R.string.browse_unhide else R.string.browse_hide,
                    ),
                )
            },
            onClick = {
                onDismiss()
                menu.onToggleHide()
            },
        )
        if (menu.onUpload != null) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.transfer_upload_action)) },
                onClick = {
                    onDismiss()
                    menu.onUpload.invoke()
                },
            )
        }
        if (menu.onShare != null) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.share)) },
                onClick = {
                    onDismiss()
                    menu.onShare.invoke()
                },
            )
        }
        if (menu.onShareViaHttp != null) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.browse_share_via_http)) },
                onClick = {
                    onDismiss()
                    menu.onShareViaHttp.invoke()
                },
            )
        }
        DropdownMenuItem(
            text = { Text(stringResource(R.string.browse_open_folder)) },
            onClick = {
                onDismiss()
                menu.onOpenFolder()
            },
        )
    }
}

@Composable
fun LocalGalleryListItem(
    gallery: LocalGalleryEntity,
    onClick: () -> Unit,
    onLongClick: () -> Unit = onClick,
    showPages: Boolean,
    showProgress: Boolean,
    modifier: Modifier = Modifier,
    captionMenu: LocalGalleryCaptionMenu? = null,
) {
    val haptic = LocalHapticFeedback.current
    var captionMenuExpanded by remember { mutableStateOf(false) }
    val listDecodePx = CoverThumb.listDecodePx()
    val isArchive = gallery.kind == LOCAL_GALLERY_KIND_ARCHIVE
    val isVideoFolder = gallery.kind == LOCAL_GALLERY_KIND_VIDEO_FOLDER
    val isVideoFile = gallery.kind == LOCAL_GALLERY_KIND_VIDEO_FILE
    val isImageFile = gallery.kind == LOCAL_GALLERY_KIND_IMAGE_FILE
    val isLooseFile = isArchive || isVideoFile || isImageFile
    val isGallery = isLibraryGalleryKind(gallery.kind)
    val leadMod = GalleryGridDefaults.listLeadModifier(isGallery = isGallery)
    val leadHeight = GalleryGridDefaults.listLeadHeight(isGallery = isGallery)
    // Indexed sizes also work for MediaStore/SAF paths without a per-file query.
    // Keep the filesystem fallback for older archive rows not yet rescanned.
    val fileSizeBytes = remember(gallery.contentPath, gallery.size, isLooseFile) {
        if (!isLooseFile) {
            0L
        } else if (gallery.size > 0L) {
            gallery.size
        } else if (!gallery.contentPath.startsWith('/')) {
            0L
        } else {
            runCatching {
                java.io.File(gallery.contentPath).takeIf { it.isFile }?.length() ?: 0L
            }.getOrDefault(0L)
        }
    }
    val pageCount = if (showPages && !isVideoFile && !isImageFile) gallery.pageCount else 0
    val savedPage = remember(gallery.id) { EhDB.getReadProgressFlow(gallery.id) }.collectAsState(0).value
    val readProgress = if (showProgress && pageCount > 0) savedPage else 0
    val metaLine = browseListSupportingLine(
        typeLabel = when {
            isArchive -> browseFileExtensionLabel(gallery.contentPath)
            isVideoFile || isImageFile -> browseFileExtensionLabel(gallery.title)
            else -> "Folder"
        },
        sizeBytes = fileSizeBytes,
        pageCount = pageCount,
        lastModifiedMs = gallery.mtime,
        readProgress = readProgress,
    )
    val videoThumbPath = gallery.coverPath ?: gallery.contentPath.takeIf { isVideoFile || isVideoFolder }
    BrowseFolderListItem(
        headlineContent = {
            Box(
                modifier = if (captionMenu != null) {
                    Modifier.fillMaxWidth().combinedClickable(
                        interactionSource = null,
                        indication = null,
                        onClick = if (captionMenu.tapToOpen) {
                            { captionMenuExpanded = true }
                        } else {
                            onClick
                        },
                        onLongClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            captionMenuExpanded = true
                        },
                    )
                } else {
                    Modifier.fillMaxWidth()
                },
            ) {
                Text(
                    gallery.title.safFolderLabel(),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (captionMenu != null) {
                    LocalGalleryCaptionDropdown(
                        expanded = captionMenuExpanded,
                        onDismiss = { captionMenuExpanded = false },
                        menu = captionMenu,
                    )
                }
            }
        },
        supportingContent = { Text(metaLine) },
        leadingContent = {
            if (isVideoFile || isVideoFolder) {
                BrowseVideoThumbnail(
                    source = videoThumbPath?.let { VideoThumbnailSource.Local(it) },
                    modifier = leadMod.clip(ShapeDefaults.Medium),
                    iconSize = BrowseListLeadingIconSize,
                    decodeSizePx = listDecodePx,
                )
            } else {
                CoverImage(
                    coverPath = gallery.coverPath,
                    progressGid = gallery.id,
                    sizePx = listDecodePx,
                    placeholder = when {
                        isArchive -> Icons.Default.Inventory2
                        isImageFile -> Icons.AutoMirrored.Filled.InsertDriveFile
                        else -> Icons.Default.Folder
                    },
                    archiveContentPath = gallery.contentPath.takeIf { isArchive },
                    modifier = leadMod.clip(ShapeDefaults.Medium),
                )
            }
        },
        verticalAlignment = Alignment.Top,
        leadHeight = leadHeight,
        modifier = modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongClick()
                },
            ),
    )
}

/**
 * History list row — top-aligned [BrowseFolderListItem] matching browse folder list.
 * Does not use EH thumb CDN / shared-element transitions.
 */
@Composable
fun HistoryListItem(
    info: GalleryInfo,
    onClick: () -> Unit,
    onLongClick: () -> Unit = onClick,
    onCaptionLongClick: (() -> Unit)? = null,
    showPages: Boolean,
    showProgress: Boolean,
    modifier: Modifier = Modifier,
    overflow: BrowseOverflowActions? = null,
    catalog: HistorySection? = null,
    catalogIcon: ImageVector? = null,
    previewCover: (@Composable (Modifier) -> Unit)? = null,
    overflowExpanded: MutableState<Boolean>? = null,
    onCaptionClick: (() -> Unit)? = null,
) {
    val haptic = LocalHapticFeedback.current
    val kind = LocalHistory.kindLabelKey(info)
    val placeholderIcon = catalogIcon ?: historyIcon(info, catalog, kind)
    val historyFileName = remember(info.uploader, info.title) { LocalHistory.fileNameOfHistory(info) }
    val typeLabel = when {
        LocalHistory.isBrowseDirectory(info) -> "Dir"
        kind == LocalHistory.KindLabel.Archive ||
            kind == LocalHistory.KindLabel.Video ||
            kind == LocalHistory.KindLabel.File -> browseFileExtensionLabel(historyFileName)
        kind == LocalHistory.KindLabel.Folder ||
            kind == LocalHistory.KindLabel.Library -> "Folder"
        kind == LocalHistory.KindLabel.Smb -> "SMB"
        kind == LocalHistory.KindLabel.WebDav -> "WebDAV"
        else -> "File"
    }
    val pageCount = if (showPages && LocalHistory.showsPageProgress(info)) info.pages else 0
    // Always subscribe. Putting remember/collectAsState behind showProgress changes
    // the slot table when the setting toggles.
    val savedPage by remember(info.gid) { EhDB.getReadProgressFlow(info.gid) }.collectAsState(0)
    val readProgress = if (showProgress && pageCount > 0) savedPage else 0
    val path = remember(info.gid, info.token, info.uploader, info.thumbKey) {
        historyListPath(LocalHistory.parse(info))
    }
    val metadata = browseListSupportingLine(
        typeLabel = typeLabel,
        pageCount = pageCount,
        readProgress = readProgress,
    )
    val metaLine = path?.takeIf { it.isNotBlank() }?.let { "$metadata · $it" } ?: metadata
    val listDecodePx = CoverThumb.listDecodePx()
    val browseFolderThumbs by Settings.browseFolderThumbs.collectAsState()
    val videoFolderCover by Settings.videoFolderCover.collectAsState()
    val coverKey = if (previewCover == null) rememberHistoryCoverKey(info, catalog) else null
    // Browse dir may store a video cover key; pref off skips paint / resolve effect.
    val displayCoverKey = remember(coverKey, videoFolderCover, info.token) {
        directoryFolderDisplayCoverKey(info, coverKey, videoFolderCover)
    }
    val directoryWithoutThumb = LocalHistory.isBrowseDirectory(info) && !browseFolderThumbs
    val leadMod = GalleryGridDefaults.historyListLeadModifier()
    val leadHeight = GalleryGridDefaults.historyListLeadHeight()
    BrowseFolderListItem(
        headlineContent = {
            Text(
                info.title.orEmpty(),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = if (onCaptionLongClick != null) {
                    Modifier.fillMaxWidth().combinedClickable(
                        interactionSource = null,
                        indication = null,
                        onClick = onCaptionClick ?: onClick,
                        onLongClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onCaptionLongClick()
                        },
                    )
                } else {
                    Modifier
                },
            )
        },
        supportingContent = {
            // Same type icon as [HistoryGridItem] caption row.
            BrowseListSupportingContent(text = metaLine, typeIcon = placeholderIcon, maxLines = 1)
        },
        leadingContent = {
            if (previewCover != null) {
                previewCover(leadMod.clip(ShapeDefaults.Medium))
            } else if (directoryWithoutThumb) {
                Box(
                    modifier = leadMod,
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Default.Folder,
                        contentDescription = null,
                        modifier = Modifier.size(BrowseListLeadingIconSize),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            } else {
                CoverImage(
                    coverPath = displayCoverKey,
                    progressGid = info.gid,
                    sizePx = listDecodePx,
                    placeholder = placeholderIcon,
                    modifier = leadMod.clip(ShapeDefaults.Medium),
                )
            }
        },
        trailingContent = overflow?.let { actions ->
            {
                BrowseItemOverflowButton(actions, BrowseOverflowPlacement.ListTrailing, expandedState = overflowExpanded)
            }
        },
        verticalAlignment = Alignment.Top,
        leadHeight = leadHeight,
        modifier = modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongClick()
                },
            ),
    )
}

/** Allow long history titles to wrap within words in narrow grid cells. */
private fun breakableHistoryTitle(title: String): String = buildString {
    var offset = 0
    while (offset < title.length) {
        val codePoint = title.codePointAt(offset)
        val next = offset + Character.charCount(codePoint)
        appendCodePoint(codePoint)
        if (
            next < title.length &&
            Character.isLetterOrDigit(codePoint) &&
            Character.isLetterOrDigit(title.codePointAt(next))
        ) {
            append('\u200B')
        }
        offset = next
    }
}

/** History grid cell — same layout as [LocalGalleryGridItem], covers library + browse path rows. */
@Composable
fun HistoryGridItem(
    info: GalleryInfo,
    onClick: () -> Unit,
    onLongClick: () -> Unit = onClick,
    onCaptionLongClick: (() -> Unit)? = null,
    showPages: Boolean,
    showProgress: Boolean,
    modifier: Modifier = Modifier,
    overflow: BrowseOverflowActions? = null,
    catalog: HistorySection? = null,
    catalogIcon: ImageVector? = null,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    placeholderSize: Dp = BrowseGridPlaceholderIconSize,
) {
    if (Settings.gridCards) {
        HistoryGridItemCard(info, onClick, onLongClick, onCaptionLongClick, showPages, showProgress, modifier, overflow, catalog, catalogIcon)
        return
    }
    val placeholderIcon = catalogIcon ?: historyIcon(info, catalog)
    val namePadH = GalleryGridDefaults.namePaddingH()
    val captionGap = 6.dp
    val aspectRatio = GalleryGridDefaults.historyAspectRatio()
    val captionMaxLines = historyCaptionMaxLines(info, aspectRatio)
    val nameHeight = captionBelowNameHeight()
    val breakableTitle = remember(info.title) { breakableHistoryTitle(info.title.orEmpty()) }
    val gridDecodePx = GalleryGridDefaults.gridDecodePx()
    val coverKey = rememberHistoryCoverKey(info, catalog)
    CaptionBelowGridFrame(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(aspectRatio)
                .clip(captionBelowGridShape(aspectRatio))
                .background(containerColor),
        ) {
            CoverImage(
                coverPath = coverKey,
                progressGid = info.gid,
                sizePx = gridDecodePx,
                placeholder = placeholderIcon,
                placeholderSize = placeholderSize,
                modifier = Modifier.fillMaxSize(),
            )
            if (info.isMusicHistoryItem()) {
                info.musicDiscBadge()?.let { MusicCoverBadge(it) }
            } else if (PLEX_SEASON_TAG in info.simpleTags.orEmpty()) {
                MusicCoverBadge(disc = false)
            }
            if (showPages && LocalHistory.showsPageProgress(info)) {
                val readProgress = if (showProgress) {
                    remember(info.gid) { EhDB.getReadProgressFlow(info.gid) }.collectAsState(0).value
                } else {
                    0
                }
                CaptionBelowPageBadge(
                    text = if (readProgress > 0) {
                        "${readProgress + 1}/${info.pages}"
                    } else {
                        "${info.pages}"
                    },
                    modifier = Modifier.align(Alignment.TopEnd),
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = nameHeight + captionGap)
                .padding(top = captionGap)
                .padding(horizontal = namePadH),
        ) {
            val title = buildAnnotatedString {
                appendInlineContent("kind", " ")
                append(" ")
                append(breakableTitle)
            }
            val inlineContent = historyCaptionIcon(placeholderIcon, MaterialTheme.colorScheme.onSurfaceVariant)
            if (overflow != null) {
                BrowseItemOverflowButton(
                    actions = overflow,
                    placement = BrowseOverflowPlacement.GridBottomEnd,
                    modifier = Modifier.fillMaxWidth(),
                    triggerLongClick = onCaptionLongClick,
                    triggerContent = { trigger ->
                        Text(
                            text = title,
                            inlineContent = inlineContent,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = captionMaxLines,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Start,
                            modifier = trigger.fillMaxWidth(),
                        )
                    },
                )
            } else {
                Text(
                    text = title,
                    inlineContent = inlineContent,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = captionMaxLines,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Start,
                    modifier = if (onCaptionLongClick != null) {
                        Modifier.fillMaxWidth().combinedClickable(
                            interactionSource = null,
                            indication = null,
                            onClick = onClick,
                            onLongClick = onCaptionLongClick,
                        )
                    } else {
                        Modifier.fillMaxWidth()
                    },
                )
            }
        }
    }
}

@Composable
private fun historyCaptionIcon(icon: ImageVector, tint: Color) = mapOf(
    "kind" to InlineTextContent(
        Placeholder(
            MaterialTheme.typography.labelMedium.fontSize,
            MaterialTheme.typography.labelMedium.fontSize,
            PlaceholderVerticalAlign.TextCenter,
        ),
    ) { Icon(icon, contentDescription = null, tint = tint) },
)

/** Library Recents uses a full-bleed caption only after a cover decodes. */
@Composable
fun HistorySquareGridItem(
    info: GalleryInfo,
    onClick: () -> Unit,
    onLongClick: () -> Unit = onClick,
    showPages: Boolean,
    showProgress: Boolean,
    modifier: Modifier = Modifier,
    previewCover: (@Composable (MutableState<Boolean>) -> Unit)? = null,
    overflow: BrowseOverflowActions? = null,
    overflowExpanded: MutableState<Boolean>? = null,
    placeholderIcon: ImageVector = historyIcon(info),
    onCaptionClick: (() -> Unit)? = null,
    itemCount: Int? = null,
    showCaptionIcon: Boolean = false,
) {
    val namePadH = GalleryGridDefaults.namePaddingH()
    val namePadBottom = GalleryGridDefaults.namePaddingBottom()
    val coverKey = if (previewCover == null) rememberHistoryCoverKey(info) else null
    val loaded = remember(info.gid, coverKey) { mutableStateOf(false) }
    val aspectRatio = GalleryGridDefaults.historyAspectRatio()
    ElevatedCard(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier.fillMaxWidth().aspectRatio(aspectRatio),
        colors = GalleryGridDefaults.cardColors(),
    ) {
        Box(Modifier.fillMaxSize().clip(ShapeDefaults.Medium)) {
            if (previewCover != null) {
                previewCover(loaded)
            } else {
                CoverImage(
                    coverPath = coverKey,
                    loaded = loaded,
                    progressGid = info.gid,
                    sizePx = GalleryGridDefaults.gridDecodePx(),
                    placeholder = placeholderIcon,
                    placeholderSize = BrowseGridPlaceholderIconSize,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (overflow != null) {
                BrowseItemOverflowButton(
                    overflow,
                    BrowseOverflowPlacement.GridBottomEnd,
                    Modifier.align(Alignment.TopEnd),
                    triggerContent = {},
                    expandedState = overflowExpanded,
                )
            }
            if (info.isMusicHistoryItem()) {
                info.musicDiscBadge()?.let { MusicCoverBadge(it) }
            } else if (PLEX_SEASON_TAG in info.simpleTags.orEmpty()) {
                MusicCoverBadge(disc = false)
            }
            if (itemCount != null || showPages && LocalHistory.showsPageProgress(info)) {
                Badge(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .widthIn(min = 32.dp)
                        .height(24.dp),
                ) {
                    val readProgress = if (itemCount == null && showProgress) {
                        remember(info.gid) { EhDB.getReadProgressFlow(info.gid) }.collectAsState(0).value
                    } else {
                        0
                    }
                    Text(
                        text = if (itemCount != null) {
                            itemCount.toString()
                        } else if (readProgress > 0) {
                            "${readProgress + 1}/${info.pages}"
                        } else {
                            "${info.pages}"
                        },
                    )
                }
            }
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                if (!loaded.value) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = placeholderIcon,
                            contentDescription = null,
                            modifier = Modifier.size(BrowseGridPlaceholderIconSize),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                val captionColor = if (loaded.value) Color.White else MaterialTheme.colorScheme.onSurface
                Text(
                    text = buildAnnotatedString {
                        if (showCaptionIcon) {
                            appendInlineContent("kind", " ")
                            append(" ")
                        }
                        append(info.title.orEmpty())
                    },
                    inlineContent = if (showCaptionIcon) historyCaptionIcon(placeholderIcon, captionColor) else emptyMap(),
                    color = captionColor,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = historyCaptionMaxLines(info, aspectRatio),
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Start,
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (loaded.value) Modifier.coverCaptionScrim().padding(top = 4.dp) else Modifier)
                        .padding(horizontal = namePadH)
                        .padding(bottom = namePadBottom)
                        .then(
                            if (onCaptionClick != null) {
                                Modifier.combinedClickable(
                                    onClick = onCaptionClick,
                                    onLongClick = overflowExpanded?.let { { it.value = true } },
                                )
                            } else {
                                Modifier
                            },
                        ),
                )
            }
        }
    }
}

/**
 * History **Directories** section grid cell — same square layout as Library
 * [FavoriteSourceGridCell]: full-bleed cover + bottom scrim when folder thumbs are on
 * and a thumb is cached. Off ([Settings.browseFolderThumbs]) keeps the folder icon
 * and does not resolve a thumb. Lan/Cloud badge for network browse pins.
 */
@Composable
fun HistoryDirectoryGridItem(
    info: GalleryInfo,
    onClick: () -> Unit,
    onLongClick: () -> Unit = onClick,
    onCaptionLongClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    overflow: BrowseOverflowActions? = null,
    catalog: HistorySection? = null,
    catalogIcon: ImageVector? = null,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    placeholderSize: Dp = BrowseGridPlaceholderIconSize,
) {
    val namePadH = GalleryGridDefaults.namePaddingH()
    val namePadBottom = GalleryGridDefaults.namePaddingBottom()
    val browseFolderThumbs by Settings.browseFolderThumbs.collectAsState()
    val videoFolderCover by Settings.videoFolderCover.collectAsState()
    val coverKey = rememberHistoryCoverKey(info, catalog)
    val displayCoverKey = remember(coverKey, videoFolderCover, info.token) {
        directoryFolderDisplayCoverKey(info, coverKey, videoFolderCover)
    }
    var resolvedThumb by remember(displayCoverKey, browseFolderThumbs) { mutableStateOf<String?>(null) }
    if (browseFolderThumbs && displayCoverKey != null) {
        LaunchedEffect(displayCoverKey) {
            resolvedThumb = withIOContext { HistoryThumbKey.resolveReadablePath(displayCoverKey) }
        }
    }
    val useThumbStyle = browseFolderThumbs && resolvedThumb != null
    val networkBadge = when (info.token) {
        SMB_BROWSE_TOKEN -> Icons.Default.Lan
        WEBDAV_BROWSE_TOKEN -> catalogIcon ?: historyIcon(info, catalog)
        else -> null
    }
    val aspectRatio = GalleryGridDefaults.historyAspectRatio()
    ElevatedCard(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier.fillMaxWidth().aspectRatio(aspectRatio),
        colors = GalleryGridDefaults.cardColors(),
    ) {
        if (useThumbStyle) {
            Box(Modifier.fillMaxSize().clip(ShapeDefaults.Medium)) {
                CoverImage(
                    coverPath = displayCoverKey,
                    progressGid = info.gid,
                    sizePx = GalleryGridDefaults.gridDecodePx(),
                    placeholder = Icons.Default.Folder,
                    placeholderSize = BrowseGridPlaceholderIconSize,
                    modifier = Modifier.fillMaxSize(),
                )
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .coverCaptionScrim()
                        .padding(horizontal = namePadH)
                        .padding(top = 4.dp, bottom = namePadBottom)
                        .then(
                            if (onCaptionLongClick != null) {
                                Modifier.combinedClickable(
                                    interactionSource = null,
                                    indication = null,
                                    onClick = onClick,
                                    onLongClick = onCaptionLongClick,
                                )
                            } else {
                                Modifier
                            },
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (catalogIcon != null) {
                        Icon(catalogIcon, contentDescription = null, tint = Color.White, modifier = Modifier.padding(end = 4.dp).size(16.dp))
                    }
                    Text(
                        text = info.title.orEmpty(),
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = historyCaptionMaxLines(info, aspectRatio),
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Start,
                        modifier = Modifier.weight(1f),
                    )
                    overflow?.let { actions ->
                        BrowseItemOverflowButton(
                            actions = actions,
                            placement = BrowseOverflowPlacement.GridBottomEnd,
                            iconTint = Color.White,
                        )
                    }
                }
            }
        } else {
            val labelIconSize = with(LocalDensity.current) {
                MaterialTheme.typography.labelMedium.fontSize.toDp()
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(ShapeDefaults.Medium),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Default.Folder,
                    contentDescription = null,
                    modifier = Modifier.size(BrowseGridPlaceholderIconSize),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = namePadH)
                    .padding(bottom = namePadBottom)
                    .then(
                        if (onCaptionLongClick != null) {
                            Modifier.combinedClickable(
                                interactionSource = null,
                                indication = null,
                                onClick = onClick,
                                onLongClick = onCaptionLongClick,
                            )
                        } else {
                            Modifier
                        },
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (networkBadge != null) {
                    Icon(
                        networkBadge,
                        contentDescription = null,
                        modifier = Modifier
                            .padding(end = 4.dp)
                            .size(labelIconSize),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = info.title.orEmpty(),
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = historyCaptionMaxLines(info, aspectRatio),
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Start,
                    modifier = Modifier.weight(1f),
                )
                overflow?.let { actions ->
                    BrowseItemOverflowButton(
                        actions = actions,
                        placement = BrowseOverflowPlacement.GridBottomEnd,
                    )
                }
            }
        }
    }
}

@Composable
fun LocalGalleryGridItem(
    gallery: LocalGalleryEntity,
    onClick: () -> Unit,
    onLongClick: () -> Unit = onClick,
    showPages: Boolean,
    showProgress: Boolean,
    modifier: Modifier = Modifier,
    captionMenu: LocalGalleryCaptionMenu? = null,
) {
    if (Settings.gridCards) {
        LocalGalleryGridItemCard(gallery, onClick, onLongClick, showPages, showProgress, modifier, captionMenu)
        return
    }
    val haptic = LocalHapticFeedback.current
    var captionMenuExpanded by remember { mutableStateOf(false) }
    val namePadH = GalleryGridDefaults.namePaddingH()
    val captionGap = 6.dp
    val gridDecodePx = GalleryGridDefaults.gridDecodePx()
    val isGallery = isLibraryGalleryKind(gallery.kind)
    val aspectRatio = GalleryGridDefaults.cellAspectRatio(isGallery = isGallery)
    val captionMaxLines = libraryCaptionMaxLines(gallery.title, isGallery, aspectRatio)
    val nameHeight = captionBelowNameHeight()
    CaptionBelowGridFrame(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(aspectRatio)
                .clip(captionBelowGridShape(aspectRatio))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        ) {
            val isArchive = gallery.kind == LOCAL_GALLERY_KIND_ARCHIVE
            val isImageFile = gallery.kind == LOCAL_GALLERY_KIND_IMAGE_FILE
            val isVideo = gallery.kind == LOCAL_GALLERY_KIND_VIDEO_FILE ||
                gallery.kind == LOCAL_GALLERY_KIND_VIDEO_FOLDER
            if (isVideo) {
                BrowseVideoThumbnail(
                    source = (gallery.coverPath ?: gallery.contentPath)
                        .takeIf { it.isNotBlank() }
                        ?.let { VideoThumbnailSource.Local(it) },
                    modifier = Modifier.fillMaxSize(),
                    iconSize = BrowseGridPlaceholderIconSize,
                    decodeSizePx = gridDecodePx,
                )
            } else {
                CoverImage(
                    coverPath = gallery.coverPath,
                    progressGid = gallery.id,
                    sizePx = gridDecodePx,
                    archiveContentPath = gallery.contentPath.takeIf { isArchive },
                    placeholder = when {
                        isArchive -> Icons.Default.Inventory2
                        isImageFile -> Icons.AutoMirrored.Filled.InsertDriveFile
                        else -> Icons.Default.Folder
                    },
                    placeholderSize = BrowseGridPlaceholderIconSize,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (showPages && gallery.pageCount > 0) {
                val readProgress = if (showProgress) {
                    remember(gallery.id) { EhDB.getReadProgressFlow(gallery.id) }.collectAsState(0).value
                } else {
                    0
                }
                CaptionBelowPageBadge(
                    text = if (readProgress > 0) {
                        "${readProgress + 1}/${gallery.pageCount}"
                    } else {
                        "${gallery.pageCount}"
                    },
                    modifier = Modifier.align(Alignment.TopEnd),
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = nameHeight + captionGap)
                .then(
                    if (captionMenu != null) {
                        Modifier.combinedClickable(
                            interactionSource = null,
                            indication = null,
                            onClick = if (captionMenu.tapToOpen) {
                                { captionMenuExpanded = true }
                            } else {
                                onClick
                            },
                            onLongClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                captionMenuExpanded = true
                            },
                        )
                    } else {
                        Modifier
                    },
                )
                .padding(top = captionGap)
                .padding(horizontal = namePadH),
        ) {
            Text(
                text = gallery.title.safFolderLabel(),
                style = MaterialTheme.typography.labelMedium,
                maxLines = captionMaxLines,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth(),
            )
            if (captionMenu != null) {
                LocalGalleryCaptionDropdown(
                    expanded = captionMenuExpanded,
                    onDismiss = { captionMenuExpanded = false },
                    menu = captionMenu,
                )
            }
        }
    }
}

@Composable
private fun HistoryGridItemCard(
    info: GalleryInfo,
    onClick: () -> Unit,
    onLongClick: () -> Unit = onClick,
    onCaptionLongClick: (() -> Unit)? = null,
    showPages: Boolean,
    showProgress: Boolean,
    modifier: Modifier = Modifier,
    overflow: BrowseOverflowActions? = null,
    catalog: HistorySection? = null,
    catalogIcon: ImageVector? = null,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    placeholderSize: Dp = BrowseGridPlaceholderIconSize,
) {
    val placeholderIcon = catalogIcon ?: historyIcon(info, catalog)
    val aspectRatio = GalleryGridDefaults.historyAspectRatio()
    val captionMaxLines = historyCaptionMaxLines(info, aspectRatio)
    val nameHeight = GalleryGridDefaults.nameHeight()
    val namePadH = GalleryGridDefaults.namePaddingH()
    val namePadBottom = GalleryGridDefaults.namePaddingBottom()
    val gridDecodePx = GalleryGridDefaults.gridDecodePx()
    val coverKey = rememberHistoryCoverKey(info, catalog)
    ElevatedCard(
        modifier = modifier.fillMaxWidth(),
        onClick = onClick,
        onLongClick = onLongClick,
        colors = GalleryGridDefaults.cardColors(),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(aspectRatio)
                    .clip(ShapeDefaults.Medium),
            ) {
                CoverImage(
                    coverPath = coverKey,
                    progressGid = info.gid,
                    sizePx = gridDecodePx,
                    placeholder = placeholderIcon,
                    placeholderSize = BrowseGridPlaceholderIconSize,
                    modifier = Modifier.fillMaxSize(),
                )
                if (info.isMusicHistoryItem()) {
                    info.musicDiscBadge()?.let { MusicCoverBadge(it) }
                } else if (PLEX_SEASON_TAG in info.simpleTags.orEmpty()) {
                    MusicCoverBadge(disc = false)
                }
                if (showPages && LocalHistory.showsPageProgress(info)) {
                    Badge(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .widthIn(min = 32.dp)
                            .height(24.dp),
                    ) {
                        val readProgress = if (showProgress) {
                            remember(info.gid) { EhDB.getReadProgressFlow(info.gid) }.collectAsState(0).value
                        } else {
                            0
                        }
                        Text(
                            text = if (readProgress > 0) {
                                "${readProgress + 1}/${info.pages}"
                            } else {
                                "${info.pages}"
                            },
                        )
                    }
                }
            }
            // Fixed name band (same as before): caption sits on the bottom.
            // Icon is CenterVertically with the text only — not the whole name box.
            val labelIconSize = with(LocalDensity.current) {
                MaterialTheme.typography.labelMedium.fontSize.toDp()
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = nameHeight)
                    .padding(horizontal = namePadH)
                    .then(
                        if (onCaptionLongClick != null) {
                            Modifier.combinedClickable(
                                interactionSource = null,
                                indication = null,
                                onClick = onClick,
                                onLongClick = onCaptionLongClick,
                            )
                        } else {
                            Modifier
                        },
                    ),
                contentAlignment = Alignment.BottomStart,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = namePadBottom),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = placeholderIcon,
                        contentDescription = null,
                        modifier = Modifier
                            .padding(end = 4.dp)
                            .size(labelIconSize),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = info.title.orEmpty(),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = captionMaxLines,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Start,
                        modifier = Modifier.weight(1f),
                    )
                    overflow?.let { actions ->
                        BrowseItemOverflowButton(
                            actions = actions,
                            placement = BrowseOverflowPlacement.GridBottomEnd,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalGalleryGridItemCard(
    gallery: LocalGalleryEntity,
    onClick: () -> Unit,
    onLongClick: () -> Unit = onClick,
    showPages: Boolean,
    showProgress: Boolean,
    modifier: Modifier = Modifier,
    captionMenu: LocalGalleryCaptionMenu? = null,
) {
    val haptic = LocalHapticFeedback.current
    var captionMenuExpanded by remember { mutableStateOf(false) }
    val isGallery = isLibraryGalleryKind(gallery.kind)
    val aspectRatio = GalleryGridDefaults.cellAspectRatio(isGallery = isGallery)
    val captionMaxLines = libraryCaptionMaxLines(gallery.title, isGallery, aspectRatio)
    val nameHeight = GalleryGridDefaults.nameHeight()
    val namePadH = GalleryGridDefaults.namePaddingH()
    val namePadBottom = GalleryGridDefaults.namePaddingBottom()
    val gridDecodePx = GalleryGridDefaults.gridDecodePx()
    ElevatedCard(
        modifier = modifier.fillMaxWidth(),
        onClick = onClick,
        onLongClick = onLongClick,
        colors = GalleryGridDefaults.cardColors(),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(aspectRatio)
                    .clip(ShapeDefaults.Medium),
            ) {
                val isArchive = gallery.kind == LOCAL_GALLERY_KIND_ARCHIVE
                val isImageFile = gallery.kind == LOCAL_GALLERY_KIND_IMAGE_FILE
                val isVideo = gallery.kind == LOCAL_GALLERY_KIND_VIDEO_FILE ||
                    gallery.kind == LOCAL_GALLERY_KIND_VIDEO_FOLDER
                if (isVideo) {
                    BrowseVideoThumbnail(
                        source = (gallery.coverPath ?: gallery.contentPath)
                            .takeIf { it.isNotBlank() }
                            ?.let { VideoThumbnailSource.Local(it) },
                        modifier = Modifier.fillMaxSize(),
                        iconSize = BrowseGridPlaceholderIconSize,
                        decodeSizePx = gridDecodePx,
                    )
                } else {
                    CoverImage(
                        coverPath = gallery.coverPath,
                        progressGid = gallery.id,
                        sizePx = gridDecodePx,
                        archiveContentPath = gallery.contentPath.takeIf { isArchive },
                        placeholder = when {
                            isArchive -> Icons.Default.Inventory2
                            isImageFile -> Icons.AutoMirrored.Filled.InsertDriveFile
                            else -> Icons.Default.Folder
                        },
                        placeholderSize = BrowseGridPlaceholderIconSize,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                if (showPages && gallery.pageCount > 0) {
                    Badge(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .widthIn(min = 32.dp)
                            .height(24.dp),
                    ) {
                        val readProgress = if (showProgress) {
                            remember(gallery.id) { EhDB.getReadProgressFlow(gallery.id) }.collectAsState(0).value
                        } else {
                            0
                        }
                        Text(
                            text = if (readProgress > 0) {
                                "${readProgress + 1}/${gallery.pageCount}"
                            } else {
                                "${gallery.pageCount}"
                            },
                        )
                    }
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = nameHeight)
                    .then(
                        if (captionMenu != null) {
                            Modifier.combinedClickable(
                                interactionSource = null,
                                indication = null,
                                onClick = if (captionMenu.tapToOpen) {
                                    { captionMenuExpanded = true }
                                } else {
                                    onClick
                                },
                                onLongClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    captionMenuExpanded = true
                                },
                            )
                        } else {
                            Modifier
                        },
                    )
                    .padding(horizontal = namePadH),
                contentAlignment = Alignment.BottomStart,
            ) {
                Text(
                    text = gallery.title.safFolderLabel(),
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = captionMaxLines,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Start,
                    modifier = Modifier.fillMaxWidth().padding(vertical = namePadBottom),
                )
                if (captionMenu != null) {
                    LocalGalleryCaptionDropdown(
                        expanded = captionMenuExpanded,
                        onDismiss = { captionMenuExpanded = false },
                        menu = captionMenu,
                    )
                }
            }
        }
    }
}
