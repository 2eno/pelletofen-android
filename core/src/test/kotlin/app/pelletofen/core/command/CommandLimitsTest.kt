package app.pelletofen.core.command

import app.pelletofen.core.register.EncodedValue
import app.pelletofen.core.register.RegisterDef
import app.pelletofen.core.register.RegisterMap
import app.pelletofen.core.register.StoveReading
import app.pelletofen.core.stove.StoveView
import java.math.BigDecimal
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import org.junit.Test

/** Write limits (set_min, set_max, step), writability and on/off permission of [CommandPlanner]. */
class CommandLimitsTest {
    private val onOff = RegisterDef(
        key = "status_managed_get",
        offset = 10,
        setMin = BigDecimal.ZERO,
        setMax = BigDecimal(255),
        encVal = listOf(EncodedValue("ENG", BigDecimal(85), "ON"), EncodedValue("ENG", BigDecimal(170), "OFF")),
    )
    private val onEnable = RegisterDef(key = "status_managed_on_enable", offset = 11, type = "ENABLE", enableVal = listOf(BigDecimal.ONE))
    private val offEnable = RegisterDef(key = "status_managed_off_enable", offset = 12, type = "ENABLE", enableVal = listOf(BigDecimal.ONE))

    // 10..30 in steps of 2 → 10, 12, ..., 30
    private val target = RegisterDef(
        key = "temp_water_set",
        offset = 20,
        setMin = BigDecimal(10),
        setMax = BigDecimal(30),
        step = BigDecimal(2),
    )
    private val halfStep = RegisterDef(
        key = "temp_air_set",
        offset = 21,
        setMin = BigDecimal("10.5"),
        setMax = BigDecimal("20.5"),
        step = BigDecimal("0.5"),
        formulaInverse = "#*2",
        formula = "#/2",
    )
    private val noStep = RegisterDef(key = "power_set", offset = 22, setMin = BigDecimal(1), setMax = BigDecimal(5))
    private val noLimits = RegisterDef(key = "vent_front_set", offset = 23)
    private val readonlySet = RegisterDef(key = "temp_gas_set", offset = 24, setMin = BigDecimal.ONE, setMax = BigDecimal.TEN, readonly = true)
    private val getOnly = RegisterDef(key = "temp_water_get", offset = 25, setMin = BigDecimal.ONE, setMax = BigDecimal.TEN)
    private val enableAsSet = RegisterDef(key = "x_set", offset = 26, type = "ENABLE", setMin = BigDecimal.ONE, setMax = BigDecimal.TEN)
    private val expertReg = RegisterDef(key = "vent_rear_set", offset = 27, setMin = BigDecimal.ONE, setMax = BigDecimal.TEN)

    private val all = listOf(onOff, onEnable, offEnable, target, halfStep, noStep, noLimits, readonlySet, getOnly, enableAsSet, expertReg)

    private fun view(defs: List<RegisterDef> = all, vararg raw: Pair<Int, Long>) = StoveView(StoveReading(RegisterMap(defs), raw.toMap(), Instant.EPOCH))

    private fun reason(view: StoveView, command: StoveCommand) = assertFailsWith<CommandRejected> { CommandPlanner.plan(view, command) }.reason

    private fun set(key: String, value: String, expert: Boolean = false) = StoveCommand.SetValue(key, BigDecimal(value), expert)

    // ---- set_min / set_max / step ----

    @Test fun valueBelowMinimumIsRejected() {
        assertEquals(CommandRejected.Reason.OUT_OF_RANGE, reason(view(), set("temp_water_set", "8")))
        assertEquals(CommandRejected.Reason.OUT_OF_RANGE, reason(view(), set("power_set", "0")))
        assertEquals(CommandRejected.Reason.OUT_OF_RANGE, reason(view(), set("power_set", "-1")))
    }

    @Test fun valueAboveMaximumIsRejected() {
        assertEquals(CommandRejected.Reason.OUT_OF_RANGE, reason(view(), set("temp_water_set", "32")))
        assertEquals(CommandRejected.Reason.OUT_OF_RANGE, reason(view(), set("power_set", "6")))
    }

