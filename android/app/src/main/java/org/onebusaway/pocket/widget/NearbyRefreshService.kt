package org.onebusaway.pocket.widget

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.onebusaway.pocket.R

/** One foreground session for overlapping, user-initiated Nearby refreshes. */
class NearbyRefreshService : Service() {
    private val scope = MainScope()
    private var pending = 0
    private var latestStart = 0

    override fun onBind(intent: Intent?) = null

    private fun promote(): Boolean {
        val channel = NotificationChannel(
            "nearby-widget", getString(R.string.widget_nearby_stops), NotificationManager.IMPORTANCE_LOW,
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val notification = Notification.Builder(this, channel.id)
            .setSmallIcon(R.drawable.ic_widget_bus)
            .setContentTitle(getString(R.string.widget_nearby_refreshing))
            .setOngoing(true)
            .build()
        return try {
            startForeground(1, notification)
            true
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalStateException) {
            false
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStart = startId
        val id = intent?.getIntExtra(WidgetRefresh.WIDGET_ID, -1) ?: -1
        if (!promote()) {
            // Android rechecks while-in-use access when promoting the service.
            WidgetRefresh.enqueueWorker(this, id)
            if (pending == 0) stopSelf(startId)
            return START_NOT_STICKY
        }

        pending++
        scope.launch {
            try {
                val widget = findWidget(applicationContext, id) ?: return@launch
                WidgetRefresh.sync(applicationContext, id, widget) { WidgetLocation.find(applicationContext) }
            } finally {
                if (--pending == 0) stopSelf(latestStart)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
