package com.hippo.ehviewer.ui

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Binder
import com.hippo.ehviewer.R

/** Bound only while the video activity needs playback to survive screen lock. */
class ScreenOffPlaybackService : Service() {
    override fun onBind(intent: Intent): Binder {
        val channel = "video_screen_off"
        val title = getString(R.string.video_screen_off)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel, title, NotificationManager.IMPORTANCE_LOW),
        )
        val notification = Notification.Builder(this, channel)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(applicationInfo.loadLabel(packageManager))
            .setContentText(title)
            .setOngoing(true)
            .build()
        try {
            startForeground(4731, notification)
        } catch (e: IllegalStateException) {
            // The activity may have stopped between binding and foreground promotion.
            android.util.Log.w("VideoPlayer", "Screen-off playback service unavailable", e)
        }
        return Binder()
    }
}
