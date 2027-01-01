package app.pelletofen.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import app.pelletofen.core.backend.StoveException
import app.pelletofen.core.command.StoveCommand
import app.pelletofen.core.register.RegisterMap
import app.pelletofen.core.register.StoveReading
import app.pelletofen.core.schedule.Occurrence
import app.pelletofen.core.schedule.Profile
import app.pelletofen.core.schedule.ScheduleAction
import app.pelletofen.core.schedule.ScheduleEntry
import app.pelletofen.core.stove.StoveView
import app.pelletofen.data.repo.CommandProgress
import app.pelletofen.data.settings.AppSettings
import app.pelletofen.ui.dashboard.DashboardActions
import app.pelletofen.ui.dashboard.DashboardContent
import app.pelletofen.ui.dashboard.DashboardUi
import app.pelletofen.ui.theme.PelletTheme
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "de-w411dp-h891dp")
class DashboardTest {
    @get:Rule val compose = createComposeRule()

    private class Recorder : DashboardActions {
        val calls = mutableListOf<String>()

        override fun refresh() {
            calls += "refresh"
        }

        override fun selectDevice(key: String) {
            calls += "select $key"
        }

        override fun turnOn() {
            calls += "on"
        }

        override fun turnOff() {
            calls += "off"
        }

        override fun setValue(key: String, value: BigDecimal) {
            calls += "set $key=${value.stripTrailingZeros().toPlainString()}"
        }

        override fun dismissCommand() {
            calls += "dismiss"
        }
    }

    private val actions = Recorder()
    private val today = LocalDate.of(2026, 12, 1)

    private fun show(ui: DashboardUi, confirmToggle: Boolean = false) {
        compose.setContent {
            PelletTheme(dynamicColor = false) {
                DashboardContent(ui, actions, confirmToggleRequested = confirmToggle, now = Fixtures.t0.plusSeconds(300))
            }
        }
    }

    private fun scrollTo(tag: String) = compose.onNodeWithTag("dashboard").performScrollToNode(hasTestTag(tag))

    @Test fun showsStatusAndValues() {
        show(DashboardUi(Fixtures.state()))
        compose.onNodeWithTag("status_text").assertTextContains("BETRIEB")
        compose.onNodeWithText("Heizt").assertIsDisplayed()
        scrollTo("water_current")
        compose.onNodeWithTag("water_current").assertIsDisplayed()
        compose.onNodeWithText("Soll: 65 °C").assertExists()
    }

    @Test fun powerOffNeedsConfirmation() {
        show(DashboardUi(Fixtures.state()))
        compose.onNodeWithTag("power_button").performClick()
        assertEquals(emptyList<String>(), actions.calls)
        compose.onNodeWithText("Ofen ausschalten?").assertIsDisplayed()
        compose.onNodeWithTag("confirm_power").performClick()
        assertEquals(listOf("off"), actions.calls)
    }

    @Test fun powerOnFromOffState() {
        show(DashboardUi(Fixtures.state(view = Fixtures.view(heating = false))))
        compose.onNodeWithTag("power_button").performClick()
        compose.onNodeWithText("Ofen einschalten?").assertIsDisplayed()
        compose.onNodeWithText("Abbrechen").performClick()
        assertEquals(emptyList<String>(), actions.calls)
    }

    @Test fun widgetToggleOpensConfirmation() {
        show(DashboardUi(Fixtures.state()), confirmToggle = true)
        compose.onNodeWithText("Ofen ausschalten?").assertIsDisplayed()
    }

    @Test fun setpointIsSentOnlyOnApply() {
        show(DashboardUi(Fixtures.state()))
        scrollTo("water_plus")
        compose.onNodeWithTag("water_plus").performClick()
        compose.onNodeWithTag("water_plus").performClick()
        compose.onNodeWithTag("water_draft").assertTextContains("67 °C")
        assertEquals(emptyList<String>(), actions.calls)
        scrollTo("water_apply")
        compose.onNodeWithTag("water_apply").performClick()
        assertEquals(listOf("set temp_water_set=67"), actions.calls)
    }

    @Test fun setpointStopsAtMaximum() {
        show(DashboardUi(Fixtures.state()))
        scrollTo("water_plus")
        repeat(20) { compose.onNodeWithTag("water_plus").performClick() }
        compose.onNodeWithTag("water_draft").assertTextContains("80 °C")
        compose.onNodeWithTag("water_plus").assertIsNotEnabled()
    }

    @Test fun powerLevelSelection() {
        show(DashboardUi(Fixtures.state()))
        scrollTo("power_levels")
        compose.onNodeWithContentDescription("Stufe 4").performClick()
        assertEquals(listOf("set power_set=4"), actions.calls)
    }

