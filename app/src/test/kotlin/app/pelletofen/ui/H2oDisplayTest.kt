package app.pelletofen.ui

import app.pelletofen.core.demo.DemoStove
import app.pelletofen.core.stove.StoveKeys
import app.pelletofen.data.settings.TemperatureUnit
import app.pelletofen.ui.components.Units
import java.math.BigDecimal
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The stove shows "H2O" for a room setpoint of 40.5 °C; the app does the same. */
class H2oDisplayTest {
    private val roomSet = DemoStove(Instant.parse("2026-12-01T10:00:00Z")).map["temp_air_set"]!!

    @Test fun roomSetpointOf405IsShownAsH2o() {
        assertEquals("H2O", Units.roomSetpoint(BigDecimal("40.5"), TemperatureUnit.CELSIUS))
        assertEquals("H2O", Units.roomSetpoint(BigDecimal("40.50"), TemperatureUnit.FAHRENHEIT))
        assertEquals("H2O", Units.value(roomSet, BigDecimal("40.5"), TemperatureUnit.CELSIUS))
    }

    @Test fun otherValuesStayNumbers() {
        assertEquals("21 °C", Units.roomSetpoint(BigDecimal(21), TemperatureUnit.CELSIUS))
        assertEquals("40 °C", Units.roomSetpoint(BigDecimal(40), TemperatureUnit.CELSIUS))
        assertEquals("21 °C", Units.value(roomSet, BigDecimal(21), TemperatureUnit.CELSIUS))
        // the actual room temperature and the water setpoint are never relabelled
        assertEquals("40.5 °C", Units.temperature(BigDecimal("40.5"), TemperatureUnit.CELSIUS))
        val water = DemoStove(Instant.parse("2026-12-01T10:00:00Z")).map["temp_water_set"]!!
        assertEquals("40.5 °C", Units.value(water, BigDecimal("40.5"), TemperatureUnit.CELSIUS))
    }

    @Test fun onlyRoomSetpointKeysCount() {
        assertTrue(StoveKeys.isRoomSetpoint("temp_air_set"))
        assertTrue(StoveKeys.isRoomSetpoint("temp_air2_set"))
        assertFalse(StoveKeys.isRoomSetpoint("temp_air_get"))
        assertFalse(StoveKeys.isRoomSetpoint("temp_water_set"))
    }
}
