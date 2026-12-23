package app.pelletofen.core.stove

import app.pelletofen.core.TestMaps
import app.pelletofen.core.register.StoveReading
import java.math.BigDecimal
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class StoveViewTest {
    private val map = TestMaps.sample()

    private fun view(vararg raw: Pair<Int, Long>, lang: String = "ENG") = StoveView(StoveReading(map, raw.toMap(), Instant.EPOCH), lang)

    @Test fun picksFirstEnabledNonZeroWaterRegister() {
        // hydraulic type 1: temp_water_* enabled
        val v = view(32828 to 1L, 3 to 62L, 32896 to 65L, 74 to 130L, 32899 to 60L)
        assertEquals("temp_water_get", v.waterTemperature?.key)
        assertEquals("temp_water_set", v.waterSetpoint?.key)
        // hydraulic type 3: puffer
        val p = view(32828 to 3L, 3 to 62L, 32896 to 65L, 74 to 130L, 32899 to 60L)
        assertEquals("temp_water_puffer_get", p.waterTemperature?.key)
        assertEquals(0, BigDecimal(65).compareTo(p.waterTemperature?.value))
        assertEquals("temp_water_puffer_set", p.waterSetpoint?.key)
    }

    @Test fun zeroValuesAreSkipped() {
        val v = view(32828 to 1L, 3 to 0L, 32896 to 65L)
        assertNull(v.waterTemperature)
        assertEquals("temp_water_set", v.waterSetpoint?.key)
    }

    @Test fun statusAndColors() {
        assertEquals(StoveState.HEATING, view(33 to 4L).state)
        assertEquals(StoveState.OFF, view(33 to 0L).state)
        assertEquals(StoveState.ALARM, view(33 to 8L).state)
        assertEquals("WORK", view(33 to 4L).statusText)
        assertEquals("BETRIEB", view(33 to 4L, lang = "GER").statusText)
    }

    @Test fun onOffFollowsEnableRegisters() {
        val off = view(33 to 0L)
        assertTrue(off.canTurnOn)
        assertFalse(off.canTurnOff)
        val work = view(33 to 4L)
        assertFalse(work.canTurnOn)
        assertTrue(work.canTurnOff)
        // final cleaning (6) is in neither list
        val finalCleaning = view(33 to 6L)
        assertFalse(finalCleaning.canTurnOn)
        assertFalse(finalCleaning.canTurnOff)
        assertEquals(0, BigDecimal(85).compareTo(off.onValue!!))
        assertEquals(0, BigDecimal(170).compareTo(off.offValue!!))
    }

    @Test fun alarmUsesEnableRegister() {
        // alarm code set but status not 8/9 → alarm register not active
        assertFalse(view(33 to 4L, 51 to 2L).alarmActive)
        val alarm = view(33 to 8L, 51 to 2L)
        assertTrue(alarm.alarmActive)
        assertEquals("AL 02 NO IGNITION", alarm.alarmText)
        assertFalse(alarm.canTurnOn)
    }

    @Test fun powerOptionsFromLimits() {
        val v = view(32895 to 3L)
        assertEquals("power_set", v.powerKey)
        assertEquals(listOf("1", "2", "3", "4", "5"), v.powerOptions.map { it.label })
        assertEquals("3", v.powerLevelText)
    }

    @Test fun flueGasFallsBackToProbeK() {
        assertEquals("temp_probe_k_get", view(89 to 145L).flueGasTemperature?.key)
    }
}
