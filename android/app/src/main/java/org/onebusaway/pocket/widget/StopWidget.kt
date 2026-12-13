package org.onebusaway.pocket.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.icu.text.MeasureFormat
import android.icu.text.NumberFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.currentState
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextDecoration
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import org.onebusaway.pocket.MainActivity
import org.onebusaway.pocket.R
import org.onebusaway.pocket.model.ArrivalRow
import org.onebusaway.pocket.model.ArrivalWindow
import org.onebusaway.pocket.model.PocketLink
import org.onebusaway.pocket.model.ResourceStrings
import org.onebusaway.pocket.model.StopWidgetContent
import org.onebusaway.pocket.model.StopWidgetDeparture
import org.onebusaway.pocket.model.StopWidgetGroup
import org.onebusaway.pocket.service.rawStopId
import org.onebusaway.pocket.ui.theme.DarkPocketColors
import org.onebusaway.pocket.ui.theme.LightPocketColors

/**
 * The home screen widget: a saved stop's next buses, as on the iPhone. The
 * small size shows the next bus large and the two after it; the medium,
 * up to four buses with where they're going.
 */
class StopWidget : GlanceAppWidget() {
    // Use the launcher's full allocation, especially for the scrollable board.
    override val sizeMode = SizeMode.Exact

    override val stateDefinition = PreferencesGlanceStateDefinition

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val firstStamp = getAppWidgetState<Preferences>(context, id)[REFRESHED]
        val first = WidgetData.content(context, appWidgetId)
        provideContent {
            // Both syncs and countdown ticks publish the latest snapshot.
            val stamp = currentState(REFRESHED)
            var content by remember { mutableStateOf(first) }
            LaunchedEffect(stamp) {
                if (stamp != firstStamp) content = WidgetData.content(context, appWidgetId)
            }
            StopWidgetView(content, appWidgetId)
        }
    }

    companion object {
        private val REFRESHED = longPreferencesKey("refreshed")

        suspend fun redraw(context: Context, id: GlanceId) {
            updateAppWidgetState(context, id) { it[REFRESHED] = System.nanoTime() }
            StopWidget().update(context, id)
        }

        val WIDE_WIDTH = 250.dp
    }
}

class StopWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = StopWidget()

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        appWidgetIds.forEach {
            WidgetRefresh.countdown(context, it, null)
            WidgetRefresh.cancelManual(context, it)
        }
        WidgetData.forget(context, appWidgetIds)
    }
}

// Colours: the app's, light and dark with the system.

private fun both(light: Color, dark: Color) = ColorProvider(day = light, night = dark)

private val background = both(LightPocketColors.card, DarkPocketColors.card)
private val primary = both(Color.Black, Color.White)
private val secondary = both(LightPocketColors.secondaryText, DarkPocketColors.secondaryText)
private val accent = both(LightPocketColors.pin, DarkPocketColors.pin)
private val buttonFill = both(LightPocketColors.brandFill, DarkPocketColors.brandFill)
private val buttonText = both(LightPocketColors.onBrandFill, DarkPocketColors.onBrandFill)
private val buttonBusyFill = both(LightPocketColors.panel, DarkPocketColors.panel)

@Composable
private fun StopWidgetView(display: WidgetData.Display, appWidgetId: Int) {
    val context = LocalContext.current
    val content = display.content
    val groups = when (content) {
        is StopWidgetContent.Board -> listOf(
            StopWidgetGroup(content.board.title, content.board.stopId, content.board.rows.map { StopWidgetDeparture(content.board.stopId, it) }),
        )
        is StopWidgetContent.Grouped -> content.groups
        else -> emptyList()
    }
    val hasDepartures = groups.any { it.departures.isNotEmpty() }
    val refreshScreen = groups.isNotEmpty() || display.failed || content == null ||
        content == StopWidgetContent.NoNearbyDepartures || content == StopWidgetContent.NearbyLocationUnavailable
    val backgroundAction = when {
        content == StopWidgetContent.NearbyLocationPermission -> GlanceModifier.clickable(actionStartActivity(
            Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE, "obapocket://widget/$appWidgetId".toUri(), context, ChooseStopActivity::class.java)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId),
        ))
        refreshScreen && !hasDepartures && !display.refreshing -> GlanceModifier.clickable(actionRunCallback<RefreshDeparturesAction>())
        !refreshScreen -> GlanceModifier.clickable(actionStartActivity(Intent(context, MainActivity::class.java)))
        else -> GlanceModifier
    }
    Box(
        GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .cornerRadius(16.dp)
            .background(background)
            .then(backgroundAction)
            .padding(12.dp),
    ) {
        when {
            hasDepartures -> {
                val (asOf, live) = when (content) {
                    is StopWidgetContent.Board -> content.board.asOf to content.board.isLive
                    is StopWidgetContent.Grouped -> content.asOf to content.isLive
                    else -> error("Departures require a board")
                }
                GroupedBoard(groups, asOf, live, display, (content as? StopWidgetContent.Grouped)?.fallbackMeters)
            }
            refreshScreen -> RefreshScreen(display)
            content == StopWidgetContent.NotSetUp -> WidgetMessage(context.getString(R.string.widget_not_set_up))
            content == StopWidgetContent.NoSavedStops -> WidgetMessage(context.getString(R.string.widget_no_saved_stops))
            content == StopWidgetContent.NearbyLocationPermission ->
                WidgetMessage(context.getString(R.string.widget_nearby_location_permission))
            content is StopWidgetContent.Gone -> WidgetMessage(
                context.getString(R.string.my_stops_gone),
                title = context.getString(R.string.stop_number, rawStopId(content.stopId)),
            )
        }
    }
}

