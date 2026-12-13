package org.onebusaway.pocket.service

import java.io.File
import java.net.URI
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.onebusaway.pocket.core.FeedStatus
import org.onebusaway.pocket.core.MapRegion
import org.onebusaway.pocket.core.Pocket
import org.onebusaway.pocket.core.PocketException
import org.onebusaway.pocket.core.StopArrivals
import org.onebusaway.pocket.core.StopList
import org.onebusaway.pocket.core.StopSummary

/** The original schedule retains its directory and unqualified stop IDs, including old widget links. */
class Feed(val id: String, val service: PocketService) : AutoCloseable {
    var status: FeedStatus? = null
    val name: String? get() = status?.let { it.agencyName ?: runCatching { URI(it.config.staticUrl).host }.getOrNull() }

    fun key(raw: String) = if (id.isEmpty()) raw else "@$id:$raw"
    override fun close() { (service as? AutoCloseable)?.close() }
}

private const val UUID_PATTERN = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
private val qualified = Regex("^@($UUID_PATTERN):")
fun feedId(key: String): String = qualified.find(key)?.groupValues?.get(1).orEmpty()
fun rawStopId(key: String): String = key.replaceFirst(qualified, "")

/** One Pocket per directory. The core publishes a completed import atomically; no second
 * copy of feed links, credentials or installation state needs to be kept in preferences. */
class FeedFiles(private val root: File) {
    private val extra = root.resolve("feeds")
    private fun dir(id: String) = if (id.isEmpty()) root else extra.resolve(id)
    private val feedDirectory = Regex(UUID_PATTERN)
    private fun ids() = extra.list().orEmpty().filter(feedDirectory::matches).sorted()

    fun open(id: String): LivePocketService {
        require(id.isEmpty() || feedDirectory.matches(id))
        val dir = dir(id)
        return LivePocketService(Pocket.withDirectories(dir.resolve("work").path, dir.resolve("shared").path))
    }

    /** Only for a canceled import or a schedule that has already been reset. */
    suspend fun discard(id: String) = withContext(Dispatchers.IO) {
        require(feedDirectory.matches(id))
        dir(id).deleteRecursively()
    }

    suspend fun additional() = withContext(Dispatchers.IO) {
        ids().mapNotNull { id ->
            val service = runCatching { open(id) }.getOrNull() ?: return@mapNotNull null
            if (service.isSetUp()) Feed(id, service) else {
                service.close()
                null
            }
        }
    }

    /** Widgets may run before the app has opened its writable Pockets. */
    suspend fun <T> read(showAgency: Boolean = false, block: suspend (CombinedStops) -> T): T = withContext(Dispatchers.IO) {
        val feeds = mutableListOf<Feed>()
        try {
            for (id in listOf("") + ids()) {
                val pocket = runCatching { Pocket.reader(dir(id).resolve("shared").path) }.getOrNull() ?: continue
                if (!pocket.isSetUp()) {
                    pocket.close()
                    continue
                }
                feeds += Feed(id, LivePocketService(pocket)).apply { status = runCatching { pocket.feedStatus() }.getOrNull() }
            }
            block(CombinedStops(feeds, showAgency))
        } finally {
            feeds.forEach { it.close() }
        }
    }
}

/** A snapshot of the installed feeds for one map or widget refresh. */
class CombinedStops(private val feeds: List<Feed>, private val showAgency: Boolean = true) : StopSource {
    private val byId = feeds.associateBy { it.id }
    override suspend fun isSetUp() = feeds.isNotEmpty()
    override suspend fun timezones() = feeds.mapNotNull { feed -> feed.status?.let { feed.id to it.timezone } }.toMap()

    private fun Feed.label(name: String): String =
        if (showAgency && feeds.size > 1 && this.name != null) "$name · ${this.name}" else name

    private fun Feed.summary(stop: StopSummary) = stop.copy(id = key(stop.id), name = label(stop.name))
    private fun Feed.board(board: StopArrivals) = board.copy(stopId = key(board.stopId), stopName = label(board.stopName))

    override suspend fun stop(id: String): StopSummary? {
        val feed = byId[feedId(id)] ?: return null
        return feed.service.stop(rawStopId(id))?.let { feed.summary(it) }
    }

    override suspend fun arrivals(stopId: String, now: Instant, windowMinutes: UInt): StopArrivals {
        val feed = byId[feedId(stopId)] ?: throw PocketException.UnknownStop(rawStopId(stopId))
        return feed.board(feed.service.arrivals(rawStopId(stopId), now, windowMinutes))
    }

    /** Preserve successful results when a different feed fails. Propagate a total failure. */
    private suspend fun <T> query(sources: List<Feed> = feeds, read: suspend (Feed) -> T): Map<Feed, T> = coroutineScope {
        val results = sources.map { feed ->
            async {
                feed to try {
                    Result.success(read(feed))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }
        }.awaitAll()
        val good = results.filter { it.second.isSuccess }
        if (good.isEmpty()) results.firstOrNull()?.second?.exceptionOrNull()?.let { throw it }
        good.associate { it.first to it.second.getOrThrow() }
    }

    override suspend fun batch(ids: List<String>, now: Instant, window: UInt): ArrivalBatch {
        val groups = ids.groupBy { byId[feedId(it)] }
        val results = query(groups.keys.filterNotNull()) { feed ->
            feed.service.arrivals(groups.getValue(feed).map(::rawStopId), now, window).map { feed.board(it) }
        }
        val found = results.values.flatten().associateBy { it.stopId }
        val failed = groups.filterKeys { it != null && it !in results }.values.flatten().toSet()
        return ArrivalBatch(ids.mapNotNull(found::get), failed)
    }

    override suspend fun arrivals(stopIds: List<String>, now: Instant, windowMinutes: UInt) =
        batch(stopIds, now, windowMinutes).boards

    override suspend fun mapRegion(): MapRegion? {
        val regions = query { it.service.mapRegion() }.values.filterNotNull()
        if (regions.size <= 1) return regions.firstOrNull()
        val south = regions.minOf { it.centerLat - it.latSpan / 2 }
        val north = regions.maxOf { it.centerLat + it.latSpan / 2 }
        val west = regions.minOf { it.centerLon - it.lonSpan / 2 }
        val east = regions.maxOf { it.centerLon + it.lonSpan / 2 }
        return MapRegion((south + north) / 2, (west + east) / 2, north - south, east - west)
    }

    override suspend fun stops(bounds: Bounds, maxCount: UInt) =
        merge(maxCount) { it.stops(bounds, maxCount) }

    override suspend fun searchStops(query: String, limit: UInt) =
        merge(limit, query) { it.searchStops(query, limit) }

    /** Interleave each feed's ranked results so a large bus network can't crowd out rail. */
    private suspend fun merge(limit: UInt, text: String? = null, read: suspend (PocketService) -> StopList): StopList {
        val lists = query { read(it.service) }
        val stops = mutableListOf<StopSummary>()
        for (i in 0 until (lists.values.maxOfOrNull { it.stops.size } ?: 0)) {
            for ((feed, list) in lists) list.stops.getOrNull(i)?.let { stops += feed.summary(it) }
        }
        if (text != null) stops.sortByDescending { it.code == text || rawStopId(it.id) == text }
        return StopList(stops.take(limit.toInt()), stops.size.toUInt() > limit || lists.values.any { it.limitExceeded })
    }
}
