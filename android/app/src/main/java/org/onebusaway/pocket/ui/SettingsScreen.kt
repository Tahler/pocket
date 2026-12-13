package org.onebusaway.pocket.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import org.onebusaway.pocket.R
import org.onebusaway.pocket.model.AppModel
import org.onebusaway.pocket.model.SettingsModel
import org.onebusaway.pocket.model.SetupModel
import org.onebusaway.pocket.ui.theme.pocketColors

/** Settings: installed schedules and their individual updates. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(app: AppModel, feeds: Map<String, SettingsModel>) {
    val states = feeds.mapValues { (_, model) -> model.state.collectAsStateWithLifecycle().value }
    val appState by app.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    var showsWantMore by rememberSaveable { mutableStateOf(false) }
    val canChangeAgency = states.values.none { it.isUpdating } && !appState.isChangingAgency

    FullScreenDialog(onDismiss = app::closeSettings) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.settings), modifier = Modifier.semantics { heading() }) },
                    navigationIcon = {
                        IconButton(onClick = app::closeSettings, modifier = Modifier.testTag("settings-done")) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.close))
                        }
                    },
                )
            },
        ) { padding ->
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 24.dp),
            ) {
                LinkRow(
                    stringResource(R.string.add_feed), external = false, tag = "add-feed",
                    color = MaterialTheme.colorScheme.primary, enabled = canChangeAgency, onClick = app::showAgencies,
                )
                HorizontalDivider()
                for ((id, settings) in feeds) {
                    val state = states.getValue(id)
                    LaunchedEffect(settings) { settings.load() }
                    Section(R.string.settings_feed_header) {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp).semantics(mergeDescendants = true) {}) {
                            Text(state.agencyName, style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("agency-name"))
                            RealtimeLine(settings, state)
                        }
                        HorizontalDivider()
                        val update = state.update
                        ScheduleRow(
                            status = if (update != null) statusLine(update) else state.updateFailure ?: state.scheduleLine,
                            failed = state.updateFailure != null && state.update == null,
                            isUpdating = state.isUpdating,
                            updateEnabled = canChangeAgency,
                            onUpdate = { app.launch { settings.updateNow() } },
                        )
                        HorizontalDivider()
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 12.dp).semantics(mergeDescendants = true) {},
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(stringResource(R.string.storage_used), modifier = Modifier.weight(1f))
                            Text(state.storage, color = pocketColors.secondaryText)
                        }
                        state.problem?.let { Text(it, color = pocketColors.early, modifier = Modifier.padding(16.dp)) }
                        if (feeds.size > 1) {
                            LinkRow(
                                stringResource(R.string.remove_feed), external = false, color = pocketColors.early,
                                enabled = canChangeAgency, tag = "remove-feed-$id",
                            ) { removing = id }
                            HorizontalDivider()
                        }
                    }
                }
                Section(R.string.settings_about_header) {
                    LinkRow(stringResource(R.string.get_full_oba), external = false) { showsWantMore = true }
                    HorizontalDivider()
                    LinkRow(stringResource(R.string.open_source), trailing = stringResource(R.string.license_name)) { context.openLink(Links.SOURCE) }
                    HorizontalDivider()
                    LinkRow(stringResource(R.string.report_problem), tag = "report-problem") { context.openLink(Links.ISSUES) }
                    HorizontalDivider()
                    LinkRow(stringResource(R.string.privacy_policy), tag = "privacy-policy") { context.openLink(Links.PRIVACY) }
                    if (feeds.size == 1) {
                        HorizontalDivider()
                        LinkRow(
                            stringResource(R.string.change_agency),
                            external = false,
                            color = if (canChangeAgency) pocketColors.early else pocketColors.secondaryText,
                            enabled = canChangeAgency,
                            tag = "change-agency",
                        ) { removing = feeds.keys.single() }
                    }
                }
                val problem = appState.problem
                if (problem != null) {
                    Text(
                        problem,
                        color = pocketColors.early,
                        modifier = Modifier.padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        }
        removing?.let { id ->
            val last = feeds.size == 1
            AlertDialog(
                onDismissRequest = { removing = null },
                title = { Text(if (last) stringResource(R.string.change_agency_title) else states.getValue(id).agencyName) },
                text = { Text(stringResource(if (last) R.string.change_agency_message else R.string.remove_feed_message)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            removing = null
                            app.launch { removeFeed(id) }
                        },
                        enabled = canChangeAgency,
                        modifier = Modifier.testTag("confirm-start-over"),
                    ) { Text(stringResource(if (last) R.string.start_over else R.string.remove_feed), color = pocketColors.early) }
                },
                dismissButton = {
                    TextButton(onClick = { removing = null }) { Text(stringResource(R.string.cancel)) }
                },
            )
        }
        if (showsWantMore) {
            WantMoreScreen(isSeattle = app.isSeattle) { showsWantMore = false }
        }
    }
}

/**
 * "Real-time working · fetched 12 seconds ago", counting while Settings is
 * on screen. Its own composable so each tick redraws only this line.
 */
