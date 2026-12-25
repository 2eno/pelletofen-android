package app.pelletofen.core.demo

import app.pelletofen.core.command.CommandPlanner
import app.pelletofen.core.command.StoveCommand
import app.pelletofen.core.register.StoveReading
import app.pelletofen.core.safety.Protection
import app.pelletofen.core.safety.RegisterProtection
import app.pelletofen.core.stove.StoveState
import app.pelletofen.core.stove.StoveView
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

class DemoStoveTest {
    private val t0 = Instant.parse("2026-12-01T06:00:00Z")
    private val stove = DemoStove(t0, ZoneOffset.UTC)

    private fun view(at: Instant) = StoveView(StoveReading(stove.map, stove.read(at), at))

    private fun send(at: Instant, command: StoveCommand) {
        val writes = CommandPlanner.plan(view(at), command)
        stove.write(at, writes.map { it.offset }, writes.map { it.mask }, writes.map { it.raw })
    }

    @Test fun startsOffWithValues() {
        val v = view(t0)
        assertEquals(StoveState.OFF, v.state)
        assertEquals("temp_water_get", v.waterTemperature?.key)
        assertEquals(0, BigDecimal(65).compareTo(v.waterSetpoint?.value))
        assertEquals("temp_air_get", v.roomTemperature?.key)
        assertEquals(listOf("P1", "P2", "P3", "P4", "P5"), v.powerOptions.map { it.label })
        assertTrue(v.canTurnOn)
    }

    @Test fun ignitionSequenceAndShutdown() {
        send(t0, StoveCommand.TurnOn)
        assertEquals(StoveState.STARTING, view(t0.plusSeconds(5)).state)
        val working = view(t0.plusSeconds(120))
        assertEquals(StoveState.HEATING, working.state)
        assertEquals("WORK", working.statusText)
        assertTrue(working.flueGasTemperature!!.value!! > BigDecimal(60))
        send(t0.plusSeconds(120), StoveCommand.TurnOff)
        assertEquals(StoveState.SHUTTING_DOWN, view(t0.plusSeconds(130)).state)
        assertEquals(StoveState.OFF, view(t0.plusSeconds(200)).state)
    }

    @Test fun writesSetpointsThroughCodec() {
        send(t0, StoveCommand.SetValue("temp_water_set", BigDecimal(72)))
        send(t0, StoveCommand.SetValue("temp_air_set", BigDecimal("22.5")))
        val v = view(t0.plusSeconds(1))
        assertEquals(0, BigDecimal(72).compareTo(v.waterSetpoint?.value))
        assertEquals(0, BigDecimal("22.5").compareTo(v.roomSetpoint?.value))
    }

    @Test fun clockSyncChangesStoveClock() {
        val v = view(t0)
        assertEquals(0, BigDecimal(6).compareTo(v.reading.value("clock_hour_set")))
        assertEquals(0, BigDecimal(2026).compareTo(v.reading.value("calendar_year_set")))
        val sync = StoveCommand.SetClock(LocalDateTime.of(2026, 12, 1, 8, 30))
        assertEquals(false, CommandPlanner.isConfirmed(sync, v))
        send(t0, sync)
        val after = view(t0.plusSeconds(60))
        assertEquals(0, BigDecimal(8).compareTo(after.reading.value("clock_hour_set")))
        assertEquals(0, BigDecimal(31).compareTo(after.reading.value("clock_minute_set")))
        assertEquals(true, CommandPlanner.isConfirmed(sync, view(t0.plusSeconds(4))))
        assertEquals(true, CommandPlanner.isConfirmed(sync, view(t0.plusSeconds(90))))
    }

    @Test fun alarmBlocksSwitchingOn() {
        stove.triggerAlarm(t0, 2)
        val v = view(t0)
        assertEquals(StoveState.ALARM, v.state)
        assertEquals("AL 02 IGNITION FAILED", v.alarmText)
        assertTrue(!v.canTurnOn)
    }

    @Test fun demoMapHasExpertRegisters() {
        assertEquals(Protection.EXPERT, RegisterProtection.classify(stove.map["coclea_load_set"]!!))
        assertEquals(Protection.EXPERT, RegisterProtection.classify(stove.map["temp_pump_start_set"]!!))
        assertEquals(Protection.SAFE, RegisterProtection.classify(stove.map["temp_water_set"]!!))
        assertEquals(Protection.EXPERT, RegisterProtection.classify(stove.map["chrono_p1_start_set"]!!))
        assertEquals(Protection.SAFE, RegisterProtection.classify(stove.map["clock_hour_set"]!!))
        assertEquals(Protection.SAFE, RegisterProtection.classify(stove.map["power_set"]!!))
        assertEquals(Protection.SAFE, RegisterProtection.classify(stove.map["temp_air_set"]!!))
        assertEquals(Protection.SAFE, RegisterProtection.classify(stove.map["status_managed_get"]!!))
        assertEquals(Protection.EXPERT, RegisterProtection.classify(stove.map["probe_correct_set"]!!))
        assertEquals(Protection.READ_ONLY, RegisterProtection.classify(stove.map["temp_water_enable"]!!))
        assertEquals(Protection.READ_ONLY, RegisterProtection.classify(stove.map["temp_water_get"]!!))
    }
}
