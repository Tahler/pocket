package org.onebusaway.pocket.widget

import android.Manifest
import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.glance.appwidget.GlanceAppWidgetManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.onebusaway.pocket.R
import org.onebusaway.pocket.core.Pocket
import org.onebusaway.pocket.model.ResourceStrings
import org.onebusaway.pocket.model.stopMeta
import org.onebusaway.pocket.ui.PrimaryButton
import org.onebusaway.pocket.ui.map.LocationPermission
import org.onebusaway.pocket.ui.theme.PocketTheme
import org.onebusaway.pocket.ui.theme.pocketColors

/**
 * Choosing the stops a widget shows, from My Stops or nearby: when the widget is
 * reconfigured (or added, on launchers that ask). Unchosen, a widget shows
 * the first saved stop.
 */
class ChooseStopActivity : ComponentActivity() {
    private data class Choice(val id: String, val name: String, val meta: String)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val appWidgetId = intent?.extras?.getInt(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        // Backing out leaves the widget as it was (or not added).
        setResult(Activity.RESULT_CANCELED, result)
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }
        val chosen = WidgetData.chosenStops(this, appWidgetId)
        val wasNearby = WidgetData.isNearby(this, appWidgetId)
        setContent {
            PocketTheme {
                val scope = rememberCoroutineScope()
                var choices by remember { mutableStateOf<List<Choice>?>(null) }
                var selection by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
                var nearby by rememberSaveable { mutableStateOf(wasNearby) }
                var saving by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    val loaded = loadChoices()
                    if (selection == null) {
                        selection = ArrayList(loaded.map { it.id }.filter { it in chosen }.ifEmpty {
                            loaded.take(1).map { it.id }
                        })
                    }
                    choices = loaded
                }
                val selected = selection.orEmpty().toSet()
                fun finishWith(nearby: Boolean) {
                    if (saving) return
                    saving = true
                    scope.launch {
                        WidgetData.choose(this@ChooseStopActivity, appWidgetId, selected, nearby)
                        val glanceId = GlanceAppWidgetManager(this@ChooseStopActivity).getGlanceIdBy(appWidgetId)
                        StopWidget.redraw(this@ChooseStopActivity, glanceId)
                        if (nearby && WidgetLocation.isAllowed(this@ChooseStopActivity)) {
                            WidgetRefresh.manual(this@ChooseStopActivity, appWidgetId)
                        }
                        setResult(Activity.RESULT_OK, result)
                        finish()
                    }
                }
                val background = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
                    finishWith(nearby = true)
                }
                fun requestBackgroundOrFinish() {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                        LocationPermission.hasPermission(this@ChooseStopActivity) && !WidgetLocation.isAllowed(this@ChooseStopActivity)
                    ) {
                        background.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                    } else {
                        finishWith(nearby = true)
                    }
                }
                val foreground = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
                    requestBackgroundOrFinish()
                }
                ChooseStopScreen(
                    choices, selected, nearby, saving,
                    onToggle = { id -> selection = ArrayList(if (id in selected) selected - id else selected + id) },
                    onMode = { nearby = it },
                    onOpenSettings = {
                        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))
                    }.takeIf { !WidgetLocation.isAllowed(this@ChooseStopActivity) },
                    onDone = {
                        when {
                            !nearby -> finishWith(nearby = false)
                            LocationPermission.hasPermission(this@ChooseStopActivity) -> requestBackgroundOrFinish()
                            else -> foreground.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                        }
                    },
                    onCancel = ::finish,
                )
            }
        }
    }

    /** My Stops, named as in the app; stops no longer in the schedule are left out. */
    private suspend fun loadChoices(): List<Choice> = withContext(Dispatchers.IO) {
        val ids = WidgetData.savedStopIds(this@ChooseStopActivity)
        val strings = ResourceStrings(this@ChooseStopActivity)
        val pocket = runCatching { Pocket.reader(WidgetData.sharedDir(this@ChooseStopActivity).path) }.getOrNull()
            ?: return@withContext emptyList()
        pocket.use { reader ->
            ids.mapNotNull { id ->
                runCatching { reader.stop(id) }.getOrNull()?.let { Choice(id, it.name, stopMeta(it, strings)) }
            }
        }
    }

    @Composable
    private fun ChooseStopScreen(
        choices: List<Choice>?, chosen: Set<String>, nearby: Boolean, saving: Boolean,
        onToggle: (String) -> Unit, onMode: (Boolean) -> Unit, onOpenSettings: (() -> Unit)?,
        onDone: () -> Unit, onCancel: () -> Unit,
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    stringResource(R.string.widget_choose_stop),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.padding(horizontal = 16.dp).semantics { heading() },
                )
                Column(Modifier.selectableGroup()) {
                    StopMode(stringResource(R.string.my_stops), !nearby, !saving) { onMode(false) }
                    StopMode(stringResource(R.string.widget_nearby_stops), nearby, !saving) { onMode(true) }
                }
                if (nearby) {
                    Text(
                        stringResource(R.string.widget_nearby_detail),
                        color = pocketColors.secondaryText,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                    if (onOpenSettings != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        Text(
                            stringResource(R.string.widget_nearby_location_detail),
                            color = pocketColors.secondaryText,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                        TextButton(onClick = onOpenSettings, enabled = !saving, modifier = Modifier.padding(horizontal = 8.dp)) {
                            Text(stringResource(R.string.widget_location_settings))
                        }
                    }
                } else {
                    SavedChoices(choices, chosen, saving, onToggle)
                }
                if (nearby || choices != null) {
                    val canSave = nearby || choices.orEmpty().isEmpty() || choices.orEmpty().any { it.id in chosen }
                    PrimaryButton(
                        onClick = onDone, enabled = !saving && canSave,
                        modifier = Modifier.padding(horizontal = 16.dp).testTag("widget-done"),
                    ) {
                        Text(stringResource(R.string.done))
                    }
                }
                TextButton(onClick = onCancel, enabled = !saving, modifier = Modifier.padding(horizontal = 8.dp).heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.cancel))
                }
            }
        }
    }

    @Composable
    private fun StopMode(label: String, selected: Boolean, enabled: Boolean, onSelect: () -> Unit) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected, onClick = null, enabled = enabled)
            Text(label, style = MaterialTheme.typography.titleMedium)
        }
    }

    @Composable
    private fun SavedChoices(choices: List<Choice>?, chosen: Set<String>, saving: Boolean, onToggle: (String) -> Unit) {
        Text(
            stringResource(R.string.widget_choose_stops_detail),
            color = pocketColors.secondaryText,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        if (choices?.isEmpty() == true) {
            Text(stringResource(R.string.widget_no_saved_stops), modifier = Modifier.padding(16.dp))
        }
        choices?.forEachIndexed { index, choice ->
            if (index > 0) HorizontalDivider(Modifier.padding(start = 16.dp))
            val isChosen = choice.id in chosen
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .toggleable(value = isChosen, enabled = !saving, role = Role.Checkbox) { onToggle(choice.id) }
                    .testTag("widget-stop-${choice.id}")
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(choice.name, style = MaterialTheme.typography.titleMedium)
                    Text(choice.meta, style = MaterialTheme.typography.bodySmall, color = pocketColors.secondaryText)
                }
                Checkbox(checked = isChosen, onCheckedChange = null, enabled = !saving)
            }
        }
    }
}
