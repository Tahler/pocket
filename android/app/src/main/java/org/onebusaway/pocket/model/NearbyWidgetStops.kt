package org.onebusaway.pocket.model

import java.time.Instant
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import org.onebusaway.pocket.core.ArrivalStatus
import org.onebusaway.pocket.core.RealtimeStatus
import org.onebusaway.pocket.core.StopArrivals
import org.onebusaway.pocket.core.StopSummary
import org.onebusaway.pocket.service.Bounds
import org.onebusaway.pocket.service.StopSource
import org.onebusaway.pocket.service.feedId

internal data class WidgetPosition(val lat: Double, val lon: Double) {
    fun distanceTo(other: WidgetPosition): Double {
        val latHalf = Math.toRadians(other.lat - lat) / 2
        val lonHalf = Math.toRadians(other.lon - lon) / 2
        val h = sin(latHalf) * sin(latHalf) + cos(Math.toRadians(lat)) *
            cos(Math.toRadians(other.lat)) * sin(lonHalf) * sin(lonHalf)
        return 2 * EARTH_METERS * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    /** A box enclosing the circle, split at the antimeridian if needed. */
    fun boundsWithin(meters: Int): List<Bounds> {
        val angle = meters / EARTH_METERS
        val latDelta = Math.toDegrees(angle)
        val south = (lat - latDelta).coerceAtLeast(-90.0)
        val north = (lat + latDelta).coerceAtMost(90.0)
        if (south == -90.0 || north == 90.0) return listOf(Bounds(south, north, -180.0, 180.0))
        val lonDelta = Math.toDegrees(asin(sin(angle) / cos(Math.toRadians(lat))))
        val west = lon - lonDelta
        val east = lon + lonDelta
        return when {
            west < -180.0 -> listOf(Bounds(south, north, west + 360, 180.0), Bounds(south, north, -180.0, east))
            east > 180.0 -> listOf(Bounds(south, north, west, 180.0), Bounds(south, north, -180.0, east - 360))
            else -> listOf(Bounds(south, north, west, east))
        }
    }

    private companion object {
        const val EARTH_METERS = 6_371_008.8
    }
}

internal data class NearbyWidgetSelection(val groups: List<List<String>>, val fallbackMeters: Int? = null)

internal class NearbyWidgetStops(private val service: StopSource, private val here: WidgetPosition) {
    data class Match(val groups: List<List<StopArrivals>>, val fallbackMeters: Int? = null, val failed: Boolean = false) {
        val selection get() = NearbyWidgetSelection(groups.map { group -> group.map { it.stopId } }, fallbackMeters)
    }

    private data class Platform(val stop: StopSummary, val distance: Double) {
        val position get() = WidgetPosition(stop.lat, stop.lon)
    }

    private data class ActiveGroup(
        val boards: List<StopArrivals>,
        val services: Set<Pair<String, String>>,
    )

    suspend fun match(now: Instant): Match {
        val nearby = groups(within = NEAR_METERS)
        val primary = activeGroups(nearby, now, two = true)
        if (primary.failed || primary.groups.isNotEmpty()) return primary

        val seen = nearby.flatten().mapTo(mutableSetOf()) { it.stop.id }
        return activeGroups(groups(within = FAR_METERS, excluding = seen), now, two = false)
    }

    private suspend fun groups(within: Int, excluding: Set<String> = emptySet()): List<List<Platform>> {
        val platforms = here.boundsWithin(within).flatMap { allStops(it) }
            .distinctBy { it.id }
            .filter { it.id !in excluding }
            .map { Platform(it, here.distanceTo(WidgetPosition(it.lat, it.lon))) }
            .filter { it.distance <= within }
            .sortedWith(compareBy({ it.distance }, { it.stop.id }))

        // Matching names across the street count as one stop; a repeated name
        // elsewhere in the city doesn't. Anchor each group to its closest platform.
        val byName = mutableMapOf<String, MutableList<MutableList<Platform>>>()
        val groups = mutableListOf<MutableList<Platform>>()
        for (platform in platforms) {
            val sameName = byName.getOrPut(platform.stop.name) { mutableListOf() }
            val group = sameName.firstOrNull { it.first().position.distanceTo(platform.position) <= PLATFORM_METERS }
            if (group != null) {
                group.add(platform)
            } else {
                val newGroup = mutableListOf(platform)
                sameName.add(newGroup)
                groups.add(newGroup)
            }
        }
        return groups
    }

    private suspend fun allStops(bounds: Bounds): List<StopSummary> {
        var limit = 512u
        while (true) {
            val result = service.stops(bounds, limit)
            if (!result.limitExceeded) return result.stops
            // The map API samples when capped, which can omit the nearest stop.
            limit = Math.multiplyExact(limit.toInt(), 2).toUInt()
        }
    }

    private suspend fun activeGroups(groups: List<List<Platform>>, now: Instant, two: Boolean): Match {
        var first: ActiveGroup? = null
        var sameService: ActiveGroup? = null
        // Multiple stops share a single feed fetch. Stop scanning once there
        // are enough useful groups, especially in the wider fallback area.
        for (batch in groups.chunked(32)) {
            val boards = service.arrivals(batch.flatten().map { it.stop.id }, now, ArrivalWindow.MINUTES)
            val unavailable = boards.filter { it.realtime is RealtimeStatus.Unavailable }
            if (unavailable.isNotEmpty() && unavailable.size == boards.size) return Match(emptyList(), failed = true)
            val byId = boards.associateBy { it.stopId }
            for (platforms in batch) {
                val services = mutableSetOf<Pair<String, String>>()
                val activeBoards = platforms.mapNotNull { platform ->
                    val board = byId[platform.stop.id] ?: return@mapNotNull null
                    val upcoming = board.arrivals.filter {
                        it.status != ArrivalStatus.Canceled && it.status != ArrivalStatus.Skipped &&
                            it.counted(now).minutesUntil >= 0
                    }
                    upcoming.forEach { services.add((feedId(board.stopId) + it.routeId) to it.headsign) }
                    board.takeIf { upcoming.isNotEmpty() }
                }
                if (activeBoards.isEmpty()) continue
                if (!two) {
                    val closestActive = platforms.first { it.stop.id == activeBoards.first().stopId }
                    return Match(listOf(activeBoards), closestActive.distance.roundToInt())
                }
                val group = ActiveGroup(activeBoards, services)
                if (first == null) {
                    first = group
                } else if (services.any { it !in first.services }) {
                    return Match(listOf(first.boards, group.boards))
                } else if (sameService == null) {
                    sameService = group
                }
            }
        }
        return Match(listOfNotNull(first?.boards, sameService?.boards))
    }

    private companion object {
        const val NEAR_METERS = 2_000
        const val FAR_METERS = 10_000
        const val PLATFORM_METERS = 250
    }
}
