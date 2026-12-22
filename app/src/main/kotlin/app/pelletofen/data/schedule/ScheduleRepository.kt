package app.pelletofen.data.schedule

import app.pelletofen.core.schedule.DayException
import app.pelletofen.core.schedule.ExceptionKind
import app.pelletofen.core.schedule.Profile
import app.pelletofen.core.schedule.ScheduleAction
import app.pelletofen.core.schedule.ScheduleEntry
import app.pelletofen.core.schedule.ScheduleSet
import app.pelletofen.data.db.AppDatabase
import app.pelletofen.data.db.ProfileEntity
import app.pelletofen.data.db.ScheduleEntryEntity
import app.pelletofen.data.db.ScheduleExceptionEntity
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/** Schedules of the stoves (profiles, entries, day exceptions) in Room. */
@Singleton
class ScheduleRepository @Inject constructor(private val db: AppDatabase) {
    private val dao get() = db.schedules()

    fun observe(deviceKey: String): Flow<ScheduleSet> = combine(
        dao.observeProfiles(deviceKey),
        dao.observeEntries(deviceKey),
        dao.observeExceptions(deviceKey),
    ) { p, e, x -> ScheduleSet(p.map { it.toModel() }, e.mapNotNull { it.toModelOrNull() }, x.mapNotNull { it.toModelOrNull() }) }

    suspend fun load(deviceKey: String): ScheduleSet = ScheduleSet(
        dao.profiles(deviceKey).map { it.toModel() },
        dao.entries(deviceKey).mapNotNull { it.toModelOrNull() },
        dao.exceptions(deviceKey).mapNotNull { it.toModelOrNull() },
    )

    /** Devices that have at least one profile. */
    suspend fun deviceKeys(): Set<String> = dao.allProfiles().map { it.deviceKey }.toSet()

    suspend fun addProfile(deviceKey: String, name: String, active: Boolean = true): Long {
        val index = dao.profiles(deviceKey).size
        return dao.insertProfile(ProfileEntity(deviceKey = deviceKey, name = name.trim(), active = active, sortIndex = index))
    }

    suspend fun updateProfile(id: Long, name: String? = null, active: Boolean? = null) {
        val p = dao.profile(id) ?: return
        dao.updateProfile(p.copy(name = name?.trim() ?: p.name, active = active ?: p.active))
    }

    suspend fun copyProfile(id: Long, newName: String): Long? = dao.profile(id)?.let { dao.copyProfile(it, newName.trim()) }

    suspend fun deleteProfile(id: Long) = dao.deleteProfile(id)

    suspend fun profile(id: Long): ProfileEntity? = dao.profile(id)

    suspend fun entry(id: Long): ScheduleEntry? = dao.entry(id)?.toModelOrNull()

    suspend fun saveEntry(entry: ScheduleEntry): Long {
        val entity = ScheduleEntryEntity(
            id = entry.id,
            profileId = entry.profileId,
            daysMask = ScheduleEntry.maskOf(entry.days),
            minuteOfDay = entry.time.hour * 60 + entry.time.minute,
            actionsJson = ScheduleAction.encode(entry.actions),
            enabled = entry.enabled,
        )
        return if (entry.id == 0L) dao.insertEntry(entity) else entity.id.also { dao.updateEntry(entity) }
    }

    suspend fun setEntryEnabled(id: Long, enabled: Boolean) {
        dao.entry(id)?.let { dao.updateEntry(it.copy(enabled = enabled)) }
    }

    suspend fun deleteEntry(id: Long) = dao.deleteEntry(id)

    suspend fun addException(deviceKey: String, exception: DayException): Long = dao.insertException(
        ScheduleExceptionEntity(
            deviceKey = deviceKey,
            epochDay = exception.date.toEpochDay(),
            profileId = exception.profileId,
            kind = exception.kind.name,
            replaceProfileId = exception.replaceProfileId,
            replaceDayOfWeek = exception.replaceDay?.value,
            note = exception.note,
        ),
    )

    suspend fun deleteException(id: Long) = dao.deleteException(id)

    /** "Heute überspringen": toggles a skip-all exception for [today]. Returns true if today is now skipped. */
    suspend fun toggleSkipDay(deviceKey: String, today: LocalDate): Boolean {
        val existing = dao.exceptions(deviceKey).filter { it.epochDay == today.toEpochDay() && it.kind == ExceptionKind.SKIP.name && it.profileId == null }
        if (existing.isNotEmpty()) {
            existing.forEach { dao.deleteException(it.id) }
            return false
        }
        addException(deviceKey, DayException(0, today, ExceptionKind.SKIP))
        return true
    }

    /** Removes exceptions older than [before]. */
    suspend fun cleanUp(before: LocalDate) = dao.deleteExceptionsBefore(before.toEpochDay())
}

fun ProfileEntity.toModel() = Profile(id, name, active)

/** Corrupt entry rows (out-of-range values) yield null instead of throwing, so one bad row cannot hide all schedules. */
fun ScheduleEntryEntity.toModelOrNull(): ScheduleEntry? = runCatching { toModel() }.getOrNull()

/**
 * Fail-safe: an unreadable exception must never let the normal schedule fire on a day the user overrode.
 * If only its details are corrupt, it becomes a skip-all for its date; if even the date is unreadable, it can match no day.
 */
fun ScheduleExceptionEntity.toModelOrNull(): DayException? = runCatching { toModel() }.getOrNull()
    ?: runCatching { DayException(id, LocalDate.ofEpochDay(epochDay), ExceptionKind.SKIP, note = note) }.getOrNull()

fun ScheduleEntryEntity.toModel() = ScheduleEntry(
    id = id,
    profileId = profileId,
    days = ScheduleEntry.daysFromMask(daysMask),
    time = LocalTime.of(minuteOfDay / 60, minuteOfDay % 60),
    actions = ScheduleAction.decode(actionsJson),
    enabled = enabled,
)

fun ScheduleExceptionEntity.toModel() = DayException(
    id = id,
    date = LocalDate.ofEpochDay(epochDay),
    kind = runCatching { ExceptionKind.valueOf(kind) }.getOrDefault(ExceptionKind.SKIP),
    profileId = profileId,
    replaceProfileId = replaceProfileId,
    replaceDay = replaceDayOfWeek?.let { DayOfWeek.of(it) },
    note = note,
)