@Composable
private fun RefreshScreen(display: WidgetData.Display) {
    val context = LocalContext.current
    val label = when {
        display.refreshing -> R.string.widget_refreshing
        display.failed -> R.string.widget_try_again
        else -> R.string.widget_find_departures
    }
    val message = when {
        display.refreshing -> null
        display.failed -> R.string.widget_refresh_error
        display.content == StopWidgetContent.NoNearbyDepartures -> R.string.widget_no_nearby_departures
        display.content == StopWidgetContent.NearbyLocationUnavailable -> R.string.widget_nearby_location_unavailable
        display.foundNothing -> R.string.widget_no_upcoming_departures
        else -> null
    }
    Column(
        GlanceModifier.fillMaxSize(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (message != null) {
            Text(context.getString(message), style = TextStyle(fontSize = 12.sp, color = secondary, textAlign = TextAlign.Center))
            Spacer(GlanceModifier.height(6.dp))
        }
        RefreshButton(
            context.getString(label),
            refreshing = display.refreshing,
        )
    }
}

@Composable
private fun RefreshButton(
    label: String,
    refreshing: Boolean,
    modifier: GlanceModifier = GlanceModifier,
    compact: Boolean = false,
) {
    Box(
        modifier
            .cornerRadius(12.dp)
            .background(if (refreshing) buttonBusyFill else buttonFill)
            .padding(horizontal = if (compact) 10.dp else 12.dp, vertical = if (compact) 6.dp else 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = TextStyle(
                fontSize = if (compact) 12.sp else 14.sp,
                color = if (refreshing) secondary else buttonText,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            ),
        )
    }
}

@Composable
private fun isLargeText(): Boolean = LocalContext.current.resources.configuration.fontScale >= 1.3f

@Composable
private fun noBuses(): String = ArrivalWindow.noBuses(ResourceStrings(LocalContext.current))

@Composable
private fun StopTitle(title: String, size: TextUnit) {
    Text(title, style = TextStyle(fontSize = size, fontWeight = FontWeight.Medium, color = primary), maxLines = 1)
}

/** Keep the refresh timestamp visible while scrolling through departures. */
@Composable
private fun GroupedBoard(
    groups: List<StopWidgetGroup>, asOf: String, isLive: Boolean, display: WidgetData.Display, fallbackMeters: Int?,
) {
    val context = LocalContext.current
    val compact = LocalSize.current.width < StopWidget.WIDE_WIDTH
    fun openStop(stopId: String) = actionStartActivity(
        Intent(Intent.ACTION_VIEW, PocketLink.stop(stopId).toUri(), context, MainActivity::class.java),
    )
    Column(GlanceModifier.fillMaxSize()) {
        LazyColumn(GlanceModifier.fillMaxWidth().defaultWeight()) {
            groups.forEach { group ->
                item {
                    Column(GlanceModifier.fillMaxWidth().clickable(openStop(group.stopId)).padding(vertical = 3.dp)) {
                        StopTitle(group.title, if (compact) 12.sp else 14.sp)
                        if (fallbackMeters != null) {
                            val locale = context.resources.configuration.locales[0]
                            val number = NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 1 }
                            val distance = MeasureFormat.getInstance(locale, MeasureFormat.FormatWidth.SHORT, number)
                                .formatMeasures(Measure(fallbackMeters / 1_000.0, MeasureUnit.KILOMETER))
                            Text(context.getString(R.string.widget_stop_distance, distance), style = TextStyle(fontSize = 10.sp, color = secondary))
                        }
                    }
                }
                if (group.departures.isEmpty()) {
                    item { Text(noBuses(), style = TextStyle(fontSize = 12.sp, color = secondary), maxLines = 2) }
                }
                group.departures.forEach { departure ->
                    item {
                        DepartureRow(
                            departure.row,
                            GlanceModifier.clickable(openStop(departure.stopId)).padding(vertical = 2.dp),
                            compact,
                        )
                    }
                }
            }
        }
        Row(
            GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalAlignment = Alignment.End,
        ) {
            if (display.failed && !display.refreshing) {
                Text(
                    context.getString(R.string.widget_refresh_failed),
                    modifier = GlanceModifier.defaultWeight(),
                    style = TextStyle(fontSize = 10.sp, color = secondary),
                )
            } else if (!isLive && !display.refreshing) {
                Text(
                    context.getString(R.string.agencies_schedule_only),
                    modifier = GlanceModifier.defaultWeight(),
                    style = TextStyle(fontSize = 10.sp, color = secondary),
                )
            }
            val refresh = if (display.refreshing) GlanceModifier else GlanceModifier
                .clickable(actionRunCallback<RefreshDeparturesAction>())
                .semantics { contentDescription = context.getString(R.string.widget_refresh_spoken, asOf) }
            RefreshButton(
                if (display.refreshing) context.getString(R.string.widget_refreshing) else "↻ $asOf",
                refreshing = display.refreshing,
                modifier = refresh,
                compact = true,
            )
        }
    }
}

