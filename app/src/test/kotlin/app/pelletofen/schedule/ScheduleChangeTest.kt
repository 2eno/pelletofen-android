package app.pelletofen.schedule

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import app.pelletofen.MutableClock
import app.pelletofen.TestGraph
import app.pelletofen.core.backend.StoveDevice
import app.pelletofen.core.schedule.ScheduleAction
import app.pelletofen.core.schedule.ScheduleEntry
import app.pelletofen.core.stove.StoveState
import app.pelletofen.core.stove.StoveView
import app.pelletofen.data.db.ExecutionLogEntity
import app.pelletofen.data.repo.ReadingListener
import app.pelletofen.data.schedule.ExecResult
import app.pelletofen.ui.schedule.EntryEditorViewModel
import app.pelletofen.ui.schedule.PowerChoice
import app.pelletofen.ui.schedulesViewModel
import app.pelletofen.work.AlarmScheduler
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** The user changes schedules at 18:05, the last run was at 17:55: a time of 18:00 is already past. */
@RunWith(RobolectricTestRunner::class)
class ScheduleChangeTest {
    private val zone = ZoneId.of("Europe/Berlin")

    // Monday
    private val clock = MutableClock(LocalDateTime.parse("2026-11-30T17:55").atZone(zone).toInstant(), zone)
    private lateinit var graph: TestGraph
    private lateinit var deviceKey: String
    private val on = ScheduleAction.Power(true)
    private val off = ScheduleAction.Power(false)
    private val water = ScheduleAction.WaterSetpoint(BigDecimal(72))

    /** Set to hold the next stove read, and with it the run. */
    @Volatile private var holdRead: CompletableDeferred<Unit>? = null
    private val releaseRead = CompletableDeferred<Unit>()
    private val readGate = object : ReadingListener {
        override suspend fun onReading(device: StoveDevice, view: StoveView) {
            val reached = holdRead ?: return
            holdRead = null
            reached.complete(Unit)
            releaseRead.await()
        }
    }

    @Before fun setUp() = runBlocking<Unit> {
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        graph = TestGraph(clock = clock, listeners = setOf(readGate))
        graph.notifier.createChannels()
        graph.session.startDemo()
        withTimeout(10_000) { while (graph.repository.state.devices.isEmpty()) delay(10) }
        deviceKey = graph.repository.state.selectedKey!!
        graph.repository.refresh(deviceKey)
        graph.settings.update { it.copy(catchUpMinutes = 30) }
        // sets the checkpoint
        graph.runner.run()
    }

    @After fun tearDown() = graph.close()

    private fun at(time: String) {
        clock.now = LocalDateTime.parse("2026-11-30T$time").atZone(zone).toInstant()
    }

    private suspend fun addEntry(time: String, vararg actions: ScheduleAction, active: Boolean = true): ScheduleEntry {
        val profile = graph.schedules.addProfile(deviceKey, "Werktag", active)
        val id = graph.schedules.saveEntry(ScheduleEntry(0, profile, DayOfWeek.entries.toSet(), LocalTime.parse(time), actions.toList()))
        return graph.schedules.entry(id)!!
    }

    private suspend fun log() = graph.db.log().recent(deviceKey)

    private suspend fun rowOf(entry: ScheduleEntry): ExecutionLogEntity = log().single { it.entryId == entry.id }

