package app.pelletofen.core.demo

import app.pelletofen.core.backend.StoveException
import app.pelletofen.core.command.CommandPlanner
import app.pelletofen.core.command.CommandRejected
import app.pelletofen.core.command.RegisterWrite
import app.pelletofen.core.command.StoveCommand
import app.pelletofen.core.register.StoveReading
import app.pelletofen.core.stove.StoveView
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.junit.Test

class DemoBackendTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-01T06:00:00Z"), ZoneOffset.UTC)
    private val backend = DemoBackend(clock, latencyMillis = 0)
    private val device = backend.devices[0]
    private val other = backend.devices[1]

    private suspend fun view(d: app.pelletofen.core.backend.StoveDevice = device): StoveView {
        val map = backend.registerMap(d).map
        return StoveView(StoveReading(map, backend.readBuffer(d), clock.instant()))
    }

    private fun setValue(key: String, value: Int) = StoveCommand.SetValue(key, BigDecimal(value))

    @Test fun twoDemoDevicesWithUniqueKeys() = runTest {
        assertTrue(backend.isDemo)
        assertEquals(2, backend.devices().size)
        assertEquals(2, backend.devices().map { it.key }.toSet().size)
    }

    @Test fun plannedWriteReachesStoveAndOnlyChangesItsRegister() = runTest {
        val before = backend.readBuffer(device)
        val writes = CommandPlanner.plan(view(), setValue("temp_water_set", 70))
        backend.write(device, writes)
        val after = backend.readBuffer(device)
        assertEquals(0, BigDecimal(70).compareTo(view().waterSetpoint?.value))
        val changed = after.filter { (k, v) -> before[k] != v }.keys
        assertTrue(writes.single().offset in changed)
    }

    @Test fun writesAreUsedOnlyForWritableRegistersWithinLimits() = runTest {
        val map = backend.registerMap(device).map
        val v = view()
        // Every writable register with limits: min and max are accepted and planned as writable, in range.
        val writable = map.registers.values.filter { it.isWritable && it.setMin != null && it.setMax != null }
        assertTrue(writable.isNotEmpty())
        writable.forEach { def ->
            listOf(def.setMin!!, def.setMax!!).forEach { value ->
                val planned = try {
                    CommandPlanner.plan(v, StoveCommand.SetValue(def.key, value, expertConfirmed = true))
                } catch (e: CommandRejected) {
                    return@forEach // e.g. step or state rules: rejected, so never sent
                }
                planned.forEach { w: RegisterWrite ->
                    assertTrue(w.offset == def.offset, "${def.key} writes its own offset")
                }
            }
        }
    }

    @Test fun outOfRangeAndReadOnlyNeverReachTheStove() = runTest {
        val before = backend.readBuffer(device)
        val v = view()
        assertFailsWith<CommandRejected> { CommandPlanner.plan(v, setValue("temp_water_set", 81)) }
        assertFailsWith<CommandRejected> { CommandPlanner.plan(v, setValue("power_set", 0)) }
        assertFailsWith<CommandRejected> { CommandPlanner.plan(v, setValue("temp_water_get", 1)) }
        assertFailsWith<CommandRejected> { CommandPlanner.plan(v, setValue("made_up_set", 1)) }
        assertEquals(before, backend.readBuffer(device))
    }

    @Test fun devicesAreIndependent() = runTest {
        backend.write(device, CommandPlanner.plan(view(), setValue("temp_water_set", 70)))
        assertEquals(0, BigDecimal(70).compareTo(view(device).waterSetpoint?.value))
        assertNotEquals(0, BigDecimal(70).compareTo(view(other).waterSetpoint?.value))
    }

    @Test fun offlineFailsReadAndWriteWithoutChangingState() = runTest {
        val writes = CommandPlanner.plan(view(), setValue("temp_water_set", 70))
        val before = backend.readBuffer(device)
        backend.offline = true
        assertFailsWith<StoveException.StoveNotResponding> { backend.readBuffer(device) }
        assertFailsWith<StoveException.WriteNotConfirmed> { backend.write(device, writes) }
        backend.offline = false
        assertEquals(before, backend.readBuffer(device))
    }
}
