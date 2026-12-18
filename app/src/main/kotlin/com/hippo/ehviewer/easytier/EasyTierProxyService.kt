package com.hippo.ehviewer.easytier

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.IBinder
import com.ehviewer.core.i18n.R
import com.hippo.ehviewer.ui.MainActivity

class EasyTierProxyService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop" || !EasyTierProxy.active) {
            if (EasyTierProxy.active) EasyTierRuntime.stop()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val channel = "easytier_proxy"
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel, "EasyTier", NotificationManager.IMPORTANCE_LOW),
        )
        val stop = PendingIntent.getService(this, 0, Intent(this, javaClass).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, channel)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle("EasyTier")
            .setContentText(getString(R.string.easytier_proxy_mode))
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.easytier_stop), stop).build())
            .build()
        startForeground(31472, notification)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (EasyTierProxy.active) EasyTierRuntime.stop()
        super.onDestroy()
    }
}
