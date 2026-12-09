package org.onebusaway.pocket.widget

import android.content.Context
import java.time.Instant
import org.onebusaway.pocket.core.Pocket
import org.onebusaway.pocket.model.ResourceStrings
import org.onebusaway.pocket.model.RiderFormats
import org.onebusaway.pocket.model.StopWidgetContent
import org.onebusaway.pocket.model.StopWidgetTimeline
import org.onebusaway.pocket.service.LivePocketService
import org.onebusaway.pocket.service.SavedStops
import org.onebusaway.pocket.service.SharedPreferencesStore

/**
 * The app's data as the widget sees it: the schedule in the shared
 * directory through `Pocket.reader` (which never writes), and My Stops.
 */
object WidgetData {
    /** Where the app keeps the schedule; see `PocketApplication`. */
    fun sharedDir(context: Context) = context.filesDir.resolve("pocket").resolve("shared")

    fun savedStopIds(context: Context): List<String> =
        SavedStops(SharedPreferencesStore(context, SAVED_STOPS)).ids.value

    /**
     * What [appWidgetId] shows now. A new reader each time, so it sees the
     * schedule as it is (the app may have updated or reset it).
     */
    suspend fun content(context: Context, appWidgetId: Int, now: Instant = Instant.now()): StopWidgetContent {
        val pocket = runCatching { Pocket.reader(sharedDir(context).path) }.getOrNull()
        try {
            val timeline = StopWidgetTimeline(
                pocket?.let(::LivePocketService),
                savedStopIds(context),
                ResourceStrings(context),
                RiderFormats.device(context),
            )
            return timeline.content(chosenStops(context, appWidgetId), now)
        } finally {
            pocket?.close()
        }
    }

    // Each widget has its own selection. Preserve existing single-stop choices.

    fun chosenStops(context: Context, appWidgetId: Int): Set<String> = choices(context).let { prefs ->
        prefs.getStringSet("stops.$appWidgetId", null)?.toSet()
            ?: setOfNotNull(prefs.getString("stop.$appWidgetId", null))
    }

    fun choose(context: Context, appWidgetId: Int, stopIds: Set<String>) {
        choices(context).edit().remove("stop.$appWidgetId").putStringSet("stops.$appWidgetId", stopIds).apply()
    }

    fun forget(context: Context, appWidgetIds: IntArray) {
        choices(context).edit().apply {
            appWidgetIds.forEach { remove("stop.$it").remove("stops.$it") }
        }.apply()
    }

    private fun choices(context: Context) = context.getSharedPreferences(CHOICES, Context.MODE_PRIVATE)

    /** The SharedPreferences files `PocketApplication` keeps saved stops in, and the widgets' choices. */
    const val SAVED_STOPS = "saved-stops"
    private const val CHOICES = "widgets"
}