@Composable
private fun RealtimeLine(settings: SettingsModel, state: SettingsModel.State) {
    var tick by remember { mutableLongStateOf(0L) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Only while the app is in view; ticks on the second, so "12 seconds" turns over when it should.
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                tick++
                delay(1_000 - System.currentTimeMillis() % 1_000)
            }
        }
    }
    val line = remember(state.lastRealtime, state.loaded, tick) { settings.realtimeLine() }
    Text(line, style = MaterialTheme.typography.bodySmall, color = pocketColors.secondaryText)
}

@Composable
private fun Section(title: Int, content: @Composable ColumnScope.() -> Unit) {
    Text(
        stringResource(title),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 4.dp).semantics { heading() },
    )
    Column(content = content)
}

/** "Schedule and map", how old it is (or Update Now's progress), and Update Now. */
@Composable
private fun ScheduleRow(
    status: String,
    failed: Boolean,
    isUpdating: Boolean,
    updateEnabled: Boolean,
    onUpdate: () -> Unit,
) {
    val words = @Composable { modifier: Modifier ->
        Column(modifier.semantics(mergeDescendants = true) {}) {
            Text(stringResource(R.string.settings_schedule))
            Text(
                status,
                style = MaterialTheme.typography.bodySmall,
                color = if (failed) pocketColors.early else pocketColors.secondaryText,
                modifier = Modifier.testTag("schedule-status").semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
    val button = @Composable {
        if (isUpdating) {
            val updating = stringResource(R.string.updating)
            CircularProgressIndicator(
                modifier = Modifier.size(32.dp).semantics { contentDescription = updating },
                color = pocketColors.brandFill,
                strokeWidth = 3.dp,
            )
        } else {
            val action = stringResource(R.string.update_now_action)
            OutlinedButton(
                onClick = onUpdate,
                enabled = updateEnabled,
                modifier = Modifier.heightIn(min = 48.dp).testTag("update-now").semantics { onClick(label = action) { onUpdate(); true } },
            ) { Text(stringResource(R.string.update_now)) }
        }
    }
    if (isLargeText()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            words(Modifier)
            button()
        }
    } else {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            words(Modifier.weight(1f))
            button()
        }
    }
}

@Composable
private fun LinkRow(
    text: String,
    trailing: String? = null,
    external: Boolean = true,
    color: Color = MaterialTheme.colorScheme.onSurface,
    enabled: Boolean = true,
    tag: String? = null,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .then(if (tag != null) Modifier.testTag(tag) else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(text, color = color, modifier = Modifier.weight(1f))
        if (trailing != null) Text(trailing, color = pocketColors.secondaryText)
        if (external) {
            Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, tint = pocketColors.secondaryText, modifier = Modifier.size(18.dp))
        }
    }
}

/** Update Now's one-line progress, kept current as setup reports. */
@Composable
private fun statusLine(update: SetupModel): String {
    val progress by update.state.collectAsStateWithLifecycle()
    return remember(progress) { update.statusLine }
}
