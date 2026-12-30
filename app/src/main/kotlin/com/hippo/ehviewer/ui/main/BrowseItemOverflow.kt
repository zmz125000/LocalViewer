package com.hippo.ehviewer.ui.main

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.ehviewer.core.i18n.R
import com.ehviewer.core.util.logcat
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.R as AppR
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.image.hdr.StillExportTarget
import com.hippo.ehviewer.image.hdr.isHdrExportFileName
import com.hippo.ehviewer.image.hdr.visibleForSources
import com.hippo.ehviewer.library.BrowseFolderId
import com.hippo.ehviewer.library.BrowseManualHidePersist
import com.hippo.ehviewer.library.ExplorerWindows
import com.hippo.ehviewer.library.FileRemovalAction
import com.hippo.ehviewer.library.canOpenAsText
import com.hippo.ehviewer.shortcuts.FolderHomeShortcut
import com.hippo.ehviewer.shortcuts.FolderShortcutTarget
import com.hippo.ehviewer.ui.LocalSnackBarHostState
import com.hippo.ehviewer.ui.OpenFileExternally
import com.hippo.ehviewer.ui.music.LocalMusicPlayer
import com.hippo.ehviewer.ui.music.PlaylistMenuItems
import com.hippo.ehviewer.ui.music.PlaylistSource
import com.hippo.ehviewer.ui.music.loadPlaylist
import com.hippo.ehviewer.ui.player.InternalVideoSource
import com.hippo.ehviewer.ui.player.discPlaylist
import com.hippo.ehviewer.ui.player.discTrack
import com.hippo.ehviewer.ui.screen.HideFromHistoryMenuItem
import com.hippo.ehviewer.ui.screen.LocalExplorerPanel
import com.hippo.ehviewer.ui.screen.folderModeLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

enum class BrowseOverflowKind {
    Common,
    Gallery,
    Video,
    Webpage,
    Pdf,
}

enum class BrowseOverflowPlacement {
    ListTrailing,
    GridBottomEnd,
}

/**
 * Overflow actions for a browse list/grid cell.
 * Null callbacks still appear in the menu and call [onUnsupported] (toast),
 * except Favorite, Share and Open in other app, which are hidden when unset.
 */
