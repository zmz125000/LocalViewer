package eu.kanade.tachiyomi.ui.reader

import android.content.res.Configuration
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.ViewColumn
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.FlexibleBottomAppBar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ehviewer.core.i18n.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.collectAsState
import eu.kanade.tachiyomi.ui.reader.setting.AutoRotateMode
import eu.kanade.tachiyomi.ui.reader.setting.DecodeSizeType
import eu.kanade.tachiyomi.ui.reader.setting.LandscapeCoverCycle
import eu.kanade.tachiyomi.ui.reader.setting.PreferenceType
import eu.kanade.tachiyomi.ui.reader.setting.ReadingModeQuickSwitch
import eu.kanade.tachiyomi.ui.reader.setting.ReadingModeType
import eu.kanade.tachiyomi.ui.reader.setting.ScaleFitCycle

@Composable
fun BottomReaderBar(
    onClickSettings: () -> Unit,
    containerColor: Color,
    onClickPhotoGrid: (() -> Unit)? = null,
    showScaleFitCycle: Boolean = false,
    /** Single-page landscape with dual-page on: extra cover cycle. */
    showLandscapeCover: Boolean = false,
    /** PDF reader: chapter list instead of auto-rotate. */
    onClickContents: (() -> Unit)? = null,
) = FlexibleBottomAppBar(
    containerColor = containerColor,
    contentPadding = PaddingValues.Zero,
    horizontalArrangement = Arrangement.SpaceEvenly,
) {
    // 1. Reading mode
    val rawReadingMode by Settings.readingMode.collectAsState { ReadingModeType.fromPreference(it) }
    val readingMode = if (onClickContents != null) {
        ReadingModeType.fromPdfPreference(rawReadingMode.prefValue)
    } else {
        rawReadingMode
    }
    val quickSwitch by Settings.readingModeQuickSwitch.collectAsState {
        ReadingModeQuickSwitch.fromPreference(it)
    }
    val previousPref by Settings.previousReadingMode.collectAsState()
    val previousMode = ReadingModeType.entries.find {
        it.prefValue == previousPref && it != rawReadingMode
    }
    val tapTarget = quickSwitch.resolveTapTarget(rawReadingMode, previousMode)
    val openMenuOnLongClick = quickSwitch != ReadingModeQuickSwitch.MENU
    DropdownIconButton(
        label = stringResource(R.string.viewer),
        menuItems = ReadingModeType.entries,
        selectedItem = readingMode,
        onSelectedItemChange = { Settings.selectReadingMode(it.prefValue) },
        minMenuWidth = 192.dp,
        onClickOverride = if (openMenuOnLongClick && tapTarget != null) {
            { Settings.selectReadingMode(tapTarget.prefValue) }
        } else {
            null
        },
        openMenuOnLongClick = openMenuOnLongClick,
        onLongClick = if (!openMenuOnLongClick) {
            previousMode?.let { mode -> { Settings.selectReadingMode(mode.prefValue) } }
        } else {
            null
        },
    )
    if (onClickContents != null) {
        ActionButton(
            onClick = onClickContents,
            imageVector = Icons.AutoMirrored.Outlined.MenuBook,
            contentDescription = stringResource(R.string.pdf_reader_contents),
        )
    } else {
        val generalAutoRotate by Settings.autoRotateMode.collectAsState { AutoRotateMode.fromPreference(it) }
        val slideshowAutoRotate by Settings.slideshowAutoRotateOverride.collectAsState()
        val slideshow = readingMode == ReadingModeType.SLIDESHOW
        val autoRotate = if (slideshow && slideshowAutoRotate >= 0) {
            AutoRotateMode.fromPreference(slideshowAutoRotate)
        } else {
            generalAutoRotate
        }
        ActionButton(
            onClick = {
                val modes = AutoRotateMode.entries
                val next = modes[(modes.indexOf(autoRotate) + 1) % modes.size]
                if (slideshow) {
                    Settings.slideshowAutoRotateOverride.value = next.prefValue
                } else {
                    Settings.autoRotateMode.value = next.prefValue
                }
            },
            imageVector = autoRotate.icon,
            contentDescription = stringResource(autoRotate.stringRes),
        )
    }
    // 3. Fit screen / fill screen — single page and dual no-gap
    if (showScaleFitCycle) {
        val scale by Settings.imageScaleType.collectAsState()
        val autoScroll by Settings.slideshowAutoScroll.collectAsState()
        val fillScreen by Settings.slideshowFillScreen.collectAsState()
        val slideshow = readingMode == ReadingModeType.SLIDESHOW && onClickContents == null
        val scaleFit = if (slideshow) {
            if (autoScroll || fillScreen) ScaleFitCycle.FILL_SCREEN else ScaleFitCycle.FIT_SCREEN
        } else {
            ScaleFitCycle.fromPreference(scale)
        }
        ActionButton(
            onClick = {
                if (slideshow) {
                    val enable = scaleFit != ScaleFitCycle.FILL_SCREEN
                    Settings.slideshowFillScreen.value = enable
                    Settings.slideshowAutoScroll.value = enable
                } else {
                    Settings.imageScaleType.value = ScaleFitCycle.next(scaleFit.prefValue).prefValue
                }
            },
            imageVector = scaleFit.icon,
            contentDescription = stringResource(scaleFit.stringRes),
        )
    }
    // Dual pages: landscape only. Portrait keeps the preference but never shows two pages.
    if (LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE &&
        readingMode != ReadingModeType.HORIZONTAL_STRIP
    ) {
        if (ReadingModeType.isWebtoon(readingMode)) {
            val webtoonModePref = if (onClickContents != null) Settings.pdfWebtoonLandscapeMode else Settings.webtoonLandscapeMode
            key(webtoonModePref) {
                val webtoonMode by webtoonModePref.collectAsState()
                ActionButton(
                    onClick = { webtoonModePref.value = (webtoonMode + 1) % 3 },
                    imageVector = Icons.Outlined.ViewColumn,
                    contentDescription = stringResource(R.string.pref_dual_page_landscape),
                )
            }
        } else {
            val slideshowOverride = readingMode == ReadingModeType.SLIDESHOW && onClickContents == null
            val dualPagePref = if (slideshowOverride) Settings.slideshowDualPages else Settings.dualPageLandscape
            key(dualPagePref) {
                val dualPage by dualPagePref.collectAsState()
                ActionButton(
                    onClick = { dualPagePref.value = !dualPage },
                    imageVector = Icons.Outlined.ViewColumn,
                    contentDescription = stringResource(R.string.pref_dual_page_landscape),
                )
            }
        }
    }
    if (showLandscapeCover) {
        val cover by Settings.landscapeCover.collectAsState { LandscapeCoverCycle.fromPreference(it) }
        ActionButton(
            onClick = { Settings.landscapeCover.value = LandscapeCoverCycle.next(cover.prefValue).prefValue },
            imageVector = cover.icon,
            contentDescription = stringResource(R.string.pref_landscape_cover) + " " + stringResource(cover.stringRes),
        )
    }
    // 4. Photo grid (folder / ZIP / PDF) or decode size
    if (onClickPhotoGrid != null) {
        ActionButton(
            onClick = onClickPhotoGrid,
            imageVector = Icons.Default.GridView,
            contentDescription = stringResource(R.string.browse_menu_photo_grid),
        )
    } else {
        val hiResOptimize by Settings.readerHiResOptimize.collectAsState()
        val decodeSize by Settings.readerDecodeSize.collectAsState { DecodeSizeType.fromPreference(it) }
        if (!hiResOptimize) {
            DropdownIconButton(
                label = stringResource(R.string.pref_decode_size),
                menuItems = DecodeSizeType.entries,
                selectedItem = decodeSize,
                onSelectedItemChange = {
                    Settings.readerDecodeSize.value = it.prefValue
                },
                minMenuWidth = 160.dp,
            )
        }
    }
    // 5. Settings
    ActionButton(
        onClick = onClickSettings,
        imageVector = Icons.Outlined.Settings,
        contentDescription = stringResource(R.string.action_settings),
    )
}

