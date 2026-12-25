package app.pelletofen.core.command

import app.pelletofen.core.TestMaps
import app.pelletofen.core.register.RegisterMap
import app.pelletofen.core.register.StoveReading
import app.pelletofen.core.safety.Protection
import app.pelletofen.core.safety.RegisterProtection
import app.pelletofen.core.stove.StoveView
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDateTime
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.junit.Test

class CommandPlannerTest {
    private val map = TestMaps.sample()

    private fun view(vararg raw: Pair<Int, Long>) = StoveView(StoveReading(map, raw.toMap(), Instant.EPOCH))

    private fun rejected(view: StoveView, command: StoveCommand) = assertFailsWith<CommandRejected> { CommandPlanner.plan(view, command) }.reason

    @Test fun turnOnWritesOnValue() {
        val writes = CommandPlanner.plan(view(33 to 0L), StoveCommand.TurnOn)
        assertEquals(listOf(RegisterWrite("status_managed_get", 232, 0xFFFF, 85, BigDecimal(85), false)), writes)
    }

    @Test fun turnOnRejectedWhenRunningOrAlarm() {
        assertEquals(CommandRejected.Reason.NOT_ALLOWED_IN_STATE, rejected(view(33 to 4L), StoveCommand.TurnOn))
        assertEquals(CommandRejected.Reason.ALARM_ACTIVE, rejected(view(33 to 8L, 51 to 2L), StoveCommand.TurnOn))
    }

    @Test fun turnOffOnlyWhenAllowed() {
        assertEquals(170L, CommandPlanner.plan(view(33 to 4L), StoveCommand.TurnOff).single().raw)
        assertEquals(CommandRejected.Reason.NOT_ALLOWED_IN_STATE, rejected(view(33 to 0L), StoveCommand.TurnOff))
    }

    @Test fun setValueWithinLimits() {
        val w = CommandPlanner.plan(view(), StoveCommand.SetValue("temp_water_set", BigDecimal(70))).single()
        assertEquals(32896, w.offset)
        assertEquals(255L, w.mask)
        assertEquals(70L, w.raw)
        assertEquals(true, w.eeprom)
    }

    @Test fun setValueOutsideLimitsIsNeverSent() {
        assertEquals(CommandRejected.Reason.OUT_OF_RANGE, rejected(view(), StoveCommand.SetValue("temp_water_set", BigDecimal(81))))
        assertEquals(CommandRejected.Reason.OUT_OF_RANGE, rejected(view(), StoveCommand.SetValue("power_set", BigDecimal(0))))
    }

    @Test fun stepIsEnforced() {
        assertEquals(CommandRejected.Reason.INVALID_STEP, rejected(view(), StoveCommand.SetValue("temp_water_set", BigDecimal("60.5"))))
    }

    @Test fun readOnlyAndUnknownRegisters() {
        assertEquals(CommandRejected.Reason.NOT_WRITABLE, rejected(view(), StoveCommand.SetValue("temp_water_get", BigDecimal(1))))
        assertEquals(CommandRejected.Reason.NOT_SUPPORTED, rejected(view(), StoveCommand.SetValue("made_up_set", BigDecimal(1))))
        assertEquals(CommandRejected.Reason.NOT_SUPPORTED, rejected(view(), StoveCommand.SetValue("status_managed_get", BigDecimal(85))))
    }

    @Test fun expertRegistersNeedConfirmation() {
        assertEquals(Protection.EXPERT, RegisterProtection.classify(map["vent_front_set"]!!))
        assertEquals(CommandRejected.Reason.EXPERT_REQUIRED, rejected(view(), StoveCommand.SetValue("vent_front_set", BigDecimal(2))))
        val w = CommandPlanner.plan(view(), StoveCommand.SetValue("vent_front_set", BigDecimal(2), expertConfirmed = true))
        assertEquals(2L, w.single().raw)
    }

    @Test fun clockUsesRawLimits() {
        val writes = CommandPlanner.plan(view(), StoveCommand.SetClock(LocalDateTime.of(2026, 12, 1, 23, 5)))
        assertEquals(listOf(0x23L), writes.map { it.raw })
        // set_min of clock_hour_set is 1 in this map → hour 0 is refused
        assertEquals(CommandRejected.Reason.OUT_OF_RANGE, rejected(view(), StoveCommand.SetClock(LocalDateTime.of(2026, 12, 1, 0, 5))))
    }

