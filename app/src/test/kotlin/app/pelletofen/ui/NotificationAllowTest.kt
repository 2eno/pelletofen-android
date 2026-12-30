package app.pelletofen.ui

import android.app.Application
import android.app.NotificationManager
import android.os.Build
import android.provider.Settings
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.pelletofen.TestGraph
import app.pelletofen.ui.navigation.NotificationPrompt
import app.pelletofen.ui.navigation.RootViewModel
import app.pelletofen.ui.schedule.SchedulesScreen
import app.pelletofen.ui.theme.PelletTheme
import kotlin.test.assertEquals
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Below Android 13 there is no permission to request: "Allow" opens the notification settings of the app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.S_V2], qualifiers = "de-w411dp-h891dp")
class NotificationAllowTest {
    @get:Rule val compose = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var graph: TestGraph

    @Before fun setUp() {
        graph = TestGraph()
        shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)
    }

    @After fun tearDown() = graph.close()

    private fun clickAllow() {
        compose.waitReal(message = { "\"Erlauben\" is not shown" }) { compose.onAllNodesWithText("Erlauben").fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText("Erlauben").performClick()
        compose.waitForIdle()
        val started = shadowOf(app).nextStartedActivity
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, started?.action)
        assertEquals(app.packageName, started?.getStringExtra(Settings.EXTRA_APP_PACKAGE))
    }

    @Test fun `allow in the schedules hint opens the notification settings`() {
        val vm = graph.schedulesViewModel()
        compose.setContent { PelletTheme { SchedulesScreen({ _, _ -> }, vm) } }
        compose.onNodeWithTag("tab_profiles").performClick()
        clickAllow()
    }

    @Test fun `allow in the first start prompt opens the notification settings`() {
        val vm = RootViewModel(graph.repository, graph.settings, graph.notifier)
        compose.setContent { PelletTheme { NotificationPrompt(vm) } }
        clickAllow()
    }
}
