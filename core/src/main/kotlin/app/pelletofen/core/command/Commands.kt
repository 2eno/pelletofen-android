package app.pelletofen.core.command

import app.pelletofen.core.register.RegisterDef
import app.pelletofen.core.register.ValueCodec
import app.pelletofen.core.register.WriteRejection
import app.pelletofen.core.safety.Protection
import app.pelletofen.core.safety.RegisterProtection
import app.pelletofen.core.stove.StoveKeys
import app.pelletofen.core.stove.StoveState
import app.pelletofen.core.stove.StoveView
import java.math.BigDecimal
import java.time.LocalDateTime

/** One register write as sent to the cloud (parallel lists Items/Masks/Values). */
data class RegisterWrite(
    val key: String,
    val offset: Int,
    val mask: Long,
    val raw: Long,
    val value: BigDecimal,
    val eeprom: Boolean,
)

sealed interface StoveCommand {
    data object TurnOn : StoveCommand

    data object TurnOff : StoveCommand

    /** Writes [value] (display value) to [key]. EXPERT registers need [expertConfirmed]. */
    data class SetValue(val key: String, val value: BigDecimal, val expertConfirmed: Boolean = false) : StoveCommand

    /** Several values in one write request (one EEPROM command instead of several). */
    data class SetValues(val values: List<SetValue>) : StoveCommand

    /** Sets the stove clock (clock_*, calendar_* registers present in the map). */
    data class SetClock(val dateTime: LocalDateTime) : StoveCommand
}

class CommandRejected(val reason: Reason, message: String, cause: Throwable? = null) : Exception(message, cause) {
    enum class Reason {
        NOT_SUPPORTED,
        NOT_ALLOWED_IN_STATE,
        ALARM_ACTIVE,
        NOT_WRITABLE,
        EXPERT_REQUIRED,
        OUT_OF_RANGE,
        INVALID_STEP,
        INVALID,
    }
}

/**
 * Turns commands into register writes. This is the single gate for all writes: only registers
 * of the map, only writable ones, only values within set_min..set_max, on/off only when the
 * register map allows it in the current state.
 */
object CommandPlanner {
    fun plan(view: StoveView, command: StoveCommand): List<RegisterWrite> = when (command) {
        StoveCommand.TurnOn -> {
            requireOnOff(view)
            val value = view.onValue ?: throw noValue("ON")
            if (view.alarmActive) throw CommandRejected(CommandRejected.Reason.ALARM_ACTIVE, "alarm active")
            if (!view.canTurnOn) throw CommandRejected(CommandRejected.Reason.NOT_ALLOWED_IN_STATE, "switching on not allowed now")
            listOf(write(view.reading.map[StoveKeys.STATUS_MANAGED]!!, value, limitRaw = false))
        }
        StoveCommand.TurnOff -> {
            requireOnOff(view)
            val value = view.offValue ?: throw noValue("OFF")
            if (!view.canTurnOff) throw CommandRejected(CommandRejected.Reason.NOT_ALLOWED_IN_STATE, "switching off not allowed now")
            listOf(write(view.reading.map[StoveKeys.STATUS_MANAGED]!!, value, limitRaw = false))
        }
        is StoveCommand.SetValue -> {
            val def = view.reading.map[command.key]
                ?: throw CommandRejected(CommandRejected.Reason.NOT_SUPPORTED, "register ${command.key} does not exist")
            when (RegisterProtection.classify(def)) {
                Protection.READ_ONLY -> throw CommandRejected(CommandRejected.Reason.NOT_WRITABLE, "${def.key} is read-only")
                Protection.EXPERT -> if (!command.expertConfirmed) {
                    throw CommandRejected(CommandRejected.Reason.EXPERT_REQUIRED, "${def.key} needs expert confirmation")
                }
                Protection.SAFE -> Unit
            }
            if (def.key == StoveKeys.STATUS_MANAGED) {
                throw CommandRejected(CommandRejected.Reason.NOT_SUPPORTED, "use TurnOn/TurnOff")
            }
            checkStep(def, command.value)
            listOf(write(def, command.value, limitRaw = false))
        }
        is StoveCommand.SetValues -> {
            if (command.values.isEmpty()) throw CommandRejected(CommandRejected.Reason.INVALID, "nothing to write")
            if (command.values.map { it.key.lowercase() }.distinct().size != command.values.size) {
                throw CommandRejected(CommandRejected.Reason.INVALID, "register written twice")
            }
            command.values.flatMap { plan(view, it) }
        }
        is StoveCommand.SetClock -> {
            val dt = command.dateTime
            val values = linkedMapOf(
                "clock_hour_set" to dt.hour,
                "clock_minute_set" to dt.minute,
                "calendar_day_set" to dt.dayOfMonth,
                "calendar_month_set" to dt.monthValue,
                "calendar_year_set" to dt.year,
                StoveKeys.CLOCK_WEEKDAY to dt.dayOfWeek.value,
            )
            val present = values.mapNotNull { (key, v) -> view.reading.map[key]?.let { def -> def to v } }
            // Checked before encoding so that the clock is never half-set.
            present.firstOrNull { (def, _) -> !def.isWritable }?.let { (def, _) ->
                throw CommandRejected(CommandRejected.Reason.NOT_WRITABLE, "${def.key} is read-only")
            }
            val writes = present.map { (def, v) -> write(def, BigDecimal(v), limitRaw = def.key != StoveKeys.CLOCK_WEEKDAY) }
            if (writes.isEmpty()) throw CommandRejected(CommandRejected.Reason.NOT_SUPPORTED, "stove has no clock registers")
            writes
        }
    }

