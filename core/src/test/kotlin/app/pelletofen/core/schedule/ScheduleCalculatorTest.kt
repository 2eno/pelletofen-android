package app.pelletofen.core.schedule

import java.time.DayOfWeek
import java.time.DayOfWeek.MONDAY
import java.time.DayOfWeek.SUNDAY
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/** Edge cases of [ScheduleCalculator] and [CatchUpPlanner]: DST, midnight, overlaps, empty sets, exceptions. */
class ScheduleCalculatorTest {
    private val berlin = ZoneId.of("Europe/Berlin")
    private val p1 = Profile(1, "A", active = true)
    private val p2 = Profile(2, "B", active = true)
    private val off = listOf<ScheduleAction>(ScheduleAction.Power(false))
    private val on = listOf<ScheduleAction>(ScheduleAction.Power(true))
    private val allDays = DayOfWeek.entries.toSet()

    private fun at(text: String): Instant = LocalDateTime.parse(text).atZone(berlin).toInstant()

    private fun entry(id: Long, time: String, days: Set<DayOfWeek> = allDays, profile: Profile = p1, actions: List<ScheduleAction> = on) =
        ScheduleEntry(id, profile.id, days, LocalTime.parse(time), actions)

    private fun scheduleOf(vararg entries: ScheduleEntry, profiles: List<Profile> = listOf(p1, p2), exceptions: List<DayException> = emptyList()) =
        ScheduleSet(profiles, entries.toList(), exceptions)

    // --- DST ---

    @Test fun springForwardEntryAtGapStartRunsAtThree() {
        // 2026-03-29 02:00 does not exist in Berlin; it is moved forward to 03:00 CEST (01:00Z)
        val occ = ScheduleCalculator.occurrences(scheduleOf(entry(1, "02:00")), at("2026-03-29T00:00"), at("2026-03-29T12:00"), berlin)
        assertEquals(listOf(Instant.parse("2026-03-29T01:00:00Z")), occ.map { it.instant })
    }

    @Test fun springForwardTwoEntriesCollapseOntoSameInstantSortedById() {
        // 02:30 (gap) and 03:30 both end up at 03:30 CEST; order falls back to the entry id
        val s = scheduleOf(entry(7, "03:30"), entry(3, "02:30"))
        val occ = ScheduleCalculator.occurrences(s, at("2026-03-29T00:00"), at("2026-03-29T12:00"), berlin)
        assertEquals(listOf(3L, 7L), occ.map { it.entry.id })
        assertEquals(1, occ.map { it.instant }.distinct().size)
        // keys stay unique because they contain the entry id
        assertEquals(2, occ.map { it.key }.distinct().size)
    }

    @Test fun springForwardDayIsTwentythreeHoursLong() {
        val s = scheduleOf(entry(1, "00:00"))
        val occ = ScheduleCalculator.occurrences(s, at("2026-03-28T12:00"), at("2026-03-30T12:00"), berlin)
        assertEquals(listOf("2026-03-29", "2026-03-30"), occ.map { it.date.toString() })
        assertEquals(Duration.ofHours(23), Duration.between(occ[0].instant, occ[1].instant))
    }

    @Test fun fallBackAmbiguousEntryRunsAtFirstOccurrenceOnly() {
        // 2026-10-25 02:00 exists twice (00:00Z CEST and 01:00Z CET): executed once, at the first one
        val s = scheduleOf(entry(1, "02:00"))
        val occ = ScheduleCalculator.occurrences(s, at("2026-10-25T00:00"), at("2026-10-26T00:00"), berlin)
        assertEquals(Instant.parse("2026-10-25T00:00:00Z"), occ.first { it.date == LocalDate.parse("2026-10-25") }.instant)
        assertEquals(1, occ.count { it.date == LocalDate.parse("2026-10-25") })
    }

    @Test fun fallBackEntryAfterRepeatedHourUsesWinterTime() {
        // 03:00 on 2026-10-25 is CET (02:00Z); the day is 25 hours long
        val s = scheduleOf(entry(1, "03:00"), entry(2, "00:00"))
        val occ = ScheduleCalculator.occurrences(s, at("2026-10-24T23:00"), at("2026-10-25T12:00"), berlin)
        assertEquals(Instant.parse("2026-10-25T02:00:00Z"), occ.single { it.entry.id == 1L }.instant)
        // 00:00 CEST (22:00Z) to 03:00 CET (02:00Z) are four real hours
        assertEquals(Duration.ofHours(4), Duration.between(occ.single { it.entry.id == 2L }.instant, occ.single { it.entry.id == 1L }.instant))
    }

