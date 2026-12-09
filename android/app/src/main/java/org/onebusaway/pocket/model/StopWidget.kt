package org.onebusaway.pocket.model

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import org.onebusaway.pocket.R
import org.onebusaway.pocket.core.ArrivalItem
import org.onebusaway.pocket.core.ArrivalStatus
import org.onebusaway.pocket.core.RealtimeStatus
import org.onebusaway.pocket.core.arrivalCountedFrom
import org.onebusaway.pocket.service.PocketService

/** What the home screen widget shows: the iPhone widget's `StopWidgetContent`. */
sealed interface StopWidgetContent {
    /** No agency set up yet: "Open OBA Pocket to set up your city". */
    data object NotSetUp : StopWidgetContent

    /** "Save a stop in OBA Pocket to see it here". */
    data object NoSavedStops : StopWidgetContent

    /** The stop's times couldn't be read. */
    data class Unavailable(val stopId: String) : StopWidgetContent

    /** The stop isn't in the schedule any more (dropped by an update). */
    data class Gone(val stopId: String) : StopWidgetContent

    /** A stop and its next buses (none soon, if `rows` is empty). */
    data class Board(val board: StopWidgetBoard) : StopWidgetContent

    /** Multiple platforms, grouped by their displayed stop name. */
    data class Grouped(val groups: List<StopWidgetGroup>, val status: String) : StopWidgetContent

    /** Where a tap goes: the stop on the map, or (null) just the app. */
    val link: String?
        get() = when (this) {
            is Board -> PocketLink.stop(board.stopId)
            is Unavailable -> PocketLink.stop(stopId)
            // Just the app: the map can't show a stop that's gone (My
            // Stops lists it, with Unsave).
            NotSetUp, NoSavedStops, is Gone, is Grouped -> null
        }
}

data class StopWidgetGroup(val title: String, val stopId: String, val departures: List<StopWidgetDeparture>)

data class StopWidgetDeparture(val stopId: String, val row: ArrivalRow)

/** A stop's next buses, as of one refresh. */
data class StopWidgetBoard(
    val stopId: String,
    val title: String,
    /** Buses not yet gone, soonest first. */
    val rows: List<ArrivalRow>,
    /** The times include real-time predictions. */
    val isLive: Boolean,
    /** When the times were fetched ("8:52 PM"): widgets refresh only now and then, so it always says. */
    val asOf: String,
    /**
     * "As of 8:52 PM", or "Scheduled times · 8:52 PM" without real-time:
     * the timetable's minutes can be minutes off the app's, so it says so,
     * as My Stops does.
     */
    val status: String,
) {
    /**
     * The next bus that's coming (not canceled), and the buses after it;
     * null if none is. A canceled bus due before the next is left out:
     * listed under it, it would read as coming after.
     */
    fun split(): Pair<ArrivalRow, List<ArrivalRow>>? {
        val index = rows.indexOfFirst { !it.isCanceled }
        if (index < 0) return null
        return rows[index] to rows.drop(index + 1)
    }
}

/**
 * Builds what the widget shows, from the shared schedule (read-only) and
 * My Stops. The iPhone widget's `StopWidgetTimeline`, but one entry per
 * refresh: Android redraws widgets when the app asks, not on a timeline.
 */
