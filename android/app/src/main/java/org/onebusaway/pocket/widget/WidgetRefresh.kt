package org.onebusaway.pocket.widget

import android.content.Context
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Keeps the widgets current: every 15 minutes (WorkManager's shortest
 * period), and at once when stops are saved or unsaved or the schedule
 * changes. Each widget says when its times are from.
 */
object WidgetRefresh {
    private const val PERIODIC = "stop-widget-periodic"
    private const val NOW = "stop-widget-now"

    /** Redraws every widget soon (the app calls this when its data changes). */
    fun now(context: Context) {
        WorkManager.getInstance(context)
            .enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<RefreshWorker>().build())
    }

    /** Starts the 15-minute refresh while any widget is on the home screen. */
    fun schedule(context: Context) {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            PERIODIC,
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<RefreshWorker>(15, TimeUnit.MINUTES).build(),
        )
    }

    fun cancel(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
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
                .setInputData(workDataOf(CountdownWorker.WIDGET_ID to id))
                .build())
        }
    }
}

class RefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        StopWidget.refresh(applicationContext)
        return Result.success()
    }
}

class CountdownWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val manager = GlanceAppWidgetManager(applicationContext)
        val widget = inputData.getInt(WIDGET_ID, -1)
        val id = manager.getGlanceIds(StopWidget::class.java).firstOrNull { manager.getAppWidgetId(it) == widget }
        if (id != null) StopWidget.redraw(applicationContext, id)
        return Result.success()
    }

    companion object {
        const val WIDGET_ID = "widget-id"
    }
}
