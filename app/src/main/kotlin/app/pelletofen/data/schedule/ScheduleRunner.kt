package app.pelletofen.data.schedule

import android.content.Context
import androidx.room.withTransaction
import app.pelletofen.R
import app.pelletofen.core.backend.StoveException
import app.pelletofen.core.command.CommandRejected
import app.pelletofen.core.command.StoveCommand
import app.pelletofen.core.schedule.CatchUpPlanner
import app.pelletofen.core.schedule.Occurrence
import app.pelletofen.core.schedule.PlannedRun
import app.pelletofen.core.schedule.ScheduleAction
import app.pelletofen.core.schedule.ScheduleCalculator
import app.pelletofen.core.schedule.ScheduleSet
import app.pelletofen.core.schedule.ScheduleTargets
import app.pelletofen.core.stove.StoveState
import app.pelletofen.core.stove.StoveView
import app.pelletofen.data.db.AppDatabase
import app.pelletofen.data.db.ExecutionLogEntity
import app.pelletofen.data.db.ScheduleStateEntity
import app.pelletofen.data.repo.CommandResult
import app.pelletofen.data.repo.CommandSource
import app.pelletofen.data.repo.StoveRepository
import app.pelletofen.data.settings.AppSettings
import app.pelletofen.data.settings.NotificationType
import app.pelletofen.data.settings.SettingsRepository
import app.pelletofen.notify.Notifier
import app.pelletofen.util.DebugLog
import dagger.hilt.android.qualifiers.ApplicationContext
import java.math.BigDecimal
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Result of a schedule occurrence, stored in the execution log. */
enum class ExecResult {
    RUNNING,
    SUCCESS,
    ALREADY_SET,
    PARTIAL,
    FAILED,
    UNCONFIRMED,
    SKIPPED,
    PAUSED_ALARM,
    PAUSED_USER,
    MISSED,
    SUPERSEDED,
    RETRY,
    ;

    val isFinal: Boolean get() = this != RUNNING && this != RETRY
}

data class RunReport(val executed: Int, val retryPending: Boolean)

/**
 * Executes due schedule entries. Every occurrence is logged once (unique key), so an action is
 * never executed twice. Before each action the stove is read: nothing is sent during an alarm,
 * ON only when the stove allows it, and values that are already set are not written again.
 * A failed write is not repeated blindly: the next attempt reads first and only sends what is
 * still missing. A retry drops every action that a later occurrence of the device has taken over
 * or that the user has withdrawn since (entry deleted, disabled or edited, profile off, day skipped).
 * An on/off that the stove or its register map does not allow is skipped for good, so it is notified.
 */