    @Test fun alarmShowsBannerAndBlocksSwitchingOn() {
        show(DashboardUi(Fixtures.state(view = Fixtures.view(heating = false, alarm = true))))
        compose.onNodeWithTag("alarm_banner").assertIsDisplayed()
        compose.onNodeWithText("AL 03 PELLETS LEER").assertIsDisplayed()
        compose.onNodeWithTag("power_unavailable").assertIsDisplayed()
        compose.onNodeWithTag("power_button").assertDoesNotExist()
    }

    @Test fun mapWithoutOnOffValuesExplainsWhyThereIsNoButton() {
        val view = Fixtures.view(heating = false)
        val map = RegisterMap(view.reading.map.registers.values.map { if (it.key == "status_managed_get") it.copy(encVal = emptyList()) else it })
        show(DashboardUi(Fixtures.state(view = StoveView(StoveReading(map, view.reading.raw, view.reading.timestamp), "GER"))))
        compose.onNodeWithTag("power_button").assertDoesNotExist()
        compose.onNodeWithText("Die Registerkarte definiert keinen Wert für Ein bzw. Aus. Die App rät keinen Wert.").assertExists()
    }

    @Test fun offlineBanner() {
        show(DashboardUi(Fixtures.state(error = StoveException.StoveNotResponding(30))))
        compose.onNodeWithText("Ofen offline").assertIsDisplayed()
        compose.onNodeWithText("Erneut versuchen").performClick()
        assertEquals(listOf("refresh"), actions.calls)
    }

    @Test fun commandProgressIsShown() {
        val state = Fixtures.state().copy(
            command = CommandProgress(
                1,
                Fixtures.device.key,
                StoveCommand.SetValue("temp_water_set", BigDecimal(70)),
                CommandProgress.Phase.CONFIRMED,
                Fixtures.t0,
            ),
        )
        show(DashboardUi(state, AppSettings()))
        compose.onNodeWithText("Sollwert 70 °C: bestätigt").assertIsDisplayed()
    }

    @Test fun fahrenheitDisplay() {
        show(DashboardUi(Fixtures.state(), AppSettings(temperatureUnit = app.pelletofen.data.settings.TemperatureUnit.FAHRENHEIT)))
        compose.onNodeWithText("Soll: 149 °F").assertExists()
    }

    private fun occurrence(daysAhead: Long, on: Boolean): Occurrence {
        val entry = ScheduleEntry(1, 1, DayOfWeek.entries.toSet(), LocalTime.of(22, 30), listOf(ScheduleAction.Power(on)))
        val date = today.plusDays(daysAhead)
        return Occurrence(entry, Profile(1, "Werktag", active = true), date, date.atTime(entry.time).atZone(ZoneId.systemDefault()).toInstant())
    }

    @Test fun nextActionToday() {
        show(DashboardUi(Fixtures.state(), next = occurrence(0, on = false), today = today))
        compose.onNodeWithTag("next_action").assertIsDisplayed().assertTextEquals("Nächste: heute 22:30, Aus")
    }

    @Test fun nextActionTomorrow() {
        show(DashboardUi(Fixtures.state(), next = occurrence(1, on = true), today = today))
        compose.onNodeWithTag("next_action").assertTextEquals("Nächste: morgen 22:30, Ein")
    }

    @Test fun nextActionOnALaterDayShowsTheDate() {
        show(DashboardUi(Fixtures.state(), next = occurrence(3, on = true), today = today))
        compose.onNodeWithTag("next_action").assertTextContains("Fr 04.12.", substring = true)
    }

    @Test fun pausedSchedulesAreShown() {
        show(DashboardUi(Fixtures.state(), schedulesPaused = true, today = today))
        compose.onNodeWithTag("next_action").assertIsDisplayed().assertTextEquals("Zeitpläne pausiert")
    }

    @Test fun noLineWithoutActiveEntries() {
        show(DashboardUi(Fixtures.state(), today = today))
        compose.onNodeWithTag("next_action").assertDoesNotExist()
    }

    @Test fun roomSetpointH2oIsShownWithHint() {
        val base = Fixtures.view()
        val room = base.reading.map["temp_air_set"]!!
        val raw = HashMap(base.reading.raw).apply { put(room.offset, 81L) } // 40.5 °C
        val view = StoveView(StoveReading(base.reading.map, raw, base.reading.timestamp), "GER")
        show(DashboardUi(Fixtures.state(view)))
        scrollTo("room_h2o_hint")
        compose.onNodeWithText("Soll: H2O").assertExists()
        compose.onNodeWithTag("room_h2o_hint").assertExists()
        compose.onNodeWithTag("room_draft").assertTextContains("H2O")
    }
}
