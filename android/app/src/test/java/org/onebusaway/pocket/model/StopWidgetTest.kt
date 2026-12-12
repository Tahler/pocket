package org.onebusaway.pocket.model

import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.onebusaway.pocket.core.ArrivalStatus
import org.onebusaway.pocket.core.PocketException
import org.onebusaway.pocket.core.RealtimeProblem
import org.onebusaway.pocket.core.RealtimeStatus

class StopWidgetTest {
    private val now: Instant = Instant.ofEpochSecond(EVENING)
    private val formatter = ArrivalFormatter(SEATTLE, XmlStrings, RiderFormats.US)

    private fun timeline(service: FakePocketService?, saved: List<String>) =
        StopWidgetTimeline(service, saved, XmlStrings, RiderFormats.US, SEATTLE)

    @Test fun withNoScheduleItAsksToSetUp() = runTest {
        assertEquals(StopWidgetContent.NotSetUp, timeline(null, listOf("431")).content(emptySet(), now))
        assertEquals(StopWidgetContent.NotSetUp, timeline(FakePocketService(listOf(pike)), listOf("431")).content(emptySet(), now))
    }

    @Test fun withNoSavedStopsItAsksToSaveOne() = runTest {
        val service = FakePocketService(listOf(pike), setUp = true)
        assertEquals(StopWidgetContent.NoSavedStops, timeline(service, emptyList()).content(emptySet(), now))
    }

    @Test fun showsTheChosenStopWhileItsSavedElseTheFirst() = runTest {
        val service = FakePocketService(listOf(pike, fourth), setUp = true)
        val chosen = timeline(service, listOf("431", "1108")).content(setOf("1108"), now) as StopWidgetContent.Board
        assertEquals("1108", chosen.board.stopId)
        assertEquals("Pike St & 4th Ave", chosen.board.title)
        // Unsaved since: the first saved stop.
        val first = timeline(service, listOf("431")).content(setOf("1108"), now) as StopWidgetContent.Board
        assertEquals("431", first.board.stopId)
        val unchosen = timeline(service, listOf("1108", "431")).content(emptySet(), now) as StopWidgetContent.Board
        assertEquals("1108", unchosen.board.stopId)
    }

    @Test fun groupsOppositeDirectionsByNameAndSortsByActualDepartureTime() = runTest {
        val north = stop("575", pike.name, direction = "N")
        val empty = stop("900", "Empty stop")
        val service = FakePocketService(listOf(pike, north, fourth, empty), setUp = true)
        service.arrivals["431"] = listOf(
            item(headsign = "South", scheduled = EVENING + 60, predicted = EVENING + 300),
            item(headsign = "Gone", scheduled = EVENING - 120),
        )
        service.arrivals["575"] = listOf(item(headsign = "North", scheduled = EVENING + 240))
        service.arrivals["1108"] = listOf(item(scheduled = EVENING + 120))
        val saved = listOf("431", "575", "1108", "900", "missing")
        val board = timeline(service, saved).content(saved.toSet() + "unsaved", now) as StopWidgetContent.Grouped

        assertEquals(listOf(saved), service.multiArrivalCalls)
        assertEquals(listOf(fourth.name, pike.name, empty.name), board.groups.map { it.title })
        val departures = board.groups[1].departures
        assertEquals(listOf("North", "South"), departures.map { it.row.headsign })
        assertEquals(listOf("575", "431"), departures.map { it.stopId })
        assertEquals(listOf("4 min", "5 min"), departures.map { it.row.minutes })
        assertTrue(board.groups.last().departures.isEmpty())
    }

    @Test fun aFailedReadIsUnavailableAndStillLinksToTheStop() = runTest {
        val service = FakePocketService(listOf(pike), setUp = true)
        service.isSetUp = true
        service.failure = PocketException.Storage("disk full")
        val content = timeline(service, listOf("431")).content(emptySet(), now)
        // isSetUp isn't scripted to fail, arrivals is.
        assertEquals(StopWidgetContent.Unavailable("431"), content)
        assertEquals("obapocket://stop?id=431", content.link)
    }

    @Test fun byDefaultASavedStopThatLeftTheScheduleGivesWayToTheNext() = runTest {
        val service = FakePocketService(listOf(pike, fourth), setUp = true)
        val content = timeline(service, listOf("999", "1108", "431")).content(emptySet(), now) as StopWidgetContent.Board
        assertEquals("1108", content.board.stopId)
        // The rest asked for only once the first proved gone.
        assertEquals(listOf(listOf("999"), listOf("1108", "431")), service.multiArrivalCalls)
        service.multiArrivalCalls.clear()
        timeline(service, listOf("1108", "431")).content(emptySet(), now)
        assertEquals(listOf(listOf("1108")), service.multiArrivalCalls)
    }

