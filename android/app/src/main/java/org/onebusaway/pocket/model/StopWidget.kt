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
import org.onebusaway.pocket.core.StopArrivals
import org.onebusaway.pocket.core.arrivalCountedFrom
import org.onebusaway.pocket.service.StopSource
import org.onebusaway.pocket.service.feedId

/** What the home screen widget shows: the iPhone widget's `StopWidgetContent`. */
sealed interface StopWidgetContent {
    /** No agency set up yet: "Open OBA Pocket to set up your city". */
    data object NotSetUp : StopWidgetContent

    /** "Save a stop in OBA Pocket to see it here". */
    data object NoSavedStops : StopWidgetContent
    data object NoNearbyDepartures : StopWidgetContent
    data object NearbyLocationPermission : StopWidgetContent
    data object NearbyLocationUnavailable : StopWidgetContent
    data object NearbyUnavailable : StopWidgetContent

    /** The stop's times couldn't be read. */
    data class Unavailable(val stopId: String) : StopWidgetContent

    /** The stop isn't in the schedule any more (dropped by an update). */
    data class Gone(val stopId: String) : StopWidgetContent

    /** A stop and its next buses (none soon, if `rows` is empty). */
    data class Board(val board: StopWidgetBoard) : StopWidgetContent

    /** Multiple platforms, grouped by their displayed stop name. */
    data class Grouped(
        val groups: List<StopWidgetGroup>, val asOf: String, val isLive: Boolean, val fallbackMeters: Int? = null,
    ) : StopWidgetContent

