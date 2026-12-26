package app.pelletofen

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import app.pelletofen.ui.waitReal
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Starts the real app (PelletApp, Hilt, MainActivity, navigation) like on a device. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w411dp-h891dp-xxhdpi", sdk = [36, 37])
class AppLaunchTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    /** Uncaught exceptions on background threads crash the app on a device, but not in Robolectric. */
    private val uncaught = CopyOnWriteArrayList<Throwable>()
    private var previous: Thread.UncaughtExceptionHandler? = null

    @Before fun catchBackgroundCrashes() {
        previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> uncaught += e }
    }

    @After fun checkBackgroundCrashes() {
        Thread.setDefaultUncaughtExceptionHandler(previous)
        if (uncaught.isNotEmpty()) throw AssertionError("uncaught background exception", uncaught.first())
    }

    private fun exists(text: String) = compose.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun waitText(text: String, ms: Long = 10_000) = compose.waitReal(ms, { "'$text' not shown" }) { exists(text) }

    private fun tab(name: String) {
        compose.onAllNodesWithText(name, useUnmergedTree = true).fetchSemanticsNodes().let { require(it.isNotEmpty()) { "tab $name" } }
        compose.onNodeWithText(name, useUnmergedTree = true).performClick()
        compose.waitForIdle()
    }

    private fun startDemo() {
        waitText("Demo-Modus ohne Anmeldung")
        compose.onNodeWithText("Demo-Modus ohne Anmeldung").performClick()
        compose.waitReal(15_000, { "dashboard not shown" }) { compose.onAllNodesWithTag("status_text").fetchSemanticsNodes().isNotEmpty() }
        if (exists("Benachrichtigungen erlauben?")) compose.onNodeWithText("Später").performClick()
    }

    @Test fun demoModeTypicalUse() {
        startDemo()
        // switch on, confirm
        compose.onNodeWithTag("power_button").performClick()
        compose.onNodeWithTag("confirm_power").performClick()
        compose.waitReal(10_000, { "command not confirmed" }) { exists("bestätigt") || exists("angenommen") }
        // second stove
        compose.onNodeWithText("Demo-Ofen", substring = true, useUnmergedTree = true).performClick()
        compose.waitReal(2_000) { exists("Demo-Werkstatt") }
        val workshops = compose.onAllNodesWithText("Demo-Werkstatt", substring = true, useUnmergedTree = true)
        val count = workshops.fetchSemanticsNodes().size
        if (count > 0) workshops[count - 1].performClick()
        compose.waitReal(5_000) { compose.onAllNodesWithTag("status_text").fetchSemanticsNodes().isNotEmpty() }
        // schedules: templates, add entry
        tab("Zeitpläne")
        compose.waitReal(5_000, { "today" }) { compose.onAllNodesWithTag("today_bar").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("tab_profiles").performClick()
        waitText("Vorlagen anlegen")
        compose.onNodeWithTag("profile_templates").performClick()
        compose.waitReal(5_000, { "templates" }) { compose.onAllNodesWithTag("add_entry_Werktag").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("schedules_list").performScrollToNode(hasTestTag("add_entry_Werktag"))
        compose.onNodeWithTag("add_entry_Werktag").performClick()
        compose.waitReal(5_000, { "editor" }) { compose.onAllNodesWithTag("entry_save").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("water_enabled").performScrollTo().performClick()
        compose.onNodeWithTag("entry_save").performScrollTo().performClick()
        compose.waitReal(8_000, { "editor not closed after save, uncaught=$uncaught" }) {
            compose.onAllNodesWithTag("entry_save").fetchSemanticsNodes().isEmpty()
        }
        waitText("06:00")
        // efficiency preset: inactive profile with 05:30 / 09:00 / 22:30
        compose.onNodeWithTag("schedules_list").performScrollToNode(hasTestTag("preset_efficiency"))
        compose.onNodeWithTag("preset_efficiency").performClick()
        // the preset's description already mentions 22:30, so wait for an entry of the created profile
        compose.waitReal(5_000, { "preset profile" }) {
            runCatching { compose.onNodeWithTag("schedules_list").performScrollToNode(hasText("05:30", substring = true)) }.isSuccess
        }
        for (t in listOf("tab_today", "tab_week", "tab_log")) {
            compose.onNodeWithTag(t).performClick()
            compose.waitForIdle()
        }
        // stove settings, expert view, register browser
        tab("Ofen")
        compose.onNodeWithTag("expert_switch").performClick()
        compose.onNodeWithTag("expert_confirm").performClick()
        compose.onNodeWithTag("stove_settings").performScrollToNode(hasText("Registerbrowser"))
        compose.onNodeWithText("Registerbrowser").performClick()
        compose.waitReal(3_000) { compose.onAllNodesWithTag("register_list").fetchSemanticsNodes().isNotEmpty() }
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        tab("Verlauf")
        compose.onNodeWithTag("history_table_toggle").performClick()
        tab("Optionen")
        // configuration change (rotation / dark mode) recreates the activity
        compose.activityRule.scenario.recreate()
        compose.waitReal(5_000) { true }
        tab("Übersicht")
        compose.waitReal(5_000, { "dashboard after recreate" }) { compose.onAllNodesWithTag("status_text").fetchSemanticsNodes().isNotEmpty() }
        // leave demo, start again
        tab("Optionen")
        compose.onNodeWithTag("logout").performClick()
        compose.onNodeWithTag("logout_confirm").performClick()
        startDemo()
        compose.waitReal(5_000, { "dashboard after second demo start" }) { exists("Demo-Ofen") }
    }
}