    @Test fun nextAcrossSpringForwardGap() {
        val s = scheduleOf(entry(1, "02:30", days = setOf(SUNDAY)))
        val next = ScheduleCalculator.next(s, at("2026-03-29T01:00"), berlin)!!
        assertEquals(Instant.parse("2026-03-29T01:30:00Z"), next.instant)
        // the gap occurrence is not repeated afterwards; the following Sunday is regular 02:30 CEST
        val after = ScheduleCalculator.next(s, next.instant, berlin)!!
        assertEquals(at("2026-04-05T02:30"), after.instant)
    }

    // --- midnight ---

    @Test fun midnightEntryBelongsToNewDay() {
        val s = scheduleOf(entry(1, "00:00", days = setOf(MONDAY)), entry(2, "23:59", days = setOf(SUNDAY)))
        // Sunday 2026-11-29 23:00 to Monday 2026-11-30 01:00
        val occ = ScheduleCalculator.occurrences(s, at("2026-11-29T23:00"), at("2026-11-30T01:00"), berlin)
        assertEquals(listOf(2L, 1L), occ.map { it.entry.id })
        assertEquals(LocalDate.parse("2026-11-29"), occ[0].date)
        assertEquals(LocalDate.parse("2026-11-30"), occ[1].date)
        assertEquals("1@2026-11-30T00:00", occ[1].key)
    }

    @Test fun nextCrossesMidnightAndWeekBoundary() {
        val s = scheduleOf(entry(1, "00:00", days = setOf(MONDAY)))
        val next = ScheduleCalculator.next(s, at("2026-11-29T23:59"), berlin)!! // Sunday 23:59
        assertEquals(at("2026-11-30T00:00"), next.instant)
        // exactly at the occurrence it is not "next" any more
        assertEquals(at("2026-12-07T00:00"), ScheduleCalculator.next(s, next.instant, berlin)!!.instant)
    }

    @Test fun catchUpAcrossMidnightKeepsLatestPerType() {
        val s = scheduleOf(entry(1, "23:50", actions = on), entry(2, "00:10", actions = off))
        val now = at("2026-12-01T00:15")
        val due = ScheduleCalculator.occurrences(s, at("2026-11-30T23:00"), now, berlin)
        val plan = CatchUpPlanner.plan(due, now, Duration.ofMinutes(60))
        assertEquals(listOf(2L), plan.run.map { it.occurrence.entry.id })
        assertEquals(listOf(1L), plan.superseded.map { it.entry.id })
        assertTrue(plan.missed.isEmpty())
    }

    // --- overlapping entries ---

    @Test fun identicalTimesAreSortedByEntryIdAcrossProfiles() {
        val s = scheduleOf(entry(9, "06:00", profile = p2), entry(4, "06:00", profile = p1))
        val occ = ScheduleCalculator.occurrences(s, at("2026-11-30T00:00"), at("2026-11-30T12:00"), berlin)
        assertEquals(listOf(4L, 9L), occ.map { it.entry.id })
        assertEquals(listOf(p1, p2), occ.map { it.profile })
        assertEquals(4L, ScheduleCalculator.next(s, at("2026-11-30T00:00"), berlin)!!.entry.id)
    }

    @Test fun catchUpSameTimeSameTypeExecutesHigherIdOnly() {
        val s = scheduleOf(entry(1, "06:00", actions = on), entry(2, "06:00", actions = off))
        val now = at("2026-11-30T06:01")
        val plan = CatchUpPlanner.plan(ScheduleCalculator.occurrences(s, at("2026-11-30T05:00"), now, berlin), now, Duration.ofMinutes(30))
        assertEquals(listOf(2L), plan.run.map { it.occurrence.entry.id })
        assertEquals(listOf(1L), plan.superseded.map { it.entry.id })
        assertEquals(false, plan.run.single().late)
    }

    @Test fun catchUpBeyondWindowIsMissedNotRun() {
        val s = scheduleOf(entry(1, "06:00"))
        val now = at("2026-11-30T08:00")
        val plan = CatchUpPlanner.plan(ScheduleCalculator.occurrences(s, at("2026-11-30T05:00"), now, berlin), now, Duration.ofMinutes(30))
        assertTrue(plan.run.isEmpty())
        assertEquals(1, plan.missed.size)
    }

    // --- empty / degenerate input ---