    @Test fun aFailureAfterTheFirstSavedStopProvedGoneIsAboutTheNext() = runTest {
        val service = FakePocketService(listOf(pike, fourth), setUp = true)
        service.failingStops += "1108"
        val content = timeline(service, listOf("999", "1108", "431")).content(emptySet(), now)
        assertEquals(StopWidgetContent.Unavailable("1108"), content)
        assertEquals("obapocket://stop?id=1108", content.link)
    }

    @Test fun aChosenStopThatLeftTheScheduleSaysSo() = runTest {
        // Gone for good, not a passing problem. A tap opens the app, not
        // a stop the map can't show.
        val service = FakePocketService(listOf(pike), setUp = true)
        val content = timeline(service, listOf("431", "999")).content(setOf("999"), now)
        assertEquals(StopWidgetContent.Gone("999"), content)
        assertNull(content.link)
        // Every saved stop gone: the first of them.
        assertEquals(StopWidgetContent.Gone("998"), timeline(service, listOf("998", "999")).content(emptySet(), now))
    }

    @Test fun boardHasLiveStatusTimeAndALink() = runTest {
        val service = FakePocketService(listOf(pike), setUp = true)
        service.arrivals["431"] = listOf(item(scheduled = EVENING + 240, predicted = EVENING + 240, minutes = 4, status = ArrivalStatus.OnTime))
        val content = timeline(service, listOf("431")).content(emptySet(), now) as StopWidgetContent.Board
        assertTrue(content.board.isLive)
        assertEquals(formatter.time(EVENING), content.board.asOf)
        assertEquals("4 min", content.board.rows.single().minutes)
        assertEquals("obapocket://stop?id=431", content.link)

        service.realtime = RealtimeStatus.NotConfigured
        val scheduled = timeline(service, listOf("431")).sync(emptySet(), now).afterRefresh(null)
        assertFalse(scheduled.failed)
        assertFalse((scheduled.sync as WidgetSync.Snapshot).isLive)
    }

    @Test fun countdownUsesTheSnapshotUntilTheRowExpiresAndTheNextDepartureFillsIn() = runTest {
        val service = FakePocketService(listOf(pike), setUp = true)
        service.arrivals["431"] = listOf(60L, 180L, 300L).map { item(scheduled = EVENING + it) }
        val snapshot = timeline(service, listOf("431")).sync(emptySet(), now)
        fun frame(seconds: Long) = StopWidgetTimeline.render(snapshot, now.plusSeconds(seconds), XmlStrings, RiderFormats.US)
        fun WidgetFrame.board() = (content as StopWidgetContent.Board).board

        assertEquals(listOf("1 min", "3 min"), frame(0).board().rows.map { it.minutes })
        assertEquals(now.plusSeconds(31), frame(0).nextChange)
        assertEquals("1 min", frame(30).board().rows.first().minutes)
        assertEquals("now", frame(31).board().rows.first().minutes)
        assertEquals(now.plusSeconds(90), frame(31).nextChange)
        assertEquals("now", frame(89).board().rows.first().minutes)
        assertEquals(listOf("2 min", "4 min"), frame(90).board().rows.map { it.minutes })
        assertEquals(frame(0).board().asOf, frame(90).board().asOf)
        assertNull(frame(330).nextChange)
        assertFalse(frame(330).foundNothing)
        assertEquals(1, service.multiArrivalCalls.size)
    }

    @Test fun aFailedSyncKeepsItsPredictionsAndASuccessfulSyncReplacesThem() = runTest {
        val service = FakePocketService(listOf(pike), setUp = true)
        val departure = item(scheduled = EVENING + 180, predicted = EVENING + 120)
        service.arrivals["431"] = listOf(departure)
        val timeline = timeline(service, listOf("431"))
        val previous = timeline.sync(emptySet(), now) as WidgetSync.Snapshot
        val later = now.plusSeconds(60)
        fun board(result: WidgetRefreshResult) =
            (StopWidgetTimeline.render(requireNotNull(result.sync), later, XmlStrings, RiderFormats.US).content as StopWidgetContent.Board).board

        service.realtime = RealtimeStatus.Unavailable(RealtimeProblem.Offline)
        service.arrivals["431"] = listOf(departure.copy(predictedTime = null))
        val failure = timeline.sync(emptySet(), later)
        assertEquals(WidgetRefreshResult(null, failed = true), failure.afterRefresh(null))
        val retained = failure.afterRefresh(previous)
        assertTrue(retained.failed)
        val failed = board(retained)
        assertEquals("1 min", failed.rows.single().minutes)
        assertEquals(formatter.time(EVENING), failed.asOf)

        service.realtime = RealtimeStatus.Available
        service.arrivals["431"] = listOf(departure.copy(predictedTime = EVENING + 420))
        val success = timeline.sync(emptySet(), later).afterRefresh(previous)
        assertFalse(success.failed)
        val replaced = board(success)
        assertEquals("6 min", replaced.rows.single().minutes)
        assertEquals(formatter.time(later.epochSecond), replaced.asOf)
    }

