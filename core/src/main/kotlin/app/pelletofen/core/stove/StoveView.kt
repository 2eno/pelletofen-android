package app.pelletofen.core.stove

import app.pelletofen.core.register.RegisterDef
import app.pelletofen.core.register.StoveReading
import java.math.BigDecimal

/** Well-known register keys. Always checked against the real register map. */
object StoveKeys {
    const val STATUS = "status_get"
    const val STATUS_MANAGED = "status_managed_get"
    const val ON_ENABLE = "status_managed_on_enable"
    const val OFF_ENABLE = "status_managed_off_enable"
    const val ALARMS = "alarms_get"
    const val POWER_SET = "power_set"
    const val POWER_WOOD_SET = "power_wood_set"
    const val REAL_POWER = "real_power_get"
    const val REAL_POWER_WOOD = "real_power_wood_get"
    const val PELLET_RESERVE = "ris_pellet_ris_get"
    val FLUE_GAS = listOf("temp_gas_flue_get", "temp_probe_k_get")
    val AIR_VARIANTS = listOf("air", "air2", "air3", "air_palm")
    val WATER_VARIANTS = listOf("water", "water_boiler", "water_puffer", "h2o", "h2o_mandata")
    val CLOCK = listOf("clock_hour_set", "clock_minute_set", "calendar_day_set", "calendar_month_set", "calendar_year_set")
    const val CLOCK_WEEKDAY = "calendar_day_week_set"
    val EXTRA_NUMBERS = listOf(
        "giri_estrattore_get",
        "pascal_get",
        "ore_lavoro_tot_get",
        "ore_lavoro_par_get",
        "ore_service_get",
    )

    /** The stove shows "H2O" instead of a number when the room setpoint is 40.5 °C (as reported by the owner). */
    val H2O_ROOM_SETPOINT: BigDecimal = BigDecimal("40.5")

    fun isRoomSetpoint(key: String) = AIR_VARIANTS.any { key == "temp_${it}_set" }

    /** Fallback on/off values if the map has no clear text for status_managed_get. */
    val ON_FALLBACK: BigDecimal = BigDecimal(85)
    val OFF_FALLBACK: BigDecimal = BigDecimal(170)
}

/** A selectable option of a register (e.g. a power level). */
data class ValueOption(val value: BigDecimal, val label: String)

/** A temperature with the register it comes from. */
data class TemperatureValue(val key: String, val value: BigDecimal?, val def: RegisterDef)

/** Dashboard-oriented interpretation of a reading. */
class StoveView(val reading: StoveReading, private val language: String = RegisterDef.FALLBACK_LANGUAGE) {
    private val map = reading.map

    val statusCode: BigDecimal? = reading.value(StoveKeys.STATUS)
    val statusTextEnglish: String? = reading.description(StoveKeys.STATUS, RegisterDef.FALLBACK_LANGUAGE)
    val statusText: String? = reading.description(StoveKeys.STATUS, language) ?: statusCode?.toPlainString()
    private val statusTextItalian: String? = reading.description(StoveKeys.STATUS, "ITA")
    val state: StoveState =
        if (StoveKeys.STATUS in map) StatusClassifier.classify(statusCode, statusTextEnglish, statusTextItalian) else StoveState.UNKNOWN

    val alarmCode: BigDecimal? = reading.value(StoveKeys.ALARMS)

    /** An alarm is active if the alarm register is enabled and not 0, or the status says ALARM. */
    val alarmActive: Boolean =
        state == StoveState.ALARM ||
            (alarmCode != null && alarmCode.signum() != 0 && reading.isEnabled(StoveKeys.ALARMS))

    val alarmText: String? =
        if (alarmActive) {
            reading.description(StoveKeys.ALARMS, language) ?: alarmCode?.takeIf {
                it.signum() != 0
            }?.toPlainString()
        } else {
            null
        }

    val alarmTextEnglish: String? =
        if (alarmActive) reading.description(StoveKeys.ALARMS, RegisterDef.FALLBACK_LANGUAGE) else null