    @Test fun boundsThemselvesAreAllowed() {
        assertEquals(10L, CommandPlanner.plan(view(), set("temp_water_set", "10")).single().raw)
        assertEquals(30L, CommandPlanner.plan(view(), set("temp_water_set", "30")).single().raw)
        assertEquals(1L, CommandPlanner.plan(view(), set("power_set", "1")).single().raw)
        assertEquals(5L, CommandPlanner.plan(view(), set("power_set", "5")).single().raw)
        assertEquals(21L, CommandPlanner.plan(view(), set("temp_air_set", "10.5")).single().raw)
        assertEquals(41L, CommandPlanner.plan(view(), set("temp_air_set", "20.5")).single().raw)
    }

    @Test fun valueOffTheStepGridIsRejected() {
        assertEquals(CommandRejected.Reason.INVALID_STEP, reason(view(), set("temp_water_set", "11")))
        assertEquals(CommandRejected.Reason.INVALID_STEP, reason(view(), set("temp_water_set", "10.5")))
        assertEquals(CommandRejected.Reason.INVALID_STEP, reason(view(), set("temp_water_set", "29.9")))
        assertEquals(CommandRejected.Reason.INVALID_STEP, reason(view(), set("temp_air_set", "11.2")))
    }

    @Test fun valuesOnTheStepGridAreAllowed() {
        assertEquals(listOf(12L, 20L, 28L), listOf("12", "20", "28").map { CommandPlanner.plan(view(), set("temp_water_set", it)).single().raw })
        assertEquals(23L, CommandPlanner.plan(view(), set("temp_air_set", "11.5")).single().raw)
    }

    @Test fun stepGridStartsAtSetMinNotAtZero() {
        // 10.5 + n * 0.5 is also a multiple of 0.5, but a base of 10.5 with step 2 would differ:
        val shifted = target.copy(key = "temp_h2o_set", offset = 30, setMin = BigDecimal(11), setMax = BigDecimal(31))
        val v = view(all + shifted)
        assertEquals(13L, CommandPlanner.plan(v, set("temp_h2o_set", "13")).single().raw)
        assertEquals(CommandRejected.Reason.INVALID_STEP, reason(v, set("temp_h2o_set", "12")))
    }

    @Test fun withoutStepAnyValueInRangeIsAccepted() {
        assertEquals(3L, CommandPlanner.plan(view(), set("power_set", "3")).single().raw)
    }

    @Test fun stepIsCheckedBeforeRange() {
        // documents the order: off-grid and out-of-range → step error comes first, still never written
        assertEquals(CommandRejected.Reason.INVALID_STEP, reason(view(), set("temp_water_set", "101")))
    }

    // ---- writability ----

    @Test fun registerWithoutLimitsIsNotWritableEvenWithExpertConfirmation() {
        assertEquals(CommandRejected.Reason.NOT_WRITABLE, reason(view(), set("vent_front_set", "1", expert = true)))
    }

    @Test fun readonlyFlagGetSuffixAndEnableTypeAreNotWritable() {
        assertEquals(CommandRejected.Reason.NOT_WRITABLE, reason(view(), set("temp_gas_set", "5", expert = true)))
        assertEquals(CommandRejected.Reason.NOT_WRITABLE, reason(view(), set("temp_water_get", "5", expert = true)))
        assertEquals(CommandRejected.Reason.NOT_WRITABLE, reason(view(), set("x_set", "5", expert = true)))
        assertEquals(CommandRejected.Reason.NOT_WRITABLE, reason(view(), set("status_managed_on_enable", "1", expert = true)))
    }

    @Test fun unknownRegisterIsNotSupported() {
        assertEquals(CommandRejected.Reason.NOT_SUPPORTED, reason(view(), set("does_not_exist_set", "1", expert = true)))
    }

    @Test fun onOffRegisterCannotBeWrittenAsValue() {
        assertEquals(CommandRejected.Reason.NOT_SUPPORTED, reason(view(), set("status_managed_get", "85", expert = true)))
    }

    @Test fun expertRegisterNeedsConfirmationAndStillObeysLimits() {
        assertEquals(CommandRejected.Reason.EXPERT_REQUIRED, reason(view(), set("vent_rear_set", "5")))
        assertEquals(CommandRejected.Reason.OUT_OF_RANGE, reason(view(), set("vent_rear_set", "11", expert = true)))
        assertEquals(5L, CommandPlanner.plan(view(), set("vent_rear_set", "5", expert = true)).single().raw)
    }