@Singleton
class ScheduleRunner @Inject constructor(
    private val schedules: ScheduleRepository,
    private val stoves: StoveRepository,
    private val settings: SettingsRepository,
    private val db: AppDatabase,
    private val notifier: Notifier,
    private val clock: Clock,
    private val log: DebugLog,
    @ApplicationContext private val context: Context,
) {
    private val mutex = Mutex()

    suspend fun run(): RunReport = mutex.withLock {
        var executed = 0
        var retry = false
        val demo = settings.current().demoMode
        val devices = db.devices().all(demo).associate { it.key to it.name }
        // all devices of the session: the checkpoint is kept even without profiles, so actions of a
        // newly created profile that were missed while the phone was off are logged as missed
        for ((deviceKey, name) in devices) {
            val r = runDevice(deviceKey, name)
            executed += r.executed
            retry = retry || r.retryPending
        }
        RunReport(executed, retry)
    }

    /**
     * Drops everything that is due or waiting for another attempt, without executing or notifying.
     * Called at login: what fell due while logged out must not switch a stove on afterwards.
     */
    suspend fun skipUntilNow() = mutex.withLock {
        val now = clock.millis()
        schedules.deviceKeys().forEach { db.log().saveCheckpoint(ScheduleStateEntity(it, now)) }
        (db.log().withResult(ExecResult.RETRY.name) + db.log().withResult(ExecResult.RUNNING.name)).forEach {
            db.log().update(it.copy(result = ExecResult.SKIPPED.name, executedAt = now, message = "not run: logged out"))
        }
    }

    /**
     * Applies a change of the schedules made by the user. What is planned only since [block], but for a
     * time that has already passed, is logged as skipped, so that no run executes it afterwards.
     * An open attempt that [block] withdraws ends here, so that undoing the change does not revive it.
     * Occurrences that were planned before and are still waiting are left to be caught up.
     *
     * Does not wait for the [mutex], which a run holds during its stove reads. The transaction is enough: a
     * run that sees the changed schedules also sees the log rows, and a logged occurrence is never due.
     */
    suspend fun change(block: suspend () -> Unit) {
        val s = settings.current()
        db.withTransaction {
            val now = clock.instant()
            val devices = db.devices().all(s.demoMode).map { it.key }
            val before = devices.associateWith { key -> plannedSinceCheckpoint(key, now, s).associateBy { it.key } }
            block()
            for (key in devices) {
                withdrawOpenAttempts(key, now)
                plannedSinceCheckpoint(key, now, s).forEach { withdrawPlannedLate(key, before.getValue(key)[it.key], it) }
            }
        }
    }

    /**
     * Switches paused schedules on again. What fell due until now is logged as paused first, exactly as
     * a run during the pause would have done. Does not wait for a run either, see [change].
     */
    suspend fun resume() {
        val s = settings.current()
        if (!s.schedulesPaused) return
        db.withTransaction {
            val now = clock.instant()
            for (key in db.devices().all(s.demoMode).map { it.key }) {
                logPaused(key, plannedSinceCheckpoint(key, now, s), pendingRows(key, now), now)
            }
        }
        settings.update { it.copy(schedulesPaused = false) }
    }

    private suspend fun plannedSinceCheckpoint(deviceKey: String, now: Instant, s: AppSettings): List<Occurrence> {
        val checkpoint = db.log().checkpoint(deviceKey)?.let(Instant::ofEpochMilli) ?: now.minus(catchUpWindow(s))
        return ScheduleCalculator.occurrences(schedules.load(deviceKey), lookback(checkpoint, now), now, clock.zone, includeEmpty = true)
    }

    /**
     * Withdraws the actions of the past occurrence [o] that were not part of it [before] the change.
     * Actions that were already planned and have not been executed yet stay open for the next run.
     */
    private suspend fun withdrawPlannedLate(deviceKey: String, before: Occurrence?, o: Occurrence) {
        val kept = before?.entry?.actions.orEmpty().filter { it in o.entry.actions }
        if (before != null && kept.size == o.entry.actions.size) return
        // both inserts are ignored if the occurrence already has a log row
        if (kept.isEmpty()) {
            logFinal(deviceKey, o, o.entry.actions, ExecResult.SKIPPED, PLANNED_LATE)
        } else {
            // the next run merges it with the other open attempts and due occurrences by time
            insertRow(deviceKey, o, kept, ExecResult.RETRY, null)
        }
    }

    /** Ends open attempts that are no longer planned and drops their actions that are no longer part of the entry. */
    private suspend fun withdrawOpenAttempts(deviceKey: String, now: Instant) {
        val set = schedules.load(deviceKey)
        for (row in pendingRows(deviceKey, now)) {
            val stored = ScheduleAction.decode(row.actions)
            val open = stillPlanned(row, stored, set)
            if (open == null) {
                db.log().update(row.copy(result = ExecResult.SKIPPED.name, executedAt = now.toEpochMilli(), message = NOT_PLANNED))
            } else if (open.size < stored.size) {
                db.log().update(row.copy(actions = ScheduleAction.encode(open)))
            }
        }
    }

    private suspend fun logPaused(deviceKey: String, due: List<Occurrence>, pending: List<ExecutionLogEntity>, now: Instant) {
        due.forEach { logFinal(deviceKey, it, it.entry.actions, ExecResult.PAUSED_USER, null) }
        pending.forEach { db.log().update(it.copy(result = ExecResult.PAUSED_USER.name, executedAt = now.toEpochMilli())) }
    }

    /** RETRY rows, and RUNNING rows of a run that was killed (process death): they are attempted again. */
    private suspend fun pendingRows(deviceKey: String, now: Instant): List<ExecutionLogEntity> {
        val stale = db.log().withResult(deviceKey, ExecResult.RUNNING.name).filter {
            Duration.between(Instant.ofEpochMilli(it.scheduledAt), now) > STALE_RUNNING
        }
        return (db.log().withResult(deviceKey, ExecResult.RETRY.name) + stale).sortedBy { it.slot }
    }

    private fun catchUpWindow(s: AppSettings): Duration = Duration.ofMinutes(s.catchUpMinutes.coerceAtLeast(MIN_WINDOW_MINUTES).toLong())

    private fun lookback(checkpoint: Instant, now: Instant): Instant = maxOf(checkpoint, now.minus(MAX_LOOKBACK))

    private suspend fun runDevice(deviceKey: String, deviceName: String): RunReport {
        val s = settings.current()
        val now = clock.instant()
        val window = catchUpWindow(s)
        // one snapshot: a concurrent [change] must not hide an occurrence that replaces an earlier one
        val (set, retries, due) = db.withTransaction {
            val set = schedules.load(deviceKey)
            val stored = db.log().checkpoint(deviceKey)?.let(Instant::ofEpochMilli)
            val checkpoint = stored ?: now.minus(window)
            // first run: keep the start of its window, so an interrupted run does not move it
            if (stored == null) saveCheckpoint(deviceKey, checkpoint)
            val due = ScheduleCalculator.occurrences(set, lookback(checkpoint, now), now, clock.zone, includeEmpty = true)
                .filter { db.log().byKey(it.key) == null }
            Triple(set, pendingRows(deviceKey, now), due)
        }
        // The checkpoint only advances once every due occurrence has a log row. An interrupted run
        // (cancelled worker, process death) finds the others again; byKey skips the logged ones.
        if (due.isEmpty() && retries.isEmpty()) {
            saveCheckpoint(deviceKey, now)
            return RunReport(0, false)
        }

        if (s.schedulesPaused) {
            logPaused(deviceKey, due, retries, now)
            saveCheckpoint(deviceKey, now)
            return RunReport(0, false)
        }

        // A row without an attempt was only stored by [change]: outside the window it is missed like any other occurrence.
        val (expired, waiting) = openAttempts(retries, set, now).partition { (row, _) ->
            row.result == ExecResult.RETRY.name && row.attempts == 0 && isTooLate(row, now, window)
        }
        expired.forEach { (row, _) -> db.log().update(row.copy(result = ExecResult.MISSED.name, executedAt = now.toEpochMilli())) }
        val plan = CatchUpPlanner.plan(due, now, window)
        plan.missed.forEach { logFinal(deviceKey, it, it.entry.actions, ExecResult.MISSED, null) }
        plan.superseded.forEach { logFinal(deviceKey, it, it.entry.actions, ExecResult.SUPERSEDED, null) }
        notifyMissed(deviceKey, deviceName, plan.missed.map { it.instant to it.profile.name } + expired.map { (row, _) -> row.instant to row.profileName })

        // Waiting rows and due occurrences are one sequence: the later action replaces the earlier one, whichever list it is in.
        val runs = plan.run.mapNotNull { run ->
            val later = waiting.filter { (row, _) -> row.slot > run.occurrence.slot }.flatMap { it.actions }.map { it.groupKey }.toSet()
            val open = run.actions.filter { it.groupKey !in later }
            if (open.isEmpty() && run.actions.isNotEmpty()) {
                logFinal(deviceKey, run.occurrence, run.occurrence.entry.actions, ExecResult.SUPERSEDED, null)
                null
            } else {
                run.copy(actions = open)
            }
        }
        val steps = waiting.map { Step(it.row.slot) { retry(it, runs, now, window) } } +
            runs.map { run -> Step(run.occurrence.slot) { startRow(deviceKey, run)?.let { execute(deviceKey, it, run.actions) } } }

        var executed = 0
        var retryPending = false
        for (step in steps.sortedBy { it.slot }) {
            val r = step.run() ?: continue
            executed++
            retryPending = retryPending || r == ExecResult.RETRY
        }
        saveCheckpoint(deviceKey, now)
        return RunReport(executed, retryPending)
    }

    /** Place of an occurrence in the plan; of two actions of the same kind the one with the later slot counts. */
    private data class Slot(val at: Long, val entryId: Long) : Comparable<Slot> {
        override fun compareTo(other: Slot): Int = compareValuesBy(this, other, { it.at }, { it.entryId })
    }

    private val ExecutionLogEntity.slot get() = Slot(scheduledAt, entryId)
    private val ExecutionLogEntity.instant: Instant get() = Instant.ofEpochMilli(scheduledAt)
    private val Occurrence.slot get() = Slot(instant.toEpochMilli(), entry.id)

    /** An earlier [row] that is attempted again, with those of its actions that are still planned. */
    private data class OpenAttempt(val row: ExecutionLogEntity, val actions: List<ScheduleAction>)

    /** One occurrence to carry out; [run] returns null if nothing was attempted. */
    private class Step(val slot: Slot, val run: suspend () -> ExecResult?)

    private fun isTooLate(row: ExecutionLogEntity, now: Instant, window: Duration) = Duration.between(row.instant, now) > window

    /** The [rows] that are still planned; the others are logged as skipped. */
    private suspend fun openAttempts(rows: List<ExecutionLogEntity>, set: ScheduleSet, now: Instant): List<OpenAttempt> = rows.mapNotNull { row ->
        val actions = stillPlanned(row, ScheduleAction.decode(row.actions), set)
        if (actions == null) {
            db.log().update(row.copy(result = ExecResult.SKIPPED.name, executedAt = now.toEpochMilli(), message = NOT_PLANNED))
            log.i("schedule ${row.occurrenceKey}: ${ExecResult.SKIPPED} $NOT_PLANNED")
        }
        actions?.let { OpenAttempt(row, it) }
    }

    /** Attempts a row again, unless later occurrences have taken over all its actions or it is too late. */
    private suspend fun retry(attempt: OpenAttempt, planned: List<PlannedRun>, now: Instant, window: Duration): ExecResult? {
        val (row, actions) = attempt
        val open = notTakenOver(row, actions, planned)
        if (open.isEmpty() && actions.isNotEmpty()) {
            db.log().update(row.copy(result = ExecResult.SUPERSEDED.name, executedAt = now.toEpochMilli()))
            return null
        }
        if (isTooLate(row, now, window)) {
            db.log().update(row.copy(result = ExecResult.FAILED.name, executedAt = now.toEpochMilli(), message = "too late for another attempt"))
            notifyFailure(row.profileName, row.message)
            return null
        }
        return execute(row.deviceKey, row.copy(actions = ScheduleAction.encode(open)), open)
    }

    /**
     * The [stored] actions of an earlier [row] that the user still wants, or null if the occurrence was
     * withdrawn: entry deleted, disabled or moved, profile inactive, day skipped, or all its actions edited.
     * Compares occurrence keys (local date and time), so a time zone change does not matter. Unreadable
     * stored actions of a planned occurrence give an empty list, which is reported as a failure.
     */
    private fun stillPlanned(row: ExecutionLogEntity, stored: List<ScheduleAction>, set: ScheduleSet): List<ScheduleAction>? {
        val date = runCatching { LocalDate.parse(row.occurrenceKey.substringAfter('@').substringBefore('T')) }.getOrNull() ?: return null
        val entry = ScheduleCalculator.entriesFor(date, set, includeEmpty = true)
            .firstOrNull { (_, entry) -> entry.occurrenceKey(date) == row.occurrenceKey }?.second ?: return null
        return stored.filter { it in entry.actions }.takeIf { it.isNotEmpty() || stored.isEmpty() }
    }

    /**
     * The actions of an earlier [row] that no later occurrence has taken over: neither a logged one
     * (whatever its result, the plan has moved on) nor one that is about to run. An occurrence that was
     * planned only after its time does not count: it never applied.
     */
    private suspend fun notTakenOver(row: ExecutionLogEntity, actions: List<ScheduleAction>, planned: List<PlannedRun>): List<ScheduleAction> {
        val logged = db.log().recent(row.deviceKey)
            .filter { it.slot > row.slot }
            .filter { it.message != PLANNED_LATE }
            .flatMap { ScheduleAction.decode(it.actions) }
        val later = (logged + planned.filter { it.occurrence.slot > row.slot }.flatMap { it.actions }).map { it.groupKey }.toSet()
        return actions.filter { it.groupKey !in later }
    }

    private suspend fun saveCheckpoint(deviceKey: String, at: Instant) = db.log().saveCheckpoint(ScheduleStateEntity(deviceKey, at.toEpochMilli()))

    private suspend fun startRow(deviceKey: String, run: PlannedRun): ExecutionLogEntity? {
        val o = run.occurrence
        val row = ExecutionLogEntity(
            deviceKey = deviceKey,
            occurrenceKey = o.key,
            entryId = o.entry.id,
            profileName = o.profile.name,
            scheduledAt = o.instant.toEpochMilli(),
            executedAt = null,
            actions = ScheduleAction.encode(run.actions),
            result = ExecResult.RUNNING.name,
            message = if (run.late) "late" else null,
        )
        val id = db.log().insert(row)
        return if (id == -1L) null else row.copy(id = id)
    }

    private suspend fun logFinal(deviceKey: String, o: Occurrence, actions: List<ScheduleAction>, result: ExecResult, message: String?) =
        insertRow(deviceKey, o, actions, result, message, executedAt = clock.millis())

    private suspend fun insertRow(
        deviceKey: String,
        o: Occurrence,
        actions: List<ScheduleAction>,
        result: ExecResult,
        message: String?,
        executedAt: Long? = null,
    ) {
        db.log().insert(
            ExecutionLogEntity(
                deviceKey = deviceKey,
                occurrenceKey = o.key,
                entryId = o.entry.id,
                profileName = o.profile.name,
                scheduledAt = o.instant.toEpochMilli(),
                executedAt = executedAt,
                actions = ScheduleAction.encode(actions),
                result = result.name,
                message = message,
            ),
        )
    }

    private suspend fun execute(deviceKey: String, row: ExecutionLogEntity, actions: List<ScheduleAction>): ExecResult {
        val attempts = row.attempts + 1

        // [notice]: text for the notification, if it differs from the (English) log message
        // [powerSkipped]: on/off was not carried out, so even a skipped entry is notified
        suspend fun finish(result: ExecResult, message: String?, notice: String? = message, powerSkipped: Boolean = false): ExecResult {
            val final = if (result == ExecResult.RETRY && attempts >= MAX_ATTEMPTS) ExecResult.FAILED else result
            db.log().update(row.copy(result = final.name, message = message, attempts = attempts, executedAt = clock.millis()))
            log.i("schedule ${row.occurrenceKey}: $final ${message ?: ""}")
            if (final in setOf(ExecResult.FAILED, ExecResult.UNCONFIRMED, ExecResult.PARTIAL, ExecResult.PAUSED_ALARM) ||
                (powerSkipped && final == ExecResult.SKIPPED)
            ) {
                notifyFailure(row.profileName, notice, final == ExecResult.PAUSED_ALARM)
            }
            return final
        }

        // the stored actions could not be decoded: nothing is known about them, so report it
        if (actions.isEmpty()) return finish(ExecResult.FAILED, "stored actions cannot be read")

        // a corrupt stored number: write nothing for this entry, not even its other actions
        if (actions.any { !it.isValid }) return finish(ExecResult.SKIPPED, "invalid stored value, entry skipped")

        val view = try {
            stoves.refresh(deviceKey)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return finish(ExecResult.RETRY, describe(e))
        }
        if (view.alarmActive) return finish(ExecResult.PAUSED_ALARM, view.alarmText ?: view.statusText)

        val targets = ScheduleTargets.resolve(view.reading.map, view.reading)
        val outcomes = ArrayList<ExecResult>()
        val messages = ArrayList<String>()
        var limitMessage: String? = null

        // 1. setpoints (only those that differ) in one write request
        val values = valueCommands(actions, view, targets, outcomes, messages)
        if (values.isNotEmpty()) {
            val command = if (values.size == 1) values.single() else StoveCommand.SetValues(values)
            val executed = stoves.execute(command, CommandSource.SCHEDULE, deviceKey)
            val (result, message) = outcome(executed)
            outcomes += result
            message?.let { messages += it }
            limitMessage = eepromLimitMessage(executed)
        }

        // 2. on/off, only if the current state allows it
        val power = actions.filterIsInstance<ScheduleAction.Power>().firstOrNull()?.let { switchPower(deviceKey, it, view) }
        power?.let { step ->
            outcomes += step.result
            step.message?.let { messages += it }
        }
        val notices = messages.map {
            when (it) {
                limitMessage -> context.getString(R.string.reject_eeprom_limit)
                power?.message -> power?.notice?.let(context::getString) ?: it
                else -> it
            }
        }
        return finish(
            combine(outcomes),
            messages.joinToString("; ").ifBlank { null },
            notices.joinToString("; ").ifBlank { null },
            powerSkipped = power?.notice != null,
        )
    }

    /** Result of the on/off step. [notice]: localized reason if the stove or its map does not allow it. */
    private data class PowerStep(val result: ExecResult, val message: String? = null, val notice: Int? = null)

    private suspend fun switchPower(deviceKey: String, power: ScheduleAction.Power, view: StoveView): PowerStep {
        val current = stoves.lastView(deviceKey) ?: view
        val unsupported = missingValue(current, power.on)
        val notAllowed = if (power.on) R.string.notify_schedule_on_not_allowed else R.string.notify_schedule_off_not_allowed
        val notSupported = if (power.on) R.string.notify_schedule_on_not_supported else R.string.notify_schedule_off_not_supported

        fun skip(message: String, notice: Int) = PowerStep(ExecResult.SKIPPED, message, notice)
        return when {
            current.alarmActive -> PowerStep(ExecResult.PAUSED_ALARM)
            power.on && current.state.isRunning -> PowerStep(ExecResult.ALREADY_SET)
            !power.on && (current.state == StoveState.OFF || current.state == StoveState.SHUTTING_DOWN) -> PowerStep(ExecResult.ALREADY_SET)
            unsupported != null -> skip(unsupported, notSupported)
            power.on && !current.canTurnOn -> skip("on not allowed in state ${current.statusTextEnglish}", notAllowed)
            !power.on && !current.canTurnOff -> skip("off not allowed in state ${current.statusTextEnglish}", notAllowed)
            else -> {
                val executed = stoves.execute(if (power.on) StoveCommand.TurnOn else StoveCommand.TurnOff, CommandSource.SCHEDULE, deviceKey)
                val (result, message) = outcome(executed)
                // the command check can still refuse what the view above allowed
                val notice = when ((executed as? CommandResult.Rejected)?.reason?.reason) {
                    CommandRejected.Reason.NOT_ALLOWED_IN_STATE -> notAllowed
                    CommandRejected.Reason.NOT_SUPPORTED -> notSupported
                    else -> null
                }
                PowerStep(result, message, notice)
            }
        }
    }

    /** Log message if the register map does not name the value for switching on or off, else null. */
    private fun missingValue(view: StoveView, on: Boolean): String? = when {
        on && view.onValue == null -> "on not supported: the register map defines no ON value"
        !on && view.offValue == null -> "off not supported: the register map defines no OFF value"
        else -> null
    }

    /** Setpoints and modes that differ from the stove's current values (one write request). */
    private suspend fun valueCommands(
        actions: List<ScheduleAction>,
        view: StoveView,
        targets: ScheduleTargets,
        outcomes: MutableList<ExecResult>,
        messages: MutableList<String>,
    ): List<StoveCommand.SetValue> {
        val expertMode = settings.current().expertMode
        return actions.mapNotNull { a ->
            val parsed = when (a) {
                is ScheduleAction.WaterSetpoint -> a.decimal
                is ScheduleAction.RoomSetpoint -> a.decimal
                is ScheduleAction.PowerLevel -> a.decimal
                is ScheduleAction.SetMode -> a.decimal
                is ScheduleAction.Power -> return@mapNotNull null
            }
            if (parsed == null) {
                outcomes += ExecResult.SKIPPED
                messages += "${a.groupKey}: invalid value"
                return@mapNotNull null
            }
            val value: BigDecimal = parsed
            val def = targets.target(a)
            if (def == null) {
                outcomes += ExecResult.SKIPPED
                messages += "${a.groupKey} not supported"
                return@mapNotNull null
            }
            // expert registers only while expert view is switched on (it was confirmed when saving)
            val expert = a is ScheduleAction.SetMode && a.expert
            if (expert && !expertMode) {
                outcomes += ExecResult.SKIPPED
                messages += "${def.key}: expert view is off"
                return@mapNotNull null
            }
            if (view.reading.value(def.key)?.compareTo(value) == 0) {
                outcomes += ExecResult.ALREADY_SET
                null
            } else {
                StoveCommand.SetValue(def.key, value, expertConfirmed = expert)
            }
        }
    }

    private fun outcome(result: CommandResult): Pair<ExecResult, String?> = when (result) {
        is CommandResult.Confirmed, CommandResult.Accepted -> ExecResult.SUCCESS to null
        is CommandResult.Unconfirmed -> ExecResult.UNCONFIRMED to "accepted but not confirmed"
        is CommandResult.Rejected -> when (result.reason.reason) {
            CommandRejected.Reason.ALARM_ACTIVE -> ExecResult.PAUSED_ALARM
            CommandRejected.Reason.NOT_ALLOWED_IN_STATE -> ExecResult.SKIPPED
            // the user has to know that the value was not set; FAILED is not attempted again
            CommandRejected.Reason.EEPROM_LIMIT -> ExecResult.FAILED
            else -> ExecResult.FAILED
        } to result.reason.message
        // nothing was confirmed: the next attempt reads first and only sends what is still missing
        is CommandResult.Failed -> ExecResult.RETRY to describe(result.error)
    }

    /** Log message if the EEPROM daily limit blocked the write, else null. */
    private fun eepromLimitMessage(result: CommandResult): String? =
        (result as? CommandResult.Rejected)?.reason?.takeIf { it.reason == CommandRejected.Reason.EEPROM_LIMIT }?.message

    private fun combine(outcomes: List<ExecResult>): ExecResult = when {
        outcomes.isEmpty() -> ExecResult.SKIPPED
        ExecResult.RETRY in outcomes -> ExecResult.RETRY
        ExecResult.PAUSED_ALARM in outcomes -> ExecResult.PAUSED_ALARM
        outcomes.all { it == ExecResult.ALREADY_SET } -> ExecResult.ALREADY_SET
        outcomes.all { it == ExecResult.SUCCESS || it == ExecResult.ALREADY_SET } -> ExecResult.SUCCESS
        ExecResult.UNCONFIRMED in outcomes && outcomes.none { it == ExecResult.FAILED } -> ExecResult.UNCONFIRMED
        outcomes.any { it == ExecResult.SUCCESS || it == ExecResult.ALREADY_SET } -> ExecResult.PARTIAL
        outcomes.all { it == ExecResult.SKIPPED } -> ExecResult.SKIPPED
        else -> ExecResult.FAILED
    }

    private fun describe(e: Throwable): String = when (e) {
        is StoveException -> e.message ?: e.javaClass.simpleName
        else -> e.javaClass.simpleName
    }

    private suspend fun notifyFailure(profile: String, message: String?, alarm: Boolean = false) {
        val title = context.getString(if (alarm) R.string.notify_schedule_paused_title else R.string.notify_schedule_failed_title)
        val text = context.getString(if (alarm) R.string.notify_schedule_paused_text else R.string.notify_schedule_failed_text, profile, message ?: "")
        notifier.notify(NotificationType.SCHEDULE_FAILED, title, text, tag = "schedule", openSchedules = true)
    }

    /** One summary per stove and run; [missed] holds time and profile name. Its own tag keeps it from replacing a failure notification. */
    private suspend fun notifyMissed(deviceKey: String, deviceName: String, missed: List<Pair<Instant, String>>) {
        val (latest, profile) = missed.maxByOrNull { (instant, _) -> instant } ?: return
        val resources = context.resources
        val time = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)
            .withLocale(resources.configuration.locales[0])
            .format(latest.atZone(clock.zone))
        val title = context.getString(R.string.notify_schedule_missed_title, deviceName)
        val text = resources.getQuantityString(R.plurals.notify_schedule_missed_text, missed.size, missed.size, profile, time)
        notifier.notify(NotificationType.SCHEDULE_FAILED, title, text, tag = "schedule_missed/$deviceKey", openSchedules = true)
    }

    /** The view after a schedule run (for tests and the UI). */
    fun lastView(deviceKey: String): StoveView? = stoves.lastView(deviceKey)

    companion object {
        const val MAX_ATTEMPTS = 3
        const val MIN_WINDOW_MINUTES = 5
        private const val NOT_PLANNED = "not run: no longer planned"
        private const val PLANNED_LATE = "not run: planned after its time"
        val MAX_LOOKBACK: Duration = Duration.ofHours(48)
        val STALE_RUNNING: Duration = Duration.ofMinutes(10)
    }
}
