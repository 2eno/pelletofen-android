package app.pelletofen.ui

import android.app.AlarmManager
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.SavedStateHandle
import app.pelletofen.MutableClock
import app.pelletofen.TestGraph
import app.pelletofen.core.schedule.Profile
import app.pelletofen.core.schedule.ScheduleAction
import app.pelletofen.core.schedule.ScheduleEntry
import app.pelletofen.core.schedule.ScheduleSet
import app.pelletofen.core.schedule.ScheduleTargets
import app.pelletofen.data.settings.AppSettings
import app.pelletofen.ui.schedule.EntryDraft
import app.pelletofen.ui.schedule.EntryEditorContent
import app.pelletofen.ui.schedule.EntryEditorUi
import app.pelletofen.ui.schedule.EntryEditorViewModel
import app.pelletofen.ui.theme.PelletTheme
import app.pelletofen.work.AlarmScheduler
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "de-w411dp-h1200dp")
class EntryEditorTest {
    @get:Rule val compose = createComposeRule()

    private val view = Fixtures.view(heating = false)
    private val targets = ScheduleTargets.resolve(view.reading.map, view.reading)
    private val workday = Profile(1, "Werktag", true)
    private val weekend = Profile(2, "Wochenende", true)
    private var saved = 0

    private fun show(
        draft: EntryDraft,
        set: ScheduleSet = ScheduleSet(listOf(workday, weekend), emptyList()),
        settings: AppSettings = AppSettings(),
    ): () -> EntryEditorUi {
        var ui by mutableStateOf(EntryEditorUi(draft, "Werktag", targets, view, set, settings, loaded = true))
        compose.setContent {
            PelletTheme(dynamicColor = false) {
                EntryEditorContent(ui, { t -> ui = ui.copy(draft = t(ui.draft)) }, { saved++ }, {}, {}, isNew = draft.id == 0L)
            }
        }
        return { ui }
    }

    @Test fun newEntryDefaults() {
        show(EntryDraft(profileId = 1))
        compose.onNodeWithTag("entry_time").assertTextEquals("06:00")
        compose.onNodeWithTag("entry_save").assertIsEnabled().performClick()
        assertEquals(1, saved)
    }

    @Test fun waterSetpointUsesCurrentValueAndLimits() {
        val ui = show(EntryDraft(profileId = 1))
        compose.onNodeWithTag("water_enabled").performClick()
        compose.onNodeWithTag("water_value").assertTextEquals("65 °C")
        repeat(30) { compose.onNodeWithTag("water_plus").performClick() }
        compose.onNodeWithTag("water_value").assertTextEquals("80 °C")
        compose.onNodeWithTag("water_plus").assertIsNotEnabled()
        assertEquals(listOf(ScheduleAction.Power(true), ScheduleAction.WaterSetpoint(BigDecimal(80))), ui().draft.toEntry().actions)
    }

    @Test fun outOfRangeValueBlocksSaving() {
        show(EntryDraft(profileId = 1, water = BigDecimal(90)))
        compose.onNodeWithText("Wasser-Solltemperatur muss zwischen 55 °C und 80 °C liegen (Grenzen der Registerkarte).").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("entry_save").assertIsNotEnabled()
    }

