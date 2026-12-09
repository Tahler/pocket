package org.onebusaway.pocket.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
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
import androidx.compose.ui.unit.DpSize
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
import androidx.glance.text.TextDecoration
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import org.onebusaway.pocket.MainActivity
import org.onebusaway.pocket.R
import org.onebusaway.pocket.model.ArrivalRow
import org.onebusaway.pocket.model.ArrivalTone
import org.onebusaway.pocket.model.ArrivalWindow
import org.onebusaway.pocket.model.PocketLink
import org.onebusaway.pocket.model.ResourceStrings
import org.onebusaway.pocket.model.StopWidgetBoard
import org.onebusaway.pocket.model.StopWidgetContent
import org.onebusaway.pocket.ui.theme.DarkPocketColors
import org.onebusaway.pocket.ui.theme.LightPocketColors

/**
 * The home screen widget: a saved stop's next buses, as on the iPhone. The
 * small size shows the next bus large and the two after it; the medium,
 * up to four buses with where they're going.
 */
class StopWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Responsive(setOf(SMALL, MEDIUM, SMALL_TALL, MEDIUM_TALL))

    override val stateDefinition = PreferencesGlanceStateDefinition

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val firstStamp = getAppWidgetState<Preferences>(context, id)[REFRESHED]
        val first = WidgetData.content(context, appWidgetId)
        provideContent {
            // A running session only recomposes on update: each refresh
            // stamps the state, and the stop's times are read again.
            val stamp = currentState(REFRESHED)
            var content by remember { mutableStateOf(first) }
            LaunchedEffect(stamp) {
                if (stamp != firstStamp) content = WidgetData.content(context, appWidgetId)
            }
            StopWidgetView(content)
        }
    }

    companion object {
        private val REFRESHED = longPreferencesKey("refreshed")

        /** Reads every widget's stop again and redraws it. */
        suspend fun refresh(context: Context) {
            GlanceAppWidgetManager(context).getGlanceIds(StopWidget::class.java).forEach { refresh(context, it) }
        }

        suspend fun refresh(context: Context, id: GlanceId) {
            updateAppWidgetState(context, id) { it[REFRESHED] = System.nanoTime() }
            StopWidget().update(context, id)
        }

        val SMALL = DpSize(110.dp, 110.dp)
        val MEDIUM = DpSize(250.dp, 110.dp)

        /** Launchers with tall cells make a 2x2 widget taller than wide: room for more. */
        val SMALL_TALL = DpSize(110.dp, 180.dp)
        val MEDIUM_TALL = DpSize(250.dp, 180.dp)
    }
}

class StopWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = StopWidget()

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        WidgetRefresh.schedule(context)
    }

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        WidgetRefresh.schedule(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        WidgetRefresh.cancel(context)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        WidgetData.forget(context, appWidgetIds)
    }
}

// Colours: the app's, light and dark with the system.

private fun both(light: Color, dark: Color) = ColorProvider(day = light, night = dark)

private val background = both(LightPocketColors.card, DarkPocketColors.card)
private val primary = both(Color.Black, Color.White)
private val secondary = both(LightPocketColors.secondaryText, DarkPocketColors.secondaryText)
private val accent = both(LightPocketColors.pin, DarkPocketColors.pin)

private fun tone(tone: ArrivalTone) = both(LightPocketColors.tone(tone), DarkPocketColors.tone(tone))

@Composable
fun StopWidgetView(content: StopWidgetContent) {
    val context = LocalContext.current
    val tap = content.link?.let { link ->
        Intent(Intent.ACTION_VIEW, link.toUri(), context, MainActivity::class.java)
    } ?: Intent(context, MainActivity::class.java)
    Box(
        GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .cornerRadius(16.dp)
            .background(background)
            .clickable(actionStartActivity(tap))
            .padding(12.dp),
    ) {
        val wide = LocalSize.current.width >= StopWidget.MEDIUM.width
        when (content) {
            is StopWidgetContent.Board -> if (wide) MediumBoard(content.board) else SmallBoard(content.board)
            is StopWidgetContent.Grouped -> GroupedBoard(content)
            StopWidgetContent.NotSetUp -> WidgetMessage(context.getString(R.string.widget_not_set_up))
            StopWidgetContent.NoSavedStops -> WidgetMessage(context.getString(R.string.widget_no_saved_stops))
            is StopWidgetContent.Unavailable -> WidgetMessage(context.getString(R.string.my_stops_failed))
            is StopWidgetContent.Gone -> WidgetMessage(
                context.getString(R.string.my_stops_gone),
                title = context.getString(R.string.stop_number, content.stopId),
            )
        }
    }
}

/** Taller than the usual 2-cell height: a bus more, and roomier rows. */
@Composable
private fun isTall(): Boolean = LocalSize.current.height >= StopWidget.SMALL_TALL.height

/** Large text: fewer buses, so the rest still fits. */
@Composable
private fun isLargeText(): Boolean = LocalContext.current.resources.configuration.fontScale >= 1.3f

@Composable
private fun noBuses(): String = ArrivalWindow.noBuses(ResourceStrings(LocalContext.current))

@Composable
private fun StopTitle(title: String, size: TextUnit) {
    Text(title, style = TextStyle(fontSize = size, fontWeight = FontWeight.Medium, color = primary), maxLines = 1)
}

