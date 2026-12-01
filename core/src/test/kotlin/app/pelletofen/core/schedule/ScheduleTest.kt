package app.pelletofen.core.schedule

import app.pelletofen.core.demo.DemoStove
import app.pelletofen.core.register.StoveReading
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.DayOfWeek.FRIDAY
import java.time.DayOfWeek.MONDAY
import java.time.DayOfWeek.SATURDAY
import java.time.DayOfWeek.SUNDAY
import java.time.DayOfWeek.WEDNESDAY
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class ScheduleTest {
    private val berlin = ZoneId.of("Europe/Berlin")
    private val workdays = setOf(MONDAY, DayOfWeek.TUESDAY, WEDNESDAY, DayOfWeek.THURSDAY, FRIDAY)
    private val weekend = setOf(SATURDAY, SUNDAY)
    private val werktag = Profile(1, "Werktag", active = true)
    private val wochenende = Profile(2, "Wochenende", active = true)
    private val urlaub = Profile(3, "Urlaub", active = false)
    private val on = listOf(ScheduleAction.Power(true), ScheduleAction.WaterSetpoint(BigDecimal(70)))
    private val off = listOf(ScheduleAction.Power(false))

    private fun entry(id: Long, profile: Profile, days: Set<DayOfWeek>, time: String, actions: List<ScheduleAction> = on) =
        ScheduleEntry(id, profile.id, days, LocalTime.parse(time), actions)

    private val set = ScheduleSet(
        profiles = listOf(werktag, wochenende, urlaub),
        entries = listOf(
            entry(10, werktag, workdays, "06:00"),
            entry(11, werktag, workdays, "21:30", off),
            entry(20, wochenende, weekend, "08:00"),
            entry(21, wochenende, weekend, "22:30", off),
            entry(30, urlaub, DayOfWeek.entries.toSet(), "12:00"),
        ),
    )

    private fun local(text: String, zone: ZoneId = berlin): Instant = java.time.LocalDateTime.parse(text).atZone(zone).toInstant()

    @Test fun weekdaysAndInactiveProfiles() {
        // Monday 2026-11-30 to Sunday 2026-12-06
        val occ = ScheduleCalculator.occurrences(set, local("2026-11-30T00:00"), local("2026-12-07T00:00"), berlin)
        assertEquals(14, occ.size)
        assertTrue(occ.none { it.profile == urlaub })
        assertEquals(listOf(10L, 11L), occ.take(2).map { it.entry.id })
        assertEquals(local("2026-11-30T06:00"), occ.first().instant)
        assertEquals(listOf(20L, 21L, 20L, 21L), occ.takeLast(4).map { it.entry.id })
    }

    @Test fun boundsAreExclusiveInclusive() {
        val at = local("2026-11-30T06:00")
        assertEquals(1, ScheduleCalculator.occurrences(set, at.minusSeconds(1), at, berlin).size)
        assertEquals(0, ScheduleCalculator.occurrences(set, at, at.plusSeconds(60), berlin).size)
    }

    @Test fun nextOccurrence() {
        val next = ScheduleCalculator.next(set, local("2026-12-04T22:00"), berlin)!! // Friday 22:00
        assertEquals(20L, next.entry.id)
        assertEquals(local("2026-12-05T08:00"), next.instant)
        assertEquals("20@2026-12-05T08:00", next.key)
        assertNull(ScheduleCalculator.next(ScheduleSet(emptyList(), emptyList()), Instant.EPOCH, berlin))
    }

    @Test fun timeZonesUseLocalTime() {
        val tokyo = ZoneId.of("Asia/Tokyo")
        val occ = ScheduleCalculator.next(set, local("2026-11-30T00:00", tokyo), tokyo)!!
        assertEquals(local("2026-11-30T06:00", tokyo), occ.instant)
        assertEquals(Instant.parse("2026-11-29T21:00:00Z"), occ.instant)
    }

    @Test fun springForwardGapMovesTimeLater() {
        // 2026-03-29: 02:00 → 03:00 in Berlin; an entry at 02:30 runs at 03:30 CEST
        val night = ScheduleSet(listOf(wochenende), listOf(entry(40, wochenende, setOf(SUNDAY), "02:30")))
        val occ = ScheduleCalculator.occurrences(night, local("2026-03-28T12:00"), local("2026-03-29T12:00"), berlin)
        assertEquals(1, occ.size)
        assertEquals(Instant.parse("2026-03-29T01:30:00Z"), occ.single().instant)
        assertEquals("03:30", occ.single().instant.atZone(berlin).toLocalTime().toString())
    }

    @Test fun fallBackRunsOnlyOnce() {
        // 2026-10-25: 03:00 → 02:00; 02:30 exists twice, executed once (first, CEST)
        val night = ScheduleSet(listOf(wochenende), listOf(entry(41, wochenende, setOf(SUNDAY), "02:30")))
        val occ = ScheduleCalculator.occurrences(night, local("2026-10-24T12:00"), local("2026-10-25T12:00"), berlin)
        assertEquals(1, occ.size)
        assertEquals(Instant.parse("2026-10-25T00:30:00Z"), occ.single().instant)
    }

    @Test fun regularEntriesAroundDstKeepWallClockTime() {
        val occ = ScheduleCalculator.occurrences(set, local("2026-03-27T00:00"), local("2026-03-31T00:00"), berlin)
        // Saturday 08:00 CET and Sunday 08:00 CEST are 23 hours apart
        val sat = occ.first { it.date == LocalDate.parse("2026-03-28") && it.entry.id == 20L }
        val sun = occ.first { it.date == LocalDate.parse("2026-03-29") && it.entry.id == 20L }
        assertEquals(Duration.ofHours(23), Duration.between(sat.instant, sun.instant))
        assertEquals("08:00", sun.instant.atZone(berlin).toLocalTime().toString())
    }

    @Test fun skipTodayAndExceptions() {
        val monday = LocalDate.parse("2026-11-30")
        val skipAll = set.copy(exceptions = listOf(DayException(1, monday, ExceptionKind.SKIP)))
        assertTrue(ScheduleCalculator.entriesFor(monday, skipAll).isEmpty())
        val skipOne = set.copy(exceptions = listOf(DayException(1, monday, ExceptionKind.SKIP, profileId = wochenende.id)))
        assertEquals(2, ScheduleCalculator.entriesFor(monday, skipOne).size)
        // holiday on a Monday: use Sunday of "Wochenende"
        val holiday = set.copy(exceptions = listOf(DayException(1, monday, ExceptionKind.REPLACE, replaceProfileId = wochenende.id, replaceDay = SUNDAY)))
        val entries = ScheduleCalculator.entriesFor(monday, holiday)
        assertEquals(listOf(20L, 21L), entries.map { it.second.id })
        val occ = ScheduleCalculator.occurrences(holiday, local("2026-11-30T00:00"), local("2026-12-01T00:00"), berlin)
        assertEquals(local("2026-11-30T08:00"), occ.first().instant)
        assertEquals("20@2026-11-30T08:00", occ.first().key)
    }

    @Test fun disabledEntriesAreIgnored() {
        val disabled = set.copy(entries = set.entries.map { if (it.id == 10L) it.copy(enabled = false) else it })
        assertEquals(listOf(11L), ScheduleCalculator.entriesFor(LocalDate.parse("2026-11-30"), disabled).map { it.second.id })
    }

    @Test fun catchUpExecutesOnlyRecentAndLatestPerType() {
        val now = local("2026-11-30T06:20")
        val due = ScheduleCalculator.occurrences(set, local("2026-11-29T20:00"), now, berlin)
        // Sunday 22:30 OFF (missed, > 30 min) and Monday 06:00 ON+70°C (20 min late)
        val plan = CatchUpPlanner.plan(due, now, Duration.ofMinutes(30))
        assertEquals(listOf(21L), plan.missed.map { it.entry.id })
        assertEquals(listOf(10L), plan.run.map { it.occurrence.entry.id })
        assertTrue(plan.run.single().late)
        assertEquals(on, plan.run.single().actions)
    }

    @Test fun catchUpOnAndOffKeepsOnlyOff() {
        val quick = ScheduleSet(
            listOf(werktag),
            listOf(entry(1, werktag, workdays, "06:00"), entry(2, werktag, workdays, "06:10", off)),
        )
        val now = local("2026-11-30T06:11")
        val plan = CatchUpPlanner.plan(ScheduleCalculator.occurrences(quick, local("2026-11-30T05:00"), now, berlin), now, Duration.ofMinutes(30))
        // the water setpoint of 06:00 is still applied, its ON is superseded by the OFF of 06:10
        assertEquals(listOf(listOf<ScheduleAction>(ScheduleAction.WaterSetpoint(BigDecimal(70))), off), plan.run.map { it.actions })
        assertTrue(plan.superseded.isEmpty())
        assertEquals(false, plan.run.last().late)
    }

    @Test fun validationAgainstRegisterMap() {
        val t0 = Instant.parse("2026-12-01T06:00:00Z")
        val stove = DemoStove(t0, ZoneOffset.UTC)
        val targets = ScheduleTargets.resolve(stove.map, StoveReading(stove.map, stove.read(t0), t0))
        assertEquals("temp_water_set", targets.water?.key)
        assertEquals("temp_air_set", targets.room?.key)
        assertEquals("power_set", targets.power?.key)
        fun check(vararg actions: ScheduleAction, days: Set<DayOfWeek> = workdays) =
            ScheduleValidator.validate(ScheduleEntry(0, 1, days, LocalTime.NOON, actions.toList()), targets)
        assertTrue(check(ScheduleAction.Power(true), ScheduleAction.WaterSetpoint(BigDecimal(80)), ScheduleAction.PowerLevel(BigDecimal(5))).isEmpty())
        assertIs<ScheduleIssue.OutOfRange>(check(ScheduleAction.WaterSetpoint(BigDecimal(81))).single())
        assertIs<ScheduleIssue.OutOfRange>(check(ScheduleAction.PowerLevel(BigDecimal(0))).single())
        assertIs<ScheduleIssue.InvalidStep>(check(ScheduleAction.RoomSetpoint(BigDecimal("21.3"))).single())
        assertTrue(check(ScheduleAction.RoomSetpoint(BigDecimal("21.5"))).isEmpty())
        assertEquals(listOf(ScheduleIssue.NoDays), check(ScheduleAction.Power(false), days = emptySet()))
        assertEquals(listOf(ScheduleIssue.NoActions), check())
        val noRoom = targets.copy(room = null)
        assertIs<ScheduleIssue.NotSupported>(
            ScheduleValidator.validate(ScheduleEntry(0, 1, workdays, LocalTime.NOON, listOf(ScheduleAction.RoomSetpoint("20"))), noRoom).single(),
        )
        assertEquals(1, ConflictDetector.eepromCommandsPerDay(set, targets))
    }

    @Test fun conflicts() {
        val conflicting = set.copy(entries = set.entries + entry(12, wochenende, setOf(MONDAY), "06:00", off) + entry(13, werktag, setOf(MONDAY), "21:32"))
        val conflicts = ConflictDetector.detect(conflicting)
        assertEquals(2, conflicts.size)
        val same = conflicts.first { it.time == LocalTime.parse("06:00") }
        assertEquals(MONDAY, same.day)
        assertTrue(same.sameMinute)
        assertEquals(setOf(10L, 12L), same.entries.map { it.second.id }.toSet())
        assertEquals(false, conflicts.first { it.time == LocalTime.parse("21:30") }.sameMinute)
        // inactive profile entries do not conflict
        assertTrue(ConflictDetector.detect(set).isEmpty())
        val candidate = entry(0, werktag, setOf(SATURDAY), "08:01")
        assertEquals(1, ConflictDetector.conflictsFor(candidate, set).size)
    }

    @Test fun actionsJsonRoundTrip() {
        val json = ScheduleAction.encode(on + ScheduleAction.PowerLevel("3") + ScheduleAction.RoomSetpoint("21.5"))
        assertTrue(json.contains("\"type\":\"power\""))
        assertEquals(on + ScheduleAction.PowerLevel("3") + ScheduleAction.RoomSetpoint("21.5"), ScheduleAction.decode(json))
        assertEquals(emptyList(), ScheduleAction.decode("not json"))
        val mask = ScheduleEntry.maskOf(weekend)
        assertEquals(0b1100000, mask)
        assertEquals(weekend, ScheduleEntry.daysFromMask(mask))
    }

    @Test fun ruleExports() {
        val yaml = RuleExport.homeAssistantYaml(set)
        assertTrue(yaml.contains("at: \"06:00:00\""))
        assertTrue(yaml.contains("weekday: [mon, tue, wed, thu, fri]"))
        assertTrue(yaml.contains("service: climate.turn_on"))
        assertTrue(yaml.contains("data: { temperature: 70 }"))
        assertTrue(!yaml.contains("Urlaub"))
        val text = RuleExport.text(set, RuleExport::hubitatLabel)
        assertTrue(text.contains("06:00  mon,tue,wed,thu,fri  on(); setWaterSetpoint(70)"))
        assertTrue(text.contains("Urlaub (inactive)"))
    }

    @Test fun modeActions() {
        val t0 = Instant.parse("2026-12-01T06:00:00Z")
        val stove = DemoStove(t0, ZoneOffset.UTC)
        val targets = ScheduleTargets.resolve(stove.map, StoveReading(stove.map, stove.read(t0), t0))
        assertEquals(listOf("eco_stop_set", "standby_set"), targets.modes.map { it.key })
        fun check(vararg actions: ScheduleAction) = ScheduleValidator.validate(ScheduleEntry(0, 1, workdays, LocalTime.NOON, actions.toList()), targets)
        assertTrue(check(ScheduleAction.SetMode("eco_stop_set", "1", expert = true)).isEmpty())
        // a value without clear text in the register map is not offered
        assertIs<ScheduleIssue.NotSupported>(check(ScheduleAction.SetMode("eco_stop_set", "5", expert = true)).single())
        // registers outside the mode list are never accepted as mode
        assertIs<ScheduleIssue.NotSupported>(check(ScheduleAction.SetMode("coclea_load_set", "1", expert = true)).single())
        val json = ScheduleAction.encode(listOf(ScheduleAction.SetMode("eco_stop_set", "1", true)))
        assertEquals(listOf(ScheduleAction.SetMode("eco_stop_set", "1", true)), ScheduleAction.decode(json))
    }

    @Test fun catchUpGroupsModesPerRegister() {
        val p = Profile(1, "P", true)
        val set = ScheduleSet(
            listOf(p),
            listOf(
                ScheduleEntry(
                    1,
                    1,
                    workdays,
                    LocalTime.parse("06:00"),
                    listOf(ScheduleAction.SetMode("eco_stop_set", "1"), ScheduleAction.SetMode("standby_set", "1")),
                ),
                ScheduleEntry(2, 1, workdays, LocalTime.parse("06:05"), listOf(ScheduleAction.SetMode("eco_stop_set", "0"))),
            ),
        )
        val now = local("2026-11-30T06:10")
        val plan = CatchUpPlanner.plan(ScheduleCalculator.occurrences(set, local("2026-11-30T05:00"), now, berlin), now, Duration.ofMinutes(30))
        assertEquals(
            listOf(listOf<ScheduleAction>(ScheduleAction.SetMode("standby_set", "1")), listOf(ScheduleAction.SetMode("eco_stop_set", "0"))),
            plan.run.map {
                it.actions
            },
        )
    }
}
