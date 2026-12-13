package org.onebusaway.pocket.model

import org.onebusaway.pocket.R
import org.onebusaway.pocket.core.StopSummary
import org.onebusaway.pocket.service.rawStopId

/** How far ahead the app shows buses. */
object ArrivalWindow {
    /** Arrivals from 5 minutes ago to this many minutes ahead. */
    const val MINUTES: UInt = 35u

    fun noBuses(strings: Strings): String = strings.get(R.string.no_buses, MINUTES.toInt())
}

/** "Southbound · Stop 431". */
fun stopMeta(stop: StopSummary, strings: Strings): String = stopMeta(stop.code ?: rawStopId(stop.id), stop.direction, strings)

/** "Southbound · Stop 431", from the stop's number and compass direction. */
fun stopMeta(number: String, compass: String?, strings: Strings): String {
    val direction = compass?.let { directionName(it, strings) } ?: return stopNumber(number, strings)
    return strings.get(R.string.stop_meta, direction, number)
}

/** "Stop 431". */
fun stopNumber(number: String, strings: Strings): String = strings.get(R.string.stop_number, number)

/** "Southbound", for GTFS's compass directions. */
fun directionName(compass: String, strings: Strings): String? {
    val id = when (compass.uppercase()) {
        "N" -> R.string.direction_n
        "S" -> R.string.direction_s
        "E" -> R.string.direction_e
        "W" -> R.string.direction_w
        "NE" -> R.string.direction_ne
        "NW" -> R.string.direction_nw
        "SE" -> R.string.direction_se
        "SW" -> R.string.direction_sw
        else -> return null
    }
    return strings.get(id)
}
