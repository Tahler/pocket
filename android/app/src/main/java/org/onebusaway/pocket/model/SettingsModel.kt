package org.onebusaway.pocket.model

import java.net.URI
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.onebusaway.pocket.R
import org.onebusaway.pocket.core.RealtimeCheck
import org.onebusaway.pocket.core.RealtimeStatus
import org.onebusaway.pocket.service.AppVisibility
import org.onebusaway.pocket.service.PocketService

/** Settings: the feed's status, Update Now, and storage. */
class SettingsModel(
    private val service: PocketService,
    private val strings: Strings,
    private val formats: RiderFormats,
    private val now: () -> Instant = Instant::now,
    /** The phone's time zone: when the schedule was downloaded is the rider's day. */
    private val deviceZone: ZoneId = ZoneId.systemDefault(),
    private val visibility: AppVisibility = AppVisibility.AlwaysForeground,
) {
    data class State(
        val agencyName: String = "",
        /** The last real-time fetch, as of load; [realtimeLine] words it. */
        val lastRealtime: RealtimeCheck? = null,
        val loaded: Boolean = false,
        val scheduleLine: String = "",
        val storage: String = "",
        val problem: String? = null,
        /** The update in progress, if any. */
        val update: SetupModel? = null,
        val preparing: Boolean = false,
        /** Why the last update failed. */
        val updateFailure: String? = null,
    ) {
        val isUpdating: Boolean get() = preparing || update != null
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    val isUpdating: Boolean get() = _state.value.isUpdating

    /** Called after Update Now succeeds, so the map reloads; the update ends once it returns. */
    var onUpdated: suspend () -> Unit = {}

    suspend fun load() {
        try {
            val status = service.feedStatus()
            val name = status.agencyName
                ?: runCatching { URI(status.config.staticUrl).host }.getOrNull()
                ?: strings.get(R.string.settings_your_agency)
            _state.update {
                it.copy(
                    agencyName = name,
                    lastRealtime = status.lastRealtime,
                    loaded = true,
                    scheduleLine = updatedText(status.importedAt),
                    storage = fileSize(status.storageBytes.toLong(), strings, formats),
                    problem = null,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(problem = riderMessage(e, strings)) }
        }
    }

    /** Downloads the schedule again with the saved links. */
    suspend fun updateNow() {
        if (isUpdating) return
        _state.update { it.copy(preparing = true) }
        try {
            val config = orNull { service.savedConfig() } ?: return
            val setup = SetupModel(config, service, strings, formats, visibility)
            _state.update { it.copy(update = setup, updateFailure = null, preparing = false) }
            setup.run()
            when (val phase = setup.phase) {
                is SetupModel.Phase.Failed -> _state.update { it.copy(updateFailure = phase.message) }
                SetupModel.Phase.Finished -> onUpdated()
                else -> {}
            }
        } finally {
            _state.update { it.copy(update = null, preparing = false) }
        }
        load()
    }

    /**
     * "Real-time working · fetched 2 minutes ago", as of now: call it again
     * as time passes (the screen does, each second) to keep it current.
     */
    fun realtimeLine(): String = _state.value.let { if (it.loaded) realtimeText(it.lastRealtime) else "" }

    private fun realtimeText(check: RealtimeCheck?): String {
        if (check == null) return strings.get(R.string.settings_realtime_not_checked)
        val checked = Instant.ofEpochSecond(check.checkedAt)
        // A fetch this second (or a moment ahead of the phone's clock).
        val justNow = checked.epochSecond - now().epochSecond > -1
        val elapsed = timeAgo(checked, now(), strings, formats)
        return when (val status = check.status) {
            RealtimeStatus.Available -> if (justNow) {
                strings.get(R.string.settings_realtime_working_just_now)
            } else {
                strings.get(R.string.settings_realtime_working, elapsed)
            }
            is RealtimeStatus.Unavailable -> if (justNow) {
                strings.get(R.string.settings_realtime_problem_just_now, realtimeProblem(status.reason))
            } else {
                strings.get(R.string.settings_realtime_problem, realtimeProblem(status.reason), elapsed)
            }
            RealtimeStatus.NotConfigured -> strings.get(R.string.settings_realtime_none)
        }
    }

    /** "Updated today, 3:12 AM", "Updated yesterday, 3:12 AM", "Updated Nov 21, 3:12 AM". */
    private fun updatedText(unix: Long): String {
        val time = formats.time(unix, deviceZone)
        val day = Instant.ofEpochSecond(unix).atZone(deviceZone).toLocalDate()
        val today = now().atZone(deviceZone).toLocalDate()
        return when (day) {
            today -> strings.get(R.string.settings_updated_today, time)
            today.minusDays(1) -> strings.get(R.string.settings_updated_yesterday, time)
            else -> strings.get(R.string.settings_updated_day, formats.shortDay(day), time)
        }
    }
}
