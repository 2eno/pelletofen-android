package app.pelletofen.core.schedule

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test

class DayPlanTest {
    private val wednesday = LocalDate.of(2026, 12, 2)
    private val all = DayOfWeek.entries.toSet()
    private val profile = Profile(1, "Effizient", active = true)

    private fun entry(id: Long, time: String, vararg actions: ScheduleAction, days: Set<DayOfWeek> = all) =
        ScheduleEntry(id, profile.id, days, LocalTime.parse(time), actions.toList())

    private val efficient = ScheduleSet(
        listOf(profile),
        listOf(
            entry(1, "05:30", ScheduleAction.PowerLevel("3"), ScheduleAction.Power(true)),
            entry(2, "09:00", ScheduleAction.PowerLevel("2")),
            entry(3, "22:30", ScheduleAction.Power(false)),
        ),
    )

    @Test fun dayIsSplitIntoBlocksWithStateCarriedOverFromYesterday() {
        val s = DayPlan.segments(wednesday, efficient)
        assertEquals(listOf("00:00", "05:30", "09:00", "22:30"), s.map { it.from.toString() })
        assertEquals(listOf("05:30", "09:00", "22:30", null), s.map { it.to?.toString() })
        assertEquals(listOf(false, true, true, false), s.map { it.on })
        // the level set yesterday is still the planned level at night
        assertEquals(listOf("2", "3", "2", "2"), s.map { it.level })
        assertNull(s[0].entry)
        assertEquals(listOf(1L, 2L, 3L), s.drop(1).map { it.entry!!.id })
    }

    @Test fun nothingKnownWithoutSchedules() {
        val s = DayPlan.segments(wednesday, ScheduleSet(listOf(profile), emptyList()))
        assertEquals(1, s.size)
        assertNull(s[0].on)
        assertNull(s[0].to)
    }

    @Test fun skippedDayHasNoBlocksButKeepsTheCarriedState() {
        val skip = efficient.copy(exceptions = listOf(DayException(1, wednesday, ExceptionKind.SKIP)))
        val s = DayPlan.segments(wednesday, skip)
        assertEquals(1, s.size)
        assertEquals(false, s[0].on)
    }

    @Test fun entriesAtTheSameTimeAndUnchangedStateDoNotSplit() {
        val set = ScheduleSet(
            listOf(profile),
            listOf(
                entry(1, "06:00", ScheduleAction.Power(true)),
                entry(2, "06:00", ScheduleAction.WaterSetpoint("70")),
                entry(3, "12:00", ScheduleAction.Power(true)),
                entry(4, "20:00", ScheduleAction.Power(false)),
            ),
        )
        val s = DayPlan.segments(wednesday, set)
        // 06:00 is one boundary for both entries, the 12:00 "on" changes nothing
        assertEquals(listOf("00:00", "06:00", "20:00"), s.map { it.from.toString() })
        assertEquals(listOf(false, true, false), s.map { it.on })
        assertEquals(listOf("70", "70", "70"), s.map { it.water })
        assertEquals(1L, s[1].entry!!.id)
    }

    @Test fun entriesAreSortedByTime() {
        val set = efficient.copy(entries = efficient.entries.reversed())
        assertEquals(listOf(1L, 2L, 3L), DayPlan.entries(wednesday, set).map { it.second.id })
    }
}