    /** View models work on the main looper, which the test has to drive. */
    private fun waitFor(what: String, condition: suspend () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (runBlocking { condition() }) return
            assertTrue(System.currentTimeMillis() < end, "timeout: $what")
            Thread.sleep(10)
        }
    }

    /** The next run sends nothing and the only log row has the [result]. */
    private suspend fun assertNotRun(result: ExecResult = ExecResult.SKIPPED, message: String = "not run: planned after its time") {
        at("18:06")
        val report = graph.runner.run()
        assertEquals(0, report.executed)
        val row = log().single()
        assertEquals(result.name, row.result, row.message)
        if (result == ExecResult.SKIPPED) assertEquals(message, row.message)
        assertEquals(0, graph.demo.writeCalls)
        assertEquals(StoveState.OFF, graph.repository.refresh(deviceKey).state)
    }

    private fun openEditor(profileId: Long, entryId: Long): EntryEditorViewModel {
        val alarms = AlarmScheduler(graph.context, graph.schedules, graph.settings, graph.db, clock, graph.log)
        val handle = SavedStateHandle(mapOf("profileId" to profileId, "entryId" to entryId))
        val vm = EntryEditorViewModel(handle, graph.schedules, graph.runner, graph.repository, graph.settings, alarms)
        waitFor("editor loaded") { vm.state.value.loaded }
        return vm
    }

    private fun saveInEditor(profileId: Long, entryId: Long, time: String) {
        val vm = openEditor(profileId, entryId)
        vm.update { it.copy(time = LocalTime.parse(time), days = DayOfWeek.entries.toSet(), power = PowerChoice.ON) }
        vm.save()
        waitFor("entry saved") { vm.state.value.saved }
    }

    @Test fun entryCreatedAfterItsTimeIsNotRun() = runBlocking<Unit> {
        val profile = graph.schedules.addProfile(deviceKey, "Werktag")
        at("18:05")
        saveInEditor(profile, 0, "18:00")
        assertNotRun()
    }

    @Test fun entryMovedToAPastTimeIsNotRun() = runBlocking<Unit> {
        val entry = addEntry("20:00", on)
        at("18:05")
        saveInEditor(entry.profileId, entry.id, "18:00")
        assertNotRun()
    }

    @Test fun executedEntryMovedToAnotherPastTimeIsNotRunAgain() = runBlocking<Unit> {
        val entry = addEntry("17:58", on)
        at("17:58:10")
        graph.runner.run()
        assertEquals(1, graph.demo.writeCalls)
        at("18:05")
        saveInEditor(entry.profileId, entry.id, "18:00")
        graph.runner.run()
        assertEquals(listOf(ExecResult.SKIPPED.name, ExecResult.SUCCESS.name), log().map { it.result })
        assertEquals(1, graph.demo.writeCalls)
    }

    @Test fun entryEnabledAfterItsTimeIsNotRun() = runBlocking<Unit> {
        val entry = addEntry("18:00", on)
        graph.schedules.setEntryEnabled(entry.id, false)
        at("18:05")
        graph.schedulesViewModel().setEntryEnabled(entry.id, true)
        waitFor("entry enabled") { graph.schedules.entry(entry.id)!!.enabled }
        assertNotRun()
    }

    @Test fun profileActivatedAfterTheTimeIsNotRun() = runBlocking<Unit> {
        val entry = addEntry("18:00", on, active = false)
        at("18:05")
        graph.schedulesViewModel().setProfileActive(entry.profileId, true)
        waitFor("profile active") { graph.schedules.profile(entry.profileId)!!.active }
        assertNotRun()
    }

    @Test fun removedSkipDayDoesNotRunPastTimes() = runBlocking<Unit> {
        addEntry("18:00", on)
        graph.schedules.toggleSkipDay(deviceKey, clock.now.atZone(zone).toLocalDate())
        at("18:05")
        graph.schedulesViewModel().toggleSkipToday()
        waitFor("exception removed") { graph.schedules.load(deviceKey).exceptions.isEmpty() }
        assertNotRun()
    }

    @Test fun resumingDoesNotRunWhatFellDueDuringThePause() = runBlocking<Unit> {
        addEntry("18:00", on)
        val vm = graph.schedulesViewModel()
        vm.setPaused(true)
        waitFor("paused") { graph.settings.current().schedulesPaused }
        at("18:05")
        vm.setPaused(false)
        waitFor("resumed") { !graph.settings.current().schedulesPaused }
        assertNotRun(ExecResult.PAUSED_USER)
    }

    @Test fun occurrencePlannedBeforeTheChangeIsStillCaughtUp() = runBlocking<Unit> {
        val pending = addEntry("18:00", on)
        at("18:05")
        lateinit var late: ScheduleEntry
        // also a later time of the same kind, which must not replace the pending one
        graph.runner.change { late = addEntry("18:02", off) }
        at("18:06")
        assertEquals(1, graph.runner.run().executed)
        assertEquals(ExecResult.SUCCESS.name, rowOf(pending).result)
        assertEquals(ExecResult.SKIPPED.name, rowOf(late).result)
        assertEquals(StoveState.STARTING, graph.repository.refresh(deviceKey).state)
    }

    @Test fun waitingRetryIsNotReplacedByAnEntryPlannedAfterItsTime() = runBlocking<Unit> {
        val pending = addEntry("18:00", on)
        failOffline()
        at("18:05")
        graph.runner.change { addEntry("18:02", off) }
        at("18:06")
        graph.runner.run()
        assertEquals(ExecResult.SUCCESS.name, rowOf(pending).result)
        assertEquals(StoveState.STARTING, graph.repository.refresh(deviceKey).state)
    }

    /** A run at 18:00:10 that fails because the stove is offline; it moves the checkpoint past the entry. */
    private suspend fun failOffline() {
        graph.demo.offline = true
        at("18:00:10")
        assertTrue(graph.runner.run().retryPending)
        graph.demo.offline = false
    }

    @Test fun waitingRetryIsDroppedWhenItsEntryWasDisabledAndEnabledAgain() = runBlocking<Unit> {
        val entry = addEntry("18:00", on)
        failOffline()
        at("18:05")
        graph.runner.change { graph.schedules.setEntryEnabled(entry.id, false) }
        graph.runner.change { graph.schedules.setEntryEnabled(entry.id, true) }
        assertNotRun(message = "not run: no longer planned")
    }

    @Test fun actionRemovedFromAWaitingRetryIsNotRevived() = runBlocking<Unit> {
        val entry = addEntry("18:00", on, water)
        failOffline()
        at("18:05")
        graph.runner.change { graph.schedules.saveEntry(entry.copy(actions = listOf(water))) }
        graph.runner.change { graph.schedules.saveEntry(entry) }
        at("18:06")
        graph.runner.run()
        val row = log().single()
        assertEquals(ExecResult.SUCCESS.name, row.result, row.message)
        assertEquals(listOf<ScheduleAction>(water), ScheduleAction.decode(row.actions))
        assertEquals(StoveState.OFF, graph.repository.refresh(deviceKey).state)
    }

    @Test fun resumingDropsAWaitingRetry() = runBlocking<Unit> {
        addEntry("18:00", on)
        failOffline()
        graph.settings.update { it.copy(schedulesPaused = true) }
        at("18:05")
        graph.runner.resume()
        assertNotRun(ExecResult.PAUSED_USER)
    }

    @Test fun actionReplacedAfterItsTimeIsNotRun() = runBlocking<Unit> {
        val entry = addEntry("18:00", off)
        at("18:05")
        graph.runner.change { graph.schedules.saveEntry(entry.copy(actions = listOf(on))) }
        assertNotRun()
    }

    @Test fun onlyActionsPlannedBeforeTheChangeAreCaughtUp() = runBlocking<Unit> {
        val entry = addEntry("18:00", water)
        at("18:05")
        graph.runner.change { graph.schedules.saveEntry(entry.copy(actions = listOf(on, water))) }
        at("18:06")
        graph.runner.run()
        val row = log().single()
        assertEquals(ExecResult.SUCCESS.name, row.result, row.message)
        assertEquals(listOf<ScheduleAction>(water), ScheduleAction.decode(row.actions))
        val view = graph.repository.refresh(deviceKey)
        assertEquals(StoveState.OFF, view.state)
        assertEquals(0, BigDecimal(72).compareTo(view.waterSetpoint?.value))
    }

    @Test fun changeDoesNotWaitForARunInProgress() = runBlocking<Unit> {
        val running = addEntry("18:00", water)
        at("18:05")
        val reached = CompletableDeferred<Unit>()
        holdRead = reached
        val run = launch(Dispatchers.Default) { graph.runner.run() }
        withTimeout(10_000) { reached.await() }
        try {
            lateinit var late: ScheduleEntry
            withTimeout(5_000) { graph.runner.change { late = addEntry("18:01", on) } }
            assertEquals(ExecResult.SKIPPED.name, rowOf(late).result)
        } finally {
            releaseRead.complete(Unit)
        }
        run.join()
        assertEquals(ExecResult.SUCCESS.name, rowOf(running).result)
        at("18:06")
        assertEquals(0, graph.runner.run().executed)
        assertEquals(StoveState.OFF, graph.repository.refresh(deviceKey).state)
    }

    /** 'On' at 18:00 and 'Off' at 18:02, both still pending at 18:05: only 'Off' counts, whichever was edited. */
    private suspend fun assertOnlyOffCounts(edit: (on: ScheduleEntry, off: ScheduleEntry) -> ScheduleEntry) {
        val first = addEntry("18:00", on)
        val second = addEntry("18:02", off)
        at("18:05")
        val edited = edit(first, second)
        graph.runner.change { graph.schedules.saveEntry(edited.copy(actions = edited.actions + water)) }
        at("18:06")
        graph.runner.run()
        assertEquals(ExecResult.SUPERSEDED.name, rowOf(first).result)
        assertEquals(ExecResult.ALREADY_SET.name, rowOf(second).result)
        assertEquals(0, graph.demo.writeCalls)
        assertEquals(StoveState.OFF, graph.repository.refresh(deviceKey).state)
    }

    @Test fun editedPendingOffStillReplacesAnEarlierOn() = runBlocking<Unit> { assertOnlyOffCounts { _, second -> second } }

    @Test fun editedPendingOnIsStillReplacedByALaterOff() = runBlocking<Unit> { assertOnlyOffCounts { first, _ -> first } }

    @Test fun editedPendingEntryRunsAfterAnEarlierOne() = runBlocking<Unit> {
        val first = addEntry("18:00", on)
        val second = addEntry("18:02", water)
        at("18:05")
        graph.runner.change { graph.schedules.saveEntry(second.copy(actions = listOf(water, ScheduleAction.PowerLevel(BigDecimal(4))))) }
        // all rows share the same clock time, so record the order of their updates
        val sql = graph.db.openHelper.writableDatabase
        sql.execSQL("CREATE TABLE update_order (seq INTEGER PRIMARY KEY AUTOINCREMENT, entryId INTEGER)")
        sql.execSQL(
            "CREATE TRIGGER record_update AFTER UPDATE ON execution_log " +
                "BEGIN INSERT INTO update_order (entryId) VALUES (NEW.entryId); END",
        )
        at("18:06")
        assertEquals(2, graph.runner.run().executed)
        val order = sql.query("SELECT entryId FROM update_order ORDER BY seq").use { c -> buildList { while (c.moveToNext()) add(c.getLong(0)) } }
        assertEquals(listOf(first.id, second.id), order)
        assertEquals(listOf(ExecResult.SUCCESS.name, ExecResult.SUCCESS.name), log().map { it.result })
    }

    @Test fun editedPendingEntryOutsideTheWindowIsMissedNotFailed() = runBlocking<Unit> {
        val edited = addEntry("18:00", on)
        val untouched = addEntry("18:01", water)
        at("18:05")
        graph.runner.change { graph.schedules.saveEntry(edited.copy(actions = listOf(on, water))) }
        at("18:45")
        assertEquals(0, graph.runner.run().executed)
        assertEquals(ExecResult.MISSED.name, rowOf(edited).result)
        assertEquals(ExecResult.MISSED.name, rowOf(untouched).result)
        assertEquals(0, graph.demo.writeCalls)
        // one summary for both, no failure notification
        val manager = graph.context.getSystemService(NotificationManager::class.java)
        assertEquals(listOf("schedule_missed/$deviceKey"), manager.activeNotifications.map { it.tag }.filter { it.orEmpty().startsWith("schedule") })
    }

    @Test fun deletingInTheEditorEndsAWaitingRetry() = runBlocking<Unit> {
        val entry = addEntry("18:00", on)
        failOffline()
        at("18:05")
        val vm = openEditor(entry.profileId, entry.id)
        vm.delete()
        waitFor("entry deleted") { vm.state.value.saved }
        assertEquals(ExecResult.SKIPPED.name, log().single().result)
        assertNotRun(message = "not run: no longer planned")
    }
}
