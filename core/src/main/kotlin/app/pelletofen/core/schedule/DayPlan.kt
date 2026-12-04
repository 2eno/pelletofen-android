package app.pelletofen.core.schedule

import java.time.LocalDate
import java.time.LocalTime

/**
 * What the schedules intend for one day, as consecutive blocks ("off", "heating at level 3", …).
 * This is the plan, not what the stove really did: a skipped or failed action, an alarm or a
 * change at the stove are not part of it.
 */
data class DaySegment(
    /** Start of the block, inclusive. */
    val from: LocalTime,
    /** End of the block, exclusive; null means until midnight. */
    val to: LocalTime?,
    /** Planned on (true) / off (false); null if no schedule has said so yet. */
    val on: Boolean?,
    val level: String?,
    val water: String?,
    /** The entry that starts this block; null for the state carried over from the previous days. */
    val entry: ScheduleEntry?,
    val profile: Profile?,
)

object DayPlan {
    /** How many previous days are replayed to find the state at midnight. */
    private const val LOOKBACK_DAYS = 7L

    private data class Planned(val on: Boolean?, val level: String?, val water: String?) {
        fun after(actions: List<ScheduleAction>): Planned = actions.fold(this) { s, a ->
            when (a) {
                is ScheduleAction.Power -> s.copy(on = a.on)
                is ScheduleAction.PowerLevel -> s.copy(level = a.value)
                is ScheduleAction.WaterSetpoint -> s.copy(water = a.value)
                else -> s
            }
        }
    }

    /** Entries of [date] in execution order. */
    fun entries(date: LocalDate, set: ScheduleSet): List<Pair<Profile, ScheduleEntry>> =
        ScheduleCalculator.entriesFor(date, set).sortedWith(compareBy({ it.second.time }, { it.second.id }))

    /** The blocks of [date], from midnight to midnight. Entries at the same time form one boundary. */
    fun segments(date: LocalDate, set: ScheduleSet): List<DaySegment> {
        var state = Planned(null, null, null)
        for (offset in LOOKBACK_DAYS downTo 1) {
            entries(date.minusDays(offset), set).forEach { (_, e) -> state = state.after(e.actions) }
        }
        val result = mutableListOf(DaySegment(LocalTime.MIDNIGHT, null, state.on, state.level, state.water, null, null))
        entries(date, set).groupBy { it.second.time }.forEach { (time, group) ->
            group.forEach { (_, e) -> state = state.after(e.actions) }
            val last = result.last()
            val (profile, entry) = group.first()
            val unchanged = last.on == state.on && last.level == state.level && last.water == state.water
            when {
                time == last.from -> result[result.lastIndex] =
                    last.copy(on = state.on, level = state.level, water = state.water, entry = entry, profile = profile)
                unchanged -> Unit
                else -> {
                    result[result.lastIndex] = last.copy(to = time)
                    result += DaySegment(time, null, state.on, state.level, state.water, entry, profile)
                }
            }
        }
        return result
    }
}