/** Small: the next bus large, how it's running, then the ones after it. */
@Composable
private fun SmallBoard(board: StopWidgetBoard) {
    val large = isLargeText()
    val coming = board.split()
    // Without real-time a plain "scheduled" says only what the status line
    // at the bottom does: its room goes to that line's second. "every 10
    // min" still shows: it says more.
    val scheduled = LocalContext.current.getString(R.string.status_scheduled)
    val firstStatus = coming?.first?.status?.takeIf { board.isLive || it != scheduled }
    Column(GlanceModifier.fillMaxSize()) {
        StopTitle(board.title, 12.sp)
        if (coming == null) {
            Text(noBuses(), style = TextStyle(fontSize = 12.sp, color = secondary), maxLines = 3)
        } else {
            val (first, rest) = coming
            Column(GlanceModifier.fillMaxWidth().semantics { contentDescription = first.accessibilityLabel }) {
                Row(GlanceModifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    RouteBadge(first)
                    Spacer(GlanceModifier.defaultWeight())
                    Minutes(first, 24.sp, 12.sp)
                }
                if (firstStatus != null) {
                    Text(firstStatus, style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, color = tone(first.tone)), maxLines = 1)
                }
            }
            rest.take(if (large) (if (isTall()) 1 else 0) else if (isTall()) 3 else 2).forEach { row ->
                Row(
                    GlanceModifier.fillMaxWidth().padding(top = if (isTall()) 4.dp else 0.dp).semantics { contentDescription = row.accessibilityLabel },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        row.route,
                        style = TextStyle(
                            fontSize = 11.sp, fontWeight = FontWeight.Bold, color = primary,
                            textDecoration = if (row.isCanceled) TextDecoration.LineThrough else TextDecoration.None,
                        ),
                        maxLines = 1,
                        modifier = GlanceModifier.defaultWeight(),
                    )
                    Text(row.minutes, style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, color = tone(row.minutesTone)), maxLines = 1)
                }
            }
        }
        Spacer(GlanceModifier.defaultWeight())
        // Two lines if need be: "Scheduled times · 8:52 PM" mustn't lose its
        // time. With the bus's status line shown, it keeps to one: that line
        // has the room.
        Text(board.status, style = TextStyle(fontSize = 10.sp, color = secondary), maxLines = if (firstStatus != null) 1 else 2)
    }
}

/** Medium: up to four buses, each with its badge, where it's going, and minutes. */
@Composable
private fun MediumBoard(board: StopWidgetBoard) {
    val large = isLargeText()
    Column(GlanceModifier.fillMaxSize()) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(GlanceModifier.defaultWeight()) { StopTitle(board.title, 14.sp) }
            Spacer(GlanceModifier.width(8.dp))
            Text(board.status, style = TextStyle(fontSize = 10.sp, color = secondary), maxLines = 1)
        }
        Spacer(GlanceModifier.height(4.dp))
        if (board.rows.isEmpty()) {
            Text(noBuses(), style = TextStyle(fontSize = 13.sp, color = secondary), maxLines = 2)
        }
        val tall = isTall()
        board.rows.take(if (large) (if (tall) 3 else 2) else 4).forEach { row ->
            DepartureRow(row, GlanceModifier.padding(vertical = if (tall) 5.dp else 1.dp))
        }
    }
}

/** Keep the refresh timestamp visible while scrolling through departures. */
@Composable
private fun GroupedBoard(board: StopWidgetContent.Grouped) {
    val context = LocalContext.current
    val compact = LocalSize.current.width < StopWidget.MEDIUM.width
    fun openStop(stopId: String) = actionStartActivity(
        Intent(Intent.ACTION_VIEW, PocketLink.stop(stopId).toUri(), context, MainActivity::class.java),
    )
    Column(GlanceModifier.fillMaxSize()) {
        LazyColumn(GlanceModifier.fillMaxWidth().defaultWeight()) {
            board.groups.forEach { group ->
                item {
                    Box(GlanceModifier.fillMaxWidth().clickable(openStop(group.stopId)).padding(vertical = 3.dp)) {
                        StopTitle(group.title, if (compact) 12.sp else 14.sp)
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
        Text(board.status, style = TextStyle(fontSize = 10.sp, color = secondary), maxLines = if (compact) 2 else 1)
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

/** "4 min", with the number large, in the row's colour. */
@Composable
private fun Minutes(row: ArrivalRow, numberSize: TextUnit, unitSize: TextUnit) {
    val color = tone(row.minutesTone)
    val number = row.minutesNumber
    if (number == null) {
        Text(row.minutes, style = TextStyle(fontSize = numberSize, fontWeight = FontWeight.Bold, color = color), maxLines = 1)
        return
    }
    // The unit may come before or after the number in the translated text.
    val at = row.minutes.indexOf(number)
    val before = if (at > 0) row.minutes.substring(0, at).trim() else ""
    val after = if (at >= 0) row.minutes.substring(at + number.length).trim() else ""
    Row(verticalAlignment = Alignment.Bottom) {
        if (before.isNotEmpty()) Text("$before ", style = TextStyle(fontSize = unitSize, fontWeight = FontWeight.Medium, color = color), maxLines = 1)
        Text(number, style = TextStyle(fontSize = numberSize, fontWeight = FontWeight.Bold, color = color), maxLines = 1)
        if (after.isNotEmpty()) Text(" $after", style = TextStyle(fontSize = unitSize, fontWeight = FontWeight.Medium, color = color), maxLines = 1)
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