@Composable
private fun DropdownIconButton(
    label: String,
    menuItems: List<PreferenceType>,
    selectedItem: PreferenceType,
    onSelectedItemChange: (PreferenceType) -> Unit,
    modifier: Modifier = Modifier,
    minMenuWidth: Dp = Dp.Unspecified,
    onClickOverride: (() -> Unit)? = null,
    openMenuOnLongClick: Boolean = false,
    onLongClick: (() -> Unit)? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    val useCombinedClickable = onClickOverride != null || openMenuOnLongClick || onLongClick != null
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        modifier = modifier,
    ) {
        if (!useCombinedClickable) {
            ActionButton(
                onClick = {},
                imageVector = selectedItem.icon,
                contentDescription = label,
                modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
            )
        } else {
            Box(
                modifier = Modifier
                    .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = false)
                    .minimumInteractiveComponentSize()
                    .size(IconButtonDefaults.mediumContainerSize(IconButtonDefaults.IconButtonWidthOption.Wide))
                    .clip(IconButtonDefaults.mediumRoundShape)
                    .combinedClickable(
                        role = Role.Button,
                        onClick = {
                            if (onClickOverride != null) {
                                onClickOverride()
                            } else {
                                expanded = true
                            }
                        },
                        onLongClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            if (openMenuOnLongClick) {
                                expanded = true
                            } else {
                                onLongClick?.invoke()
                            }
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = selectedItem.icon,
                    contentDescription = label,
                    modifier = Modifier.size(IconButtonDefaults.mediumIconSize),
                )
            }
        }
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.widthIn(min = minMenuWidth),
            matchAnchorWidth = false,
        ) {
            menuItems.forEach {
                DropdownMenuItem(
                    text = { Text(stringResource(it.stringRes)) },
                    onClick = {
                        expanded = false
                        onSelectedItemChange(it)
                    },
                    leadingIcon = {
                        if (selectedItem == it) {
                            Icon(imageVector = Icons.Default.Check, contentDescription = null)
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun ActionButton(
    onClick: () -> Unit,
    imageVector: ImageVector,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    IconButton(
        onClick = onClick,
        modifier = modifier.size(IconButtonDefaults.mediumContainerSize(IconButtonDefaults.IconButtonWidthOption.Wide)),
        shapes = IconButtonDefaults.shapes(IconButtonDefaults.mediumRoundShape, IconButtonDefaults.mediumPressedShape),
    ) {
        Icon(
            imageVector = imageVector,
            contentDescription = contentDescription,
            modifier = Modifier.size(IconButtonDefaults.mediumIconSize),
        )
    }
}