    @Test fun noBusesIsABoardWithNoRows() = runTest {
        val service = FakePocketService(listOf(pike), setUp = true)
        val result = timeline(service, listOf("431")).sync(emptySet(), now).afterRefresh(null)
        assertFalse(result.failed)
        val frame = StopWidgetTimeline.render(requireNotNull(result.sync), now, XmlStrings, RiderFormats.US)
        assertTrue(frame.foundNothing)
        val content = frame.content as StopWidgetContent.Board
        assertTrue(content.board.rows.isEmpty())
    }

    @Test fun rowsKeepTheNextTwoPerLineAndSkipGoneOrCanceledDepartures() {
        val arrivals = listOf(
            item(scheduled = EVENING - 120, minutes = -2),
            item(route = "1", scheduled = EVENING + 60, predicted = EVENING + 600),
            item(route = "1", scheduled = EVENING + 120, status = ArrivalStatus.Canceled),
            item(route = "2", scheduled = EVENING + 180),
            item(route = "1", scheduled = EVENING + 240),
            item(route = "1", scheduled = EVENING + 300),
            item(route = "2", scheduled = EVENING + 360),
            item(route = "2", scheduled = EVENING + 420),
        )
        val rows = StopWidgetTimeline.rows(arrivals, now, formatter)
        assertEquals(listOf("2", "1", "1", "2"), rows.map { it.route })
        assertEquals(listOf("3 min", "4 min", "5 min", "6 min"), rows.map { it.minutes })
    }

    @Test fun rowsCountMinutesFromTheRefresh() {
        val later = now.plusSeconds(150)
        val rows = StopWidgetTimeline.rows(listOf(item(scheduled = EVENING + 300, predicted = EVENING + 420, minutes = 7)), later, formatter)
        // 270 s from the refresh: rounded as the core rounds, 5 min.
        assertEquals("5 min", rows.single().minutes)
    }

    @Test fun countedRoundsLikeTheCore() {
        val bus = item(scheduled = EVENING + 89)
        assertEquals(1L, bus.counted(now).minutesUntil)
        assertEquals(2L, item(scheduled = EVENING + 90).counted(now).minutesUntil)
        assertEquals(-1L, item(scheduled = EVENING - 31).counted(now).minutesUntil)
        assertEquals(0L, item(scheduled = EVENING - 29).counted(now).minutesUntil)
    }

    @Test fun westlakeAndBothBeaconHillDirectionsHaveEightDepartures() = runTest {
        val westlake = stop("westlake", "Westlake")
        val north = stop("north", "Beacon Hill", direction = "N")
        val south = stop("south", "Beacon Hill", direction = "S")
        val ids = listOf(westlake.id, north.id, south.id)
        val service = FakePocketService(listOf(westlake, north, south), setUp = true)
        fun line(route: String, vararg minutes: Int) = minutes.map { item(route = route, scheduled = EVENING + it * 60L) }
        service.arrivals[westlake.id] = line("1", 1, 5, 9) + line("2", 2, 6, 10)
        service.arrivals[north.id] = line("1", 3, 7, 11)
        service.arrivals[south.id] = line("1", 4, 8, 12)

        val timeline = timeline(service, ids)
        val single = timeline.content(setOf(westlake.id), now) as StopWidgetContent.Board
        assertEquals(listOf("1", "2", "1", "2"), single.board.rows.map { it.route })
        val grouped = timeline.content(ids.toSet(), now) as StopWidgetContent.Grouped
        assertEquals(listOf("Westlake", "Beacon Hill"), grouped.groups.map { it.title })
        assertEquals(listOf(4, 4), grouped.groups.map { it.departures.size })
        val beaconHill = grouped.groups.last().departures
        assertEquals(listOf(north.id, south.id, north.id, south.id), beaconHill.map { it.stopId })
        assertEquals(listOf("3 min", "4 min", "7 min", "8 min"), beaconHill.map { it.row.minutes })
    }

