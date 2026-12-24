package app.pelletofen.core.schedule

import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Computes when schedule entries are due. Local times are converted with the time zone rules:
 * a time that does not exist (spring forward gap) is moved forward by the gap, a time that
 * exists twice (fall back) is executed once, at the first (summer time) occurrence.
 */
object ScheduleCalculator {
    /**
     * Entries that apply on [date], considering active profiles and day exceptions. Entries without
     * actions (unreadable stored actions) are left out unless [includeEmpty] is set.
     */
    fun entriesFor(date: LocalDate, set: ScheduleSet, includeEmpty: Boolean = false): List<Pair<Profile, ScheduleEntry>> {
        val exceptions = set.exceptions.filter { it.date == date }
        if (exceptions.any { it.kind == ExceptionKind.SKIP && it.profileId == null }) return emptyList()
        val replace = exceptions.firstOrNull { it.kind == ExceptionKind.REPLACE }
        if (replace != null) {
            val profile = set.profiles.firstOrNull { it.id == replace.replaceProfileId } ?: return emptyList()
            val day = replace.replaceDay ?: date.dayOfWeek
            return entriesOf(profile, day, set, includeEmpty)
        }
        val skipped = exceptions.filter { it.kind == ExceptionKind.SKIP }.mapNotNull { it.profileId }.toSet()
        return set.profiles.filter { it.active && it.id !in skipped }.flatMap { entriesOf(it, date.dayOfWeek, set, includeEmpty) }
    }

    private fun entriesOf(profile: Profile, day: DayOfWeek, set: ScheduleSet, includeEmpty: Boolean) = set.entries
        .filter { it.profileId == profile.id && it.enabled && day in it.days && (includeEmpty || it.actions.isNotEmpty()) }
        .map { profile to it }

    fun instantOf(date: LocalDate, entry: ScheduleEntry, zone: ZoneId): Instant = ZonedDateTime.of(date, entry.time, zone).toInstant()

    /** Occurrences with `from < instant ≤ to`, sorted by time. */
    fun occurrences(set: ScheduleSet, from: Instant, to: Instant, zone: ZoneId, includeEmpty: Boolean = false): List<Occurrence> {
        if (!to.isAfter(from)) return emptyList()
        val first = from.atZone(zone).toLocalDate().minusDays(1)
        val last = to.atZone(zone).toLocalDate().plusDays(1)
        val result = ArrayList<Occurrence>()
        var date = first
        while (!date.isAfter(last)) {
            for ((profile, entry) in entriesFor(date, set, includeEmpty)) {
                val instant = instantOf(date, entry, zone)
                if (instant.isAfter(from) && !instant.isAfter(to)) result += Occurrence(entry, profile, date, instant)
            }
            date = date.plusDays(1)
        }
        return result.sortedWith(compareBy({ it.instant }, { it.entry.id }))
    }

    /** The next occurrence after [after], searching up to [horizonDays] days ahead. */
    fun next(set: ScheduleSet, after: Instant, zone: ZoneId, horizonDays: Long = 400, includeEmpty: Boolean = false): Occurrence? {
        var date = after.atZone(zone).toLocalDate().minusDays(1)
        val end = date.plusDays(horizonDays)
        while (!date.isAfter(end)) {
            val found = entriesFor(date, set, includeEmpty)
                .map { (p, e) -> Occurrence(e, p, date, instantOf(date, e, zone)) }
                .filter { it.instant.isAfter(after) }
                .minWithOrNull(compareBy({ it.instant }, { it.entry.id }))
            if (found != null) return found
            date = date.plusDays(1)
        }
        return null
    }
}

/** What to do with due occurrences (on time or missed while the phone was off or offline). */
data class CatchUpPlan(val run: List<PlannedRun>, val missed: List<Occurrence>, val superseded: List<Occurrence>)

data class PlannedRun(val occurrence: Occurrence, val actions: List<ScheduleAction>, val late: Boolean)

object CatchUpPlanner {
    /** Delays up to this are normal alarm jitter and count as on time. */
    val ON_TIME: Duration = Duration.ofMinutes(2)

    /**
     * Occurrences older than [window] are reported as missed. Of the remaining ones, only the
     * latest action of each type is executed (an ON followed by an OFF while the phone was off
     * results in OFF only); older actions of the same type are superseded. An occurrence without
     * actions is passed on to be reported as a failure.
     */
    fun plan(due: List<Occurrence>, now: Instant, window: Duration): CatchUpPlan {
        val sorted = due.sortedWith(compareBy({ it.instant }, { it.entry.id }))
        val (missed, recent) = sorted.partition { Duration.between(it.instant, now) > window }
        val latest = HashMap<String, Occurrence>()
        recent.forEach { o -> o.entry.actions.forEach { latest[it.groupKey] = o } }
        val run = ArrayList<PlannedRun>()
        val superseded = ArrayList<Occurrence>()
        recent.forEach { o ->
            val actions = o.entry.actions.filter { latest[it.groupKey] === o }
            if (actions.isEmpty() && o.entry.actions.isNotEmpty()) {
                superseded += o
            } else {
                run += PlannedRun(o, actions, late = Duration.between(o.instant, now) > ON_TIME)
            }
        }
        return CatchUpPlan(run, missed, superseded)
    }
}
