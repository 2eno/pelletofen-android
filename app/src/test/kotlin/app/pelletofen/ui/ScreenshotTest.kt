package app.pelletofen.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import app.pelletofen.core.command.StoveCommand
import app.pelletofen.core.schedule.Occurrence
import app.pelletofen.core.schedule.Profile
import app.pelletofen.core.schedule.ScheduleAction
import app.pelletofen.core.schedule.ScheduleEntry
import app.pelletofen.data.repo.CommandProgress
import app.pelletofen.data.settings.ThemeMode
import app.pelletofen.ui.dashboard.DashboardActions
import app.pelletofen.ui.dashboard.DashboardContent
import app.pelletofen.ui.dashboard.DashboardUi
import app.pelletofen.ui.theme.PelletTheme
import com.github.takahirom.roborazzi.captureRoboImage
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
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

    private val today = LocalDate.of(2026, 12, 1)

    private fun eveningOff(): Occurrence {
        val entry = ScheduleEntry(1, 1, DayOfWeek.entries.toSet(), LocalTime.of(22, 30), listOf(ScheduleAction.Power(false)))
        val instant = today.atTime(entry.time).atZone(ZoneId.systemDefault()).toInstant()
        return Occurrence(entry, Profile(1, "Werktag", active = true), today, instant)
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
        DashboardContent(DashboardUi(state, next = eveningOff(), today = today), noop, now = Fixtures.t0.plusSeconds(300))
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

    @Test
    @Config(qualifiers = "de-w411dp-h1500dp-xhdpi")
    fun schedules() {
        val (graph, _) = demoGraph()
        val key = graph.repository.state.selectedKey!!
        kotlinx.coroutines.runBlocking {
            val workday = graph.schedules.addProfile(key, "Werktag")
            val weekend = graph.schedules.addProfile(key, "Wochenende")
            graph.schedules.addProfile(key, "Urlaub", active = false)
            val wd = java.time.DayOfWeek.entries.take(5).toSet()
            val we = setOf(java.time.DayOfWeek.SATURDAY, java.time.DayOfWeek.SUNDAY)
            fun e(p: Long, d: Set<java.time.DayOfWeek>, t: String, vararg a: app.pelletofen.core.schedule.ScheduleAction) =
                app.pelletofen.core.schedule.ScheduleEntry(0, p, d, java.time.LocalTime.parse(t), a.toList())
            val on = app.pelletofen.core.schedule.ScheduleAction.Power(true)
            val off = app.pelletofen.core.schedule.ScheduleAction.Power(false)
            graph.schedules.saveEntry(e(workday, wd, "05:30", on, app.pelletofen.core.schedule.ScheduleAction.WaterSetpoint(BigDecimal(70))))
            graph.schedules.saveEntry(e(workday, wd, "08:00", off))
            graph.schedules.saveEntry(e(workday, wd, "16:00", on, app.pelletofen.core.schedule.ScheduleAction.PowerLevel(BigDecimal(3))))
            graph.schedules.saveEntry(e(workday, wd, "22:00", off))
            graph.schedules.saveEntry(e(weekend, we, "07:30", on, app.pelletofen.core.schedule.ScheduleAction.WaterSetpoint(BigDecimal(65))))
            graph.schedules.saveEntry(e(weekend, we, "23:00", off))
        }
        val vm = graph.schedulesViewModel()
        compose.setContent { PelletTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) { app.pelletofen.ui.schedule.SchedulesScreen({ _, _ -> }, vm) } }
        compose.waitReal { vm.state.value.set.entries.size == 6 && vm.state.value.targets != null }
        compose.onRoot().captureRoboImage("screenshots/schedules_today.png")
        compose.onNodeWithTag("tab_profiles").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/schedules_profiles.png")
        compose.onNodeWithTag("tab_week").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/schedules_week.png")
        graph.close()
    }

    @Test
    @Config(qualifiers = "de-w411dp-h891dp-xhdpi")
    fun schedulesExportFailed() {
        val (graph, _) = demoGraph()
        val uri = android.net.Uri.parse("content://app.pelletofen.test/export.txt")
        org.robolectric.Shadows.shadowOf(graph.context.contentResolver).registerOutputStreamSupplier(uri) { throw java.io.FileNotFoundException() }
        val vm = graph.schedulesViewModel()
        compose.setContent { PelletTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) { app.pelletofen.ui.schedule.SchedulesScreen({ _, _ -> }, vm) } }
        vm.export(uri, app.pelletofen.ui.schedule.ExportFormat.TEXT)
        compose.waitReal { compose.onAllNodesWithText("Export fehlgeschlagen.").fetchSemanticsNodes().isNotEmpty() }
        compose.mainClock.advanceTimeBy(500)
        compose.onRoot().captureRoboImage("screenshots/schedules_export_failed.png")
        graph.close()
    }

    @Test
    @Config(qualifiers = "de-w411dp-h2000dp-xhdpi")
    fun history() {
        val now = Fixtures.t0.plusSeconds(24 * 3600)
        val rows = (0 until 24 * 12).map { i ->
            val t = Fixtures.t0.plusSeconds(i * 300L)
            val h = i / 12.0
            val on = h in 5.5..8.0 || h in 16.0..22.0
            app.pelletofen.core.history.Measurement(
                timestamp = t,
                waterTemp = if (on) 55.0 + (h % 6) * 2.5 else 42.0 - (h % 6),
                waterSetpoint = if (h < 12) 70.0 else 65.0,
                flueTemp = if (on) 140.0 + (i % 7) * 3 else 30.0,
                powerLevel = if (h < 16) 4.0 else 3.0,
                realPower = if (on) (if (h < 16) 4.0 else 3.0) else 0.0,
                roomTemp = 20.0 + kotlin.math.sin(h / 3) * 1.5,
                state = if (on) (if (h < 5.7 || h in 16.0..16.2) "STARTING" else "HEATING") else (if (h in 8.0..8.3) "SHUTTING_DOWN" else "OFF"),
                roomSetpoint = if (h < 8 || h > 16) 21.0 else 19.0,
                statusText = if (on) "WORK" else "OFF",
                temps = mapOf("temp_water_puffer_get" to 50.0 + (h % 5), "temp_water_puffer_set" to 60.0),
            )
        }.filter { it.timestamp.isBefore(Fixtures.t0.plusSeconds(11 * 3600)) || it.timestamp.isAfter(Fixtures.t0.plusSeconds(13 * 3600)) }
        val ui = app.pelletofen.ui.history.HistoryUi(
            Fixtures.state(),
            app.pelletofen.data.settings.AppSettings(),
            app.pelletofen.ui.history.HistoryRange.DAY,
            Fixtures.t0,
            now,
            rows,
        )
        shot("history") { app.pelletofen.ui.history.HistoryContent(ui, table = false, onTable = {}, onRange = {}) }
    }

    @Test
    @Config(qualifiers = "de-w411dp-h891dp-xxhdpi", fontScale = 1.5f)
    fun dashboardLargeFont() = shot("dashboard_large_font") {
        DashboardContent(DashboardUi(Fixtures.state()), noop, now = Fixtures.t0.plusSeconds(300))
    }

    @Test
    @Config(qualifiers = "en-w411dp-h891dp-xxhdpi")
    fun dashboardEnglish() = shot("dashboard_english") {
        DashboardContent(
            DashboardUi(Fixtures.state(view = Fixtures.view(language = "ENG")), next = eveningOff(), today = today),
            noop,
            now = Fixtures.t0.plusSeconds(300),
        )
    }
}
