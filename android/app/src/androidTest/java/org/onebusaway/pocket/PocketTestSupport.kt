package org.onebusaway.pocket

import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.onebusaway.pocket.model.AppModel
import org.onebusaway.pocket.model.ResourceStrings
import org.onebusaway.pocket.model.RiderFormats
import org.onebusaway.pocket.service.DemoPocketService
import org.onebusaway.pocket.service.MemoryStore
import org.onebusaway.pocket.service.SavedStops
import org.onebusaway.pocket.ui.RootScreen
import org.onebusaway.pocket.ui.theme.PocketTheme

/** An app model on made-up Seattle data, shown in the test's composition. */
class DemoApp(setUp: Boolean = false) {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    val savedStops = SavedStops(MemoryStore())
    val model = AppModel(
        DemoPocketService(setUp = setUp, stepDelayMs = 20),
        savedStops,
        ResourceStrings(context),
        RiderFormats.device(context),
        scope,
        newService = { DemoPocketService(stepDelayMs = 20) },
    )

    fun show(rule: ComposeContentTestRule) {
        rule.setContent { PocketTheme { RootScreen(model) } }
        scope.launch { model.start() }
    }

    fun close() = scope.cancel()
}

/** The words the rider sees, from the app's strings. */
fun text(id: Int, vararg args: Any): String =
    InstrumentationRegistry.getInstrumentation().targetContext.getString(id, *args)

fun ComposeContentTestRule.waitForTag(tag: String, timeoutMs: Long = 10_000) {
    waitUntil(timeoutMs) { onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
}

fun SemanticsNodeInteractionsProvider.exists(tag: String): Boolean =
    onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
