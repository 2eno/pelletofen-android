package app.pelletofen.core.schedule

import app.pelletofen.core.formula.toPlainNumber
import app.pelletofen.core.register.RegisterDef
import app.pelletofen.core.register.RegisterMap
import app.pelletofen.core.register.StoveReading
import app.pelletofen.core.stove.StoveKeys
import app.pelletofen.core.stove.StoveView
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalTime

/** Registers the schedule actions write to, resolved from the register map. */
data class ScheduleTargets(
    val water: RegisterDef?,
    val room: RegisterDef?,
    val power: RegisterDef?,
    val onOff: Boolean,
    /** Operating mode registers of this stove that schedules may set (enumerated values). */
    val modes: List<RegisterDef> = emptyList(),
) {
    fun target(type: ActionType): RegisterDef? = when (type) {
        ActionType.WATER_SETPOINT -> water
        ActionType.ROOM_SETPOINT -> room
        ActionType.POWER_LEVEL -> power
        ActionType.POWER, ActionType.MODE -> null
    }

    /** Register written by [action] (null for on/off). */
    fun target(action: ScheduleAction): RegisterDef? = when (action) {
        is ScheduleAction.SetMode -> modes.firstOrNull { it.key == action.key }
        else -> target(action.type)
    }

    companion object {
        /** Like the dashboard: the enabled register with a value if a reading exists, else the first existing variant. */
        fun resolve(map: RegisterMap, reading: StoveReading?): ScheduleTargets {
            val view = reading?.let { StoveView(it) }
            fun first(variants: List<String>) = variants.firstNotNullOfOrNull { v ->
                map["temp_${v}_set"]?.takeIf { reading == null || reading.isEnabled(it.key) }
            }
            return ScheduleTargets(
                water = view?.waterSetpoint?.def ?: first(StoveKeys.WATER_VARIANTS),
                room = view?.roomSetpoint?.def ?: first(StoveKeys.AIR_VARIANTS),
                power = (view?.powerKey ?: StoveKeys.POWER_SET.takeIf { it in map })?.let { map[it] },
                onOff = StoveKeys.STATUS_MANAGED in map,
                modes = MODE_KEYS.mapNotNull { map[it] }
                    .filter { it.isWritable && it.setMin != null && it.setMax != null && it.encVal.isNotEmpty() }
                    .filter { reading == null || reading.isEnabled(it.key) },
            )
        }

        /**
         * Known operating mode registers (enumerated, e.g. ECO STOP on/off). Only these are offered,
         * and only if the stove's register map contains them. They are expert registers: a schedule
         * may set them only after confirmation in expert view.
         */
        val MODE_KEYS = listOf(
            "eco_stop_set",
            "standby_set",
            "sleep_mode_set",
            "fun_auto_set",
            "power_auto_set",
            "natural_mode_manual_set",
            "multifire_modality_set",
            "therm_ext_set",
        )
    }
}

sealed interface ScheduleIssue {
    data object NoDays : ScheduleIssue

    data object NoActions : ScheduleIssue

    data class NotSupported(val type: ActionType) : ScheduleIssue

    data class OutOfRange(val type: ActionType, val value: BigDecimal, val min: BigDecimal, val max: BigDecimal) : ScheduleIssue

    /** The stored number text of an action is not a number. */
    data class InvalidValue(val type: ActionType) : ScheduleIssue

    data class InvalidStep(val type: ActionType, val value: BigDecimal, val step: BigDecimal) : ScheduleIssue
}