    @Test fun emptyProfilesAndEntriesYieldNothing() {
        val empty = ScheduleSet(emptyList(), emptyList())
        assertTrue(ScheduleCalculator.occurrences(empty, at("2026-11-30T00:00"), at("2026-12-30T00:00"), berlin).isEmpty())
        assertNull(ScheduleCalculator.next(empty, at("2026-11-30T00:00"), berlin))
        // profile without entries
        assertTrue(ScheduleCalculator.entriesFor(LocalDate.parse("2026-11-30"), scheduleOf()).isEmpty())
        val plan = CatchUpPlanner.plan(emptyList(), Instant.EPOCH, Duration.ofMinutes(30))
        assertTrue(plan.run.isEmpty() && plan.missed.isEmpty() && plan.superseded.isEmpty())
    }

    @Test fun entriesWithoutActionsOrOfInactiveProfilesAreIgnored() {
        val inactive = Profile(3, "Off", active = false)
        val s = ScheduleSet(
            listOf(p1, inactive),
            listOf(entry(1, "06:00", actions = emptyList()), entry(2, "07:00", profile = inactive), entry(3, "08:00", days = emptySet())),
        )
        assertTrue(ScheduleCalculator.entriesFor(LocalDate.parse("2026-11-30"), s).isEmpty())
        assertNull(ScheduleCalculator.next(s, at("2026-11-30T00:00"), berlin, horizonDays = 30))
    }

    @Test fun entriesWithoutActionsAreDueOnlyOnRequest() {
        // unreadable stored actions: the runner has to see the entry to report it
        val s = scheduleOf(entry(1, "06:00", actions = emptyList()), entry(2, "07:00"))
        val from = at("2026-11-30T00:00")
        val now = at("2026-11-30T07:00")
        assertEquals(1L, ScheduleCalculator.next(s, from, berlin, includeEmpty = true)!!.entry.id)
        val due = ScheduleCalculator.occurrences(s, from, now, berlin, includeEmpty = true)
        val plan = CatchUpPlanner.plan(due, now, Duration.ofMinutes(90))
        assertEquals(listOf(1L, 2L), plan.run.map { it.occurrence.entry.id })
        assertTrue(plan.superseded.isEmpty())
    }

    @Test fun invertedOrEmptyWindowHasNoOccurrences() {
        val s = scheduleOf(entry(1, "06:00"))
        val t = at("2026-11-30T06:00")
        assertTrue(ScheduleCalculator.occurrences(s, t, t, berlin).isEmpty())
        assertTrue(ScheduleCalculator.occurrences(s, t.plusSeconds(60), t, berlin).isEmpty())
    }

    @Test fun nextRespectsHorizon() {
        val s = scheduleOf(entry(1, "06:00", days = setOf(MONDAY)))
        // Tuesday: next Monday is 6 days away
        val from = at("2026-12-01T12:00")
        assertNull(ScheduleCalculator.next(s, from, berlin, horizonDays = 2))
        assertEquals(at("2026-12-07T06:00"), ScheduleCalculator.next(s, from, berlin, horizonDays = 10)!!.instant)
    }

    // --- exceptions ---

    @Test fun replaceWithUnknownProfileYieldsNothing() {
        val monday = LocalDate.parse("2026-11-30")
        val s = scheduleOf(entry(1, "06:00"), exceptions = listOf(DayException(1, monday, ExceptionKind.REPLACE, replaceProfileId = 99)))
        assertTrue(ScheduleCalculator.entriesFor(monday, s).isEmpty())
    }

    @Test fun globalSkipWinsOverReplace() {
        val monday = LocalDate.parse("2026-11-30")
        val s = scheduleOf(
            entry(1, "06:00"),
            exceptions = listOf(
                DayException(1, monday, ExceptionKind.REPLACE, replaceProfileId = p1.id, replaceDay = SUNDAY),
                DayException(2, monday, ExceptionKind.SKIP),
            ),
        )
        assertTrue(ScheduleCalculator.entriesFor(monday, s).isEmpty())
    }

    @Test fun profileSkipKeepsOtherProfiles() {
        val monday = LocalDate.parse("2026-11-30")
        val s =
            scheduleOf(entry(1, "06:00"), entry(2, "07:00", profile = p2), exceptions = listOf(DayException(1, monday, ExceptionKind.SKIP, profileId = p1.id)))
        assertEquals(listOf(2L), ScheduleCalculator.entriesFor(monday, s).map { it.second.id })
    }
}
