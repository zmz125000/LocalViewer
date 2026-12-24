package com.hippo.ehviewer.ui.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.integerArrayResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ehviewer.core.i18n.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.asMutableState
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.image.hdr.NetworkCacheCompression
import com.hippo.ehviewer.image.hdr.ReaderToneMapper
import com.hippo.ehviewer.library.ReaderGalleryPlaylist
import com.hippo.ehviewer.library.ReaderGallerySortMode
import com.hippo.ehviewer.ui.confirmMenuReset
import com.hippo.ehviewer.ui.settings.Preference

@Composable
fun ReaderGeneralSetting(
    galleryFolder: com.hippo.ehviewer.library.BrowseFolderId? = null,
    isDocument: Boolean = false,
    isPdfReader: Boolean = false,
) = Column(modifier = Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding()) {
    SpinnerChoice(
        title = stringResource(id = R.string.pref_reader_theme),
        entries = stringArrayResource(id = com.hippo.ehviewer.R.array.reader_themes),
        values = integerArrayResource(id = com.hippo.ehviewer.R.array.reader_themes_values).toList(),
        field = if (isDocument) Settings.ebookTheme.asMutableState() else Settings.readerTheme.asMutableState(),
    )
    if (isPdfReader) {
        SwitchChoice(
            title = stringResource(com.hippo.ehviewer.R.string.pdf_file_open_toast),
            field = Settings.pdfFileOpenToast.asMutableState(),
        )
    }
    val hdrDisplay = Settings.readerHdrDisplay.asMutableState()
    val toneMapper = Settings.readerHdrToneMapper.asMutableState()
    SpinnerChoice(
        title = stringResource(R.string.pref_reader_hdr_tone_mapping),
        entries = stringArrayResource(com.hippo.ehviewer.R.array.reader_tone_mapper_entries),
        values = ReaderToneMapper.entries.indices.toList(),
        field = toneMapper,
    )
    if (isDocument) {
        SwitchChoice(
            title = stringResource(id = R.string.pref_ebook_show_pictures),
            field = Settings.ebookShowPictures.asMutableState(),
        )
    }
    SwitchChoice(
        title = stringResource(id = R.string.pref_reader_hdr_display),
        field = hdrDisplay,
    )
    AnimatedVisibility(visible = hdrDisplay.value) {
        SwitchChoice(
            title = stringResource(id = R.string.pref_reader_oppo_proxdr),
            field = Settings.readerOppoProxdr.asMutableState(),
        )
    }
    val advancedColor = Settings.readerAdvancedColor.asMutableState()
    SwitchChoice(
        title = stringResource(id = R.string.pref_reader_advanced_color),
        field = advancedColor,
    )
    SwitchChoice(
        title = stringResource(id = R.string.pref_reader_camera_raw),
        field = Settings.readerCameraRaw.asMutableState(),
    )
    val disableNetworkCache = Settings.disableReaderNetworkCache.asMutableState()
    val allowNetworkCacheArchives = Settings.readerAllowNetworkCacheArchives.asMutableState()
    val allowNetworkCacheCloud = Settings.readerAllowNetworkCacheCloud.asMutableState()
    val networkCacheCompression = Settings.readerNetworkCacheCompression.asMutableState()
    SwitchChoice(
        title = stringResource(id = R.string.settings_advanced_disable_reader_network_cache),
        field = disableNetworkCache,
    )
    AnimatedVisibility(visible = disableNetworkCache.value) {
        Column {
            SwitchChoice(
                title = stringResource(id = R.string.settings_reader_allow_network_cache_raw),
                field = Settings.readerAllowNetworkCacheRaw.asMutableState(),
            )
            SwitchChoice(
                title = stringResource(id = R.string.settings_reader_allow_network_cache_archives),
                field = allowNetworkCacheArchives,
            )
            SwitchChoice(
                title = stringResource(id = R.string.settings_reader_allow_network_cache_cloud),
                field = allowNetworkCacheCloud,
            )
        }
    }
    AnimatedVisibility(visible = !disableNetworkCache.value || allowNetworkCacheArchives.value || allowNetworkCacheCloud.value) {
        Column {
            SpinnerChoice(
                title = stringResource(id = R.string.settings_reader_network_cache_compression),
                entries = stringArrayResource(id = com.hippo.ehviewer.R.array.reader_network_cache_compression_entries),
                values = integerArrayResource(id = com.hippo.ehviewer.R.array.reader_network_cache_compression_values).toList(),
                field = networkCacheCompression,
            )
            AnimatedVisibility(visible = networkCacheCompression.value != NetworkCacheCompression.Original.value) {
                SwitchChoice(
                    title = stringResource(id = R.string.settings_reader_network_cache_compress_lossy),
                    field = Settings.readerNetworkCacheCompressLossy.asMutableState(),
                )
            }
        }
    }
    SwitchChoice(
        title = stringResource(id = R.string.pref_reader_lib_direct_bitmap),
        summary = stringResource(id = R.string.pref_reader_lib_direct_bitmap_summary),
        field = Settings.readerLibDirectBitmap.asMutableState(),
    )
    val cropBorder by Settings.cropBorder.collectAsState()
    val readerHardwareBitmap = Settings.readerHardwareBitmap.asMutableState()
    SwitchChoice(
        title = stringResource(id = R.string.pref_reader_hardware_bitmap),
        summary = stringResource(id = R.string.pref_reader_hardware_bitmap_summary),
        checked = !cropBorder && readerHardwareBitmap.value,
        onCheckedChange = { readerHardwareBitmap.value = it },
        enabled = !cropBorder,
    )
    val hiResOptimize = Settings.readerHiResOptimize.asMutableState()
    SwitchChoice(
        title = stringResource(id = R.string.pref_reader_hi_res_optimize),
        summary = stringResource(id = R.string.pref_reader_hi_res_optimize_summary),
        field = hiResOptimize,
    )
    val comicRendering = Settings.readerComicRendering.asMutableState()
    AnimatedVisibility(visible = hiResOptimize.value) {
        SwitchChoice(
            title = stringResource(id = R.string.pref_reader_comic_rendering),
            summary = stringResource(id = R.string.pref_reader_comic_rendering_summary),
            field = comicRendering,
        )
    }
    AnimatedVisibility(visible = !hiResOptimize.value) {
        SpinnerChoice(
            title = stringResource(id = R.string.pref_decode_size),
            entries = arrayOf(
                stringResource(id = R.string.pref_decode_size_1_5x),
                stringResource(id = R.string.pref_decode_size_2x),
                stringResource(id = R.string.pref_decode_size_2_5x),
                stringResource(id = R.string.pref_decode_size_3x),
                stringResource(id = R.string.pref_decode_size_origin),
            ),
            values = ReaderToneMapper.entries.indices.toList(),
            field = Settings.readerDecodeSize.asMutableState(),
        )
    }
    val softwareDownscale = Settings.readerHiResSoftwareDownscale.asMutableState()
    AnimatedVisibility(visible = hiResOptimize.value && !comicRendering.value) {
        SwitchChoice(
            title = stringResource(id = R.string.pref_reader_hi_res_software_downscale),
            summary = stringResource(id = R.string.pref_reader_hi_res_software_downscale_summary),
            field = softwareDownscale,
        )
    }
    AnimatedVisibility(visible = comicRendering.value || !hiResOptimize.value || softwareDownscale.value) {
        DecodeScalerChoice()
    }
    if (isPdfReader) {
        SwitchChoice(
            title = stringResource(id = R.string.pref_pdf_direct_image),
            summary = stringResource(id = R.string.pref_pdf_direct_image_summary),
            field = Settings.pdfDirectImage.asMutableState(),
        )
        SwitchChoice(
            title = stringResource(id = R.string.pref_comic_ebook_direct_image),
            summary = stringResource(id = R.string.pref_comic_ebook_direct_image_summary),
            field = Settings.comicEbookDirectImage.asMutableState(),
        )
    }
    SwitchChoice(
        title = stringResource(id = R.string.pref_vector_compose_ahead),
        summary = stringResource(id = R.string.pref_vector_compose_ahead_summary),
        field = Settings.vectorComposeAhead.asMutableState(),
    )
    SwitchChoice(
        title = stringResource(id = R.string.pref_reader_photo_grid),
        field = Settings.readerPhotoGrid.asMutableState(),
    )
    SwitchChoice(
        title = stringResource(id = R.string.pref_reader_generate_page_thumb),
        field = Settings.readerGeneratePageThumb.asMutableState(),
    )
    SwitchChoice(
        title = stringResource(com.hippo.ehviewer.R.string.music_player),
        field = Settings.musicShowInReader.asMutableState(),
    )
    SwitchChoice(
        title = stringResource(id = R.string.pref_show_page_number),
        field = Settings.showPageNumber.asMutableState(),
    )
    SwitchChoice(
        title = stringResource(id = R.string.pref_reader_hide_top_bar),
        field = Settings.readerHideTopBar.asMutableState(),
    )
    SwitchChoice(
        title = stringResource(id = R.string.pref_show_reader_seekbar),
        field = Settings.showReaderSeekbar.asMutableState(),
    )
    SwitchChoice(
        title = stringResource(id = R.string.pref_reader_hide_fab),
        field = Settings.readerHideFab.asMutableState(),
    )
    val doubleTapAction = Settings.readerDoubleTapAction.asMutableState()
    SpinnerChoice(
        title = stringResource(R.string.pref_double_tap_actions),
        entries = arrayOf(
            stringResource(R.string.pref_keep_screen_on_off),
            stringResource(R.string.pref_double_tap_exit),
            stringResource(R.string.pref_double_tap_zoom),
            stringResource(R.string.pref_double_tap_gallery),
        ),
        values = listOf(Settings.DOUBLE_TAP_OFF, Settings.DOUBLE_TAP_EXIT, Settings.DOUBLE_TAP_ZOOM, Settings.DOUBLE_TAP_GALLERY),
        field = doubleTapAction,
    )
    AnimatedVisibility(visible = doubleTapAction.value == Settings.DOUBLE_TAP_GALLERY) {
        SwitchChoice(
            title = stringResource(R.string.pref_fast_tap),
            field = Settings.readerFastTap.asMutableState(),
        )
    }
    val fullscreen = Settings.fullscreen.asMutableState()
    SwitchChoice(
        title = stringResource(id = R.string.pref_fullscreen),
        field = fullscreen,
    )
    val view = LocalView.current
    val hasDisplayCutout = remember(view) { view.rootWindowInsets.displayCutout != null }
    if (hasDisplayCutout) {
        AnimatedVisibility(visible = fullscreen.value) {
            SwitchChoice(
                title = stringResource(id = R.string.pref_cutout_short),
                field = Settings.cutoutShort.asMutableState(),
            )
        }
    }
    SwitchChoice(
        title = stringResource(id = R.string.pref_read_with_long_tap),
        field = Settings.readerLongTapAction.asMutableState(),
    )
    if (galleryFolder != null) GallerySortingChoice(galleryFolder)
    GallerySortingChoice()
    SpinnerChoice(
        title = stringResource(id = R.string.pref_two_finger_double_tap),
        entries = TwoFingerDoubleTapAction.entries.map { stringResource(id = it.stringRes) }.toTypedArray(),
        values = TwoFingerDoubleTapAction.entries.map { it.prefValue },
        field = Settings.readerTwoFingerDoubleTap.asMutableState(),
    )
    SpinnerChoice(
        title = stringResource(id = R.string.pref_keep_screen_on),
        entries = KeepScreenOnMode.entries.map { it.displayLabel() }.toTypedArray(),
        values = KeepScreenOnMode.entries.map { it.prefValue },
        field = Settings.keepScreenOnMode.asMutableState(),
    )
    val volumeMode = Settings.readWithVolumeKeysMode.asMutableState()
    SpinnerChoice(
        title = stringResource(id = R.string.settings_read_volume_keys),
        entries = arrayOf(
            stringResource(id = R.string.settings_read_volume_keys_off),
            stringResource(id = R.string.settings_read_volume_keys_turn_pages),
            stringResource(id = R.string.settings_read_volume_keys_change_galleries),
        ),
        values = listOf(
            Settings.READER_VOLUME_KEYS_OFF,
            Settings.READER_VOLUME_KEYS_TURN_PAGES,
            Settings.READER_VOLUME_KEYS_CHANGE_GALLERIES,
        ),
        field = volumeMode,
    )
    AnimatedVisibility(visible = volumeMode.value != Settings.READER_VOLUME_KEYS_OFF) {
        SwitchChoice(
            title = stringResource(id = R.string.settings_read_reverse_volume),
            field = Settings.readWithVolumeKeysInverted.asMutableState(),
        )
    }
    val context = LocalView.current.context
    Preference(
        title = stringResource(com.hippo.ehviewer.R.string.reset_menu_settings),
        onClick = { context.confirmMenuReset { Settings.resetReaderGeneral(isDocument, isPdfReader) } },
    )
}

