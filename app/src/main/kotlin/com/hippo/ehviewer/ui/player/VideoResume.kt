package com.hippo.ehviewer.ui.player

import android.content.Context
import com.ehviewer.core.i18n.R
import com.hippo.ehviewer.Settings

internal val videoDurationMinutes = listOf(1, 2, 5, 10, 20, 30)

// Keep the existing Auto/On/Off preference IDs. Duration thresholds are stored in seconds.
internal fun Context.videoResumeOptions(): Map<Int, String> = buildMap {
    put(Settings.MEDIA3_RESUME_AUTO, getString(R.string.settings_media3_playback_resume_auto))
    put(Settings.MEDIA3_RESUME_ON, getString(R.string.settings_media3_playback_resume_on))
    put(Settings.MEDIA3_RESUME_OFF, getString(R.string.settings_media3_playback_resume_off))
    for (minutes in videoDurationMinutes) {
        put(minutes * 60, getString(R.string.pref_keep_screen_on_minutes, minutes))
    }
}

internal fun shouldResumeVideo(mode: Int, durationMs: Long): Boolean = when (mode) {
    Settings.MEDIA3_RESUME_AUTO -> durationMs > 3 * 60_000L
    Settings.MEDIA3_RESUME_ON -> durationMs > 0L
    Settings.MEDIA3_RESUME_OFF -> false
    else -> mode >= 60 && durationMs >= mode * 1_000L
}
