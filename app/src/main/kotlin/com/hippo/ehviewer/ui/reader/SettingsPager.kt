package com.hippo.ehviewer.ui.reader

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.ehviewer.core.i18n.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.gallery.NoRawLoaded
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

private val tabs = intArrayOf(
    R.string.pref_category_reading_mode,
    R.string.pref_category_general,
    R.string.custom_filter,
)

@Composable
fun SettingsPager(
    isWebtoon: Boolean,
    galleryFolder: com.hippo.ehviewer.library.BrowseFolderId? = null,
    isDocument: Boolean = false,
    rawLoaded: StateFlow<Boolean> = NoRawLoaded,
    showImageScaler: Boolean = true,
    isPdfReader: Boolean = false,
    supportsSlideshow: Boolean = true,
    supportsPageTransitions: Boolean = true,
    supportsScreenWidget: Boolean = true,
    showGrayscaleDithering: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val showCameraRaw by rawLoaded.collectAsState()
    val initialPage = Settings.readerSettingsTab.value.coerceIn(0, tabs.lastIndex)
    val pagerState = rememberPagerState(initialPage = initialPage) { tabs.size }
    LaunchedEffect(Unit) {
        snapshotFlow { pagerState.currentPage }.collect { page ->
            Settings.readerSettingsTab.value = page
        }
    }
    val scope = rememberCoroutineScope()
    Column(modifier) {
        PrimaryTabRow(
            selectedTabIndex = pagerState.currentPage,
            containerColor = BottomSheetDefaults.ContainerColor,
        ) {
            tabs.forEachIndexed { index, res ->
                Tab(
                    selected = pagerState.currentPage == index,
                    onClick = { scope.launch { pagerState.animateScrollToPage(index) } },
                    text = { Text(text = stringResource(id = res)) },
                    unselectedContentColor = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        HorizontalPager(
            modifier = Modifier.fillMaxSize().weight(1f),
            state = pagerState,
            verticalAlignment = Alignment.Top,
            overscrollEffect = null,
        ) { page ->
            ProvideTextStyle(value = MaterialTheme.typography.labelLarge) {
                when (page) {
                    0 -> ReaderModeSetting(isWebtoon, isDocument, supportsSlideshow, supportsPageTransitions, supportsScreenWidget)
                    1 -> ReaderGeneralSetting(galleryFolder, isDocument, isPdfReader)
                    2 -> ColorFilterSetting(showImageScaler, showCameraRaw, showGrayscaleDithering)
                }
            }
        }
    }
}
