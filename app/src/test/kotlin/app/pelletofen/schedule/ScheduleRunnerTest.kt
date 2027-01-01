package app.pelletofen.schedule

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.pelletofen.MainActivity
import app.pelletofen.MutableClock
import app.pelletofen.TestGraph
import app.pelletofen.core.backend.StoveDevice
import app.pelletofen.core.command.RegisterWrite
import app.pelletofen.core.command.StoveCommand
import app.pelletofen.core.demo.DemoStove
import app.pelletofen.core.schedule.ScheduleAction
import app.pelletofen.core.schedule.ScheduleEntry
import app.pelletofen.core.stove.StoveState
import app.pelletofen.core.stove.StoveView
import app.pelletofen.data.db.ExecutionLogEntity
import app.pelletofen.data.db.ScheduleEntryEntity
import app.pelletofen.data.repo.ReadingListener
import app.pelletofen.data.schedule.ExecResult
import app.pelletofen.work.AlarmScheduler
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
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
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "de")
class ScheduleRunnerTest {
    private val zone = ZoneId.of("Europe/Berlin")

    // Monday 2026-11-30 05:50 local
    private val clock = MutableClock(LocalDateTime.parse("2026-11-30T05:50").atZone(zone).toInstant(), zone)
    private lateinit var graph: TestGraph
    private lateinit var deviceKey: String
    private val workdays = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)

    /** Set to hold the next stove read, so the test can cancel a run in the middle of an entry. */
    @Volatile private var holdRead: CompletableDeferred<Unit>? = null
    private val releaseRead = CompletableDeferred<Unit>()

    /** Number of successful stove reads. */
    @Volatile private var reads = 0

    /** Runs once right after the next stove read, so the stove can change before a command is checked. */
    @Volatile private var afterRead: (suspend () -> Unit)? = null
    private val readGate = object : ReadingListener {
        override suspend fun onReading(device: StoveDevice, view: StoveView) {
            reads++
            afterRead?.let {
                afterRead = null
                it()
            }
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
        // the first run only sets the checkpoint
        graph.runner.run()
    }

    @After fun tearDown() = graph.close()

    private suspend fun addEntry(time: String, vararg actions: ScheduleAction): Long {
        val profile = graph.schedules.addProfile(deviceKey, "Werktag")
        return graph.schedules.saveEntry(ScheduleEntry(0, profile, workdays, LocalTime.parse(time), actions.toList()))
    }

    private fun at(time: String) {
        clock.now = LocalDateTime.parse("2026-11-30T$time").atZone(zone).toInstant()
    }

    private suspend fun log() = graph.db.log().recent(deviceKey)

    private suspend fun eepromWrites() = graph.db.log().eepromSince(deviceKey, 0).size

    private suspend fun view() = graph.repository.refresh(deviceKey)

    private fun notificationManager() = graph.context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun notifications() = shadowOf(notificationManager()).allNotifications

    @Test fun executesOnTimeAndOnlyOnce() = runBlocking<Unit> {
        addEntry("06:00", ScheduleAction.Power(true), ScheduleAction.WaterSetpoint(BigDecimal(70)), ScheduleAction.PowerLevel(BigDecimal(4)))
        at("06:00:20")
        val report = graph.runner.run()
        assertEquals(1, report.executed)
        val row = log().single()
        assertEquals(ExecResult.SUCCESS.name, row.result, row.message)
        assertEquals("${row.entryId}@2026-11-30T06:00", row.occurrenceKey)
        val v = view()
        assertEquals(StoveState.STARTING, v.state)
        assertEquals(0, BigDecimal(70).compareTo(v.waterSetpoint?.value))
        assertEquals(0, BigDecimal(4).compareTo(v.powerLevel))
        // setpoint and power level in one write request = one EEPROM command
        assertEquals(1, eepromWrites())
        at("06:05")
        assertEquals(0, graph.runner.run().executed)
        assertEquals(1, log().size)
        assertEquals(1, eepromWrites())
    }

    private suspend fun cancelRunDuringFirstEntry() = coroutineScope {
        val reached = CompletableDeferred<Unit>()
        holdRead = reached
        val run = launch { graph.runner.run() }
        withTimeout(10_000) { reached.await() }
        run.cancelAndJoin()
        // the read runs in the repository's scope and is shared: let it finish, or later reads wait for it
        releaseRead.complete(Unit)
    }

    @Test fun interruptedRunExecutesTheNotYetStartedEntryLater() = runBlocking<Unit> {
        graph.settings.update { it.copy(catchUpMinutes = 30) }
        val first = addEntry("06:00", ScheduleAction.WaterSetpoint(BigDecimal(72)))
        val second = addEntry("06:01", ScheduleAction.PowerLevel(BigDecimal(4)))
        at("06:01:10")
        cancelRunDuringFirstEntry()
        assertEquals(listOf(first), log().map { it.entryId })
        at("06:02")
        assertEquals(1, graph.runner.run().executed)
        assertEquals(ExecResult.SUCCESS.name, log().single { it.entryId == second }.result)
        assertEquals(1, eepromWrites())
        // the interrupted entry is attempted again once it is stale, the other one is not repeated
        at("06:12")
        assertEquals(1, graph.runner.run().executed)
        at("06:13")
        assertEquals(0, graph.runner.run().executed)
        assertEquals(listOf(ExecResult.SUCCESS.name, ExecResult.SUCCESS.name), log().map { it.result })
        assertEquals(2, eepromWrites())
    }

    @Test fun interruptedRunLogsTheNotYetStartedEntryAsMissedOutsideTheWindow() = runBlocking<Unit> {
        graph.settings.update { it.copy(catchUpMinutes = 30) }
        addEntry("06:00", ScheduleAction.WaterSetpoint(BigDecimal(72)))
        val second = addEntry("06:01", ScheduleAction.Power(false))
        at("06:01:10")
        cancelRunDuringFirstEntry()
        at("06:45")
        assertEquals(0, graph.runner.run().executed)
        assertEquals(2, log().size)
        assertEquals(ExecResult.MISSED.name, log().single { it.entryId == second }.result)
        assertEquals(0, eepromWrites())
    }

    @Test fun interruptedFirstEverRunKeepsTheStartOfItsWindow() = runBlocking<Unit> {
        graph.db.openHelper.writableDatabase.execSQL("DELETE FROM schedule_state")
        graph.settings.update { it.copy(catchUpMinutes = 30) }
        addEntry("06:00", ScheduleAction.WaterSetpoint(BigDecimal(72)))
        val second = addEntry("06:01", ScheduleAction.Power(false))
        at("06:01:10")
        cancelRunDuringFirstEntry()
        at("06:45")
        graph.runner.run()
        assertEquals(ExecResult.MISSED.name, log().single { it.entryId == second }.result)
    }

    @Test fun corruptStoredNumberSkipsWholeEntryWithoutWriting() = runBlocking<Unit> {
        addEntry("06:00", ScheduleAction.Power(true), ScheduleAction.WaterSetpoint("abc"), ScheduleAction.PowerLevel(BigDecimal(4)))
        at("06:00:10")
        graph.runner.run()
        assertEquals(ExecResult.SKIPPED.name, log().single().result)
        assertEquals(0, eepromWrites())
    }

    /** Overwrites the stored actions of an entry with text that cannot be decoded. */
    private suspend fun corrupt(entryId: Long) {
        val dao = graph.db.schedules()
        dao.updateEntry(dao.entry(entryId)!!.copy(actionsJson = "{not json"))
    }

    @Test fun unreadableStoredActionsFailWithMessageAndNotify() = runBlocking<Unit> {
        val broken = addEntry("06:00", ScheduleAction.Power(false))
        val other = addEntry("06:00", ScheduleAction.WaterSetpoint(BigDecimal(72)))
        corrupt(broken)
        at("06:00:10")
        graph.runner.run()
        val row = rowOf(broken)
        assertEquals(ExecResult.FAILED.name, row.result)
        assertEquals("stored actions cannot be read", row.message)
        assertEquals(1, notifications().count { it.extras.getString("android.title") == "Zeitplan-Aktion fehlgeschlagen" })
        // the other entry still runs; its write is the only one
        assertEquals(ExecResult.SUCCESS.name, rowOf(other).result)
        assertEquals(1, eepromWrites())
        at("06:05")
        graph.runner.run()
        assertEquals(1, notifications().count { it.extras.getString("android.title") == "Zeitplan-Aktion fehlgeschlagen" })
    }

    @Test fun entryWithUnreadableActionsStillGetsAnAlarm() = runBlocking<Unit> {
        corrupt(addEntry("06:00", ScheduleAction.Power(false)))
        val alarms = AlarmScheduler(graph.context, graph.schedules, graph.settings, graph.db, clock, graph.log)
        assertEquals(LocalTime.of(6, 0), alarms.nextOccurrence()?.second?.entry?.time)
    }

    @Test fun valuesAlreadySetAreNotWrittenAgain() = runBlocking<Unit> {
        addEntry("06:00", ScheduleAction.WaterSetpoint(BigDecimal(65)), ScheduleAction.Power(false))
        at("06:00:10")
        graph.runner.run()
        assertEquals(ExecResult.ALREADY_SET.name, log().single().result)
        assertEquals(0, eepromWrites())
        assertTrue(notifications().isEmpty())
    }

    @Test fun alarmPausesAndNotifies() = runBlocking<Unit> {
        addEntry("06:00", ScheduleAction.Power(true))
        graph.demo.triggerAlarm(graph.repository.state.selected!!, 2)
        at("06:00:10")
        graph.runner.run()
        assertEquals(ExecResult.PAUSED_ALARM.name, log().single().result)
        assertEquals(StoveState.ALARM, view().state)
        assertTrue(notifications().any { it.extras.getString("android.title") == "Zeitplan pausiert wegen Alarm" })
    }

    @Test fun missedActionsBeyondWindowAreLoggedNotExecuted() = runBlocking<Unit> {
        graph.settings.update { it.copy(catchUpMinutes = 30) }
        addEntry("06:00", ScheduleAction.Power(true))
        at("06:45")
        graph.runner.run()
        assertEquals(ExecResult.MISSED.name, log().single().result)
        assertEquals(StoveState.OFF, view().state)
    }

    private fun missedNotifications() = notifications().filter { it.extras.getString("android.title") == "Zeitplan verpasst: Demo-Ofen" }

    private fun Notification.text() = extras.getCharSequence("android.text").toString()

    @Test fun missedOffIsNotifiedOnceAndNotExecuted() = runBlocking<Unit> {
        graph.repository.execute(StoveCommand.TurnOn, deviceKey = deviceKey, awaitConfirmation = true)
        graph.settings.update { it.copy(catchUpMinutes = 30) }
        addEntry("06:00", ScheduleAction.Power(false))
        at("06:45")
        assertEquals(0, graph.runner.run().executed)
        assertEquals(ExecResult.MISSED.name, log().single().result)
        assertTrue(view().state.isRunning)
        val posted = missedNotifications().single()
        assertEquals(1, notifications().size)
        assertTrue(posted.text().startsWith("1 Eintrag "), posted.text())
        assertTrue("„Werktag“" in posted.text() && "06:00" in posted.text(), posted.text())
        assertEquals("schedule_failed", posted.channelId)
        assertEquals(MainActivity.ACTION_OPEN_SCHEDULES, shadowOf(posted.contentIntent).savedIntent.action)
        // a second run posts nothing: removed first, because a repeated tag would only replace it
        notificationManager().cancelAll()
        at("06:50")
        graph.runner.run()
        assertTrue(notifications().isEmpty())
    }

    @Test fun severalMissedEntriesGiveOneNotificationWithCountAndLatest() = runBlocking<Unit> {
        graph.settings.update { it.copy(catchUpMinutes = 30) }
        addEntry("06:10", ScheduleAction.WaterSetpoint(BigDecimal(72)))
        val last = graph.schedules.addProfile(deviceKey, "Abend")
        graph.schedules.saveEntry(ScheduleEntry(0, last, workdays, LocalTime.of(6, 20), listOf(ScheduleAction.Power(false))))
        addEntry("06:00", ScheduleAction.Power(true))
        at("07:00")
        graph.runner.run()
        assertEquals(3, log().count { it.result == ExecResult.MISSED.name })
        assertEquals(1, notifications().size)
        val text = missedNotifications().single().text()
        assertTrue(text.startsWith("3 Einträge "), text)
        assertTrue("„Abend“" in text && "06:20" in text, text)
    }

    @Test fun missedNotificationDoesNotReplaceAFailureNotification() = runBlocking<Unit> {
        graph.settings.update { it.copy(catchUpMinutes = 30) }
        addEntry("06:00", ScheduleAction.Power(true))
        addEntry("06:44", ScheduleAction.WaterSetpoint(BigDecimal(72)))
        graph.demo.triggerAlarm(graph.repository.state.selected!!, 2)
        at("06:45")
        graph.runner.run()
        assertEquals(1, missedNotifications().size)
        assertEquals(1, notifications().count { it.extras.getString("android.title") == "Zeitplan pausiert wegen Alarm" })
    }

    @Test fun supersededEntriesAreNotNotified() = runBlocking<Unit> {
        graph.settings.update { it.copy(catchUpMinutes = 30) }
        addEntry("06:00", ScheduleAction.Power(true))
        addEntry("06:10", ScheduleAction.Power(false))
        at("06:20")
        graph.runner.run()
        assertEquals(1, log().count { it.result == ExecResult.SUPERSEDED.name })
        assertTrue(notifications().isEmpty())
    }

    @Test fun missedEntriesWhilePausedByUserAreNotNotified() = runBlocking<Unit> {
        graph.settings.update { it.copy(catchUpMinutes = 30, schedulesPaused = true) }
        addEntry("06:00", ScheduleAction.Power(false))
        at("06:45")
        graph.runner.run()
        assertEquals(ExecResult.PAUSED_USER.name, log().single().result)
        assertTrue(notifications().isEmpty())
    }

    @Test fun missedActionsWithinWindowAreCaughtUpOnce() = runBlocking<Unit> {
        graph.settings.update { it.copy(catchUpMinutes = 30) }
        addEntry("06:00", ScheduleAction.Power(true))
        at("06:20")
        graph.runner.run()
        val row = log().single()
        assertEquals(ExecResult.SUCCESS.name, row.result)
        assertEquals(StoveState.STARTING, view().state)
    }

    @Test fun offlineIsRetriedWithFreshRead() = runBlocking<Unit> {
        addEntry("06:00", ScheduleAction.WaterSetpoint(BigDecimal(72)))
        graph.demo.offline = true
        at("06:00:10")
        val first = graph.runner.run()
        assertTrue(first.retryPending)
        assertEquals(ExecResult.RETRY.name, log().single().result)
        graph.demo.offline = false
        at("06:01")
        graph.runner.run()
        val row = log().single()
        assertEquals(ExecResult.SUCCESS.name, row.result)
        assertEquals(2, row.attempts)
        assertEquals(1, eepromWrites())
    }

    @Test fun retriesGiveUpAfterMaxAttempts() = runBlocking<Unit> {
        addEntry("06:00", ScheduleAction.WaterSetpoint(BigDecimal(72)))
        graph.demo.offline = true
        listOf("06:00:10", "06:01", "06:02", "06:03").forEach {
            at(it)
            graph.runner.run()
        }
        assertEquals(ExecResult.FAILED.name, log().single().result)
        assertTrue(notifications().any { it.extras.getString("android.title") == "Zeitplan-Aktion fehlgeschlagen" })
    }

    @Test fun writeBlockedByEepromLimitFailsAndNotifiesOnce() = runBlocking<Unit> {
        graph.settings.update { it.copy(eepromDailyLimit = 1) }
        graph.repository.execute(StoveCommand.SetValue("temp_water_set", BigDecimal(70)), deviceKey = deviceKey, awaitConfirmation = true)
        assertEquals(1, eepromWrites())
        addEntry("06:00", ScheduleAction.WaterSetpoint(BigDecimal(72)))
        at("06:00:10")
        graph.runner.run()
        val row = log().single()
        assertEquals(ExecResult.FAILED.name, row.result, row.message)
        val posted = notifications().single()
        assertEquals("Zeitplan-Aktion fehlgeschlagen", posted.extras.getString("android.title"))
        assertEquals(
            "Profil „Werktag“: Tageslimit für automatische Sollwert-Änderungen erreicht, Wert nicht gesetzt.",
            posted.extras.getString("android.text"),
        )
        // same tag: a second notification would replace the first one, so remove it before the next run
        (graph.context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancelAll()
        at("06:01")
        assertEquals(0, graph.runner.run().executed)
        assertEquals(row, log().single())
        assertTrue(notifications().isEmpty())
        assertEquals(1, eepromWrites())
        assertEquals(0, BigDecimal(70).compareTo(view().waterSetpoint?.value))
    }

    @Test fun pausedByUser() = runBlocking<Unit> {
        graph.settings.update { it.copy(schedulesPaused = true) }
        addEntry("06:00", ScheduleAction.Power(true))
        at("06:00:10")
        graph.runner.run()
        assertEquals(ExecResult.PAUSED_USER.name, log().single().result)
        assertEquals(StoveState.OFF, view().state)
    }

    @Test fun onNotAllowedDuringFinalCleaning() = runBlocking<Unit> {
        graph.repository.execute(StoveCommand.TurnOn, deviceKey = deviceKey, awaitConfirmation = true)
        clock.advance(Duration.ofMinutes(2))
        graph.repository.execute(StoveCommand.TurnOff, deviceKey = deviceKey, awaitConfirmation = true)
        assertEquals(StoveState.SHUTTING_DOWN, view().state)
        addEntry("06:00", ScheduleAction.Power(true))
        at("05:52:05")
        // entry time moved to "now" for this case
        graph.schedules.saveEntry(graph.schedules.load(deviceKey).entries.single().copy(time = LocalTime.of(5, 52)))
        graph.runner.run()
        assertEquals(ExecResult.SKIPPED.name, log().single().result)
    }

    private suspend fun turnOnAndWait() = graph.repository.execute(StoveCommand.TurnOn, deviceKey = deviceKey, awaitConfirmation = true)

    /** Replaces the cached register map of the stove with a changed copy of the demo map. */
    private suspend fun useMap(from: String, to: String) {
        val json = DemoStove.registersJson
        val changed = json.replace(Regex(from), to)
        assertTrue(changed != json, "pattern not found: $from")
        graph.repository.registerMap(graph.repository.state.selected!!)
        val cached = graph.db.cache().registerMap(deviceKey)!!
        graph.repository.clearSessionData()
        graph.db.cache().saveRegisterMap(cached.copy(json = changed))
        graph.repository.reloadLocal()
    }

    /** The map without any state in which switching off is allowed. */
    private suspend fun forbidOff() = useMap("""("reg_key"\s*:\s*"status_managed_off_enable"[^\[]*"enable_val"\s*:\s*)\[[^\]]*\]""", """$1[{"value":99}]""")

    /** Runs twice at and after [time]: one skipped row, no write, exactly one notification with [text]. */
    private suspend fun assertSkippedAndNotified(text: String, time: String = "06:00:10") {
        val writesBefore = graph.demo.writeCalls
        at(time)
        graph.runner.run()
        val row = log().single()
        assertEquals(ExecResult.SKIPPED.name, row.result, row.message)
        assertEquals(writesBefore, graph.demo.writeCalls)
        val posted = notifications().single()
        assertEquals("Zeitplan-Aktion fehlgeschlagen", posted.extras.getString("android.title"))
        assertEquals("Profil „Werktag“: $text", posted.text())
        assertEquals("schedule_failed", posted.channelId)
        notificationManager().cancelAll()
        at("06:05")
        assertEquals(0, graph.runner.run().executed)
        assertTrue(notifications().isEmpty())
    }

    @Test fun skippedOffOfARunningStoveIsNotifiedOnce() = runBlocking<Unit> {
        forbidOff()
        turnOnAndWait()
        assertTrue(view().state.isRunning)
        assertFalse(view().canTurnOff)
        addEntry("06:00", ScheduleAction.Power(false))
        assertSkippedAndNotified(OFF_NOT_ALLOWED)
        assertTrue(view().state.isRunning)
    }

    @Test
    @Config(qualifiers = "en")
    fun skippedOffIsNotifiedInEnglish() = runBlocking<Unit> {
        forbidOff()
        turnOnAndWait()
        addEntry("06:00", ScheduleAction.Power(false))
        at("06:00:10")
        graph.runner.run()
        assertEquals(
            "Profile “Werktag”: Not switched off: not allowed in the current operating state. Please check the stove.",
            notifications().single().text(),
        )
    }

    @Test fun skippedOnDuringFinalCleaningIsNotifiedOnce() = runBlocking<Unit> {
        // final cleaning takes 30 s in the demo: it still runs when the entry is due
        at("05:59:50")
        turnOnAndWait()
        graph.repository.execute(StoveCommand.TurnOff, deviceKey = deviceKey, awaitConfirmation = true)
        assertEquals(StoveState.SHUTTING_DOWN, view().state)
        addEntry("06:00", ScheduleAction.Power(true))
        assertSkippedAndNotified("Nicht eingeschaltet: Im aktuellen Betriebszustand nicht erlaubt. Bitte den Ofen prüfen.")
    }

    @Test fun skippedOffWithoutOffValueIsNotifiedOnce() = runBlocking<Unit> {
        useMap(""""description"\s*:\s*"(OFF|AUS|SPENTO)"""", """"description":"?"""")
        turnOnAndWait()
        assertTrue(view().offValue == null && view().state.isRunning)
        addEntry("06:00", ScheduleAction.Power(false))
        assertSkippedAndNotified("Nicht ausgeschaltet: Die Registerkarte des Ofens nennt keinen Wert zum Ausschalten. Bitte den Ofen prüfen.")
    }

    @Test fun offRejectedByTheCommandCheckIsNotifiedOnce() = runBlocking<Unit> {
        turnOnAndWait()
        addEntry("06:00", ScheduleAction.Power(false))
        val writesBefore = graph.demo.writeCalls
        // after the runner's read, switched off at the stove; the command check reads again
        afterRead = {
            val device = graph.repository.state.selected!!
            val off = DemoStove.loadMap()["status_managed_get"]!!
            graph.demo.write(device, listOf(RegisterWrite(off.key, off.offset, off.mask, 170, BigDecimal(170), eeprom = false)))
            clock.advance(Duration.ofMinutes(2))
        }
        at("06:00:10")
        graph.runner.run()
        assertEquals(ExecResult.SKIPPED.name, log().single().result, log().single().message)
        // only the write made by the test
        assertEquals(writesBefore + 1, graph.demo.writeCalls)
        assertEquals("Profil „Werktag“: $OFF_NOT_ALLOWED", notifications().single().text())
    }

    @Test fun skippedOffWithSetpointAlreadySetIsNotifiedOnceWithLocalizedReason() = runBlocking<Unit> {
        forbidOff()
        turnOnAndWait()
        addEntry("06:00", ScheduleAction.WaterSetpoint(BigDecimal(65)), ScheduleAction.Power(false))
        at("06:00:10")
        graph.runner.run()
        assertEquals(ExecResult.PARTIAL.name, log().single().result)
        assertEquals("Profil „Werktag“: $OFF_NOT_ALLOWED", notifications().single().text())
    }

    @Test fun skippedExpertModeStaysSilent() = runBlocking<Unit> {
        addEntry("06:00", ScheduleAction.SetMode("eco_stop_set", "1", expert = true))
        at("06:00:10")
        graph.runner.run()
        assertEquals(ExecResult.SKIPPED.name, log().single().result)
        assertTrue(notifications().isEmpty())
    }

    @Test fun skipTodayException() = runBlocking<Unit> {
        addEntry("06:00", ScheduleAction.Power(true))
        assertTrue(graph.schedules.toggleSkipDay(deviceKey, clock.now.atZone(zone).toLocalDate()))
        at("06:00:10")
        assertEquals(0, graph.runner.run().executed)
        assertTrue(log().isEmpty())
    }

    @Test fun alertNotificationsAreSentOnce() = runBlocking<Unit> {
        val device = graph.repository.state.selected!!
        graph.demo.setPelletReserve(device, true)
        view()
        view()
        graph.demo.triggerAlarm(device, 2)
        view()
        view()
        val titles = notifications().map { it.extras.getString("android.title") }
        assertEquals(1, titles.count { it == "Pellets knapp: Demo-Ofen" })
        assertEquals(1, titles.count { it == "Zündung fehlgeschlagen: Demo-Ofen" })
        graph.demo.offline = true
        runCatching { view() }
        runCatching { view() }
        runCatching { view() }
        assertEquals(1, notifications().count { it.extras.getString("android.title") == "Ofen offline: Demo-Ofen" })
    }

    /** Adds a log row and, if it is still open, the entry it belongs to (otherwise it counts as withdrawn). */
    private suspend fun insertRow(result: ExecResult, vararg actions: ScheduleAction, attempts: Int = 0, time: String = "05:50", entryId: Long = 99) {
        graph.settings.update { it.copy(catchUpMinutes = 60) }
        graph.db.log().insert(
            ExecutionLogEntity(
                deviceKey = deviceKey,
                occurrenceKey = "$entryId@2026-11-30T$time",
                entryId = entryId,
                profileName = "Werktag",
                scheduledAt = LocalDateTime.parse("2026-11-30T$time").atZone(zone).toInstant().toEpochMilli(),
                executedAt = null,
                actions = ScheduleAction.encode(actions.toList()),
                result = result.name,
                message = null,
                attempts = attempts,
            ),
        )
        if (!result.isFinal) {
            graph.db.schedules().insertEntry(
                ScheduleEntryEntity(
                    id = entryId,
                    profileId = graph.schedules.addProfile(deviceKey, "Werktag"),
                    daysMask = ScheduleEntry.maskOf(workdays),
                    minuteOfDay = LocalTime.parse(time).toSecondOfDay() / 60,
                    actionsJson = ScheduleAction.encode(actions.toList()),
                ),
            )
        }
    }

    @Test fun staleRunningRowWithReachedTargetIsNotWrittenAgain() = runBlocking<Unit> {
        // the earlier write reached the stove (demo default is already 65 °C) before the process died
        insertRow(ExecResult.RUNNING, ScheduleAction.WaterSetpoint(BigDecimal(65)))
        at("06:05")
        graph.runner.run()
        val row = log().single()
        assertEquals(ExecResult.ALREADY_SET.name, row.result)
        assertEquals(1, row.attempts)
        assertEquals(0, eepromWrites())
    }

    @Test fun staleRunningRowWithOpenTargetIsReadThenWrittenOnce() = runBlocking<Unit> {
        insertRow(ExecResult.RUNNING, ScheduleAction.WaterSetpoint(BigDecimal(72)))
        at("06:05")
        // stove unreachable: the read fails, so nothing may be written
        graph.demo.offline = true
        assertTrue(graph.runner.run().retryPending)
        assertEquals(ExecResult.RETRY.name, log().single().result)
        assertEquals(0, eepromWrites())
        graph.demo.offline = false
        at("06:06")
        graph.runner.run()
        assertEquals(ExecResult.SUCCESS.name, log().single().result)
        assertEquals(1, eepromWrites())
        assertEquals(0, BigDecimal(72).compareTo(view().waterSetpoint?.value))
        at("06:07")
        graph.runner.run()
        assertEquals(1, eepromWrites())
    }

    @Test fun staleRunningRowStaysUntouchedWhileRecent() = runBlocking<Unit> {
        insertRow(ExecResult.RUNNING, ScheduleAction.WaterSetpoint(BigDecimal(72)))
        at("05:55")
        graph.runner.run()
        assertEquals(ExecResult.RUNNING.name, log().single().result)
        assertEquals(0, eepromWrites())
    }

    @Test fun retryRowWithReachedTargetIsNotWrittenAgain() = runBlocking<Unit> {
        insertRow(ExecResult.RETRY, ScheduleAction.WaterSetpoint(BigDecimal(65)), attempts = 1)
        at("05:52")
        graph.runner.run()
        val row = log().single()
        assertEquals(ExecResult.ALREADY_SET.name, row.result)
        assertEquals(2, row.attempts)
        assertEquals(0, eepromWrites())
    }

    @Test fun retryRowWithOpenTargetIsWrittenOnceAfterRead() = runBlocking<Unit> {
        insertRow(ExecResult.RETRY, ScheduleAction.WaterSetpoint(BigDecimal(72)), attempts = 1)
        graph.demo.offline = true
        at("05:52")
        graph.runner.run()
        assertEquals(0, eepromWrites())
        graph.demo.offline = false
        at("05:53")
        graph.runner.run()
        assertEquals(ExecResult.SUCCESS.name, log().single().result)
        assertEquals(1, eepromWrites())
    }

    private suspend fun rowOf(entryId: Long) = log().single { it.entryId == entryId }

    /** Records the order in which log rows are updated (all rows share the same test clock time). */
    private fun recordUpdateOrder(): () -> List<Long> {
        val sql = graph.db.openHelper.writableDatabase
        sql.execSQL("CREATE TABLE update_order (seq INTEGER PRIMARY KEY AUTOINCREMENT, entryId INTEGER)")
        sql.execSQL(
            "CREATE TRIGGER record_update AFTER UPDATE ON execution_log " +
                "BEGIN INSERT INTO update_order (entryId) VALUES (NEW.entryId); END",
        )
        return {
            sql.query("SELECT entryId FROM update_order ORDER BY seq").use { c ->
                buildList { while (c.moveToNext()) add(c.getLong(0)) }
            }
        }
    }

    @Test fun staleOnIsNotReplayedAfterALaterOffHasRun() = runBlocking<Unit> {
        insertRow(ExecResult.RUNNING, ScheduleAction.Power(true))
        val off = addEntry("05:55", ScheduleAction.Power(false))
        at("05:55")
        graph.runner.run()
        assertEquals(ExecResult.ALREADY_SET.name, rowOf(off).result)
        at("06:05")
        assertEquals(0, graph.runner.run().executed)
        assertEquals(ExecResult.SUPERSEDED.name, rowOf(99).result)
        assertEquals(StoveState.OFF, view().state)
    }

    @Test fun staleOnIsNotSentBeforeALaterOffThatIsDueInTheSameRun() = runBlocking<Unit> {
        insertRow(ExecResult.RUNNING, ScheduleAction.Power(true))
        val off = addEntry("06:05", ScheduleAction.Power(false))
        at("06:05")
        graph.runner.run()
        assertEquals(ExecResult.SUPERSEDED.name, rowOf(99).result)
        assertEquals(ExecResult.ALREADY_SET.name, rowOf(off).result)
        assertEquals(StoveState.OFF, view().state)
    }

    @Test fun retryKeepsOnlyActionsThatNoLaterRowHandled() = runBlocking<Unit> {
        insertRow(ExecResult.RUNNING, ScheduleAction.Power(true), ScheduleAction.WaterSetpoint(BigDecimal(72)))
        insertRow(ExecResult.SKIPPED, ScheduleAction.Power(false), time = "05:55", entryId = 100)
        at("06:05")
        graph.runner.run()
        val row = rowOf(99)
        assertEquals(ExecResult.SUCCESS.name, row.result, row.message)
        assertEquals(listOf(ScheduleAction.WaterSetpoint(BigDecimal(72))), ScheduleAction.decode(row.actions))
        assertEquals(StoveState.OFF, view().state)
        assertEquals(0, BigDecimal(72).compareTo(view().waterSetpoint?.value))
    }

    @Test fun olderStaleSetpointDoesNotRevertANewerRetry() = runBlocking<Unit> {
        insertRow(ExecResult.RUNNING, ScheduleAction.WaterSetpoint(BigDecimal(72)))
        insertRow(ExecResult.RETRY, ScheduleAction.WaterSetpoint(BigDecimal(70)), attempts = 1, time = "05:51", entryId = 100)
        at("06:05")
        graph.runner.run()
        assertEquals(ExecResult.SUPERSEDED.name, rowOf(99).result)
        assertEquals(ExecResult.SUCCESS.name, rowOf(100).result)
        assertEquals(1, eepromWrites())
        assertEquals(0, BigDecimal(70).compareTo(view().waterSetpoint?.value))
    }

    @Test fun retryAndStaleRunningRowsAreProcessedInScheduledOrder() = runBlocking<Unit> {
        insertRow(ExecResult.RETRY, ScheduleAction.PowerLevel(BigDecimal(4)), attempts = 1, time = "05:51", entryId = 100)
        insertRow(ExecResult.RUNNING, ScheduleAction.WaterSetpoint(BigDecimal(72)))
        val order = recordUpdateOrder()
        at("06:05")
        graph.runner.run()
        assertEquals(listOf(99L, 100L), order())
    }

    /** An 'On' at 06:00 fails because the stove is offline; returns its entry, waiting for another attempt. */
    private suspend fun pendingOn(): ScheduleEntry {
        val id = addEntry("06:00", ScheduleAction.Power(true))
        graph.demo.offline = true
        at("06:00:10")
        assertTrue(graph.runner.run().retryPending)
        assertEquals(ExecResult.RETRY.name, log().single().result)
        graph.demo.offline = false
        return graph.schedules.entry(id)!!
    }

    /** Runs at [time]: the only log row must end as skipped, with no stove access and no failure notification. */
    private suspend fun assertWithdrawn(time: String = "06:05") {
        val readsBefore = reads
        at(time)
        val report = graph.runner.run()
        val row = log().single()
        assertEquals(0, graph.demo.writeCalls)
        assertEquals(ExecResult.SKIPPED.name, row.result, row.message)
        assertEquals("not run: no longer planned", row.message)
        assertEquals(0, report.executed)
        assertFalse(report.retryPending)
        assertEquals(readsBefore, reads)
        assertTrue(notifications().isEmpty())
        assertEquals(StoveState.OFF, view().state)
    }

    @Test fun retryIsDroppedAfterItsEntryWasDeleted() = runBlocking<Unit> {
        graph.schedules.deleteEntry(pendingOn().id)
        assertWithdrawn()
    }

    @Test fun retryIsDroppedAfterItsEntryWasDisabled() = runBlocking<Unit> {
        graph.schedules.setEntryEnabled(pendingOn().id, false)
        assertWithdrawn()
    }

    @Test fun retryIsDroppedAfterItsProfileWasDeactivated() = runBlocking<Unit> {
        graph.schedules.updateProfile(pendingOn().profileId, active = false)
        assertWithdrawn()
    }

    @Test fun retryIsDroppedAfterSkipToday() = runBlocking<Unit> {
        pendingOn()
        assertTrue(graph.schedules.toggleSkipDay(deviceKey, clock.now.atZone(zone).toLocalDate()))
        assertWithdrawn()
    }

    @Test fun retryIsDroppedAfterItsActionWasReplaced() = runBlocking<Unit> {
        graph.schedules.saveEntry(pendingOn().copy(actions = listOf(ScheduleAction.Power(false))))
        assertWithdrawn()
    }

    @Test fun withdrawnRetryOutsideTheWindowIsNotReportedAsFailure() = runBlocking<Unit> {
        graph.schedules.deleteEntry(pendingOn().id)
        assertWithdrawn("09:00")
    }

    @Test fun staleRunningRowIsDroppedAfterItsEntryWasDeleted() = runBlocking<Unit> {
        insertRow(ExecResult.RUNNING, ScheduleAction.Power(true))
        graph.schedules.deleteEntry(99)
        assertWithdrawn()
    }

    @Test fun retryStillRunsWhileItsEntryIsPlanned() = runBlocking<Unit> {
        pendingOn()
        at("06:05")
        graph.runner.run()
        assertEquals(ExecResult.SUCCESS.name, log().single().result)
        assertEquals(1, graph.demo.writeCalls)
    }

    @Test fun retryKeepsOnlyActionsThatAreStillPartOfTheEntry() = runBlocking<Unit> {
        val water = ScheduleAction.WaterSetpoint(BigDecimal(72))
        insertRow(ExecResult.RETRY, ScheduleAction.Power(true), water, ScheduleAction.PowerLevel(BigDecimal(4)), attempts = 1)
        // 'On' removed, level changed, water setpoint kept
        val entry = graph.schedules.entry(99)!!
        graph.schedules.saveEntry(entry.copy(actions = listOf(water, ScheduleAction.PowerLevel(BigDecimal(2)))))
        val levelBefore = view().powerLevel
        at("05:55")
        graph.runner.run()
        val row = log().single()
        assertEquals(ExecResult.SUCCESS.name, row.result, row.message)
        assertEquals(listOf<ScheduleAction>(water), ScheduleAction.decode(row.actions))
        assertEquals(1, graph.demo.writeCalls)
        val v = view()
        assertEquals(StoveState.OFF, v.state)
        assertEquals(0, BigDecimal(72).compareTo(v.waterSetpoint?.value))
        assertEquals(levelBefore, v.powerLevel)
    }

    @Test fun modeActionNeedsExpertViewAtExecution() = runBlocking<Unit> {
        graph.settings.update { it.copy(expertMode = true) }
        addEntry("06:00", ScheduleAction.SetMode("eco_stop_set", "1", expert = true), ScheduleAction.WaterSetpoint(BigDecimal(70)))
        at("06:00:10")
        graph.runner.run()
        assertEquals(ExecResult.SUCCESS.name, log().single().result, log().single().message)
        assertEquals(0, BigDecimal.ONE.compareTo(view().reading.value("eco_stop_set")))
        // the next day with expert view switched off: the mode is skipped, the temperature still set
        graph.settings.update { it.copy(expertMode = false) }
        graph.repository.execute(StoveCommand.SetValue("temp_water_set", BigDecimal(65)), deviceKey = deviceKey, awaitConfirmation = true)
        graph.repository.execute(
            StoveCommand.SetValue("eco_stop_set", BigDecimal.ZERO, expertConfirmed = true),
            deviceKey = deviceKey,
            awaitConfirmation = true,
        )
        clock.now = LocalDateTime.parse("2026-12-01T06:00:10").atZone(zone).toInstant()
        graph.runner.run()
        val row = log().first()
        assertEquals(ExecResult.PARTIAL.name, row.result)
        assertTrue(row.message!!.contains("expert view is off"))
        assertEquals(0, BigDecimal.ZERO.compareTo(view().reading.value("eco_stop_set")))
        assertEquals(0, BigDecimal(70).compareTo(view().waterSetpoint?.value))
    }

    private companion object {
        const val OFF_NOT_ALLOWED = "Nicht ausgeschaltet: Im aktuellen Betriebszustand nicht erlaubt. Bitte den Ofen prüfen."
    }
}
