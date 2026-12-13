package org.onebusaway.pocket

import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.onebusaway.pocket.model.AppModel

@RunWith(AndroidJUnit4::class)
class SettingsTest {
    @get:Rule val rule = createComposeRule()
    private val app = DemoApp(setUp = true)

    @After fun tearDown() = app.close()

    private fun openSettings() {
        app.show(rule)
        rule.waitForTag("settings")
        rule.onNodeWithTag("settings").performClick()
        rule.waitForTag("agency-name")
    }

    @Test fun showsTheAgencyAndTheLinks() {
        openSettings()
        rule.onNodeWithTag("agency-name", useUnmergedTree = true).assertTextContains("King County Metro")
        rule.onNodeWithTag("schedule-status", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("update-now").assertHasClickAction()
        rule.onNodeWithTag("report-problem").performScrollTo().assertHasClickAction()
        rule.onNodeWithText(text(R.string.report_problem)).assertExists()
        rule.onNodeWithTag("privacy-policy").performScrollTo().assertHasClickAction()
        rule.onNodeWithText(text(R.string.privacy_policy)).assertExists()

        rule.onNodeWithTag("settings-done").performClick()
        rule.waitUntil(5_000) { !rule.exists("agency-name") }
    }

    @Test fun updateNowRebuildsTheMap() {
        openSettings()
        rule.onNodeWithTag("update-now").performClick()
        // The update runs, then Settings is back to its usual rows.
        rule.waitUntil(10_000) { app.model.state.value.settings?.state?.value?.update == null }
        rule.onNodeWithTag("agency-name", useUnmergedTree = true).assertTextContains("King County Metro")
    }

    @Test fun changeAgencyStartsOver() {
        openSettings()
        rule.onNodeWithTag("change-agency").performScrollTo().performClick()
        rule.waitForTag("confirm-start-over")
        rule.onNodeWithTag("confirm-start-over").performClick()
        rule.waitForTag("try-seattle")
        assertEquals(AppModel.Screen.Welcome, app.model.state.value.screen)
        assertTrue(app.model.state.value.settings == null)
    }

    @Test fun addAnotherAgencyThenRemoveOnlyTheOriginal() {
        openSettings()
        rule.onNodeWithTag("add-feed").performClick()
        rule.waitForTag("agency-demo-ferry")
        rule.onNodeWithTag("agency-demo-ferry").performClick()
        rule.waitForTag("show-map")
        rule.onNodeWithTag("show-map").performClick()
        rule.waitForTag("settings")
        rule.onNodeWithTag("settings").performClick()
        rule.waitForTag("remove-feed-")
        rule.onNodeWithText("Vashon Island Ferry", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("remove-feed-").performScrollTo().performClick()
        rule.onNodeWithTag("confirm-start-over").performClick()
        rule.waitUntil(5_000) { app.model.state.value.settings == null }
        rule.onNodeWithTag("settings").performClick()
        rule.waitForTag("change-agency")
        rule.onNodeWithTag("agency-name", useUnmergedTree = true).assertTextContains("Vashon Island Ferry")
    }
}
