package app.pelletofen.ui

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import app.pelletofen.core.schedule.Occurrence
import app.pelletofen.core.schedule.Profile
import app.pelletofen.core.schedule.ScheduleAction
import app.pelletofen.core.schedule.ScheduleEntry
import app.pelletofen.core.schedule.ScheduleSet
import app.pelletofen.data.db.ExecutionLogEntity
import app.pelletofen.ui.schedule.SchedulesUi
import app.pelletofen.ui.schedule.todayTab
import app.pelletofen.ui.theme.PelletTheme
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "de-w411dp-h1200dp")
class TodayTabTest {
    @get:Rule val compose = createComposeRule()

    private val today = LocalDate.of(2026, 12, 2)
    private val profile = Profile(5, "Effizient", active = true)
    private val all = DayOfWeek.entries.toSet()
    private val morning = ScheduleEntry(11, 5, all, LocalTime.of(5, 30), listOf(ScheduleAction.PowerLevel("3"), ScheduleAction.Power(true)))
    private val day = ScheduleEntry(12, 5, all, LocalTime.of(9, 0), listOf(ScheduleAction.PowerLevel("2")))
    private val night = ScheduleEntry(13, 5, all, LocalTime.of(22, 30), listOf(ScheduleAction.Power(false)))
    private val set = ScheduleSet(listOf(profile), listOf(morning, day, night))

    private fun logOf(entry: ScheduleEntry, result: String) = ExecutionLogEntity(
        deviceKey = "k",
        occurrenceKey = Occurrence(entry, profile, today, Instant.EPOCH).key,
        entryId = entry.id,
        profileName = profile.name,
        scheduledAt = 0,
        executedAt = null,
        actions = "[]",
        result = result,
        message = null,
    )

    private fun show(ui: SchedulesUi, onEdit: (Long, Long) -> Unit = { _, _ -> }) {
        compose.setContent { PelletTheme(dynamicColor = false) { LazyColumn { todayTab(ui, onEdit) } } }
    }

    @Test fun showsPlannedStateBlocksAndResults() {
        val ui = SchedulesUi(
            stove = Fixtures.state(),
            set = set,
            today = today,
            now = LocalTime.of(10, 15),
            log = listOf(logOf(morning, "SUCCESS")),
        )
        show(ui)
        compose.onNodeWithTag("today_now_text").assertTextContains("Heizen", substring = true)
        compose.onNodeWithTag("today_now_text").assertTextContains("bis 22:30", substring = true)
        compose.onNodeWithTag("today_bar").assertExists()
        // night (carried over), 05:30, 09:00, 22:30
        compose.onNodeWithTag("today_segment_3").assertExists()
        compose.onNodeWithTag("today_segment_4").assertDoesNotExist()
        compose.onNodeWithTag("today_entry_11").assertTextContains("erfolgreich", substring = true)
        compose.onNodeWithTag("today_entry_12").assertTextContains("nicht im Protokoll", substring = true)
        compose.onNodeWithTag("today_entry_13").assertTextContains("geplant", substring = true)
    }

    @Test fun tappingABlockOrEntryOpensTheEntry() {
        val opened = mutableListOf<Pair<Long, Long>>()
        show(SchedulesUi(stove = Fixtures.state(), set = set, today = today, now = LocalTime.NOON)) { p, e -> opened += p to e }
        compose.onNodeWithTag("today_segment_2").performClick()
        compose.onNodeWithTag("today_entry_13").performClick()
        // the carried-over night block has no entry of its own
        compose.onNodeWithTag("today_segment_0").performClick()
        assertEquals(listOf(5L to 12L, 5L to 13L), opened)
    }

    @Test fun emptyDay() {
        show(SchedulesUi(stove = Fixtures.state(), set = ScheduleSet(listOf(profile), emptyList()), today = today))
        compose.onNodeWithTag("today_empty").assertExists()
        compose.onNodeWithTag("today_now_text").assertTextContains("noch nichts geplant", substring = true)
    }
}