/** Checks an entry against set_min/set_max/step of the register map before it is saved. */
object ScheduleValidator {
    fun validate(entry: ScheduleEntry, targets: ScheduleTargets): List<ScheduleIssue> {
        val issues = ArrayList<ScheduleIssue>()
        if (entry.days.isEmpty()) issues += ScheduleIssue.NoDays
        if (entry.actions.isEmpty()) issues += ScheduleIssue.NoActions
        entry.actions.forEach { action ->
            val parsed = when (action) {
                is ScheduleAction.Power -> {
                    if (!targets.onOff) issues += ScheduleIssue.NotSupported(action.type)
                    return@forEach
                }
                is ScheduleAction.WaterSetpoint -> action.decimal
                is ScheduleAction.RoomSetpoint -> action.decimal
                is ScheduleAction.PowerLevel -> action.decimal
                is ScheduleAction.SetMode -> action.decimal
            }
            if (parsed == null) {
                issues += ScheduleIssue.InvalidValue(action.type)
                return@forEach
            }
            val value: BigDecimal = parsed
            val def = targets.target(action)
            if (action is ScheduleAction.SetMode && def != null && def.options("ENG").keys.none { it.compareTo(value) == 0 }) {
                issues += ScheduleIssue.NotSupported(action.type)
                return@forEach
            }
            val min = def?.setMin
            val max = def?.setMax
            if (def == null || min == null || max == null) {
                issues += ScheduleIssue.NotSupported(action.type)
                return@forEach
            }
            if (value < min || value > max) {
                issues += ScheduleIssue.OutOfRange(action.type, value, min, max)
                return@forEach
            }
            val step = def.step
            if (step != null && (value - min).remainder(step).signum() != 0) issues += ScheduleIssue.InvalidStep(action.type, value, step)
        }
        return issues
    }
}

/** Two or more entries of active profiles at (nearly) the same time on the same weekday. */
data class ScheduleConflict(val day: DayOfWeek, val time: LocalTime, val entries: List<Pair<Profile, ScheduleEntry>>, val sameMinute: Boolean)

object ConflictDetector {
    /** Entries closer than this are reported too (writes are executed one after the other). */
    val NEAR: Duration = Duration.ofMinutes(3)

    fun detect(set: ScheduleSet): List<ScheduleConflict> {
        val active = set.profiles.filter { it.active }.associateBy { it.id }
        val entries = set.entries.filter { it.enabled && it.profileId in active }
        val result = ArrayList<ScheduleConflict>()
        DayOfWeek.entries.forEach { day ->
            val onDay = entries.filter { day in it.days }.sortedBy { it.time }
            var i = 0
            while (i < onDay.size) {
                var j = i + 1
                while (j < onDay.size && Duration.between(onDay[i].time, onDay[j].time) < NEAR) j++
                if (j - i > 1) {
                    val group = onDay.subList(i, j)
                    val same = group.map { it.time }.distinct().size < group.size
                    result += ScheduleConflict(day, group.first().time, group.map { active.getValue(it.profileId) to it }, same)
                }
                i = j
            }
        }
        return result
    }

    /** Conflicts involving [entry] if it were saved into [set]. */
    fun conflictsFor(entry: ScheduleEntry, set: ScheduleSet): List<ScheduleConflict> {
        val merged = set.copy(entries = set.entries.filter { it.id != entry.id || entry.id == 0L } + entry)
        return detect(merged).filter { c -> c.entries.any { it.second === entry } }
    }

    /** Most schedule writes of EEPROM registers on one weekday (each occurrence = one command). */
    fun eepromCommandsPerDay(set: ScheduleSet, targets: ScheduleTargets): Int {
        val active = set.profiles.filter { it.active }.map { it.id }.toSet()
        return DayOfWeek.entries.maxOf { day ->
            set.entries.count { e ->
                e.enabled &&
                    e.profileId in active &&
                    day in e.days &&
                    e.actions.any { a -> targets.target(a)?.isEeprom == true }
            }
        }
    }
}

/** Export of schedules as rule templates, for operation without the phone. */
object RuleExport {
    private val dayNames = mapOf(
        DayOfWeek.MONDAY to "mon",
        DayOfWeek.TUESDAY to "tue",
        DayOfWeek.WEDNESDAY to "wed",
        DayOfWeek.THURSDAY to "thu",
        DayOfWeek.FRIDAY to "fri",
        DayOfWeek.SATURDAY to "sat",
        DayOfWeek.SUNDAY to "sun",
    )