@Composable
private fun GallerySortingChoice(folder: com.hippo.ehviewer.library.BrowseFolderId? = null) {
    val modeField = Settings.readerGallerySortMode.asMutableState()
    val ascendingField = Settings.readerGallerySortAscending.asMutableState()
    val order = if (folder != null) com.hippo.ehviewer.ui.screen.rememberFolderOrder(folder, gallery = true) else null
    val mode = when (order?.mode) {
        null -> ReaderGallerySortMode.fromPref(modeField.value)
        com.hippo.ehviewer.ui.screen.BrowseSortMode.Date -> ReaderGallerySortMode.DATE
        else -> ReaderGallerySortMode.NAME
    }
    val ascending = order?.ascending ?: ascendingField.value
    var expanded by remember { mutableStateOf(false) }

    val nameLabel = stringResource(id = R.string.library_sort_name)
    val dateLabel = stringResource(id = R.string.library_sort_date)
    val randomLabel = stringResource(id = R.string.pref_slideshow_random)
    val folderListingLabel = stringResource(id = R.string.pref_reader_gallery_sort_folder_listing)

    val selectedLabel = when (mode) {
        ReaderGallerySortMode.NAME -> nameLabel
        ReaderGallerySortMode.DATE -> dateLabel
        ReaderGallerySortMode.RANDOM -> randomLabel
        ReaderGallerySortMode.FOLDER_LISTING -> folderListingLabel
    }

    fun selectSort(target: ReaderGallerySortMode) {
        if (folder != null) {
            val up = if (target == mode) !ascending else target != ReaderGallerySortMode.DATE
            com.hippo.ehviewer.library.BrowseSortPersist.set(folder, (target.prefValue + 1) * if (up) 1 else -1)
        } else if (target.hasDirection) {
            if (mode == target) {
                ascendingField.value = !ascending
            } else {
                modeField.value = target.prefValue
                ascendingField.value = target != ReaderGallerySortMode.DATE
            }
        } else {
            modeField.value = target.prefValue
            if (target == ReaderGallerySortMode.RANDOM) {
                ReaderGalleryPlaylist.reshuffleRandom()
            }
            expanded = false
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clickable { expanded = true }
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(id = if (folder == null) R.string.pref_reader_sibling_sorting else R.string.pref_reader_current_gallery_sorting),
            modifier = Modifier.weight(0.5f),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier.weight(0.5f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = selectedLabel, modifier = Modifier.weight(1f))
            if (mode.hasDirection) {
                Icon(
                    imageVector = if (ascending) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            }
            Icon(
                imageVector = Icons.Default.KeyboardArrowDown,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
            )
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                val options = listOf(
                    ReaderGallerySortMode.NAME to nameLabel,
                    ReaderGallerySortMode.DATE to dateLabel,
                    ReaderGallerySortMode.RANDOM to randomLabel,
                    ReaderGallerySortMode.FOLDER_LISTING to folderListingLabel,
                )
                options.filter { folder == null || it.first.hasDirection }.forEach { (option, label) ->
                    val selected = mode == option
                    DropdownMenuItem(
                        text = { Text(text = label) },
                        onClick = { selectSort(option) },
                        modifier = Modifier.width(192.dp),
                        trailingIcon = {
                            Box(
                                modifier = Modifier.size(24.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (selected) {
                                    Icon(
                                        imageVector = when {
                                            option.hasDirection && ascending -> Icons.Default.ArrowUpward
                                            option.hasDirection -> Icons.Default.ArrowDownward
                                            else -> Icons.Default.Check
                                        },
                                        contentDescription = null,
                                    )
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun DecodeScalerChoice() {
    SpinnerChoice(
        title = stringResource(id = R.string.pref_decode_scaler),
        entries = arrayOf(
            stringResource(id = R.string.pref_image_scaler_default),
            stringResource(id = R.string.pref_image_scaler_nearest),
            stringResource(id = R.string.pref_image_scaler_bilinear),
            stringResource(id = R.string.pref_image_scaler_bspline),
            stringResource(id = R.string.pref_image_scaler_catmull),
            stringResource(id = R.string.pref_image_scaler_mitchell),
            stringResource(id = R.string.pref_image_scaler_lanczos),
        ),
        values = listOf(0, 1, 2, 3, 4, 5, 6),
        field = Settings.readerDecodeScaler.asMutableState(),
    )
}
