package app.pelletofen.core.schedule

import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalTime

/**
 * Schedule preset "Effizient", derived from the owner's history (water stove, no buffer tank):
 *
 * - At night the heat demand is below the stove's lowest output: it burns 30–80 minutes,
 *   overshoots the water setpoint by ~15 K, goes to stand-by and ignites again ~40 minutes later
 *   (4–5 ignitions per night). Switching off at night replaces these by one start in the morning.
 * - Both AL6 alarms followed hours at level 1–2 with a cold house, the water not rising above
 *   ~40 °C and the flue gas falling to 60–100 °C. The preset warms up with a higher level first
 *   and only then goes back to the normal level.
 *
 * Only on/off and the power level are scheduled, within set_min..set_max of the register map;
 * the water setpoint stays as it is. Times and levels can be changed in the editor afterwards.
 */
object EfficiencyPreset {
    data class Settings(
        val morningOn: LocalTime = LocalTime.of(5, 30),
        val warmupLevel: BigDecimal = BigDecimal(3),
        val dayAt: LocalTime = LocalTime.of(9, 0),
        val dayLevel: BigDecimal = BigDecimal(2),
        val nightOff: LocalTime = LocalTime.of(22, 30),
    )

    /** Entries for [profileId]; empty if the stove can neither switch on/off nor set a level. */
    fun entries(profileId: Long, targets: ScheduleTargets, settings: Settings = Settings()): List<ScheduleEntry> {
        val power = targets.power
        fun level(v: BigDecimal): ScheduleAction.PowerLevel? {
            val min = power?.setMin ?: return null
            val max = power.setMax ?: return null
            return ScheduleAction.PowerLevel(v.coerceIn(min, max))
        }
        val all = DayOfWeek.entries.toSet()
        fun entry(time: LocalTime, vararg actions: ScheduleAction?) =
            actions.filterNotNull().takeIf { it.isNotEmpty() }?.let { ScheduleEntry(0, profileId, all, time, it) }
        val onOff = targets.onOff
        return listOfNotNull(
            entry(settings.morningOn, level(settings.warmupLevel), ScheduleAction.Power(true).takeIf { onOff }),
            entry(settings.dayAt, level(settings.dayLevel)),
            entry(settings.nightOff, ScheduleAction.Power(false).takeIf { onOff }),
        )
    }
}