    @Test fun nearbyCombinesPlatformsAndPrefersASecondGroupWithDifferentService() = runTest {
        val north = stop("north", "Main Street", lat = 0.001, lon = 0.0, direction = "N")
        val south = stop("south", "Main Street", lat = 0.002, lon = 0.0)
        val duplicate = stop("duplicate", "First Avenue", lat = 0.004, lon = 0.0)
        val useful = stop("useful", "Main Street", lat = 0.01, lon = 0.0)
        val empty = stop("empty", "Empty", lat = 0.0, lon = 0.0)
        val service = FakePocketService(listOf(useful, duplicate, south, north, empty), setUp = true)
        service.arrivals[north.id] = listOf(item(route = "8", headsign = "North", scheduled = EVENING + 300))
        service.arrivals[south.id] = listOf(item(route = "8", headsign = "South", scheduled = EVENING + 360))
        service.arrivals[duplicate.id] = service.arrivals.getValue(north.id)
        service.arrivals[useful.id] = listOf(item(route = "8", headsign = "Express", scheduled = EVENING + 120))
        service.arrivals[empty.id] = listOf(item(scheduled = EVENING + 60, status = ArrivalStatus.Canceled))

        val timeline = timeline(service, emptyList())
        val snapshot = timeline.syncNearby({ WidgetPosition(0.0, 0.0) }, { now })
        val content = StopWidgetTimeline.render(snapshot, now, XmlStrings, RiderFormats.US).content as StopWidgetContent.Grouped
        assertEquals(listOf(north.id, useful.id), content.groups.map { it.stopId })
        assertEquals(listOf(north.id, south.id), content.groups.first().departures.map { it.stopId })
        assertNull(content.fallbackMeters)
        val expired = StopWidgetTimeline.render(snapshot, now.plusSeconds(390), XmlStrings, RiderFormats.US)
        assertEquals(StopWidgetContent.NoNearbyDepartures, expired.content)

        service.arrivals[useful.id] = emptyList()
        val repeat = timeline.syncNearby({ WidgetPosition(0.0, 0.0) }, { now }) as WidgetSync.Snapshot
        assertEquals(listOf(listOf(north.id, south.id), listOf(duplicate.id)), repeat.nearby?.groups)
    }

    @Test fun nearbyUsesACircularRadiusAndOnlyOneDistantFallbackAcrossTheDateLine() = runTest {
        val here = WidgetPosition(0.0, 179.999)
        val corner = stop("corner", "Outside the 2 km circle", lat = 0.015, lon = -179.986)
        val farther = stop("farther", "Farther stop", lat = 0.03, lon = 179.999)
        val outside = stop("outside", "Outside the 10 km circle", lat = 0.085, lon = 179.95)
        val service = FakePocketService(listOf(outside, farther, corner), setUp = true)
        listOf(corner, farther, outside).forEach { service.arrivals[it.id] = listOf(item(scheduled = EVENING + 300)) }
        val timeline = timeline(service, emptyList())
        val snapshot = timeline.syncNearby({ here }, { now })
        val content = StopWidgetTimeline.render(snapshot, now, XmlStrings, RiderFormats.US).content as StopWidgetContent.Grouped
        assertEquals(listOf(corner.id), content.groups.map { it.stopId })
        assertTrue(requireNotNull(content.fallbackMeters) in 2_300..2_400)

        service.arrivals[corner.id] = emptyList()
        service.arrivals[farther.id] = emptyList()
        val empty = timeline.syncNearby({ here }, { now })
        assertEquals(WidgetSync.Message(StopWidgetContent.NoNearbyDepartures), empty)
        assertTrue(service.multiArrivalCalls.flatten().none { it == outside.id })
    }

    @Test fun nearbyRetriesASampledMapQueryAndReportsUnavailableLocation() = runTest {
        val near = stop("near", "Closest stop", lat = 0.0, lon = 0.0)
        val others = List(512) { stop("other-$it", "Other $it", lat = 0.005, lon = 0.0) }
        val service = FakePocketService(others + near, setUp = true)
        service.arrivals[near.id] = listOf(item(scheduled = EVENING + 300))
        val timeline = timeline(service, emptyList())
        assertEquals(
            WidgetSync.Message(StopWidgetContent.NearbyLocationUnavailable),
            timeline.syncNearby({ null }, { now }),
        )
        assertTrue(service.boundsQueries.isEmpty())
        val match = timeline.syncNearby({ WidgetPosition(0.0, 0.0) }, { now }) as WidgetSync.Snapshot
        assertEquals(listOf(near.id), match.boards.map { it.stopId })
        assertEquals(2, service.boundsQueries.size)
    }

    @Test fun linksRoundTrip() {
        assertEquals("obapocket://stop?id=431", PocketLink.stop("431"))
        assertEquals("431", PocketLink.stopId("obapocket://stop?id=431"))
        assertEquals("1_431 & co", PocketLink.stopId(PocketLink.stop("1_431 & co")))
        assertNull(PocketLink.stopId("obapocket://stop?id="))
        assertNull(PocketLink.stopId("obapocket://map?id=431"))
        assertNull(PocketLink.stopId("https://stop?id=431"))
        assertNull(PocketLink.stopId(null))
        assertNull(PocketLink.stopId("not a link"))
    }
}