    /** Home Assistant automations for the "Micronova Agua IOT" integration (entity ids are placeholders). */
    fun homeAssistantYaml(set: ScheduleSet, stoveEntity: String = "climate.pelletofen", waterEntity: String = "climate.pelletofen_water"): String =
        buildString {
            appendLine("# Generated by the Pelletofen app. Adjust the entity ids to your installation.")
            appendLine("# Only active profiles; day exceptions are not exported.")
            val active = set.profiles.filter { it.active }.associateBy { it.id }
            set.entries.filter { it.enabled && it.profileId in active }.sortedBy { it.time }.forEach { e ->
                val profile = active.getValue(e.profileId)
                appendLine("- alias: \"Pelletofen ${profile.name} ${e.time}\"")
                appendLine("  trigger:")
                appendLine("    - platform: time")
                appendLine("      at: \"${e.time}:00\"")
                appendLine("  condition:")
                appendLine("    - condition: time")
                appendLine("      weekday: [${DayOfWeek.entries.filter { it in e.days }.joinToString(", ") { dayNames.getValue(it) }}]")
                appendLine("  action:")
                e.actions.sortedBy { if (it is ScheduleAction.Power) 1 else 0 }.forEach { a ->
                    when (a) {
                        is ScheduleAction.Power -> {
                            appendLine("    - service: climate.${if (a.on) "turn_on" else "turn_off"}")
                            appendLine("      target: { entity_id: $stoveEntity }")
                        }
                        is ScheduleAction.WaterSetpoint -> {
                            appendLine("    - service: climate.set_temperature")
                            appendLine("      target: { entity_id: $waterEntity }")
                            appendLine("      data: { temperature: ${a.value} }")
                        }
                        is ScheduleAction.RoomSetpoint -> {
                            appendLine("    - service: climate.set_temperature")
                            appendLine("      target: { entity_id: $stoveEntity }")
                            appendLine("      data: { temperature: ${a.value} }")
                        }
                        is ScheduleAction.PowerLevel -> {
                            appendLine("    - service: climate.set_fan_mode")
                            appendLine("      target: { entity_id: $stoveEntity }")
                            appendLine("      data: { fan_mode: \"${a.value}\" }")
                        }
                        is ScheduleAction.SetMode -> appendLine("    # ${a.key} = ${a.value}: set manually (no standard Home Assistant service)")
                    }
                }
            }
        }

    /** Plain text, e.g. to create rules by hand (Hubitat Rule Machine with the driver commands). */
    fun text(set: ScheduleSet, labels: (ScheduleAction) -> String): String = buildString {
        set.profiles.forEach { p ->
            appendLine("${p.name}${if (p.active) "" else " (inactive)"}")
            set.entries.filter { it.profileId == p.id }.sortedBy { it.time }.forEach { e ->
                val days = DayOfWeek.entries.filter { it in e.days }.joinToString(",") { dayNames.getValue(it) }
                appendLine("  ${e.time}  $days  ${e.actions.joinToString("; ") { labels(it) }}${if (e.enabled) "" else "  (disabled)"}")
            }
        }
        if (set.exceptions.isNotEmpty()) {
            appendLine("Exceptions")
            set.exceptions.sortedBy { it.date }.forEach { x ->
                appendLine("  ${x.date}  ${x.kind}${x.replaceDay?.let { " → $it" } ?: ""}${x.note?.let { "  $it" } ?: ""}")
            }
        }
    }

    /** Hubitat driver commands (2eno/stufeapelletitalia-hubitat) per action. */
    fun hubitatLabel(a: ScheduleAction): String = when (a) {
        is ScheduleAction.Power -> if (a.on) "on()" else "off()"
        is ScheduleAction.WaterSetpoint -> "setWaterSetpoint(${a.value})"
        is ScheduleAction.RoomSetpoint -> "setHeatingSetpoint(${a.value})"
        is ScheduleAction.PowerLevel -> "setPowerLevel(${BigDecimal(a.value).toPlainNumber()})"
        is ScheduleAction.SetMode -> "setRegister(\"${a.key}\", \"${a.value}\")"
    }
}