class StopWidgetTimeline(
    /** The shared schedule, read-only; null if it can't be opened. */
    private val service: PocketService?,
    /** My Stops, in order. */
    private val savedStopIds: List<String>,
    private val strings: Strings,
    private val formats: RiderFormats,
    private val deviceZone: ZoneId = ZoneId.systemDefault(),
) {
    /**
     * The chosen stops while they're saved, else the first saved stop still
     * in the schedule (the rest asked for only if the first has left it).
     */
    suspend fun content(chosen: Set<String>, now: Instant): StopWidgetContent {
        val service = service ?: return StopWidgetContent.NotSetUp
        if (orNull { service.isSetUp() } != true) return StopWidgetContent.NotSetUp
        val selected = savedStopIds.filter { it in chosen }
        val stopIds = selected.ifEmpty { savedStopIds }
        val first = stopIds.firstOrNull() ?: return StopWidgetContent.NoSavedStops
        // Stops no longer in the schedule are left out.
        suspend fun boards(ids: List<String>) =
            if (ids.isEmpty()) emptyList() else service.arrivals(ids, now, ArrivalWindow.MINUTES)
        // The stop a failure is about: the first, or, once it's known to be
        // gone, the next (a tap opens it; the map can't show a gone stop).
        var asked = first
        val boards = try {
            if (selected.isNotEmpty()) boards(selected) else boards(listOf(first)).ifEmpty {
                asked = stopIds.getOrNull(1) ?: first
                boards(stopIds.drop(1)).take(1)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return StopWidgetContent.Unavailable(asked)
        }
        val board = boards.firstOrNull() ?: return StopWidgetContent.Gone(first)
        val status = orNull { service.feedStatus() }
        val formatter = ArrivalFormatter(status?.zone ?: deviceZone, strings, formats)
        val isLive = boards.all { it.realtime == RealtimeStatus.Available }
        val asOf = formatter.time(now.epochSecond)
        val label = strings.get(if (isLive) R.string.widget_as_of else R.string.my_stops_scheduled, asOf)
        if (boards.size > 1) {
            val groups = boards.groupBy { it.stopName }.map { (name, stops) ->
                val sorted = stops.flatMap { stop ->
                    stop.arrivals.map { stop.stopId to it.counted(now) }
                }.filter { (_, item) -> item.minutesUntil >= 0 }
                    .sortedBy { (_, item) -> item.predictedTime ?: item.scheduledTime }
                val firstComing = sorted.firstOrNull { (_, item) -> item.status != ArrivalStatus.Canceled }?.second
                val departures = sorted.map { (stopId, item) -> StopWidgetDeparture(stopId, formatter.row(item)) }
                (firstComing?.let { it.predictedTime ?: it.scheduledTime } ?: Long.MAX_VALUE) to
                    StopWidgetGroup(name, stops.first().stopId, departures)
            }.sortedBy { it.first }.map { it.second }
            return StopWidgetContent.Grouped(groups, label)
        }
        return StopWidgetContent.Board(
            StopWidgetBoard(
                stopId = board.stopId,
                title = board.stopName,
                rows = rows(board.arrivals, now, formatter),
                isLive = isLive,
                asOf = asOf,
                status = label,
            ),
        )
    }

    companion object {
        /** The most buses (not counting canceled ones) any size shows. */
        const val SHOWN_BUSES = 4

        /** The buses still to come at [at], up to [SHOWN_BUSES] of them. */
        fun rows(arrivals: List<ArrivalItem>, at: Instant, formatter: ArrivalFormatter): List<ArrivalRow> {
            val rows = mutableListOf<ArrivalRow>()
            var buses = 0
            for (item in arrivals) {
                val counted = item.counted(at)
                if (counted.minutesUntil < 0) continue
                val row = formatter.row(counted)
                rows += row
                if (!row.isCanceled) buses += 1
                if (buses == SHOWN_BUSES) break
            }
            return rows
        }
    }
}

/** This arrival with its minutes counted from [at], by the core. */
fun ArrivalItem.counted(at: Instant): ArrivalItem = arrivalCountedFrom(this, at.epochSecond)

/** Links into the app, such as the widget's: `obapocket://stop?id=431` opens the map on stop 431. */
object PocketLink {
    const val SCHEME = "obapocket"

    /** Opens the map with [stopId] selected. */
    fun stop(stopId: String): String = "$SCHEME://stop?id=${URLEncoder.encode(stopId, "UTF-8")}"

    /** The stop a [stop] link opens, or null for any other link. */
    fun stopId(link: String?): String? {
        val uri = link?.let { runCatching { URI(it) }.getOrNull() } ?: return null
        if (uri.scheme != SCHEME || uri.host != "stop") return null
        val id = uri.rawQuery.orEmpty().split('&')
            .map { it.split('=', limit = 2) }
            .firstOrNull { it.size == 2 && it[0] == "id" }
            ?.let { URLDecoder.decode(it[1], "UTF-8") }
        return id?.takeIf { it.isNotEmpty() }
    }
}
