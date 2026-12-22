package app.pelletofen.core.schedule

import app.pelletofen.core.register.EncodedValue
import app.pelletofen.core.register.RegisterDef
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.DayOfWeek.MONDAY
import java.time.DayOfWeek.TUESDAY
import java.time.LocalTime
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.junit.Test

/** Validation, conflict detection and export edge cases (hand-built register definitions, no device data). */
class ScheduleChecksTest {
    private val water = RegisterDef("temp_water_set", 0x8001, setMin = BigDecimal(60), setMax = BigDecimal(80), step = BigDecimal(1))
    private val room = RegisterDef("temp_air_set", 0x0002, setMin = BigDecimal(10), setMax = BigDecimal(40), step = BigDecimal("0.5"))
    private val power = RegisterDef("power_set", 0x0003, setMin = BigDecimal(1), setMax = BigDecimal(5), step = BigDecimal(1))
    private val eco = RegisterDef(
        "eco_stop_set",
        0x0004,
        setMin = BigDecimal.ZERO,
        setMax = BigDecimal.ONE,
        step = BigDecimal.ONE,
        encVal = listOf(EncodedValue("ENG", BigDecimal.ZERO, "OFF"), EncodedValue("ENG", BigDecimal.ONE, "ON")),
    )
    private val targets = ScheduleTargets(water, room, power, onOff = true, modes = listOf(eco))
    private val p1 = Profile(1, "A", active = true)
    private val p2 = Profile(2, "B", active = true)
    private val inactive = Profile(3, "C", active = false)

    private fun validate(vararg actions: ScheduleAction, days: Set<DayOfWeek> = setOf(MONDAY), t: ScheduleTargets = targets) =
        ScheduleValidator.validate(ScheduleEntry(0, 1, days, LocalTime.NOON, actions.toList()), t)

    private fun e(
        id: Long,
        time: String,
        profile: Profile = p1,
        day: DayOfWeek = MONDAY,
        enabled: Boolean = true,
        actions: List<ScheduleAction> = listOf(ScheduleAction.Power(true)),
    ) = ScheduleEntry(id, profile.id, setOf(day), LocalTime.parse(time), actions, enabled)

    private fun set(vararg entries: ScheduleEntry) = ScheduleSet(listOf(p1, p2, inactive), entries.toList())

    // --- ScheduleValidator ---

    @Test fun emptyDaysAndActionsReportBothIssues() {
        assertEquals(listOf(ScheduleIssue.NoDays, ScheduleIssue.NoActions), validate(days = emptySet()))
    }

    @Test fun limitsAreInclusive() {
        assertTrue(validate(ScheduleAction.WaterSetpoint("60")).isEmpty())
        assertTrue(validate(ScheduleAction.WaterSetpoint("80")).isEmpty())
        val below = validate(ScheduleAction.WaterSetpoint("59")).single()
        assertEquals(ScheduleIssue.OutOfRange(ActionType.WATER_SETPOINT, BigDecimal(59), BigDecimal(60), BigDecimal(80)), below)
        assertIs<ScheduleIssue.OutOfRange>(validate(ScheduleAction.WaterSetpoint("80.5")).single())
    }

    @Test fun stepIsCountedFromMinimum() {
        val offsetMin = water.copy(setMin = BigDecimal("60.5"), step = BigDecimal(1))
        val t = targets.copy(water = offsetMin)
        assertTrue(validate(ScheduleAction.WaterSetpoint("61.5"), t = t).isEmpty())
        assertEquals(
            ScheduleIssue.InvalidStep(ActionType.WATER_SETPOINT, BigDecimal(62), BigDecimal(1)),
            validate(ScheduleAction.WaterSetpoint("62"), t = t).single(),
        )
    }

    @Test fun missingStepAcceptsAnyValueInRange() {
        val t = targets.copy(room = room.copy(step = null))
        assertTrue(validate(ScheduleAction.RoomSetpoint("21.37"), t = t).isEmpty())
    }

    @Test fun registerWithoutLimitsIsNotSupported() {
        val noMax = targets.copy(water = water.copy(setMax = null))
        assertEquals(listOf(ScheduleIssue.NotSupported(ActionType.WATER_SETPOINT)), validate(ScheduleAction.WaterSetpoint("70"), t = noMax))
        val noMin = targets.copy(power = power.copy(setMin = null))
        assertEquals(listOf(ScheduleIssue.NotSupported(ActionType.POWER_LEVEL)), validate(ScheduleAction.PowerLevel("3"), t = noMin))
    }

    @Test fun powerNeedsOnOffRegister() {
        assertTrue(validate(ScheduleAction.Power(true)).isEmpty())
        assertEquals(listOf(ScheduleIssue.NotSupported(ActionType.POWER)), validate(ScheduleAction.Power(false), t = targets.copy(onOff = false)))
    }

    @Test fun nonNumericStoredValueIsReportedNotThrown() {
        assertEquals(
            listOf(
                ScheduleIssue.InvalidValue(ActionType.WATER_SETPOINT),
                ScheduleIssue.InvalidValue(ActionType.POWER_LEVEL),
                ScheduleIssue.InvalidValue(ActionType.MODE),
            ),
            validate(ScheduleAction.WaterSetpoint("abc"), ScheduleAction.PowerLevel(""), ScheduleAction.SetMode("eco_stop_set", "1,5x", false)),
        )
        assertEquals(null, ScheduleAction.RoomSetpoint("NaN").decimal)
        assertEquals(false, ScheduleAction.RoomSetpoint("1e").isValid)
    }

