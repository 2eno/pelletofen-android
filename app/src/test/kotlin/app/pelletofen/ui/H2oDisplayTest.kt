package app.pelletofen.ui

import app.pelletofen.core.demo.DemoStove
import app.pelletofen.core.register.EncodedValue
import app.pelletofen.core.register.RegisterDef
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

    /** Like temp_air_set of the owner's stove: format "{0}", formula #/2, 6..40, "t-E" for 5 and 5.5. */
    private val ownerRoomSet = RegisterDef(
        key = "temp_air_set",
        offset = 32893,
        mask = 255,
        formula = "#/2",
        formulaInverse = "#*2",
        setMin = BigDecimal(6),
        setMax = BigDecimal(40),
        step = BigDecimal("0.5"),
        formatString = "{0}",
        encVal = listOf(EncodedValue("ENG", BigDecimal(5), "t-E"), EncodedValue("ENG", BigDecimal("5.5"), "t-E")),
        isTemperatureFlag = true,
    )
    private val ownerWaterSet = RegisterDef(key = "temp_water_set", offset = 32896, formatString = "{0}", isTemperatureFlag = true)

    @Test fun ownerStoveRegistersWithoutUnitInFormatString() {
        assertEquals("H2O", Units.value(ownerRoomSet, BigDecimal("40.5"), TemperatureUnit.CELSIUS))
        assertEquals("21.5 °C", Units.value(ownerRoomSet, BigDecimal("21.5"), TemperatureUnit.CELSIUS))
        assertEquals("40 °C", Units.value(ownerRoomSet, BigDecimal(40), TemperatureUnit.CELSIUS))
        assertEquals("t-E", Units.value(ownerRoomSet, BigDecimal("5.5"), TemperatureUnit.CELSIUS))
        // is_temperature makes "{0}" registers show °C / °F
        assertEquals("65 °C", Units.value(ownerWaterSet, BigDecimal(65), TemperatureUnit.CELSIUS))
        assertEquals("149 °F", Units.value(ownerWaterSet, BigDecimal(65), TemperatureUnit.FAHRENHEIT))
    }
}