    @Test fun oneInvalidValueRejectsAllValues() {
        val cmd = StoveCommand.SetValues(listOf(set("temp_water_set", "20"), set("temp_water_set", "21").copy(key = "power_set", value = BigDecimal(9))))
        assertEquals(CommandRejected.Reason.OUT_OF_RANGE, reason(view(), cmd))
        assertEquals(CommandRejected.Reason.INVALID, reason(view(), StoveCommand.SetValues(emptyList())))
        assertEquals(CommandRejected.Reason.INVALID, reason(view(), StoveCommand.SetValues(listOf(set("power_set", "2"), set("POWER_SET", "3")))))
    }

    // ---- on/off permission ----

    private val enabled = arrayOf(11 to 1L, 12 to 1L)

    @Test fun turnOnOnlyWhenOnEnableRegisterAllows() {
        assertEquals(85L, CommandPlanner.plan(view(all, 11 to 1L), StoveCommand.TurnOn).single().raw)
        assertEquals(CommandRejected.Reason.NOT_ALLOWED_IN_STATE, reason(view(all, 11 to 0L), StoveCommand.TurnOn))
        // 2 is not in enable_val [1]
        assertEquals(CommandRejected.Reason.NOT_ALLOWED_IN_STATE, reason(view(all, 11 to 2L), StoveCommand.TurnOn))
    }

    @Test fun turnOffOnlyWhenOffEnableRegisterAllows() {
        assertEquals(170L, CommandPlanner.plan(view(all, 12 to 1L), StoveCommand.TurnOff).single().raw)
        assertEquals(CommandRejected.Reason.NOT_ALLOWED_IN_STATE, reason(view(all, 12 to 0L), StoveCommand.TurnOff))
    }

    @Test fun unreadEnableRegisterBlocksOnOff() {
        // enable register not in the reading (read error) → treated as not allowed
        assertEquals(CommandRejected.Reason.NOT_ALLOWED_IN_STATE, reason(view(), StoveCommand.TurnOn))
        assertEquals(CommandRejected.Reason.NOT_ALLOWED_IN_STATE, reason(view(), StoveCommand.TurnOff))
    }

    @Test fun onEnableDoesNotAllowTurnOffAndViceVersa() {
        assertEquals(CommandRejected.Reason.NOT_ALLOWED_IN_STATE, reason(view(all, 11 to 1L, 12 to 0L), StoveCommand.TurnOff))
        assertEquals(CommandRejected.Reason.NOT_ALLOWED_IN_STATE, reason(view(all, 11 to 0L, 12 to 1L), StoveCommand.TurnOn))
    }

    @Test fun stoveWithoutOnOffRegisterRejectsOnOffInsteadOfCrashing() {
        // the planner dereferences the on/off register after the check; enable registers alone must not suffice
        val without = all - onOff
        val v = view(without, *enabled)
        assertEquals(CommandRejected.Reason.NOT_SUPPORTED, reason(v, StoveCommand.TurnOn))
        assertEquals(CommandRejected.Reason.NOT_SUPPORTED, reason(v, StoveCommand.TurnOff))
    }

    @Test fun missingEnableRegistersFallBackToState() {
        // without enable registers and without a status register the state is unknown → no switching
        val bare = listOf(onOff)
        assertEquals(CommandRejected.Reason.NOT_ALLOWED_IN_STATE, reason(view(bare), StoveCommand.TurnOn))
        assertEquals(CommandRejected.Reason.NOT_ALLOWED_IN_STATE, reason(view(bare), StoveCommand.TurnOff))
    }

    @Test fun onOffWithoutValueTextIsNotOfferedAndNeverWritten() {
        val noText = onOff.copy(encVal = emptyList())
        val v = view(listOf(noText, onEnable, offEnable), *enabled)
        assertFalse(v.canTurnOn)
        assertFalse(v.canTurnOff)
        assertEquals(CommandRejected.Reason.NOT_SUPPORTED, reason(v, StoveCommand.TurnOn))
        assertEquals(CommandRejected.Reason.NOT_SUPPORTED, reason(v, StoveCommand.TurnOff))
    }

    @Test fun missingValueTextBlocksOnlyThatDirection() {
        val onOnly = onOff.copy(encVal = listOf(EncodedValue("ENG", BigDecimal(85), "ON")))
        val v = view(listOf(onOnly, onEnable, offEnable), *enabled)
        assertEquals(85L, CommandPlanner.plan(v, StoveCommand.TurnOn).single().raw)
        assertEquals(CommandRejected.Reason.NOT_SUPPORTED, reason(v, StoveCommand.TurnOff))
    }
}
