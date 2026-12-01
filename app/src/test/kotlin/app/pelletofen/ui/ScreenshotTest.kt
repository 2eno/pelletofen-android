package app.pelletofen.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import app.pelletofen.core.command.StoveCommand
import app.pelletofen.data.repo.CommandProgress
import app.pelletofen.data.settings.ThemeMode
import app.pelletofen.ui.dashboard.DashboardActions
import app.pelletofen.ui.dashboard.DashboardContent
import app.pelletofen.ui.dashboard.DashboardUi
import app.pelletofen.ui.theme.PelletTheme
import com.github.takahirom.roborazzi.captureRoboImage
import java.math.BigDecimal
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Screenshots for review (./gradlew :app:testDebugUnitTest -PrecordScreenshots → app/screenshots). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private val noop = object : DashboardActions {
        override fun refresh() = Unit

        override fun selectDevice(key: String) = Unit

        override fun turnOn() = Unit

        override fun turnOff() = Unit

        override fun setValue(key: String, value: BigDecimal) = Unit

        override fun dismissCommand() = Unit
    }

    private fun shot(name: String, theme: ThemeMode = ThemeMode.LIGHT, content: @Composable () -> Unit) {
        compose.setContent { PelletTheme(themeMode = theme, dynamicColor = false, content = content) }
        compose.onRoot().captureRoboImage("screenshots/$name.png")
    }

    @Test
    @Config(qualifiers = "de-w411dp-h891dp-xxhdpi")
    fun dashboardPhone() = shot("dashboard_phone") {
        val state = Fixtures.state().copy(
            command = CommandProgress(1, Fixtures.device.key, StoveCommand.SetValue("power_set", BigDecimal(3)), CommandProgress.Phase.CONFIRMED, Fixtures.t0),
        )
        DashboardContent(DashboardUi(state), noop, now = Fixtures.t0.plusSeconds(300))
    }

    @Test
    @Config(qualifiers = "de-w411dp-h891dp-night-xxhdpi")
    fun dashboardPhoneDark() = shot("dashboard_phone_dark", ThemeMode.DARK) {
        DashboardContent(DashboardUi(Fixtures.state()), noop, now = Fixtures.t0.plusSeconds(300))
    }

    @Test
    @Config(qualifiers = "de-w411dp-h891dp-xxhdpi")
    fun dashboardAlarm() = shot("dashboard_alarm") {
        DashboardContent(DashboardUi(Fixtures.state(view = Fixtures.view(heating = false, alarm = true))), noop, now = Fixtures.t0.plusSeconds(300))
    }

    @Test
    @Config(qualifiers = "de-w1280dp-h800dp-land-mdpi")
    fun dashboardTablet() = shot("dashboard_tablet") {
        DashboardContent(DashboardUi(Fixtures.state(view = Fixtures.view(pelletsLow = true))), noop, now = Fixtures.t0.plusSeconds(300))
    }

    private fun demoGraph(): Pair<app.pelletofen.TestGraph, app.pelletofen.ui.stove.StoveSettingsViewModel> {
        val graph = app.pelletofen.TestGraph()
        kotlinx.coroutines.runBlocking {
            graph.session.startDemo()
            val start = System.currentTimeMillis()
            while (graph.repository.state.devices.isEmpty() && System.currentTimeMillis() - start < 10_000) Thread.sleep(20)
            graph.repository.refresh()
        }
        return graph to app.pelletofen.ui.stove.StoveSettingsViewModel(graph.repository, graph.settings, graph.db, graph.clock, graph.context)
    }

    @Test
    @Config(qualifiers = "de-w411dp-h1600dp-xhdpi")
    fun stoveSettings() {
        val (graph, vm) = demoGraph()
        compose.setContent { PelletTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) { app.pelletofen.ui.stove.StoveSettingsScreen({}, vm) } }
        compose.waitReal { vm.state.value.groups.isNotEmpty() }
        compose.onRoot().captureRoboImage("screenshots/stove_settings.png")
        graph.close()
    }

    @Test
    @Config(qualifiers = "de-w411dp-h891dp-xhdpi")
    fun registerBrowser() {
        val (graph, vm) = demoGraph()
        compose.setContent { PelletTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) { app.pelletofen.ui.stove.RegisterBrowserScreen(null, {}, vm) } }
        compose.waitReal { vm.state.value.stove.map != null }
        compose.onRoot().captureRoboImage("screenshots/register_browser.png")
        graph.close()
    }
}
