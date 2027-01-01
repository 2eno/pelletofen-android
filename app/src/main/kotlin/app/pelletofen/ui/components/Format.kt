package app.pelletofen.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import app.pelletofen.R
import app.pelletofen.core.backend.StoveException
import app.pelletofen.core.command.CommandRejected
import app.pelletofen.core.formula.toPlainNumber
import app.pelletofen.core.register.RegisterDef
import app.pelletofen.core.stove.StoveKeys
import app.pelletofen.core.stove.StoveState
import app.pelletofen.data.settings.TemperatureUnit
import app.pelletofen.ui.theme.LocalStatusColors
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Converts and formats register values for display. Registers always hold °C. */
object Units {
    fun toDisplay(celsius: BigDecimal, unit: TemperatureUnit): BigDecimal = when (unit) {
        TemperatureUnit.CELSIUS -> celsius
        TemperatureUnit.FAHRENHEIT -> (celsius * BigDecimal(9)).divide(BigDecimal(5), 4, RoundingMode.HALF_UP) + BigDecimal(32)
    }

    fun fromDisplay(value: BigDecimal, unit: TemperatureUnit): BigDecimal = when (unit) {
        TemperatureUnit.CELSIUS -> value
        TemperatureUnit.FAHRENHEIT -> ((value - BigDecimal(32)) * BigDecimal(5)).divide(BigDecimal(9), 4, RoundingMode.HALF_UP)
    }

    fun symbol(unit: TemperatureUnit) = if (unit == TemperatureUnit.CELSIUS) "°C" else "°F"

    fun temperature(celsius: BigDecimal?, unit: TemperatureUnit): String {
        if (celsius == null) return "–"
        val v = toDisplay(celsius, unit).setScale(1, RoundingMode.HALF_UP).toPlainNumber()
        return "$v ${symbol(unit)}"
    }

    /** Room setpoint in °C; the stove's special value 40.5 °C is shown as "H2O" like on the stove display. */
    fun roomSetpoint(celsius: BigDecimal?, unit: TemperatureUnit): String =
        if (celsius != null && celsius.compareTo(StoveKeys.H2O_ROOM_SETPOINT) == 0) H2O else temperature(celsius, unit)

    const val H2O = "H2O"

    /**
     * Value as the stove shows it: clear text from `enc_val` if the map has one for this value
     * (e.g. "t-E"), "H2O" for the room setpoint 40.5, otherwise the number with unit. Temperature
     * registers are recognised by `is_temperature` (maps often have only "{0}" as format string).
     */
    fun value(def: RegisterDef?, value: BigDecimal?, unit: TemperatureUnit, lang: String = RegisterDef.FALLBACK_LANGUAGE): String {
        if (value == null) return "–"
        def?.describe(value, lang)?.let { return it }
        if (def != null && StoveKeys.isRoomSetpoint(def.key)) return roomSetpoint(value, unit)
        if (def != null && (def.isTemperature || def.unit?.contains("°") == true)) return temperature(value, unit)
        val text = value.setScale(2, RoundingMode.HALF_UP).toPlainNumber()
        return def?.unit?.let { "$text $it" } ?: text
    }
}

object Times {
    private val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
    private val dateTime = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)

    fun time(instant: Instant, zone: ZoneId = ZoneId.systemDefault()): String = time.format(instant.atZone(zone))

    fun dateTime(instant: Instant, zone: ZoneId = ZoneId.systemDefault()): String = dateTime.format(instant.atZone(zone))
}

@Composable
fun relativeTime(instant: Instant, now: Instant): String {
    val d = Duration.between(instant, now)
    return when {
        d.seconds < 60 -> stringResource(R.string.time_just_now)
        d.toMinutes() < 60 -> stringResource(R.string.time_minutes_ago, d.toMinutes())
        d.toHours() < 24 -> stringResource(R.string.time_hours_ago, d.toHours())
        else -> Times.dateTime(instant)
    }
}

@Composable
fun stateColors(state: StoveState): Pair<Color, Color> {
    val c = LocalStatusColors.current
    return when (state) {
        StoveState.OFF, StoveState.UNKNOWN -> c.off
        StoveState.STARTING -> c.starting
        StoveState.HEATING -> c.heating
        StoveState.IDLE -> c.idle
        StoveState.SHUTTING_DOWN -> c.shuttingDown
        StoveState.ALARM -> c.alarm
    }
}

@Composable
fun stateLabel(state: StoveState): String = stringResource(
    when (state) {
        StoveState.OFF -> R.string.stove_state_off
        StoveState.STARTING -> R.string.stove_state_starting
        StoveState.HEATING -> R.string.stove_state_heating
        StoveState.IDLE -> R.string.stove_state_idle
        StoveState.SHUTTING_DOWN -> R.string.stove_state_shutting_down
        StoveState.ALARM -> R.string.stove_state_alarm
        StoveState.UNKNOWN -> R.string.stove_state_unknown
    },
)

/** User-facing text for errors of the backend and the command gate. */
@Composable
fun errorText(error: Throwable): String = when (error) {
    is StoveException.Network -> stringResource(R.string.error_network) + " (" + (error.cause?.javaClass?.simpleName ?: "?") + ")"
    is StoveException.InvalidCredentials -> stringResource(R.string.error_credentials)
    is StoveException.NotLoggedIn -> stringResource(R.string.error_not_logged_in)
    is StoveException.Http -> stringResource(R.string.error_http, error.code) + (error.serverMessage?.let { " $it" } ?: "")
    is StoveException.StoveNotResponding -> stringResource(R.string.error_stove_not_responding, error.seconds)
    is StoveException.WriteNotConfirmed -> stringResource(R.string.error_write_not_confirmed)
    is StoveException.WriteAuthRejected -> stringResource(R.string.error_write_auth_rejected)
    is StoveException.Protocol -> stringResource(R.string.error_protocol, error.message ?: "")
    is CommandRejected -> when (error.reason) {
        CommandRejected.Reason.ALARM_ACTIVE -> stringResource(R.string.reject_alarm)
        CommandRejected.Reason.NOT_ALLOWED_IN_STATE -> stringResource(R.string.reject_state)
        CommandRejected.Reason.EEPROM_LIMIT -> stringResource(R.string.reject_eeprom_limit)
        CommandRejected.Reason.OUT_OF_RANGE -> stringResource(R.string.reject_range)
        CommandRejected.Reason.INVALID_STEP -> stringResource(R.string.reject_step)
        CommandRejected.Reason.EXPERT_REQUIRED -> stringResource(R.string.reject_expert)
        CommandRejected.Reason.NOT_WRITABLE -> stringResource(R.string.reject_read_only)
        CommandRejected.Reason.NOT_SUPPORTED -> stringResource(R.string.reject_not_supported)
        CommandRejected.Reason.INVALID -> stringResource(R.string.reject_invalid, error.message ?: "")
    }
    else -> error.message ?: error.javaClass.simpleName
}