    /** Where a tap goes: the stop on the map, or (null) just the app. */
    val link: String?
        get() = when (this) {
            is Board -> PocketLink.stop(board.stopId)
            is Unavailable -> PocketLink.stop(stopId)
            // Just the app: the map can't show a stop that's gone (My
            // Stops lists it, with Unsave).
            NotSetUp, NoSavedStops, NoNearbyDepartures, NearbyLocationPermission,
            NearbyLocationUnavailable, NearbyUnavailable, is Gone, is Grouped -> null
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
    /** When this snapshot was fetched ("8:52 PM"), independent of the countdowns. */
    val asOf: String,
)

internal sealed interface WidgetSync {
    data class Message(val content: StopWidgetContent) : WidgetSync
    data class Snapshot(
        val boards: List<StopArrivals>, val zone: ZoneId, val syncedAt: Instant, val nearby: NearbyWidgetSelection? = null,
        val zones: Map<String, String> = emptyMap(),
    ) : WidgetSync {
        val isLive: Boolean get() = boards.all { it.realtime == RealtimeStatus.Available }
    }
}

internal data class WidgetRefreshResult(val sync: WidgetSync?, val failed: Boolean = false)

/** A failed refresh keeps the last usable snapshot, even if its departures have expired. */
internal fun WidgetSync.afterRefresh(previous: WidgetSync.Snapshot?): WidgetRefreshResult {
    val failed = when (this) {
        is WidgetSync.Message -> content is StopWidgetContent.Unavailable || content == StopWidgetContent.NearbyUnavailable
        is WidgetSync.Snapshot -> boards.all { it.realtime is RealtimeStatus.Unavailable }
    }
    return if (failed) WidgetRefreshResult(previous, failed = true) else WidgetRefreshResult(this)
}

internal data class WidgetFrame(
    val content: StopWidgetContent,
    val nextChange: Instant? = null,
    val foundNothing: Boolean = false,
)

/**
 * Builds what the widget shows, from the shared schedule (read-only) and
 * My Stops. The iPhone widget's `StopWidgetTimeline`, but one entry per
 * refresh: Android redraws widgets when the app asks, not on a timeline.
 */
class StopWidgetTimeline(
    /** The shared schedule, read-only; null if it can't be opened. */
    private val service: StopSource?,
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
    internal suspend fun sync(chosen: Set<String>, now: Instant, completedAt: () -> Instant = { now }): WidgetSync {
        val service = service ?: return WidgetSync.Message(StopWidgetContent.NotSetUp)
        val selected = savedStopIds.filter { it in chosen }
        val stopIds = selected.ifEmpty { savedStopIds }
        // Stops no longer in the schedule are left out.
        suspend fun boards(ids: List<String>) =
            if (ids.isEmpty()) emptyList() else service.arrivals(ids, now, ArrivalWindow.MINUTES)
        // The stop a failure is about: the first, or, once it's known to be
        // gone, the next (a tap opens it; the map can't show a gone stop).
        var asked = stopIds.firstOrNull()
        val boards = try {
            if (!service.isSetUp()) return WidgetSync.Message(StopWidgetContent.NotSetUp)
            val first = asked ?: return WidgetSync.Message(StopWidgetContent.NoSavedStops)
            if (selected.isNotEmpty()) boards(selected) else boards(listOf(first)).ifEmpty {
                asked = stopIds.getOrNull(1) ?: first
                boards(stopIds.drop(1)).take(1)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return WidgetSync.Message(asked?.let { StopWidgetContent.Unavailable(it) } ?: StopWidgetContent.NoSavedStops)
        }
        if (boards.isEmpty()) return WidgetSync.Message(StopWidgetContent.Gone(stopIds.first()))
        return snapshot(service, boards, completedAt)
    }

    internal suspend fun syncNearby(
        locate: suspend () -> WidgetPosition?, now: () -> Instant,
    ): WidgetSync {
        val service = service ?: return WidgetSync.Message(StopWidgetContent.NotSetUp)
        if (!service.isSetUp()) return WidgetSync.Message(StopWidgetContent.NotSetUp)
        val position = locate() ?: return WidgetSync.Message(StopWidgetContent.NearbyLocationUnavailable)
        val match = NearbyWidgetStops(service, position).match(now())
        if (match.failed) return WidgetSync.Message(StopWidgetContent.NearbyUnavailable)
        if (match.groups.isEmpty()) return WidgetSync.Message(StopWidgetContent.NoNearbyDepartures)
        return snapshot(service, match.groups.flatten(), now, match.selection)
    }

    private suspend fun snapshot(
        service: StopSource, boards: List<StopArrivals>, completedAt: () -> Instant, nearby: NearbyWidgetSelection? = null,
    ): WidgetSync.Snapshot {
        val syncedAt = completedAt()
        val zones = orNull { service.timezones() }.orEmpty()
        val zone = runCatching { ZoneId.of(zones[feedId(boards.first().stopId)]) }.getOrDefault(deviceZone)
        return WidgetSync.Snapshot(boards.map { it.copy(alerts = emptyList()) }, zone, syncedAt, nearby, zones)
    }

    suspend fun content(chosen: Set<String>, now: Instant): StopWidgetContent =
        render(sync(chosen, now), now, strings, formats).content

    companion object {
        internal fun render(sync: WidgetSync, now: Instant, strings: Strings, formats: RiderFormats): WidgetFrame {
            if (sync is WidgetSync.Message) return WidgetFrame(sync.content)
            sync as WidgetSync.Snapshot
            val boards = sync.boards
            val formatter = ArrivalFormatter(sync.zone, strings, formats)
            val asOf = formatter.time(sync.syncedAt.epochSecond)
            val upcoming = boards.associate { it.stopId to upcoming(it.arrivals, now) }
            val nextChange = upcoming.values.asSequence().flatten().minOfOrNull { item ->
                // Half-minutes round away from zero in the core. For a positive
                // label, change one second past the tie; at 'now', expire at -30s.
                val offset = if (item.minutesUntil > 0 && item.status != ArrivalStatus.Skipped) {
                    31 - 60 * item.minutesUntil
                } else 30
                Instant.ofEpochSecond(item.departureTime + offset)
            }
            if (nextChange == null && sync.nearby != null) return WidgetFrame(StopWidgetContent.NoNearbyDepartures)
            val foundNothing = nextChange == null && boards.all { upcoming(it.arrivals, sync.syncedAt).isEmpty() }
            return WidgetFrame(boardContent(sync, upcoming, formatter, asOf), nextChange, foundNothing)
        }

        private fun boardContent(
            sync: WidgetSync.Snapshot, upcoming: Map<String, List<ArrivalItem>>, formatter: ArrivalFormatter, asOf: String,
        ): StopWidgetContent {
            val boards = sync.boards
            val formatters = sync.zones.mapValues { (_, zone) ->
                runCatching { ArrivalFormatter(ZoneId.of(zone), formatter.strings, formatter.formats) }.getOrDefault(formatter)
            }
            fun group(stops: List<StopArrivals>): Pair<Long, StopWidgetGroup> {
                val sorted = stops.flatMap { stop ->
                    upcoming.getValue(stop.stopId).map { stop.stopId to it }
                }.sortedBy { (_, item) -> item.departureTime }
                val departures = sorted.map { (stopId, item) ->
                    StopWidgetDeparture(stopId, (formatters[feedId(stopId)] ?: formatter).row(item))
                }
                val first = stops.first()
                return (sorted.firstOrNull()?.second?.departureTime ?: Long.MAX_VALUE) to
                    StopWidgetGroup(first.stopName, first.stopId, departures)
            }
            if (sync.nearby != null) {
                val byId = boards.associateBy { it.stopId }
                val groups = sync.nearby.groups.map { ids -> group(ids.map(byId::getValue)).second }
                    .filter { it.departures.isNotEmpty() }
                return StopWidgetContent.Grouped(groups, asOf, sync.isLive, sync.nearby.fallbackMeters)
            }
            if (boards.size > 1) {
                val groups = boards.groupBy { it.stopName }.values.map(::group).sortedBy { it.first }.map { it.second }
                return StopWidgetContent.Grouped(groups, asOf, sync.isLive)
            }
            val board = boards.single()
            return StopWidgetContent.Board(
                StopWidgetBoard(
                    stopId = board.stopId,
                    title = board.stopName,
                    rows = upcoming.getValue(board.stopId).map(formatter::row),
                    isLive = sync.isLive,
                    asOf = asOf,
                ),
            )
        }
        private val ArrivalItem.departureTime: Long get() = predictedTime ?: scheduledTime

        /** At one physical stop, keep the next two non-canceled departures per route. */
        private fun upcoming(arrivals: List<ArrivalItem>, at: Instant): List<ArrivalItem> {
            val counts = mutableMapOf<String, Int>()
            return arrivals.asSequence()
                .filter { it.status != ArrivalStatus.Canceled }
                .map { it.counted(at) }
                .filter { it.minutesUntil >= 0 }
                .sortedBy { it.departureTime }
                .filter { item ->
                    val count = counts.getOrDefault(item.routeId, 0)
                    if (count < 2) counts[item.routeId] = count + 1
                    count < 2
                }.toList()
        }

        fun rows(arrivals: List<ArrivalItem>, at: Instant, formatter: ArrivalFormatter): List<ArrivalRow> =
            upcoming(arrivals, at).map(formatter::row)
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
