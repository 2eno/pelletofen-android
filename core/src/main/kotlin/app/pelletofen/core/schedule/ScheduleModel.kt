package app.pelletofen.core.schedule

import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class ActionType { POWER, WATER_SETPOINT, POWER_LEVEL, ROOM_SETPOINT, MODE }

/** What an entry does. Values are display values of the register (°C, level). */
@Serializable
sealed interface ScheduleAction {
    val type: ActionType

    /** Actions with the same group key replace each other (catch-up keeps only the latest). */
    val groupKey: String get() = type.name

    /** False if the stored number text of a setpoint/level/mode action cannot be parsed (corrupt row). */
    val isValid: Boolean get() = when (this) {
        is Power -> true
        is WaterSetpoint -> decimal != null
        is PowerLevel -> decimal != null
        is RoomSetpoint -> decimal != null
        is SetMode -> decimal != null
    }

    @Serializable
    @SerialName("power")
    data class Power(val on: Boolean) : ScheduleAction {
        override val type get() = ActionType.POWER
    }

    @Serializable
    @SerialName("water")
    data class WaterSetpoint(val value: String) : ScheduleAction {
        constructor(value: BigDecimal) : this(value.stripTrailingZeros().toPlainString())

        override val type get() = ActionType.WATER_SETPOINT
        val decimal: BigDecimal? get() = value.toBigDecimalOrNull()
    }

    @Serializable
    @SerialName("level")
    data class PowerLevel(val value: String) : ScheduleAction {
        constructor(value: BigDecimal) : this(value.stripTrailingZeros().toPlainString())

        override val type get() = ActionType.POWER_LEVEL
        val decimal: BigDecimal? get() = value.toBigDecimalOrNull()
    }

    @Serializable
    @SerialName("room")
    data class RoomSetpoint(val value: String) : ScheduleAction {
        constructor(value: BigDecimal) : this(value.stripTrailingZeros().toPlainString())

        override val type get() = ActionType.ROOM_SETPOINT
        val decimal: BigDecimal? get() = value.toBigDecimalOrNull()
    }

    /**
     * Sets an operating mode register of the register map (e.g. eco_stop_set) to an enumerated value.
     * [expert] is true when the register is expert-only and the user confirmed it when saving.
     */
    @Serializable
    @SerialName("mode")
    data class SetMode(val key: String, val value: String, val expert: Boolean = false) : ScheduleAction {
        constructor(key: String, value: BigDecimal, expert: Boolean) : this(key, value.stripTrailingZeros().toPlainString(), expert)

        override val type get() = ActionType.MODE
        override val groupKey: String get() = "MODE:$key"
        val decimal: BigDecimal? get() = value.toBigDecimalOrNull()
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun encode(actions: List<ScheduleAction>): String = json.encodeToString(actions)

        fun decode(text: String): List<ScheduleAction> = runCatching { json.decodeFromString<List<ScheduleAction>>(text) }.getOrDefault(emptyList())
    }
}

data class Profile(val id: Long, val name: String, val active: Boolean)

data class ScheduleEntry(
    val id: Long,
    val profileId: Long,
    val days: Set<DayOfWeek>,
    val time: LocalTime,
    val actions: List<ScheduleAction>,
    val enabled: Boolean = true,
) {
    /** Stable key of this entry's execution on [date] (local date and time, no time zone). */
    fun occurrenceKey(date: LocalDate): String = "$id@${date}T$time"

    companion object {
        fun daysFromMask(mask: Int): Set<DayOfWeek> = DayOfWeek.entries.filter { mask and (1 shl (it.value - 1)) != 0 }.toSet()

        fun maskOf(days: Set<DayOfWeek>): Int = days.fold(0) { acc, d -> acc or (1 shl (d.value - 1)) }
    }
}

enum class ExceptionKind {
    /** No schedule actions on that day (for one profile or all). */
    SKIP,

    /** Use the entries of another profile/weekday instead (e.g. holiday → Sunday of "Wochenende"). */
    REPLACE,
}

data class DayException(
    val id: Long,
    val date: LocalDate,
    val kind: ExceptionKind,
    val profileId: Long? = null,
    val replaceProfileId: Long? = null,
    val replaceDay: DayOfWeek? = null,
    val note: String? = null,
)

/** All schedule data of one stove. */
data class ScheduleSet(
    val profiles: List<Profile>,
    val entries: List<ScheduleEntry>,
    val exceptions: List<DayException> = emptyList(),
)

/** One planned execution of an entry. The key is stable and unique (also across DST changes). */
data class Occurrence(
    val entry: ScheduleEntry,
    val profile: Profile,
    val date: LocalDate,
    val instant: Instant,
) {
    val key: String get() = entry.occurrenceKey(date)
}
