package app.pelletofen.core.safety

import app.pelletofen.core.register.RegisterDef
import app.pelletofen.core.stove.StoveKeys

/** Protection level of a register. */
enum class Protection {
    /** Clear relation to temperature, power, clock, timer or on/off: writable in normal mode. */
    SAFE,

    /** Writable according to the map, but safety-relevant or unknown: only in expert mode. */
    EXPERT,

    /** Not writable. */
    READ_ONLY,
}

/**
 * Decides which registers may be written in normal mode. Everything that is not clearly a
 * temperature setpoint, power level, clock or the on/off register is EXPERT (the stove timer
 * `chrono_*` too, until its structure is confirmed from the real register list).
 * The list is deliberately an allow list: unknown registers are never SAFE.
 */
object RegisterProtection {
    private val safeTemperatureVariants = setOf(
        "air", "air2", "air3", "air_palm",
        "water", "water_boiler", "water_puffer", "water_san",
        "h2o", "h2o_mandata", "h2o_boiler", "h2o_puffer",
    )
    private val safePower = setOf(StoveKeys.POWER_SET, StoveKeys.POWER_WOOD_SET)
    private val clock = StoveKeys.CLOCK.toSet() + StoveKeys.CLOCK_WEEKDAY

    fun classify(def: RegisterDef): Protection {
        if (def.key == StoveKeys.STATUS_MANAGED) return Protection.SAFE
        if (!def.isWritable) return Protection.READ_ONLY
        if (def.setMin == null || def.setMax == null) return Protection.READ_ONLY
        val key = def.key
        return when {
            key in safePower -> Protection.SAFE
            key in clock -> Protection.SAFE
            // The meaning of the stove's own timer registers (e.g. time encoding of start/stop)
            // differs between register maps and is not confirmed yet: expert only.
            key.startsWith("chrono_") -> Protection.EXPERT
            key.startsWith("temp_") &&
                key.endsWith("_set") &&
                key.removePrefix("temp_").removeSuffix("_set") in safeTemperatureVariants -> Protection.SAFE
            else -> Protection.EXPERT
        }
    }

    fun isClockRegister(key: String) = key in clock
}

/** Groups registers by prefix for the generic settings pages. */
object RegisterGroups {
    const val CLOCK = "clock"
    const val OTHER = "other"

    fun groupOf(key: String): String {
        val prefix = key.substringBefore('_')
        return when {
            prefix == "clock" || prefix == "calendar" -> CLOCK
            prefix == "ris" || prefix == "pellet" -> "pellet"
            key.contains('_') -> prefix
            else -> OTHER
        }
    }

    /** Stable order of well-known groups; others follow alphabetically. */
    val ORDER = listOf("status", "temp", "power", "chrono", CLOCK, "es", "eco", "vent", "fan", "canalization", "pellet", "ore", "alarms")
}
