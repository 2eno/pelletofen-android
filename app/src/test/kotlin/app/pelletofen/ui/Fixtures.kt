package app.pelletofen.ui

import androidx.work.testing.WorkManagerTestInitHelper
import app.pelletofen.TestGraph
import app.pelletofen.core.backend.StoveDevice
import app.pelletofen.core.command.CommandPlanner
import app.pelletofen.core.command.StoveCommand
import app.pelletofen.core.demo.DemoStove
import app.pelletofen.core.register.StoveReading
import app.pelletofen.core.stove.StoveView
import app.pelletofen.data.repo.Session
import app.pelletofen.data.repo.StoveUiState
import app.pelletofen.ui.schedule.SchedulesViewModel
import app.pelletofen.work.AlarmScheduler
import app.pelletofen.work.WorkScheduler
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneOffset

object Fixtures {
    val t0: Instant = Instant.parse("2026-12-01T06:00:00Z")
    val device = StoveDevice("1", "DEV1", "PROD1", "Wohnzimmer", "AABBCC", "New York 22 kW", true, "99")
    val device2 = StoveDevice("2", "DEV2", "PROD1", "Werkstatt", "DDEEFF", "New York 22 kW", true, "99")

    /** A demo stove view; [heating] runs the simulated ignition first. */
    fun view(heating: Boolean = true, alarm: Boolean = false, pelletsLow: Boolean = false, language: String = "GER"): StoveView {
        val stove = DemoStove(t0, ZoneOffset.UTC, initialWater = 58.0)
        stove.pelletReserve = pelletsLow
        var now = t0
        if (heating) {
            val v = StoveView(StoveReading(stove.map, stove.read(now), now))
            val w = CommandPlanner.plan(v, StoveCommand.TurnOn)
            stove.write(now, w.map { it.offset }, w.map { it.mask }, w.map { it.raw })
            now = now.plusSeconds(240)
        }
        if (alarm) stove.triggerAlarm(now, 3)
        return StoveView(StoveReading(stove.map, stove.read(now), now), language)
    }

    fun state(view: StoveView? = view(), session: Session = Session.Cloud("user@example.com"), error: Throwable? = null) = StoveUiState(
        session = session,
        devices = listOf(device, device2),
        selectedKey = device.key,
        map = view?.reading?.map,
        reading = view?.reading,
        view = view,
        lastSuccess = view?.reading?.timestamp,
        error = error,
        language = "GER",
    )

    fun bd(v: Int) = BigDecimal(v)
}

/** ViewModel of the schedules screen on top of a [TestGraph]. */
fun TestGraph.schedulesViewModel(): SchedulesViewModel {
    WorkManagerTestInitHelper.initializeTestWorkManager(context)
    return SchedulesViewModel(
        repository, schedules, runner, settings, db,
        AlarmScheduler(context, schedules, settings, db, clock, log),
        WorkScheduler(context, settings, schedules, scope),
        notifier, clock, context,
    )
}
