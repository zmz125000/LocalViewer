package com.hippo.ehviewer.ui.reader

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.platform.LocalResources
import com.ehviewer.core.i18n.R
import com.ehviewer.core.ui.util.thenIf
import kotlinx.coroutines.delay

@Stable
enum class KeepScreenOnMode(
    val prefValue: Int,
    val minutes: Int?,
) {
    OFF(0, null),
    ON(-1, null),
    MIN_1(1, 1),
    MIN_5(5, 5),
    MIN_10(10, 10),
    MIN_20(20, 20),
    MIN_30(30, 30),
    HOUR_1(60, 60),
    HOUR_2(120, 120),
    HOUR_5(300, 300),
    HOUR_8(480, 480),
    HOUR_12(720, 720),
    HOUR_24(1440, 1440),
    ;

    val timeoutMs: Long?
        get() = minutes?.let { it * 60_000L }

    companion object {
        fun fromPreference(value: Int): KeepScreenOnMode = entries.find { it.prefValue == value } ?: MIN_10
    }
}

@Composable
fun KeepScreenOnMode.displayLabel(): String = displayLabel(LocalResources.current)

fun KeepScreenOnMode.displayLabel(resources: Resources): String = when (this) {
    KeepScreenOnMode.OFF -> resources.getString(R.string.pref_keep_screen_on_off)
    KeepScreenOnMode.ON -> resources.getString(R.string.pref_keep_screen_on_on)
    else -> {
        val mins = minutes ?: 0
        if (mins >= 60 && mins % 60 == 0) {
            resources.getString(R.string.pref_keep_screen_on_hours, mins / 60)
        } else {
            resources.getString(R.string.pref_keep_screen_on_minutes, mins)
        }
    }
}

fun Modifier.readerKeepScreenOn(
    mode: KeepScreenOnMode,
    forceOn: Boolean = false,
): Modifier = composed {
    if (forceOn || mode == KeepScreenOnMode.ON) {
        return@composed keepScreenOn()
    }
    val timeoutMs = mode.timeoutMs ?: return@composed this
    var interactionTick by remember(mode) { mutableIntStateOf(0) }
    var active by remember(mode) { mutableStateOf(true) }
    LaunchedEffect(mode, interactionTick) {
        active = true
        delay(timeoutMs)
        active = false
    }
    this
        .onPreviewKeyEvent {
            interactionTick++
            false
        }
        .pointerInput(mode) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.type == PointerEventType.Press) {
                        interactionTick++
                    }
                }
            }
        }
        .thenIf(active) { keepScreenOn() }
}