    /** Values the next reading must show for the command to count as confirmed. */
    fun isConfirmed(command: StoveCommand, view: StoveView): Boolean = when (command) {
        StoveCommand.TurnOn -> view.state in setOf(StoveState.STARTING, StoveState.HEATING, StoveState.IDLE)
        StoveCommand.TurnOff -> view.state in setOf(StoveState.SHUTTING_DOWN, StoveState.OFF)
        is StoveCommand.SetValue -> view.reading.value(command.key)?.compareTo(command.value) == 0
        is StoveCommand.SetValues -> command.values.all { isConfirmed(it, view) }
        is StoveCommand.SetClock -> {
            val hour = view.reading.value("clock_hour_set")
            hour == null || hour.toInt() == command.dateTime.hour || hour.toInt() == command.dateTime.plusMinutes(2).hour
        }
    }

    private fun requireOnOff(view: StoveView) {
        if (!view.hasOnOff) throw CommandRejected(CommandRejected.Reason.NOT_SUPPORTED, "stove has no on/off register")
    }

    private fun noValue(text: String) = CommandRejected(CommandRejected.Reason.NOT_SUPPORTED, "register map defines no $text value")

    private fun checkStep(def: RegisterDef, value: BigDecimal) {
        val step = def.step ?: return
        val base = def.setMin ?: BigDecimal.ZERO
        if ((value - base).remainder(step).signum() != 0) {
            throw CommandRejected(
                CommandRejected.Reason.INVALID_STEP,
                "${value.toPlainString()} is not a multiple of step ${step.toPlainString()}",
            )
        }
    }

    private fun write(def: RegisterDef, value: BigDecimal, limitRaw: Boolean): RegisterWrite {
        val raw = try {
            ValueCodec.encode(def, value, limitValueRaw = limitRaw)
        } catch (e: WriteRejection.OutOfRange) {
            throw CommandRejected(CommandRejected.Reason.OUT_OF_RANGE, e.message ?: "out of range", e)
        } catch (e: WriteRejection) {
            throw CommandRejected(CommandRejected.Reason.INVALID, e.message ?: "invalid", e)
        }
        return RegisterWrite(def.key, def.offset, def.mask, raw, value, def.isEeprom)
    }
}