    @Test fun everyInvalidActionIsReported() {
        val issues = validate(ScheduleAction.WaterSetpoint("90"), ScheduleAction.RoomSetpoint("20.2"), ScheduleAction.PowerLevel("9"))
        assertEquals(3, issues.size)
        assertIs<ScheduleIssue.OutOfRange>(issues[0])
        assertIs<ScheduleIssue.InvalidStep>(issues[1])
        assertIs<ScheduleIssue.OutOfRange>(issues[2])
    }

    @Test fun modeValueMustBeAnEnumeratedOption() {
        assertTrue(validate(ScheduleAction.SetMode("eco_stop_set", "0")).isEmpty())
        assertEquals(listOf(ScheduleIssue.NotSupported(ActionType.MODE)), validate(ScheduleAction.SetMode("eco_stop_set", "2")))
        assertEquals(listOf(ScheduleIssue.NotSupported(ActionType.MODE)), validate(ScheduleAction.SetMode("unknown_set", "1")))
    }

    // --- ScheduleTargets ---

    @Test fun targetMappingPerActionType() {
        assertEquals(water, targets.target(ActionType.WATER_SETPOINT))
        assertEquals(room, targets.target(ScheduleAction.RoomSetpoint("20")))
        assertEquals(power, targets.target(ScheduleAction.PowerLevel("2")))
        assertEquals(eco, targets.target(ScheduleAction.SetMode("eco_stop_set", "1")))
        assertEquals(null, targets.target(ScheduleAction.Power(true)))
        assertEquals(null, targets.target(ActionType.MODE))
    }

    // --- ConflictDetector ---

    @Test fun entriesThreeMinutesApartAreNotConflicting() {
        assertTrue(ConflictDetector.detect(set(e(1, "06:00"), e(2, "06:03"))).isEmpty())
        val near = ConflictDetector.detect(set(e(1, "06:00"), e(2, "06:02")))
        assertEquals(1, near.size)
        assertEquals(false, near.single().sameMinute)
    }

    @Test fun conflictsOnlyOnSharedWeekday() {
        assertTrue(ConflictDetector.detect(set(e(1, "06:00"), e(2, "06:00", day = TUESDAY))).isEmpty())
    }

    @Test fun disabledAndInactiveEntriesNeverConflict() {
        assertTrue(ConflictDetector.detect(set(e(1, "06:00"), e(2, "06:00", enabled = false))).isEmpty())
        assertTrue(ConflictDetector.detect(set(e(1, "06:00"), e(2, "06:00", profile = inactive))).isEmpty())
    }

    @Test fun chainOfNearEntriesGroupsFromFirstEntry() {
        val c = ConflictDetector.detect(set(e(1, "06:00"), e(2, "06:02"), e(3, "06:04"))).single()
        // 06:00 and 06:02 are near; 06:04 is 2 min after 06:02 but 4 min after the group start, so it starts its own scan
        assertEquals(setOf(1L, 2L), c.entries.map { it.second.id }.toSet())
    }

    @Test fun midnightNeighboursOnDifferentDaysDoNotConflict() {
        // 23:59 Monday and 00:00 Tuesday are different weekdays: the detector works per weekday
        assertTrue(ConflictDetector.detect(set(e(1, "23:59"), e(2, "00:00", day = TUESDAY))).isEmpty())
    }

    @Test fun conflictsForReplacesEntryWithSameId() {
        val existing = set(e(1, "06:00"), e(2, "06:01"))
        // editing entry 2 to 09:00 resolves the conflict
        assertTrue(ConflictDetector.conflictsFor(e(2, "09:00"), existing).isEmpty())
        // a new entry (id 0) at the same time conflicts
        assertEquals(1, ConflictDetector.conflictsFor(e(0, "06:00", profile = p2), set(e(1, "06:00"))).size)
    }

    @Test fun conflictDetectionOnEmptySet() {
        assertTrue(ConflictDetector.detect(ScheduleSet(emptyList(), emptyList())).isEmpty())
    }

    // --- eepromCommandsPerDay ---

    @Test fun eepromCommandsCountOnlyEepromTargetsOfActiveEnabledEntries() {
        val water = ScheduleAction.WaterSetpoint("70") // temp_water_set at 0x8001 → EEPROM
        val level = ScheduleAction.PowerLevel("3")
        val s = set(
            e(1, "06:00", actions = listOf(water)),
            e(2, "07:00", actions = listOf(water, ScheduleAction.Power(true))),
            e(3, "08:00", actions = listOf(level)),
            e(4, "09:00", actions = listOf(water), enabled = false),
            e(5, "10:00", profile = inactive, actions = listOf(water)),
            e(6, "11:00", day = TUESDAY, actions = listOf(water)),
        )
        assertEquals(2, ConflictDetector.eepromCommandsPerDay(s, targets))
        assertEquals(0, ConflictDetector.eepromCommandsPerDay(ScheduleSet(emptyList(), emptyList()), targets))
    }

    // --- RuleExport ---

    @Test fun exportOfEmptySet() {
        val empty = ScheduleSet(emptyList(), emptyList())
        assertEquals("", RuleExport.text(empty, RuleExport::hubitatLabel))
        assertTrue(RuleExport.homeAssistantYaml(empty).lines().all { it.isBlank() || it.startsWith("#") })
    }

    @Test fun exportPutsPowerOffLastAndSkipsDisabled() {
        val s = set(
            e(1, "21:00", actions = listOf(ScheduleAction.Power(false), ScheduleAction.RoomSetpoint("18"))),
            e(2, "22:00", enabled = false),
        )
        val yaml = RuleExport.homeAssistantYaml(s)
        assertTrue(yaml.indexOf("set_temperature") < yaml.indexOf("turn_off"))
        assertTrue(!yaml.contains("22:00"))
        assertTrue(RuleExport.text(s, RuleExport::hubitatLabel).contains("22:00  mon  on()  (disabled)"))
    }
}
