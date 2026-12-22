package app.pelletofen.work

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import app.pelletofen.MutableClock
import app.pelletofen.TestGraph
import app.pelletofen.core.schedule.ScheduleAction
import app.pelletofen.core.schedule.ScheduleEntry
import app.pelletofen.core.stove.StoveState
import app.pelletofen.data.schedule.ExecResult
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

/**
 * [ScheduleAlarmReceiver]: only the app's own alarm action may start a schedule run; unknown,
 * null or manipulated intents start nothing. A valid trigger still runs through the alarm pause.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "de")
class ScheduleAlarmReceiverTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val clock = MutableClock(LocalDateTime.parse("2026-11-30T05:50").atZone(zone).toInstant(), zone)
    private lateinit var graph: TestGraph
    private lateinit var workManager: WorkManager
    private lateinit var receiver: ScheduleAlarmReceiver

    @Before fun setUp() {
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        graph = TestGraph(clock = clock)
        graph.notifier.createChannels()
        val alarms = AlarmScheduler(graph.context, graph.schedules, graph.settings, graph.db, clock, graph.log)
        val factory = object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters) =
                ScheduleWorker(appContext, workerParameters, graph.runner, alarms, graph.notifier, graph.log)
        }
        val config = Configuration.Builder().setExecutor(SynchronousExecutor()).setWorkerFactory(factory).build()
        WorkManagerTestInitHelper.initializeTestWorkManager(graph.context, config)
        workManager = WorkManager.getInstance(graph.context)
        receiver = ScheduleAlarmReceiver()
        receiver.work = WorkScheduler(graph.context, graph.settings, graph.schedules, graph.scope)
    }

    @After fun tearDown() = graph.close()

    private fun send(intent: Intent) = receiver.onReceive(graph.context, intent)

    private fun scheduleWork(): List<WorkInfo> = workManager.getWorkInfosForUniqueWork(WorkScheduler.SCHEDULE_WORK).get()

    private fun validIntent() = Intent(graph.context, ScheduleAlarmReceiver::class.java).setAction(AlarmScheduler.ACTION_ALARM)

    @Test fun unknownActionStartsNoRun() {
        send(Intent("com.evil.SPOOF"))
        send(Intent(Intent.ACTION_BOOT_COMPLETED))
        send(Intent(AlarmScheduler.ACTION_ALARM.lowercase()))
        send(Intent(AlarmScheduler.ACTION_ALARM + " "))
        assertEquals(emptyList(), scheduleWork())
    }

    @Test fun nullOrEmptyActionStartsNoRun() {
        send(Intent())
        send(Intent("").setAction(null))
        send(Intent(""))
        assertEquals(emptyList(), scheduleWork())
    }

    @Test fun missingExtrasAreIrrelevantAndForeignIntentsStartNoRun() {
        // a valid alarm carries no extras, so extras can neither trigger nor influence a run
        send(Intent("com.evil.SPOOF").putExtra("action", AlarmScheduler.ACTION_ALARM).putExtra("alarm", true))
        send(Intent().putExtra(Intent.EXTRA_TEXT, AlarmScheduler.ACTION_ALARM).setData(android.net.Uri.parse("evil://x")))
        send(Intent(null as String?, android.net.Uri.parse(AlarmScheduler.ACTION_ALARM)))
        assertEquals(emptyList(), scheduleWork())
    }

    @Test fun receiverIsNotExported() {
        val info = graph.context.packageManager.getReceiverInfo(ComponentName(graph.context, ScheduleAlarmReceiver::class.java), 0)
        assertEquals(false, info.exported)
    }

    @Test fun validTriggerEnqueuesExactlyOneScheduleRun() {
        send(validIntent())
        val runs = scheduleWork()
        assertEquals(1, runs.size)
        assertEquals(WorkInfo.State.ENQUEUED, runs.single().state)
    }

    @Test fun validTriggerWithExtraExtrasStillEnqueuesOneRun() {
        send(validIntent().putExtra("junk", "x"))
        assertEquals(1, scheduleWork().size)
    }

    @Test fun activeAlarmPausesScheduleWithoutPowerOnWhenRunComesThroughReceiver() = runBlocking<Unit> {
        graph.session.startDemo()
        withTimeout(10_000) { while (graph.repository.state.devices.isEmpty()) delay(10) }
        val key = graph.repository.state.selectedKey!!
        graph.repository.refresh(key)
        graph.runner.run() // first run only sets the checkpoint
        val profile = graph.schedules.addProfile(key, "Werktag")
        val workdays = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)
        graph.schedules.saveEntry(
            ScheduleEntry(0, profile, workdays, LocalTime.parse("06:00"), listOf(ScheduleAction.Power(true), ScheduleAction.WaterSetpoint(BigDecimal(72)))),
        )
        graph.demo.triggerAlarm(graph.repository.state.selected!!, 2)
        clock.now = LocalDateTime.parse("2026-11-30T06:00:10").atZone(zone).toInstant()

        send(validIntent())
        val id = scheduleWork().single().id
        androidx.work.testing.WorkManagerTestInitHelper.getTestDriver(graph.context)!!.setAllConstraintsMet(id)

        withTimeout(10_000) { while (workManager.getWorkInfoById(id).get()?.state?.isFinished != true) delay(20) }
        assertEquals(WorkInfo.State.SUCCEEDED, workManager.getWorkInfoById(id).get()?.state)
        assertEquals(ExecResult.PAUSED_ALARM.name, graph.db.log().recent(key).single().result)
        assertEquals(0, graph.db.log().eepromSince(key, 0).size)
        assertEquals(0, graph.demo.writeCalls)
        assertEquals(StoveState.ALARM, graph.repository.refresh(key).state)
    }
}