    @Test fun clockSyncRefusedWhenAClockRegisterIsNotWritable() {
        val readOnlyHour = RegisterMap((map.registers + ("clock_hour_set" to map["clock_hour_set"]!!.copy(readonly = true))).values)
        val view = StoveView(StoveReading(readOnlyHour, emptyMap(), Instant.EPOCH))
        val command = StoveCommand.SetClock(LocalDateTime.of(2026, 12, 1, 23, 5))
        assertEquals(CommandRejected.Reason.NOT_WRITABLE, rejected(view, command))
    }

    @Test fun confirmation() {
        assertEquals(true, CommandPlanner.isConfirmed(StoveCommand.TurnOn, view(33 to 4L)))
        assertEquals(false, CommandPlanner.isConfirmed(StoveCommand.TurnOn, view(33 to 0L)))
        assertEquals(true, CommandPlanner.isConfirmed(StoveCommand.TurnOff, view(33 to 0L)))
        assertEquals(true, CommandPlanner.isConfirmed(StoveCommand.SetValue("power_set", BigDecimal(4)), view(32895 to 4L)))
        assertEquals(false, CommandPlanner.isConfirmed(StoveCommand.SetValue("power_set", BigDecimal(4)), view(32895 to 3L)))
    }

    private val hourDef = map["clock_hour_set"]!!
    private val minuteDef = hourDef.copy(key = "clock_minute_set", offset = 33018, setMin = BigDecimal.ZERO, setMax = BigDecimal(59))
    private val clockMap = RegisterMap((map.registers + (minuteDef.key to minuteDef)).values)

    /** Is a clock sync to [hour]:[minute] confirmed by a reading with these raw (BCD) words? */
    private fun clockConfirmed(hour: Int, minute: Int, vararg raw: Pair<Int, Long>, map: RegisterMap = clockMap) = CommandPlanner.isConfirmed(
        StoveCommand.SetClock(LocalDateTime.of(2026, 12, 1, hour, minute)),
        StoveView(StoveReading(map, raw.toMap(), Instant.EPOCH)),
    )

    @Test fun clockSyncIsNotConfirmedWhenOnlyTheHourMatches() {
        assertEquals(false, clockConfirmed(14, 30, 33017 to 0x14, 33018 to 0x10))
        assertEquals(false, clockConfirmed(14, 30, 33017 to 0x14, 33018 to 0x50))
    }

    @Test fun clockSyncIsConfirmedUpToTwoMinutesLater() {
        assertEquals(false, clockConfirmed(14, 30, 33017 to 0x14, 33018 to 0x29))
        assertEquals(true, clockConfirmed(14, 30, 33017 to 0x14, 33018 to 0x30))
        assertEquals(true, clockConfirmed(14, 30, 33017 to 0x14, 33018 to 0x32))
        assertEquals(false, clockConfirmed(14, 30, 33017 to 0x14, 33018 to 0x33))
    }

    @Test fun clockSyncIsConfirmedAcrossMidnight() {
        assertEquals(true, clockConfirmed(23, 59, 33017 to 0x00, 33018 to 0x00))
        assertEquals(false, clockConfirmed(23, 59, 33017 to 0x00, 33018 to 0x02))
    }

    @Test fun clockSyncIsNotConfirmedWhenAValueIsMissing() {
        assertEquals(false, clockConfirmed(14, 30, 33018 to 0x30))
        assertEquals(false, clockConfirmed(14, 30, 33017 to 0x14))
        assertEquals(false, clockConfirmed(14, 30, map = map))
    }

    @Test fun clockSyncWithOnlyAnHourRegisterIsConfirmedByTheHour() {
        assertEquals(true, clockConfirmed(14, 30, 33017 to 0x14, map = map))
        assertEquals(true, clockConfirmed(14, 59, 33017 to 0x15, map = map))
        assertEquals(false, clockConfirmed(14, 30, 33017 to 0x15, map = map))
    }

    @Test fun setValuesInOneRequest() {
        val writes = CommandPlanner.plan(
            view(),
            StoveCommand.SetValues(listOf(StoveCommand.SetValue("temp_water_set", BigDecimal(70)), StoveCommand.SetValue("power_set", BigDecimal(2)))),
        )
        assertEquals(listOf(32896, 32895), writes.map { it.offset })
        // one invalid value rejects the whole command
        assertEquals(
            CommandRejected.Reason.OUT_OF_RANGE,
            rejected(
                view(),
                StoveCommand.SetValues(listOf(StoveCommand.SetValue("temp_water_set", BigDecimal(70)), StoveCommand.SetValue("power_set", BigDecimal(9)))),
            ),
        )
        assertEquals(
            CommandRejected.Reason.INVALID,
            rejected(
                view(),
                StoveCommand.SetValues(listOf(StoveCommand.SetValue("power_set", BigDecimal(1)), StoveCommand.SetValue("power_set", BigDecimal(2)))),
            ),
        )
    }
}
