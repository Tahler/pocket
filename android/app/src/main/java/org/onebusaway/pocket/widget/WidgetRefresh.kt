package org.onebusaway.pocket.widget

import android.content.Context
import android.content.Intent
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.action.ActionParameters
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import org.onebusaway.pocket.model.WidgetPosition
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentHashMap

object WidgetRefresh {
    internal const val WIDGET_ID = "widget-id"
    private val refreshing = ConcurrentHashMap.newKeySet<Int>()
    internal fun isRefreshing(id: Int) = id in refreshing
    private fun manualName(id: Int) = "stop-widget-manual-$id"

    /** Redraws every widget when app data changes, without querying the feed. */
    fun now(context: Context) {
        WorkManager.getInstance(context)
            .enqueueUniqueWork("stop-widget-now", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<RefreshWorker>().build())
    }

    /** Cancel jobs left by installed versions that fetched automatically. */
    fun cancelPeriodic(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork("stop-widget-periodic")
    }

    internal fun manual(context: Context, id: Int) {
        // Start during the tap: a deferred worker can't use while-in-use location.
        if (WidgetData.isNearby(context, id) && WidgetLocation.isAllowed(context)) {
            val intent = Intent(context, NearbyRefreshService::class.java).putExtra(WIDGET_ID, id)
            try {
                if (context.startForegroundService(intent) != null) return
            } catch (_: IllegalStateException) {
                // Android declined the start. Publish an unavailable result below.
            } catch (_: SecurityException) {
                // Permission may have changed since the tap.
            }
        }
        enqueueWorker(context, id)
    }

    internal fun enqueueWorker(context: Context, id: Int) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            manualName(id), ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<ManualRefreshWorker>().setInputData(workDataOf(WIDGET_ID to id)).build(),
        )
    }

    internal fun cancelManual(context: Context, id: Int) {
        WorkManager.getInstance(context).cancelUniqueWork(manualName(id))
    }

    internal suspend fun sync(
        context: Context, id: Int, glanceId: GlanceId, locate: suspend () -> WidgetPosition? = { null },
    ) {
        if (!refreshing.add(id)) return
        try {
            StopWidget.redraw(context, glanceId)
            WidgetData.sync(context, id, locate)
        } finally {
            refreshing.remove(id)
        }
        StopWidget.redraw(context, glanceId)
    }

    /** One pending redraw per widget, based on the currently displayed snapshot. */
    fun countdown(context: Context, id: Int, next: Instant?) {
        val work = WorkManager.getInstance(context)
        val name = "stop-widget-countdown-$id"
        if (next == null) {
            work.cancelUniqueWork(name)
        } else {
            val delay = Duration.between(Instant.now(), next).toMillis().coerceAtLeast(1)
            work.enqueueUniqueWork(name, ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<CountdownWorker>()
                .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .setInputData(workDataOf(WIDGET_ID to id))
                .build())
        }
    }
}

class RefreshDeparturesAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        WidgetRefresh.manual(context, GlanceAppWidgetManager(context).getAppWidgetId(glanceId))
    }
}

class RefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        GlanceAppWidgetManager(applicationContext).getGlanceIds(StopWidget::class.java).forEach {
            StopWidget.redraw(applicationContext, it)
        }
        return Result.success()
    }
}

class ManualRefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val widget = inputData.getInt(WidgetRefresh.WIDGET_ID, -1)
        val id = findWidget(applicationContext, widget)
        if (id != null) WidgetRefresh.sync(applicationContext, widget, id)
        return Result.success()
    }
}

class CountdownWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val id = findWidget(applicationContext, inputData.getInt(WidgetRefresh.WIDGET_ID, -1))
        if (id != null) StopWidget.redraw(applicationContext, id)
        return Result.success()
    }
}

internal suspend fun findWidget(context: Context, id: Int): GlanceId? =
    GlanceAppWidgetManager(context).let { manager ->
        manager.getGlanceIds(StopWidget::class.java).firstOrNull { manager.getAppWidgetId(it) == id }
    }