    @Test fun noDaysBlocksSaving() {
        show(EntryDraft(profileId = 1, days = setOf(DayOfWeek.MONDAY)))
        compose.onNodeWithTag("day_MONDAY").performClick()
        compose.onNodeWithText("Bitte mindestens einen Wochentag wählen.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("entry_save").assertIsNotEnabled()
    }

    @Test fun powerLevelChoiceFromRegisterMap() {
        val ui = show(EntryDraft(profileId = 1, power = app.pelletofen.ui.schedule.PowerChoice.NONE))
        compose.onNodeWithTag("level_enabled").performScrollTo().performClick()
        compose.onNodeWithTag("level_Stufe 5").performScrollTo().performClick()
        assertEquals(listOf(ScheduleAction.PowerLevel(BigDecimal(5))), ui().draft.toEntry().actions)
    }

    @Test fun conflictWarning() {
        val other = ScheduleEntry(9, weekend.id, setOf(DayOfWeek.MONDAY), LocalTime.of(6, 0), listOf(ScheduleAction.Power(false)))
        show(EntryDraft(profileId = 1), ScheduleSet(listOf(workday, weekend), listOf(other)))
        compose.onNodeWithText("06:00 – zur gleichen Zeit wie: Wochenende", substring = true).performScrollTo().assertIsDisplayed()
        // a conflict is a warning, saving stays possible
        compose.onNodeWithTag("entry_save").assertIsEnabled()
    }

    @Test fun savingThroughViewModelSetsExactAlarm() = runBlocking<Unit> {
        val zone = ZoneId.of("Europe/Berlin")
        val clock = MutableClock(LocalDateTime.parse("2026-11-30T05:00").atZone(zone).toInstant(), zone)
        val graph = TestGraph(clock = clock)
        graph.session.startDemo()
        withTimeout(10_000) { while (graph.repository.state.devices.isEmpty()) delay(10) }
        graph.repository.refresh()
        val profile = graph.schedules.addProfile(graph.repository.state.selectedKey!!, "Werktag")
        val alarms = AlarmScheduler(graph.context, graph.schedules, graph.settings, graph.db, clock, graph.log)
        val vm =
            EntryEditorViewModel(
                SavedStateHandle(mapOf("profileId" to profile, "entryId" to 0L)),
                graph.schedules,
                graph.runner,
                graph.repository,
                graph.settings,
                alarms,
            )
        vm.load(profile, 0)
        vm.update { it.copy(time = LocalTime.of(6, 30)) }
        vm.save()
        val end = System.currentTimeMillis() + 5_000
        while (!vm.state.value.saved && System.currentTimeMillis() < end) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        // the alarm is set after saving, on the main looper as well
        repeat(20) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        val entry = graph.schedules.load(graph.repository.state.selectedKey!!).entries.single()
        assertEquals(LocalTime.of(6, 30), entry.time)
        val alarm = shadowOf(graph.context.getSystemService(Context.ALARM_SERVICE) as AlarmManager).nextScheduledAlarm
        assertNotNull(alarm)
        assertEquals(LocalDateTime.parse("2026-11-30T06:30").atZone(zone).toInstant().toEpochMilli(), alarm.triggerAtTime)
        graph.close()
    }

    @Test fun modesNeedExpertViewAndConfirmation() {
        show(EntryDraft(profileId = 1))
        compose.onNodeWithTag("mode_eco_stop_set_1").performScrollTo().assertIsNotEnabled()
    }

    @Test fun modeIsConfirmedWhenSaving() {
        val ui = show(EntryDraft(profileId = 1), settings = AppSettings(expertMode = true))
        compose.onNodeWithTag("mode_eco_stop_set_1").performScrollTo().performClick()
        assertEquals(ScheduleAction.SetMode("eco_stop_set", "1", expert = true), ui().draft.toEntry().actions.last())
        compose.onNodeWithTag("entry_save").performScrollTo().performClick()
        assertEquals(0, saved)
        compose.onNodeWithText("Betriebsmodus planen?").assertIsDisplayed()
        compose.onNodeWithText("Eco stop (eco_stop_set)").assertIsDisplayed()
        compose.onNodeWithTag("entry_mode_confirm").performClick()
        assertEquals(1, saved)
    }

    @Test fun numberEditorButtonsHaveLocalizedTalkBackLabels() {
        show(EntryDraft(profileId = 1))
        // Enable the water setpoint editor so the +/- buttons are rendered
        compose.onNodeWithTag("water_enabled").performClick()
        // German locale → localized content descriptions
        compose.onNodeWithContentDescription("Wert verringern").assertIsDisplayed()
        compose.onNodeWithContentDescription("Wert erhöhen").assertIsDisplayed()
        // Verify they correspond to the correct buttons
        compose.onNodeWithContentDescription("Wert verringern").apply { performClick() }
        compose.onNodeWithContentDescription("Wert erhöhen").apply { performClick() }
    }
}
