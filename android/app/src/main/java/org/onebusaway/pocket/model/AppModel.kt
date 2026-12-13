package org.onebusaway.pocket.model

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.onebusaway.pocket.R
import org.onebusaway.pocket.core.CatalogFeed
import org.onebusaway.pocket.core.FeedConfig
import org.onebusaway.pocket.service.AppVisibility
import org.onebusaway.pocket.service.CombinedStops
import org.onebusaway.pocket.service.Feed
import org.onebusaway.pocket.service.FeedFiles
import org.onebusaway.pocket.service.KeyValueStore
import org.onebusaway.pocket.service.PocketService
import org.onebusaway.pocket.service.SavedStops

/** The app: which screen is showing, and the models behind each. */
class AppModel(
    private val service: PocketService,
    private val savedStops: SavedStops,
    private val strings: Strings,
    private val formats: RiderFormats,
    private val scope: CoroutineScope,
    private val now: () -> Instant = Instant::now,
    private val deviceZone: ZoneId = ZoneId.systemDefault(),
    private val visibility: AppVisibility = AppVisibility.AlwaysForeground,
    /** Where the last automatic update's time is kept between launches. */
    private val updateStore: KeyValueStore? = null,
    /** The schedule was set up, updated or deleted: the home screen widget redraws. */
    private val onScheduleChanged: () -> Unit = {},
    private val feedFiles: FeedFiles? = null,
    private val newService: (String) -> PocketService = { requireNotNull(feedFiles).open(it) },
    private val onFeedRemoved: (String) -> Unit = {},
) {
    enum class Screen {
        /** Checking whether the app is set up. */
        Launching,
        Welcome,

        /** "Find Your Agency". */
        Agencies,

        /** "Your Agency's Feeds". */
        Feeds,

        /** "Building your map". */
        Building,

        /** The home screen. */
        Map,
    }

    data class State(
        val screen: Screen = Screen.Launching,
        val feedForm: FeedForm = FeedForm(),
        /** The form was submitted with problems: show them. */
        val showsFeedErrors: Boolean = false,
        val setup: SetupModel? = null,
        val map: MapModel? = null,
        /** Settings, while it's open. */
        val feedSettings: Map<String, SettingsModel> = emptyMap(),
        /** The "Want more?" screen. */
        val showsWantMore: Boolean = false,
        val problem: String? = null,
        /** Change Agency is deleting the schedule: don't start an update. */
        val isChangingAgency: Boolean = false,
    ) {
        val settings get() = feedSettings.values.firstOrNull()
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private val current: State get() = _state.value

    var setupJob: Job? = null
        private set

    /** Undoes a canceled setup that finished anyway. */
    var cleanupJob: Job? = null
        private set

    /** The last Settings opened: reopened as is while its Update Now runs. */
    private val lastSettings = mutableMapOf<String, SettingsModel>()
    private var feeds = listOf<Feed>()
    private var pendingFeed: Feed? = null
    private var languages = emptyList<String>()

    /** [showMap] is under way (a double tap on Show the Map). */
    private var showingMap = false

    /** A stop a link (the widget) asked to open before the map showed. */
    private var pendingStopId: String? = null

    /** Where Cancel on "Building your map" goes back to. */
    private var setupOrigin = Screen.Welcome
    private val lastUpdates = mutableMapOf<String, Instant>()
    private fun updateKey(id: String) = LAST_AUTOMATIC_UPDATE_KEY + id

    suspend fun start() {
        val original = if (orNull { service.isSetUp() } == true) Feed("", service) else null
        feeds = listOfNotNull(original) + feedFiles?.additional().orEmpty()
        if (feeds.isNotEmpty()) {
            setLanguages(languages)
            showMap()
        } else {
            _state.update { it.copy(screen = Screen.Welcome) }
        }
    }

    /**
     * Whether the agency is King County Metro, which already has a full
     * OneBusAway (Want more? says so). Before setup, Welcome offers it; on
     * the map with the agency's links unreadable, don't claim it's Seattle.
     */
    val isSeattle: Boolean
        get() = current.map == null || feeds.any { it.status?.config == service.seattlePreset() }

    // Setup

    fun trySeattle() {
        startSetup(service.seattlePreset(), Screen.Welcome)
    }

    fun showAgencies() = _state.update { it.copy(screen = Screen.Agencies, feedSettings = emptyMap(), problem = null) }

    /** The agencies matching [query], those in [country] (the phone's region) first. */
    fun agencies(query: String, country: String?): List<CatalogFeed> =
        service.findFeeds(query, country, 200u).filterNot { installed(it.config) }

    // Metro's catalog entry is a mirror of the Seattle welcome preset.
    private fun installed(config: FeedConfig): Boolean {
        fun source(url: String) = if (url == "https://gtfs.sound.obaweb.org/prod/1_gtfs.zip") service.seattlePreset().staticUrl else url
        return feeds.any { it.status?.config?.let { saved -> source(saved.staticUrl) == source(config.staticUrl) } == true }
    }

    fun choose(agency: CatalogFeed) = startSetup(agency.config, Screen.Agencies)

    fun showFeedForm() = _state.update { it.copy(showsFeedErrors = false, screen = Screen.Feeds) }

    fun backToWelcome() {
        if (current.map == null) {
            _state.update { it.copy(screen = Screen.Welcome) }
        } else {
            _state.update { it.copy(screen = Screen.Map, feedForm = FeedForm()) }
            openSettings()
            pendingStopId?.let { pendingStopId = null; openStop(it) }
        }
    }

    fun dismissProblem() = _state.update { it.copy(problem = null) }

    fun updateFeedForm(form: FeedForm) = _state.update { it.copy(feedForm = form) }

    /** Starts setup with the form's links, or shows its problems. */
    fun submitFeeds(): Boolean {
        val config = current.feedForm.config
        if (config == null) {
            _state.update { it.copy(showsFeedErrors = true) }
            return false
        }
        return startSetup(config, Screen.Feeds)
    }

    fun cancelSetup() {
        val canceled = current.setup
        _state.update { it.copy(screen = setupOrigin, setup = null) }
        canceled ?: return
        val target = pendingFeed ?: return
        pendingFeed = null
        canceled.cancel()
        // Cancel is hidden once the map is built, but progress reaches the
        // screen a moment late and the core's final indexing can't be
        // interrupted, so a cancel can still come too late. The rider asked
        // to stop: undo it, even if they've started another setup since,
        // which waits for this (that one may fail, and mustn't leave this
        // agency installed).
        val running = setupJob
        cleanupJob = scope.launch {
            running?.join()
            val state = canceled.state.value
            val finished = state.finishedDespiteCancel || state.phase == SetupModel.Phase.Finished
            if (finished) {
                orNull { target.service.reset() }
                onScheduleChanged()
            }
            if (target.id.isNotEmpty()) {
                target.close()
                feedFiles?.discard(target.id)
            }
        }
    }

    fun retrySetup() {
        val setup = current.setup ?: return
        setupJob = scope.launch { setup.run() }
    }

    private fun startSetup(config: FeedConfig, origin: Screen): Boolean {
        if (current.setup != null) return false
        if (installed(config)) {
            _state.update { it.copy(problem = strings.get(R.string.feed_installed)) }
            return false
        }
        val target = try {
            if (feeds.isEmpty()) Feed("", service) else {
                val id = UUID.randomUUID().toString()
                Feed(id, newService(id))
            }
        } catch (e: Exception) {
            _state.update { it.copy(problem = riderMessage(e, strings)) }
            return false
        }
        pendingFeed = target
        target.service.setLanguages(languages)
        setupOrigin = origin
        val setup = SetupModel(config, target.service, strings, formats, visibility)
        _state.update { it.copy(setup = setup, screen = Screen.Building) }
        // A canceled setup's undo may be resetting: let it finish first, or
        // the reset would cancel this setup.
        val cleanup = cleanupJob
        setupJob = scope.launch {
            cleanup?.join()
            setup.run()
        }
        return true
    }

    // The map

    /** Shows the map, in the agency's time zone. */
    suspend fun showMap() {
        if (showingMap || current.setup?.let { it.phase != SetupModel.Phase.Finished } == true) return
        showingMap = true
        val map = try {
            pendingFeed?.let { feeds = feeds + it }
            pendingFeed = null
            feeds.forEach { feed -> feed.status = orNull { feed.service.feedStatus() } ?: feed.status }
            val formatter = ArrivalFormatter(feeds.firstOrNull()?.status?.zone ?: deviceZone, strings, formats)
            MapModel(CombinedStops(feeds), savedStops, formatter, scope, store = updateStore, now = now)
        } finally {
            showingMap = false
        }
        _state.update { it.copy(map = map, setup = null, screen = Screen.Map, feedForm = FeedForm(), feedSettings = emptyMap()) }
        showScheduleAge()
        onScheduleChanged()
        map.load()
        if (current.map === map) pendingStopId?.let { id ->
            pendingStopId = null
            map.open(id)
        }
    }

    /**
     * Opens [stopId]'s panel on the map, as the widget's link asks: now if
     * the map is showing, else once it shows. Settings and Want More close.
     */
    fun openStop(stopId: String) {
        _state.update { it.copy(feedSettings = emptyMap(), showsWantMore = false) }
        val map = current.map
        if (map == null || current.screen != Screen.Map) {
            pendingStopId = stopId
            return
        }
        scope.launch { map.open(stopId) }
    }

    // Keeping the schedule current

    /**
     * Downloads a new schedule if the one on the map is a week old or about
     * to run out, as Update Now would (Settings shows its progress). Run
     * when the map shows and whenever the app comes back.
     */
    suspend fun updateScheduleIfOld() {
        if (current.screen != Screen.Map) return
        showScheduleAge()
        for (feed in feeds) {
            if (feed.status == null) {
                feed.status = orNull { feed.service.feedStatus() }
                showScheduleAge()
            }
            if (current.screen != Screen.Map || current.isChangingAgency || feed !in feeds) return
            val status = feed.status ?: continue
            if (!ScheduleAge(status, now()).needsUpdate || lastSettings[feed.id]?.isUpdating == true) continue
            val key = updateKey(feed.id)
            val last = lastUpdates[key] ?: updateStore?.getLong(key)?.let(Instant::ofEpochMilli)
            if (last != null && Duration.between(last, now()) < AUTOMATIC_UPDATE_INTERVAL) continue
            lastUpdates[key] = now()
            updateStore?.putLong(key, lastUpdates.getValue(key).toEpochMilli())
            lastSettings.getOrPut(feed.id) { makeSettings(feed) }.updateNow()
        }
    }

    /** Warns on the map once the schedule has run out. */
    private fun showScheduleAge() {
        current.map?.scheduleNote = feeds.mapNotNull { feed ->
            val age = ScheduleAge(feed.status ?: return@mapNotNull null, now())
            val day = age.lastServiceDay ?: return@mapNotNull null
            if (!age.hasEnded) return@mapNotNull null
            val message = strings.get(R.string.schedule_ran_out, formats.shortDay(day))
            if (feeds.size > 1 && feed.name != null) "${feed.name}: $message" else message
        }.joinToString("\n").ifEmpty { null }
    }

    /** The rider's languages, most wanted first (BCP 47): what service alerts are shown in. */
    fun setLanguages(tags: List<String>) {
        languages = tags
        feeds.forEach { it.service.setLanguages(tags) }
        pendingFeed?.service?.setLanguages(tags)
    }

    /**
     * The rider chose another language (or clock setting): text already
     * written in the old one (times, "2 minutes ago") is written again.
     */
    fun languageChanged() {
        showScheduleAge()
        onScheduleChanged()
        scope.launch {
            current.map?.refresh()
            current.feedSettings.values.forEach { it.load() }
        }
    }

    // Settings

    fun openSettings() {
        val settings = feeds.associate { feed ->
            val last = lastSettings[feed.id]
            val model = last?.takeIf { it.isUpdating || it.state.value.updateFailure != null } ?: makeSettings(feed)
            lastSettings[feed.id] = model
            feed.id to model
        }
        _state.update { it.copy(problem = null, feedSettings = settings) }
    }

    fun closeSettings() = _state.update { it.copy(feedSettings = emptyMap()) }

    fun setWantMore(shown: Boolean) = _state.update { it.copy(showsWantMore = shown) }

    private fun makeSettings(feed: Feed): SettingsModel {
        val settings = SettingsModel(feed.service, strings, formats, now, deviceZone, visibility)
        settings.onUpdated = {
            // Unreadable just now: keep the old one, so updates by itself
            // and the ran-out warning carry on.
            orNull { feed.service.feedStatus() }?.let { feed.status = it }
            showScheduleAge()
            onScheduleChanged()
            current.map?.load()
        }
        return settings
    }

    /** "Change Agency (Start Over)": deletes the schedule and saved stops. */
    suspend fun changeAgency() = removeFeed(feeds.single().id)

    suspend fun removeFeed(id: String) {
        val feed = feeds.find { it.id == id } ?: return
        if (current.isChangingAgency || lastSettings.values.any { it.isUpdating }) return
        _state.update { it.copy(isChangingAgency = true, problem = null) }
        try {
            try {
                feed.service.reset()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Failed before anything was gone: still set up, so say why
                // and stay. Failed partway: the map can't work without its
                // files, so finish starting over (setup clears what's left).
                if (feed.service.isSetUp()) {
                    // Its files may have changed even so.
                    onScheduleChanged()
                    _state.update { it.copy(problem = riderMessage(e, strings)) }
                    return
                }
            }
            feeds = feeds - feed
            if (id.isNotEmpty()) {
                feed.close()
                feedFiles?.discard(id)
            }
            onFeedRemoved(id)
            lastSettings.remove(id)
            lastUpdates.remove(updateKey(id))
            updateStore?.putLong(updateKey(id), null)
            if (feeds.isNotEmpty()) {
                savedStops.removeFeed(id)
                showMap()
                return
            }
            savedStops.removeAll()
            // Starting over: the next agency opens on its whole area.
            current.map?.forgetPlace()
            updateStore?.putStringList(MapModel.LAST_REGION_KEY, null)
            onScheduleChanged()
            _state.update {
                it.copy(feedSettings = emptyMap(), map = null, feedForm = FeedForm(), screen = Screen.Welcome)
            }
        } finally {
            _state.update { it.copy(isChangingAgency = false) }
        }
    }

    /** Runs [block] in the app's scope, outliving any screen. */
    fun launch(block: suspend AppModel.() -> Unit): Job = scope.launch { block() }

    companion object {
        /** Waits this long between updates the app starts by itself, so a feed that's down isn't downloaded on every visit. */
        val AUTOMATIC_UPDATE_INTERVAL: Duration = Duration.ofHours(1)
        const val LAST_AUTOMATIC_UPDATE_KEY = "lastAutomaticUpdate"
    }
}
