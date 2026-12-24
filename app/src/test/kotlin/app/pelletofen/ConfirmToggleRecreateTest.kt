package app.pelletofen

import android.content.Intent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.pelletofen.ui.waitReal
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The on/off request from widget or tile must open the confirmation dialog only once per intent. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w411dp-h891dp-xxhdpi")
class ConfirmToggleRecreateTest {
    @get:Rule val compose = createEmptyComposeRule()

    private var controller: ActivityController<MainActivity>? = null

    @After fun destroy() {
        controller?.pause()?.stop()?.destroy()
    }

    private fun toggleIntent(flags: Int = 0) = Intent(ApplicationProvider.getApplicationContext(), MainActivity::class.java)
        .setAction(MainActivity.ACTION_CONFIRM_TOGGLE)
        .addFlags(flags)

    private fun launch(intent: Intent) = Robolectric.buildActivity(MainActivity::class.java, intent).setup().also { controller = it }

    private fun tagShown(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun textShown(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    /** Enters demo mode; an earlier test in the same JVM may have done so already. */
    private fun startDemo() {
        compose.waitReal(10_000, { "neither login nor dashboard shown" }) { textShown(DEMO_BUTTON) || tagShown("status_text") }
        if (textShown(DEMO_BUTTON)) compose.onNodeWithText(DEMO_BUTTON).performClick()
        waitForDashboard()
        if (textShown("Benachrichtigungen erlauben?")) compose.onNodeWithText("Später").performClick()
    }

    private fun waitForDashboard() = compose.waitReal(15_000, { "dashboard not shown" }) { tagShown("status_text") }

    private fun waitForDialog() = compose.waitReal(10_000, { "dialog not shown" }) { tagShown("confirm_power") }

    /** The dialog opens asynchronously, so watch for a while before declaring it absent. */
    private fun assertNoDialog() {
        val end = System.currentTimeMillis() + 1_500
        while (System.currentTimeMillis() < end) {
            compose.waitForIdle()
            check(!tagShown("confirm_power")) { "on/off dialog shown" }
            Thread.sleep(20)
        }
    }

    @Test fun dismissedDialogStaysClosedAfterRecreateAndNewIntentOpensItAgain() {
        val activity = launch(toggleIntent())
        startDemo()
        waitForDialog()
        compose.onNodeWithText("Abbrechen").performClick()
        assertNoDialog()

        activity.recreate()
        waitForDashboard()
        assertNoDialog()

        activity.newIntent(toggleIntent())
        waitForDialog()
    }

    @Test fun relaunchFromRecentsDoesNotOpenDialog() {
        launch(toggleIntent(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))
        startDemo()
        assertNoDialog()
    }

    private companion object {
        const val DEMO_BUTTON = "Demo-Modus ohne Anmeldung"
    }
}
