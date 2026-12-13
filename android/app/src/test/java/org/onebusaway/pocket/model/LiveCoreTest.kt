package org.onebusaway.pocket.model

import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.onebusaway.pocket.core.FeedConfig
import org.onebusaway.pocket.core.Pocket
import org.onebusaway.pocket.core.PocketException
import org.onebusaway.pocket.core.RealtimeStatus
import org.onebusaway.pocket.core.SetupProgress
import org.onebusaway.pocket.service.LivePocketService
import org.onebusaway.pocket.service.FeedFiles
import org.onebusaway.pocket.service.rawStopId
import org.onebusaway.pocket.service.MemoryStore
import org.onebusaway.pocket.service.SavedStops

/**
 * The app's models against the real Rust core, built for this computer by
 * scripts/build-android.sh (`mise run android-core`) and loaded through
 * JNA, with the repo's GTFS fixture feed.
 */
class LiveCoreTest {
    private val dir: File = Files.createTempDirectory("pocket").toFile()

    @After fun cleanUp() {
        dir.deleteRecursively()
    }

    /** crates/oba-pocket-db/tests/fixtures/gtfs, zipped. */
    private fun fixtureZip(): File {
        val gtfs = File("../../crates/oba-pocket-db/tests/fixtures/gtfs")
        val zip = File(dir, "gtfs.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            gtfs.listFiles { f -> f.name.endsWith(".txt") }!!.forEach { file ->
                out.putNextEntry(ZipEntry(file.name))
                file.inputStream().use { it.copyTo(out) }
                out.closeEntry()
            }
        }
        return zip
    }

    @Test fun upgradeAndWidgetReadersKeepBothSchedulesWithTheSameStopNumbers() = runTest {
        val files = FeedFiles(dir)
        val zip = fixtureZip()
        val config = FeedConfig("file://${zip.absolutePath}", null, emptyList())
        files.open("").use { it.setup(config) {} }
        val saved = SavedStops(MemoryStore()).apply { toggle("1000") }
        val second = java.util.UUID.randomUUID().toString()
        files.open(second).use { it.setup(config) {} }
        // Neither the app nor the widget should need to reimport on launch.
        zip.delete()
        val now = Instant.ofEpochSecond(1_796_076_000)
        val key = files.read { stops ->
            val results = stops.searchStops("pike", 10u).stops.filter { rawStopId(it.id) == "1000" }
            assertEquals(2, results.size)
            val key = results.single { it.id != "1000" }.id
            saved.toggle(key)
            val timeline = StopWidgetTimeline(stops, saved.ids.value, XmlStrings, RiderFormats.US)
            val widget = timeline.sync(saved.ids.value.toSet(), now) as WidgetSync.Snapshot
            assertEquals(saved.ids.value, widget.boards.map { it.stopId })
            val content = StopWidgetTimeline.render(widget, now, XmlStrings, RiderFormats.US).content as StopWidgetContent.Grouped
            assertEquals("3rd Ave & Pike St", content.groups.single().title)
            assertTrue(widget.boards.all { it.arrivals.any { arrival -> arrival.routeName == "E Line" } })
            key
        }
        files.open("").use { original ->
            val app = AppModel(original, saved, XmlStrings, RiderFormats.US, modelScope(), now = { now }, feedFiles = files)
            app.start()
            val map = app.state.value.map!!
            assertEquals(listOf("1000", key), map.state.value.board.map { it.id })
            map.open(PocketLink.stopId(PocketLink.stop(key))!!)
            assertEquals(key, map.state.value.selected?.id)
            app.removeFeed(second)
            assertEquals(listOf("1000"), saved.ids.value)
            assertTrue(original.isSetUp())
        }
        files.read { stops ->
            assertEquals(null, stops.stop(key))
            assertEquals("3rd Ave & Pike St", stops.stop("1000")?.name)
        }
    }

    @Test fun setsUpSearchesAndShowsArrivals() = runTest {
        val service = LivePocketService(Pocket.withDirectories(File(dir, "work").path, File(dir, "shared").path))
        // The list of agencies that comes with the app.
        val seattle = service.findFeeds("king county metro seattle", "US", 5u).first()
        assertTrue(seattle.hasRealtime && seattle.config.staticUrl.startsWith("https://"))
        assertTrue(!service.isSetUp())
        val reports = mutableListOf<SetupProgress>()
        val config = FeedConfig("file://${fixtureZip().absolutePath}", null, emptyList())
        val status = service.setup(config) { synchronized(reports) { reports += it } }
        assertEquals("Metro Transit", status.agencyName)
        assertTrue(service.isSetUp())
        assertEquals(SetupProgress.RealtimeChecked(RealtimeStatus.NotConfigured), reports.last())

        // The models, with the live core.
        val formatter = ArrivalFormatter(status.zone, XmlStrings, RiderFormats.US)
        // 2026-11-30 (a Monday) 14:00 in Seattle, when the fixture's buses run.
        val map = MapModel(service, SavedStops(MemoryStore()), formatter, modelScope()) { Instant.ofEpochSecond(1_796_076_000) }
        map.load()
        val found = service.searchStops("pike", 10u).stops
        assertEquals("3rd Ave & Pike St", found.first().name)
        map.toggleSave("1000")
        map.refreshBoard()
        val board = map.state.value.board.single()
        assertEquals("3rd Ave & Pike St", board.title)
        assertTrue(board.rows.any { it.route == "E Line" && it.minutes == "8 min" })
        assertEquals("Scheduled times · 2:00 PM", map.state.value.boardStatus)

        try {
            service.arrivals("no-such-stop", Instant.ofEpochSecond(1_796_076_000), 35u)
            fail("an unknown stop should fail")
        } catch (e: PocketException.UnknownStop) {
            assertEquals("Stop no-such-stop isn't in this agency's schedule.", riderMessage(e, XmlStrings).replace('’', '\''))
        }

        service.reset()
        assertTrue(!service.isSetUp())
    }
}