    val waterTemperature: TemperatureValue? = temperature(StoveKeys.WATER_VARIANTS, "get")
    val waterSetpoint: TemperatureValue? = temperature(StoveKeys.WATER_VARIANTS, "set")
    val roomTemperature: TemperatureValue? = temperature(StoveKeys.AIR_VARIANTS, "get")
    val roomSetpoint: TemperatureValue? = temperature(StoveKeys.AIR_VARIANTS, "set")

    val flueGasTemperature: TemperatureValue? = StoveKeys.FLUE_GAS.firstNotNullOfOrNull { key ->
        val def = map[key] ?: return@firstNotNullOfOrNull null
        reading.value(key)?.let { TemperatureValue(key, it, def) }
    }

    val powerKey: String? = when {
        StoveKeys.POWER_WOOD_SET in map && StoveKeys.REAL_POWER_WOOD in map && reading.isEnabled(StoveKeys.REAL_POWER_WOOD) ->
            StoveKeys.POWER_WOOD_SET
        StoveKeys.POWER_SET in map -> StoveKeys.POWER_SET
        else -> null
    }
    val powerLevel: BigDecimal? = powerKey?.let { reading.value(it) }
    val powerLevelText: String? = powerKey?.let { key -> powerLevel?.let { map[key]?.describe(it, language) ?: it.toPlainString() } }

    /** Power levels within set_min..set_max, named from enc_val. */
    val powerOptions: List<ValueOption> = powerKey?.let { map[it] }?.let { options(it) }.orEmpty()

    val realPower: BigDecimal? = reading.value(StoveKeys.REAL_POWER)

    /** true = reserve reached (pellets low), null = not supported. */
    val pelletReserveLow: Boolean? =
        if (StoveKeys.PELLET_RESERVE in map && reading.isEnabled(StoveKeys.PELLET_RESERVE)) {
            reading.value(StoveKeys.PELLET_RESERVE)?.let { it.signum() != 0 }
        } else {
            null
        }

    val hasOnOff: Boolean = StoveKeys.STATUS_MANAGED in map

    /** The register map decides in which states switching on is allowed (status_managed_on_enable). */
    val canTurnOn: Boolean = hasOnOff &&
        !alarmActive &&
        when (val enable = map[StoveKeys.ON_ENABLE]) {
            null -> state == StoveState.OFF
            else -> reading.isEnableRegisterSatisfied(enable)
        }

    val canTurnOff: Boolean = hasOnOff &&
        when (val enable = map[StoveKeys.OFF_ENABLE]) {
            null -> state.isRunning
            else -> reading.isEnableRegisterSatisfied(enable)
        }

    val onValue: BigDecimal = map[StoveKeys.STATUS_MANAGED]?.valueForText("ON") ?: StoveKeys.ON_FALLBACK
    val offValue: BigDecimal = map[StoveKeys.STATUS_MANAGED]?.valueForText("OFF") ?: StoveKeys.OFF_FALLBACK

    /**
     * Temperature register like the manufacturer app: the first existing, enabled register of the
     * variant list whose value is not 0.
     */
    private fun temperature(variants: List<String>, suffix: String): TemperatureValue? {
        for (variant in variants) {
            val key = "temp_${variant}_$suffix"
            val def = map[key] ?: continue
            if (!reading.isEnabled(key)) continue
            val v = reading.value(key) ?: continue
            if (v.signum() == 0) continue
            return TemperatureValue(key, v, def)
        }
        return null
    }

    fun options(def: RegisterDef): List<ValueOption> = optionsWithoutReading(def, language)

    companion object {
        const val MAX_OPTIONS = 60

        /** Values within set_min..set_max (by step), named from enc_val. */
        fun optionsWithoutReading(def: RegisterDef, language: String): List<ValueOption> {
            val min = def.setMin ?: return emptyList()
            val max = def.setMax ?: return emptyList()
            val step = def.step ?: BigDecimal.ONE
            if (max < min || (max - min).divide(step, 0, java.math.RoundingMode.DOWN) > BigDecimal(MAX_OPTIONS)) return emptyList()
            val names = def.options(language)
            val result = ArrayList<ValueOption>()
            var v = min
            while (v <= max) {
                result += ValueOption(v, names[v.stripTrailingZeros()] ?: v.stripTrailingZeros().toPlainString())
                v += step
            }
            return result
        }
    }
}
