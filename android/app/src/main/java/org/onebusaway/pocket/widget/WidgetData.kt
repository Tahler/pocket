package org.onebusaway.pocket.widget

import android.content.Context
import android.util.Base64
import java.nio.ByteBuffer
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.onebusaway.pocket.core.Pocket
import org.onebusaway.pocket.core.FfiConverterSequenceTypeStopArrivals
import org.onebusaway.pocket.model.ResourceStrings
import org.onebusaway.pocket.model.RiderFormats
import org.onebusaway.pocket.model.StopWidgetContent
import org.onebusaway.pocket.model.StopWidgetTimeline
import org.onebusaway.pocket.model.WidgetSync
import org.onebusaway.pocket.model.retaining
import org.onebusaway.pocket.service.LivePocketService
import org.onebusaway.pocket.service.SavedStops
import org.onebusaway.pocket.service.SharedPreferencesStore
import org.json.JSONArray
import org.json.JSONObject

/**
 * The app's data as the widget sees it: the schedule in the shared
 * directory through `Pocket.reader` (which never writes), and My Stops.
 */
object WidgetData {
    /** Where the app keeps the schedule; see `PocketApplication`. */
    fun sharedDir(context: Context) = context.filesDir.resolve("pocket").resolve("shared")

    fun savedStopIds(context: Context): List<String> =
        SavedStops(SharedPreferencesStore(context, SAVED_STOPS)).ids.value

    private data class Selection(val saved: List<String>, val chosen: Set<String>) {
        val key: String get() = JSONArray(saved.filter { it in chosen }.ifEmpty { saved }).toString() +
            if (saved.any { it in chosen }) ":chosen" else ":default"
    }

    private fun selection(context: Context, id: Int) = Selection(savedStopIds(context), chosenStops(context, id))
    private val syncLock = Mutex()

    /** Fetches once, then publishes a replacement snapshot for any pending redraw. */
    suspend fun sync(context: Context, id: Int) {
        load(context, id, force = true)
    }

    private suspend fun load(context: Context, id: Int, force: Boolean): WidgetSync = withContext(Dispatchers.IO) {
        val selection = selection(context, id)
        val prefs = choices(context)
        fun cached() = prefs.getString(snapshotKey(id), null)?.let { decode(it, selection.key) }
        if (!force) cached()?.let { return@withContext it }
        syncLock.withLock {
            val previous = cached()
            if (!force && previous != null) return@withLock previous
            val pocket = runCatching { Pocket.reader(sharedDir(context).path) }.getOrNull()
            val fresh = try {
                StopWidgetTimeline(
                    pocket?.let(::LivePocketService), selection.saved, ResourceStrings(context), RiderFormats.device(context),
                ).sync(selection.chosen, Instant.now(), Instant::now)
            } finally {
                pocket?.close()
            }
            val result = fresh.retaining(previous as? WidgetSync.Snapshot)
            if (result !== previous && selection == selection(context, id)) {
                prefs.edit().putString(snapshotKey(id), encode(result, selection.key)).apply()
            }
            result
        }
    }

    /** Countdown redraws read only the snapshot. A brand-new widget syncs once to prime it. */
    suspend fun content(context: Context, appWidgetId: Int): StopWidgetContent {
        val snapshot = load(context, appWidgetId, force = false)
        val frame = StopWidgetTimeline.render(snapshot, Instant.now(), ResourceStrings(context), RiderFormats.device(context))
        WidgetRefresh.countdown(context, appWidgetId, frame.nextChange)
        return frame.content
    }

    // Disposable, versioned cache: keep the exact timestamps and arrival statuses, not localized labels.
    private fun snapshotKey(id: Int) = "widget-snapshot-v1.$id"

    private fun encode(sync: WidgetSync, selectionKey: String): String = JSONObject().apply {
        put("selection", selectionKey)
        when (sync) {
            is WidgetSync.Snapshot -> {
                val codec = FfiConverterSequenceTypeStopArrivals
                val bytes = ByteBuffer.allocate(codec.allocationSize(sync.boards).toInt())
                codec.write(sync.boards, bytes)
                put("boards", Base64.encodeToString(bytes.array(), 0, bytes.position(), Base64.NO_WRAP))
                put("zone", sync.zone.id)
                put("syncedAt", sync.syncedAt.toEpochMilli())
            }
            is WidgetSync.Message -> when (val message = sync.content) {
                StopWidgetContent.NotSetUp -> put("message", "setup")
                StopWidgetContent.NoSavedStops -> put("message", "save")
                is StopWidgetContent.Gone -> put("message", "gone").put("stop", message.stopId)
                is StopWidgetContent.Unavailable -> put("message", "unavailable").put("stop", message.stopId)
                else -> error("Expected a widget message")
            }
        }
    }.toString()

    private fun decode(value: String, selectionKey: String): WidgetSync? = runCatching {
        val json = JSONObject(value)
        if (json.getString("selection") != selectionKey) return null
        if (json.has("boards")) {
            val bytes = ByteBuffer.wrap(Base64.decode(json.getString("boards"), Base64.NO_WRAP))
            val boards = FfiConverterSequenceTypeStopArrivals.read(bytes)
            require(boards.isNotEmpty() && !bytes.hasRemaining())
            WidgetSync.Snapshot(boards, ZoneId.of(json.getString("zone")), Instant.ofEpochMilli(json.getLong("syncedAt")))
        } else WidgetSync.Message(when (json.getString("message")) {
            "setup" -> StopWidgetContent.NotSetUp
            "save" -> StopWidgetContent.NoSavedStops
            "gone" -> StopWidgetContent.Gone(json.getString("stop"))
            "unavailable" -> StopWidgetContent.Unavailable(json.getString("stop"))
            else -> error("Unknown widget message")
        })
    }.getOrNull()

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
            appWidgetIds.forEach { remove("stop.$it").remove("stops.$it").remove(snapshotKey(it)) }
        }.apply()
    }

    private fun choices(context: Context) = context.getSharedPreferences(CHOICES, Context.MODE_PRIVATE)

    /** The SharedPreferences files `PocketApplication` keeps saved stops in, and the widgets' choices. */
    const val SAVED_STOPS = "saved-stops"
    private const val CHOICES = "widgets"
}