data class BrowseOverflowActions(
    val kind: BrowseOverflowKind = BrowseOverflowKind.Common,
    val serverItem: Boolean = false,
    val folderModeTarget: BrowseFolderId? = null,
    val historyFolderTarget: BrowseFolderId? = folderModeTarget,
    val relatedFolders: Map<Int, () -> Unit> = emptyMap(),
    val favorited: Boolean = false,
    val onFavorite: (() -> Unit)? = null,
    val pinnedAsLibraryTab: Boolean = false,
    val onToggleLibraryTab: (() -> Unit)? = null,
    val manualHidden: Boolean = false,
    /** Lazy manual-hide lookup when the overflow menu opens (e.g. History rows). */
    val resolveManualHidden: (suspend () -> Boolean)? = null,
    val onToggleHide: (() -> Unit)? = null,
    val onSaveAs: (() -> Unit)? = null,
    val onShare: (() -> Unit)? = null,
    val onOpenWith: (() -> Unit)? = null,
    val onOpenFolder: (() -> Unit)? = null,
    /** Open this folder as an explorer window and stay on the current one. Null hides the row. */
    val onOpenInNewTab: (() -> Unit)? = null,
    /** Remember this folder under explorer saved paths. Null hides the row. */
    val onSaveMusicFolder: ((Boolean) -> Unit)? = null,
    val onSaveToPaths: (() -> Unit)? = null,
    val onRead: (() -> Unit)? = null,
    val onPhotoGrid: (() -> Unit)? = null,
    val galleryImageNames: List<String>? = null,
    val onAddAlbum: (() -> Unit)? = null,
    val onAddTrack: (() -> Unit)? = null,
    val playlistSource: PlaylistSource? = null,
    val onPreviewTracks: (() -> Unit)? = null,
    val musicOnly: Boolean = false,
    val onPlay: (() -> Unit)? = null,
    val onPlayDisc: (() -> Unit)? = null,
    val onExternalPlayer: (() -> Unit)? = null,
    val onCopyUrl: (() -> Unit)? = null,
    val onOpenInBrowser: (() -> Unit)? = null,
    val onOpenIncognito: (() -> Unit)? = null,
    val onUnsupported: () -> Unit,
    /** Null hides the item (missing remote source). */
    val onShareViaHttp: (() -> Unit)? = null,
    /** Home-screen pin for this item. Null hides the menu row. */
    val shortcut: FolderShortcutTarget? = null,
    /** Still-image conversion. Null hides Convert to…. */
    val onConvert: (suspend (StillExportTarget) -> Unit)? = null,
    /** Set on folder-view rows so the overflow can enter select mode. */
    val selectKey: String? = null,
    val selectTitle: String? = null,
    /** Adds this row to one selection HTTP listing. Null means Share via HTTP ignores it. */
    val shareHttp: (suspend (HttpSelectionListing) -> Unit)? = null,
    /** Batch convert into one folder. Null means this row is ignored by Convert to…. */
    val convertStill: (suspend (okio.Path, StillExportTarget) -> Boolean)? = null,
    /** Folder icon in the Tasks selection list. */
    val selectFolder: Boolean = false,
    /** Extension, size, and the rest of the folder-list second line. */
    val listLine: BrowseListLine? = null,
    val uploadSource: com.hippo.ehviewer.library.TransferLocation? = null,
    /** Keeps ZIP-member identity for removal when upload uses the backing archive. */
    val removalSource: com.hippo.ehviewer.library.TransferLocation? = null,
    val resolveUpload: (suspend () -> com.hippo.ehviewer.library.TransferFile?)? = null,
    /** History write for Upload and Convert to, same as tapping the row open. */
    val recordOpen: (() -> Unit)? = null,
)

fun BrowseOverflowActions.manualHideable(
    folder: BrowseFolderId?,
    childRelativePath: String,
    manualHiddenKeys: Set<String>,
): BrowseOverflowActions {
    if (folder == null) return this
    val key = BrowseManualHidePersist.itemKey(folder, childRelativePath)
    return copy(
        manualHidden = key in manualHiddenKeys,
        onToggleHide = { BrowseManualHidePersist.toggle(key) },
    )
}