@Composable
private fun DepartureRow(row: ArrivalRow, modifier: GlanceModifier, compact: Boolean = false) {
    Row(
        modifier.fillMaxWidth().semantics { contentDescription = row.accessibilityLabel },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RouteBadge(row)
        Spacer(GlanceModifier.width(if (compact) 3.dp else 8.dp))
        Text(
            row.headsign,
            style = TextStyle(
                fontSize = if (compact) 11.sp else 13.sp,
                color = if (row.isCanceled) secondary else primary,
                textDecoration = if (row.isCanceled) TextDecoration.LineThrough else TextDecoration.None,
            ),
            maxLines = if (compact) 2 else 1,
            modifier = GlanceModifier.defaultWeight(),
        )
        Spacer(GlanceModifier.width(if (compact) 2.dp else 4.dp))
        Minutes(row, if (compact) 12.sp else 15.sp, if (compact) 9.sp else 11.sp)
    }
}

/** The route in the agency's colours (the reverse of the text, without them). */
@Composable
private fun RouteBadge(row: ArrivalRow) {
    val fill = row.badge?.let { ColorProvider(Color(it.background.argb)) } ?: both(Color.Black, Color.White)
    val text = row.badge?.let { ColorProvider(Color(it.text.argb)) } ?: both(Color.White, Color.Black)
    Box(
        GlanceModifier.background(fill).cornerRadius(5.dp).padding(horizontal = 5.dp, vertical = 1.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(row.route, style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Bold, color = text), maxLines = 1)
    }
}

/** "4 min", with the number large. */
@Composable
private fun Minutes(row: ArrivalRow, numberSize: TextUnit, unitSize: TextUnit) {
    val number = row.minutesNumber
    if (number == null) {
        Text(row.minutes, style = TextStyle(fontSize = numberSize, fontWeight = FontWeight.Bold, color = secondary), maxLines = 1)
        return
    }
    // The unit may come before or after the number in the translated text.
    val at = row.minutes.indexOf(number)
    val before = if (at > 0) row.minutes.substring(0, at).trim() else ""
    val after = if (at >= 0) row.minutes.substring(at + number.length).trim() else ""
    Row(verticalAlignment = Alignment.Bottom) {
        if (before.isNotEmpty()) Text("$before ", style = TextStyle(fontSize = unitSize, fontWeight = FontWeight.Medium, color = secondary), maxLines = 1)
        Text(number, style = TextStyle(fontSize = numberSize, fontWeight = FontWeight.Bold, color = secondary), maxLines = 1)
        if (after.isNotEmpty()) Text(" $after", style = TextStyle(fontSize = unitSize, fontWeight = FontWeight.Medium, color = secondary), maxLines = 1)
    }
}

/** Why there are no buses to show, with the app's bus. */
@Composable
private fun WidgetMessage(text: String, title: String? = null) {
    Column(GlanceModifier.fillMaxSize()) {
        if (!isLargeText()) {
            Image(
                ImageProvider(R.drawable.ic_widget_bus),
                contentDescription = null,
                colorFilter = ColorFilter.tint(accent),
                modifier = GlanceModifier.size(24.dp),
            )
            Spacer(GlanceModifier.height(6.dp))
        }
        if (title != null) {
            Text(title, style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Bold, color = primary), maxLines = 1)
            Spacer(GlanceModifier.height(4.dp))
        }
        Text(text, style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium, color = primary))
    }
}
