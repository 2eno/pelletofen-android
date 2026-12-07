package app.pelletofen.schedule

import android.Manifest
import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import app.pelletofen.MutableClock
import app.pelletofen.TestGraph
import app.pelletofen.core.schedule.ScheduleAction
import app.pelletofen.core.schedule.ScheduleEntry
import app.pelletofen.core.stove.StoveState
import app.pelletofen.data.schedule.ExecResult
import app.pelletofen.work.AlarmScheduler
import app.pelletofen.work.ScheduleWorker
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Retry limit, read-before-write and alarm pause of [ScheduleWorker] (WorkManager test driver). */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "de")
class ScheduleWorkerTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val clock = MutableClock(LocalDateTime.parse("2026-11-30T05:50").atZone(zone).toInstant(), zone)
    private lateinit var graph: TestGraph
    private lateinit var deviceKey: String
    private val workdays = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)

    @Before fun setUp() = runBlocking<Unit> {
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        graph = TestGraph(clock = clock)
        graph.notifier.createChannels()
        graph.session.startDemo()
        withTimeout(10_000) { while (graph.repository.state.devices.isEmpty()) delay(10) }
        deviceKey = graph.repository.state.selectedKey!!
        graph.repository.refresh(deviceKey)
        graph.runner.run() // first run only sets the checkpoint
    }

    @After fun tearDown() = graph.close()

    private fun at(time: String) {
        clock.now = LocalDateTime.parse("2026-11-30T$time").atZone(zone).toInstant()
    }

    private suspend fun addEntry(time: String, vararg actions: ScheduleAction) {
        val profile = graph.schedules.addProfile(deviceKey, "Werktag")
        graph.schedules.saveEntry(ScheduleEntry(0, profile, workdays, LocalTime.parse(time), actions.toList()))
    }

    private fun runWorker(attempt: Int): ListenableWorker.Result {
        val alarms = AlarmScheduler(graph.context, graph.schedules, graph.settings, graph.db, clock, graph.log)
        val factory = object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters) =
                ScheduleWorker(appContext, workerParameters, graph.runner, alarms, graph.notifier, graph.log)
        }
        val worker = TestListenableWorkerBuilder<ScheduleWorker>(graph.context)
            .setWorkerFactory(factory)
            .setRunAttemptCount(attempt)
            .build()
        return runBlocking { worker.doWork() }
    }

    private suspend fun log() = graph.db.log().recent(deviceKey)

    private suspend fun eepromWrites() = graph.db.log().eepromSince(deviceKey, 0).size

    @Test fun offlineRetriesWithoutAnyWrite() = runBlocking<Unit> {
        addEntry("06:00", ScheduleAction.WaterSetpoint(BigDecimal(72)))
        graph.demo.offline = true
        at("06:00:10")
        // the read (refresh) fails, so nothing is written
        assertEquals(ListenableWorker.Result.retry(), runWorker(0))
        assertEquals(ExecResult.RETRY.name, log().single().result)
        assertEquals(0, eepromWrites())
    }

    @Test fun workerRetriesUpToMaxRetries() = runBlocking<Unit> {
        assertEquals(3, ScheduleWorker.MAX_RETRIES)
        addEntry("06:00", ScheduleAction.WaterSetpoint(BigDecimal(72)))
        graph.demo.offline = true
        at("06:00:10")
        // runAttemptCount 2 = third run: a retry is still requested
        assertEquals(ListenableWorker.Result.retry(), runWorker(ScheduleWorker.MAX_RETRIES - 1))
        assertEquals(ExecResult.RETRY.name, log().single().result)
    }

    @Test fun workerStopsAfterMaxRetriesEvenIfRunnerWantsRetry() = runBlocking<Unit> {
        addEntry("06:00", ScheduleAction.WaterSetpoint(BigDecimal(72)))
        graph.demo.offline = true
        at("06:00:10")
        // runner still has a RETRY pending, but the worker has reached its limit
        assertEquals(ListenableWorker.Result.success(), runWorker(ScheduleWorker.MAX_RETRIES))
        assertEquals(ExecResult.RETRY.name, log().single().result)
        assertEquals(0, eepromWrites())
    }

    @Test fun runnerGivesUpAfterThirdAttempt() = runBlocking<Unit> {
        addEntry("06:00", ScheduleAction.WaterSetpoint(BigDecimal(72)))
        graph.demo.offline = true
        listOf("06:00:10", "06:01", "06:02").forEach {
            at(it)
            runWorker(0)
        }
        val row = log().single()
        assertEquals(ExecResult.FAILED.name, row.result)
        assertEquals(3, row.attempts)
        // nothing left to repeat: the worker does not ask for another retry
        graph.demo.offline = false
        at("06:03")
        assertEquals(ListenableWorker.Result.success(), runWorker(0))
        assertEquals(0, eepromWrites())
    }

    @Test fun retryReadsFirstThenWritesOnce() = runBlocking<Unit> {
        addEntry("06:00", ScheduleAction.WaterSetpoint(BigDecimal(72)))
        graph.demo.offline = true
        at("06:00:10")
        assertEquals(ListenableWorker.Result.retry(), runWorker(0))
        graph.demo.offline = false
        at("06:01")
        assertEquals(ListenableWorker.Result.success(), runWorker(1))
        assertEquals(ExecResult.SUCCESS.name, log().single().result)
        assertEquals(1, eepromWrites())
    }

    @Test fun alarmPausesWithoutPowerOnAndWithoutRetry() = runBlocking<Unit> {
        addEntry("06:00", ScheduleAction.Power(true), ScheduleAction.WaterSetpoint(BigDecimal(72)))
        graph.demo.triggerAlarm(graph.repository.state.selected!!, 2)
        at("06:00:10")
        assertEquals(ListenableWorker.Result.success(), runWorker(0))
        assertEquals(ExecResult.PAUSED_ALARM.name, log().single().result)
        assertEquals(0, eepromWrites())
        assertEquals(StoveState.ALARM, graph.repository.refresh(deviceKey).state)
    }
}