@Composable
fun BrowseItemOverflowButton(
    actions: BrowseOverflowActions,
    placement: BrowseOverflowPlacement,
    modifier: Modifier = Modifier,
    iconTint: Color = MaterialTheme.colorScheme.onSurface,
    triggerContent: (@Composable (Modifier) -> Unit)? = null,
    triggerLongClick: (() -> Unit)? = null,
    triggerTapInsteadOfMenu: (() -> Unit)? = null,
    triggerMenuOnLongClick: Boolean = false,
    expandedState: MutableState<Boolean>? = null,
) {
    val menuState: MutableState<Boolean> = expandedState ?: remember { mutableStateOf(false) }
    var expanded by menuState
    var convertMenu by remember { mutableStateOf(false) }
    var resolvedManualHidden by remember(actions.manualHidden, actions.resolveManualHidden) {
        mutableStateOf(actions.manualHidden)
    }
    LaunchedEffect(expanded, actions.resolveManualHidden) {
        val resolve = actions.resolveManualHidden ?: return@LaunchedEffect
        if (!expanded) return@LaunchedEffect
        resolvedManualHidden = runCatching { withIOContext { resolve() } }.getOrDefault(actions.manualHidden)
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackBarHostState.current
    val saveTransfer = rememberSaveToTransferPicker()
    val useTrashBin by Settings.useTrashBin.collectAsState()
    val enableFileDeletion by Settings.enableFileDeletion.collectAsState()
    val removalSource = actions.removalSource ?: actions.uploadSource
    val galleryRemoval = actions.kind == BrowseOverflowKind.Gallery
    val removalAction = if (useTrashBin) FileRemovalAction.Trash else FileRemovalAction.Delete
    val confirmDelete = rememberNetworkDeleteConfirmation(removalAction)
    val confirmEmptyTrash = rememberNetworkDeleteConfirmation(FileRemovalAction.EmptyTrash)
    val explorer = LocalExplorerPanel.current
    val galleryConvert = galleryConversionRoot(actions)
    val resolvedGallery = resolvedGalleryConversion(actions)
    val canConvert = galleryConvert != null || resolvedGallery || (actions.onConvert != null && actions.convertStill != null)
    val shortcutUnsupported = stringResource(R.string.browse_shortcut_unsupported)
    val grid = placement == BrowseOverflowPlacement.GridBottomEnd
    val more = stringResource(R.string.browse_item_more)
    val haptic = LocalHapticFeedback.current
    val iconSize = with(LocalDensity.current) {
        val style = if (grid) {
            MaterialTheme.typography.labelMedium
        } else {
            // ListItem headline uses titleMedium.
            MaterialTheme.typography.titleMedium
        }
        style.fontSize.toDp() * 1.3f
    }
    fun beginUpload(saveQuick: Boolean) {
        expanded = false
        actions.recordOpen?.invoke()
        scope.launch {
            val file = try {
                withIOContext {
                    actions.resolveUpload?.invoke() ?: actions.uploadSource?.let { source ->
                        com.hippo.ehviewer.library.TransferFile(
                            source,
                            actions.selectTitle ?: "Upload",
                            actions.selectFolder,
                            actions.listLine?.sizeBytes ?: -1L,
                            actions.listLine?.lastModifiedMs ?: 0L,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logcat("FileTransfer", e)
                null
            }
            if (file == null) {
                snackbar.showSnackbar(context.getString(R.string.history_unavailable))
                return@launch
            }
            if (saveQuick) {
                UploadTransfers.chooseSavedUploadDestination(file, gallery = actions.kind == BrowseOverflowKind.Gallery && actions.onPhotoGrid != null)
            } else {
                val files = collectTransferFilesForAction(listOf(file to (actions.kind == BrowseOverflowKind.Gallery && actions.onPhotoGrid != null)), snackbar, context, GalleryFileAction.Upload) ?: return@launch
                val job = UploadTransfers.prepare(files) ?: return@launch
                if (actions.uploadSource != null) UploadTransfers.recordUploadHistory(file)
                UploadTransfers.chooseDestination(job)
            }
            explorer.open()
        }
    }
    Box(modifier) {
        val interactionSource = remember { MutableInteractionSource() }
        val indication = if (triggerContent == null) ripple(bounded = false) else null
        val triggerModifier = if (triggerTapInsteadOfMenu != null || triggerMenuOnLongClick) {
            Modifier.combinedClickable(
                interactionSource = interactionSource,
                indication = indication,
                role = Role.Button,
                onClick = triggerTapInsteadOfMenu ?: { expanded = true },
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    expanded = true
                },
            )
        } else if (triggerLongClick != null) {
            Modifier.combinedClickable(
                interactionSource = interactionSource,
                indication = indication,
                role = Role.Button,
                onClick = { expanded = true },
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    triggerLongClick()
                },
            )
        } else {
            Modifier.clickable(
                interactionSource = interactionSource,
                indication = indication,
                role = Role.Button,
                onClick = { expanded = true },
            )
        }
        if (triggerContent != null) {
            triggerContent(triggerModifier)
        } else {
            Icon(
                imageVector = Icons.Default.MoreVert,
                contentDescription = more,
                modifier = Modifier.size(iconSize).then(triggerModifier),
                tint = iconTint,
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = {
                expanded = false
                convertMenu = false
            },
        ) {
            fun run(action: (() -> Unit)?) {
                expanded = false
                convertMenu = false
                (action ?: actions.onUnsupported)()
            }
            val modeTarget = actions.folderModeTarget
            if (modeTarget != null && !convertMenu) {
                val modes = com.hippo.ehviewer.library.BrowseModePersist
                val saved by com.hippo.ehviewer.Settings.persistBrowseModes.collectAsState()
                val selected = remember(modeTarget, saved) { modes.resolve(modeTarget)?.effective }
                ChoiceSubmenu(
                    title = stringResource(com.hippo.ehviewer.R.string.browse_folder_mode),
                    selected = selected ?: com.hippo.ehviewer.library.BrowseContentMode.Auto,
                    choices = com.hippo.ehviewer.library.BrowseContentMode.entries,
                    label = { stringResource(it.folderModeLabel) },
                    onSelect = { mode -> modes.set(modeTarget, mode) },
                )
            }
            if (convertMenu && canConvert) {
                val convert = actions.convertStill
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.convert_back)) },
                    onClick = { convertMenu = false },
                )
                listOf(
                    StillExportTarget.Jpeg to R.string.convert_jpeg,
                    StillExportTarget.JpegHdr to R.string.convert_jpeg_hdr,

                    StillExportTarget.Jxl to R.string.convert_jxl,
                    StillExportTarget.JxlHdr to R.string.convert_jxl_hdr,
                    StillExportTarget.JxlScRgb to R.string.convert_jxl_scrgb,
                    StillExportTarget.JxlHlg to R.string.convert_jxl_hlg,
                    StillExportTarget.JxlPq to R.string.convert_jxl_pq,
                    StillExportTarget.JxlGainMap to R.string.convert_jxl_gain_map,

                    StillExportTarget.Avif to R.string.convert_avif,
                    StillExportTarget.AvifGainMap to R.string.convert_avif_gain_map,
                    StillExportTarget.AvifHlg to R.string.convert_avif_hlg,
                    StillExportTarget.AvifPq to R.string.convert_avif_pq,

                ).filter { (target, _) -> if (galleryConvert != null || resolvedGallery) target.available else target.visibleForSources(isHdrExportFileName(actions.selectTitle)) }.forEach { (target, label) ->
                    DropdownMenuItem(
                        text = { Text(stringResource(label)) },
                        onClick = {
                            expanded = false
                            convertMenu = false
                            actions.recordOpen?.invoke()
                            val title = actions.selectTitle?.takeIf { it.isNotBlank() }
                                ?: context.getString(R.string.convert_to)
                            if (galleryConvert != null) {
                                beginGalleryConvert(scope, snackbar, context, galleryConvert, target)
                            } else if (resolvedGallery) {
                                beginResolvedGalleryConvert(scope, snackbar, context, actions, target)
                            } else if (convert != null) {
                                beginSingleConvert(scope, snackbar, context, title, target, convert)
                            }
                        },
                    )
                }
                return@DropdownMenu
            }
            @Composable
            fun openFolderItem() {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.browse_open_folder)) },
                    onClick = {
                        expanded = false
                        actions.onOpenFolder?.invoke()
                    },
                )
            }
            val iso = actions.uploadSource?.takeIf { !actions.selectFolder && it.path.endsWith(".iso", true) }
            if (iso != null) {
                val player = LocalMusicPlayer.current
                val source = when (iso.kind) {
                    ExplorerWindows.Kind.Local -> InternalVideoSource.Local(iso.path)
                    ExplorerWindows.Kind.Smb -> InternalVideoSource.Smb(iso.sourceId, iso.path)
                    ExplorerWindows.Kind.WebDav -> InternalVideoSource.WebDav(iso.sourceId, iso.path)
                }
                fun playIso(dsd: Boolean) {
                    expanded = false
                    if (!dsd && actions.onPlayDisc != null) {
                        actions.onPlayDisc.invoke()
                        return
                    }
                    scope.launch {
                        try {
                            if (dsd) {
                                val album = withIOContext { source.discTrack().loadPlaylist(emptyList()) }
                                player.playFromBrowser(album.tracks, 0, resumeAlbum = true)
                            } else {
                                OpenFileExternally.launchInternalVideo(context, source, emptyList(), source.displayName, source.mimeType)
                                OpenFileExternally.scheduleRecordVideoPlaybackHistory(source)
                            }
                        } catch (_: Exception) {
                            ensureActive()
                            Toast.makeText(context, AppR.string.video_disc_error, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                DropdownMenuItem(text = { Text(stringResource(AppR.string.iso_play_dsd)) }, onClick = { playIso(true) })
                DropdownMenuItem(text = { Text(stringResource(AppR.string.iso_play_dvd)) }, onClick = { playIso(false) })
                if (actions.kind != BrowseOverflowKind.Video) {
                    fun externalIso(copyUrl: Boolean) {
                        expanded = false
                        scope.launch {
                            try {
                                OpenFileExternally.externalDisc(context, source, requireNotNull(source.discPlaylist()), copyUrl)
                            } catch (_: Exception) {
                                ensureActive()
                                Toast.makeText(context, AppR.string.video_disc_error, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    DropdownMenuItem(text = { Text(stringResource(R.string.browse_external_player)) }, onClick = { externalIso(false) })
                    DropdownMenuItem(text = { Text(stringResource(R.string.browse_copy_url)) }, onClick = { externalIso(true) })
                }
            }
            for ((label, open) in actions.relatedFolders) {
                DropdownMenuItem(text = { Text(stringResource(label)) }, onClick = { run(open) })
            }
            actions.onPreviewTracks?.let { preview ->
                DropdownMenuItem(
                    text = { Text(stringResource(AppR.string.music_view_tracks)) },
                    onClick = { run(preview) },
                )
            }
            if (actions.onAddAlbum != null) {
                if (iso == null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.browse_play)) },
                        onClick = { run(actions.onPlay) },
                    )
                }
                DropdownMenuItem(
                    text = { Text(stringResource(AppR.string.music_add_album)) },
                    onClick = { run(actions.onAddAlbum) },
                )
                if (actions.onAddTrack != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(AppR.string.music_add_track)) },
                        onClick = { run(actions.onAddTrack) },
                    )
                }
                actions.playlistSource?.let { source ->
                    PlaylistMenuItems(source) { expanded = false }
                }
                actions.onFavorite?.let { add ->
                    DropdownMenuItem(text = { Text(stringResource(R.string.add_to_favourites)) }, onClick = { run(add) })
                }
                actions.onToggleLibraryTab?.let { toggle ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(
                                    if (actions.pinnedAsLibraryTab) {
                                        R.string.explorer_remove_library_tab
                                    } else {
                                        R.string.explorer_add_library_tab
                                    },
                                ),
                            )
                        },
                        onClick = { run(toggle) },
                    )
                }
                if (actions.onOpenFolder != null) openFolderItem()
                if (actions.musicOnly) return@DropdownMenu
                HorizontalDivider()
            }
            if (actions.selectKey != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.browse_select)) },
                    onClick = {
                        expanded = false
                        FolderSelectHost.current?.enter(actions.toPick())
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.browse_select_all)) },
                    onClick = {
                        expanded = false
                        FolderSelectHost.current?.selectAllListed()
                    },
                )
            }
            when (actions.kind) {
                BrowseOverflowKind.Gallery -> {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.read)) },
                        onClick = { run(actions.onRead) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.browse_menu_photo_grid)) },
                        onClick = { run(actions.onPhotoGrid) },
                    )
                    HorizontalDivider()
                }
                BrowseOverflowKind.Video -> {
                    if (iso == null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.browse_play)) },
                            onClick = { run(actions.onPlay) },
                        )
                    }
                    if (!actions.serverItem || actions.onExternalPlayer != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.browse_external_player)) },
                            onClick = { run(actions.onExternalPlayer) },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.browse_copy_url)) },
                        onClick = { run(actions.onCopyUrl) },
                    )
                    HorizontalDivider()
                }
                BrowseOverflowKind.Webpage -> {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.browse_open_in_browser)) },
                        onClick = { run(actions.onOpenInBrowser) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.browse_open_in_incognito)) },
                        onClick = { run(actions.onOpenIncognito) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.browse_pdf_reader)) },
                        onClick = { run(actions.onPlay) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.browse_copy_url)) },
                        onClick = { run(actions.onCopyUrl) },
                    )
                    HorizontalDivider()
                }
                BrowseOverflowKind.Pdf -> {
                    // Gallery PDFs keep Image reader. Demoted generic PDFs omit [onRead]
                    // so the image reader is blocked (text PDF → built-in PDF reader).
                    if (actions.onRead != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.browse_image_reader)) },
                            onClick = { run(actions.onRead) },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.browse_pdf_reader)) },
                        onClick = { run(actions.onPlay) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.browse_external_reader)) },
                        onClick = { run(actions.onExternalPlayer) },
                    )
                    HorizontalDivider()
                }
                BrowseOverflowKind.Common -> Unit
            }
            if (actions.onFavorite != null && actions.onAddAlbum == null) {
                DropdownMenuItem(
                    text = {
                        Text(
                            stringResource(
                                if (actions.favorited) {
                                    R.string.remove_from_favourites
                                } else {
                                    R.string.add_to_favourites
                                },
                            ),
                        )
                    },
                    onClick = { run(actions.onFavorite) },
                )
            }
            if (actions.onToggleLibraryTab != null && actions.onAddAlbum == null) {
                DropdownMenuItem(
                    text = {
                        Text(
                            stringResource(
                                if (actions.pinnedAsLibraryTab) {
                                    R.string.explorer_remove_library_tab
                                } else {
                                    R.string.explorer_add_library_tab
                                },
                            ),
                        )
                    },
                    onClick = { run(actions.onToggleLibraryTab) },
                )
            }
            if (actions.onToggleHide != null) {
                DropdownMenuItem(
                    text = {
                        Text(
                            stringResource(
                                if (resolvedManualHidden) {
                                    R.string.browse_unhide
                                } else {
                                    R.string.browse_hide
                                },
                            ),
                        )
                    },
                    onClick = { run(actions.onToggleHide) },
                )
            }
            actions.historyFolderTarget?.let { HideFromHistoryMenuItem(it) }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.action_save_to)) },
                onClick = {
                    val source = actions.uploadSource
                    if (source == null) {
                        run(actions.onSaveAs)
                    } else {
                        expanded = false
                        UploadTransfers.prepare(
                            source,
                            actions.selectTitle ?: source.path.substringAfterLast('/'),
                            actions.selectFolder,
                            actions.listLine?.sizeBytes ?: 0L,
                            actions.listLine?.lastModifiedMs ?: 0L,
                            saving = true,
                        )?.let(saveTransfer)
                    }
                },
            )
            if (actions.uploadSource != null || actions.resolveUpload != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.transfer_upload_action)) },
                    onClick = { beginUpload(saveQuick = false) },
                )
            }
            if (!actions.serverItem && enableFileDeletion && removalSource?.let {
                    com.hippo.ehviewer.library.canRemoveItem(it, removalAction)
                } == true
            ) {
                DropdownMenuItem(
                    text = { Text(stringResource(if (removalAction == FileRemovalAction.Trash) R.string.action_trash else R.string.delete)) },
                    onClick = {
                        expanded = false
                        removalSource.let { source ->
                            scope.launch {
                                val files = collectTransferFilesForAction(
                                    listOf(
                                        com.hippo.ehviewer.library.TransferFile(
                                            source,
                                            actions.selectTitle ?: source.path.substringAfterLast('/'),
                                            actions.selectFolder,
                                            actions.listLine?.sizeBytes ?: -1L,
                                            actions.listLine?.lastModifiedMs ?: 0L,
                                            galleryImageNames = actions.galleryImageNames,
                                        ) to galleryRemoval,
                                    ),
                                    snackbar,
                                    context,
                                    if (removalAction == FileRemovalAction.Trash) GalleryFileAction.Trash else GalleryFileAction.Delete,
                                ) ?: return@launch
                                confirmDelete(files)
                            }
                        }
                    },
                )
            }
            if (removalSource?.let { com.hippo.ehviewer.library.canRestore(it) } == true) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.action_restore_from_trash)) },
                    onClick = {
                        expanded = false
                        val source = requireNotNull(removalSource)
                        UploadTransfers.delete(
                            listOf(uploadRoot(source, actions.selectTitle ?: source.path.substringAfterLast('/'), actions.selectFolder, -1L, 0L)),
                            FileRemovalAction.Restore,
                        )
                    },
                )
            }
            if (enableFileDeletion && actions.selectFolder && removalSource?.let { com.hippo.ehviewer.library.canRemove(it, FileRemovalAction.EmptyTrash) } == true) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.action_empty_trash)) },
                    onClick = {
                        expanded = false
                        confirmEmptyTrash(
                            listOf(
                                com.hippo.ehviewer.library.TransferFile(
                                    requireNotNull(removalSource),
                                    actions.selectTitle ?: ".trash",
                                    true,
                                    -1L,
                                    0L,
                                ),
                            ),
                        )
                    },
                )
            }
            if (canConvert) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.convert_to)) },
                    onClick = { convertMenu = true },
                )
            }
            if (actions.onOpenInNewTab != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.browse_open_in_new_tab)) },
                    onClick = { run(actions.onOpenInNewTab) },
                )
            }
            actions.onSaveMusicFolder?.let { save ->
                DropdownMenuItem(text = { Text(stringResource(AppR.string.music_as_playlist)) }, onClick = { run { save(false) } })
                DropdownMenuItem(text = { Text(stringResource(AppR.string.music_as_artist)) }, onClick = { run { save(true) } })
            }
            if (actions.onSaveToPaths != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.browse_save_to_paths)) },
                    onClick = { run(actions.onSaveToPaths) },
                )
            }
            if (!actions.serverItem && (actions.uploadSource != null || actions.resolveUpload != null)) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.browse_save_to_upload)) },
                    onClick = { beginUpload(saveQuick = true) },
                )
            }
            if (actions.onShare != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.share)) },
                    onClick = { run(actions.onShare) },
                )
            }
            if (actions.onShareViaHttp != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.browse_share_via_http)) },
                    onClick = { run(actions.onShareViaHttp) },
                )
            }
            if (actions.onAddAlbum == null) openFolderItem()
            val shortcut = actions.shortcut
            if (shortcut != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.browse_create_shortcut)) },
                    onClick = {
                        expanded = false
                        if (!FolderHomeShortcut.request(context, shortcut)) {
                            Toast.makeText(context, shortcutUnsupported, Toast.LENGTH_SHORT).show()
                        }
                    },
                )
            }
            val file = actions.uploadSource
            val name = actions.selectTitle
            if (!actions.selectFolder && file != null && name != null && canOpenAsText(name)) {
                DropdownMenuItem(
                    text = { Text(stringResource(AppR.string.open_as_text_file)) },
                    onClick = {
                        expanded = false
                        actions.recordOpen?.invoke()
                        scope.launch {
                            try {
                                OpenFileExternally.openAsText(context, file, name)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                logcat("OpenAsText", e)
                                snackbar.showSnackbar(context.getString(R.string.history_unavailable))
                            }
                        }
                    },
                )
            }
            if (actions.onOpenWith != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.open_in_other_app)) },
                    onClick = { run(actions.onOpenWith) },
                )
            }
        }
    }
}
