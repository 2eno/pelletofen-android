package app.pelletofen.core.register

import java.math.BigDecimal
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class StoveReadingTest {
    private val map = RegisterMap(
        listOf(
            RegisterDef("temp_water_get", offset = 1, formula = "#/2", formatString = "{0}", isTemperatureFlag = true),
            RegisterDef("temp_flue_get", offset = 2, formatString = "{0} °C"),
            RegisterDef("flag_get", offset = 3, formatString = "{0}"),
            RegisterDef("hex_get", offset = 4, isHex = true),
            RegisterDef("masked_get", offset = 5, mask = 0xFF),
            RegisterDef("broken_get", offset = 6, formula = "#/0"),
            RegisterDef(
                "mode_get",
                offset = 7,
                encVal = listOf(EncodedValue("ENG", BigDecimal(1), "ON"), EncodedValue("ITA", BigDecimal(1), "ACCESO")),
            ),
            RegisterDef("sub_enable", offset = 8, type = "ENABLE", enableVal = listOf(BigDecimal(2), BigDecimal(3))),
            RegisterDef("sub_set", offset = 9),
        ),
    )

    private fun reading(vararg raw: Pair<Int, Long>) = StoveReading(map, raw.toMap(), Instant.EPOCH)

    @Test fun missingRegisterAndMissingBufferEntry() {
        val r = reading()
        assertEquals(RegisterValue.Missing, r.registerValue("does_not_exist"))
        assertEquals(RegisterValue.Missing, r.registerValue("temp_water_get"))
        assertNull(r.value("does_not_exist"))
        assertNull(r.value("temp_water_get"))
        assertNull(r.description("does_not_exist", "ENG"))
        assertNull(r.description("mode_get", "ENG"))
    }

    @Test fun readErrorIsUnknownNotZero() {
        val r = reading(1 to ValueCodec.READING_ERROR)
        assertEquals(RegisterValue.Unknown, r.registerValue("temp_water_get"))
        assertNull(r.value("temp_water_get"))
    }

    @Test fun undecodableValuesAreUnknown() {
        assertEquals(RegisterValue.Unknown, reading(4 to 0x2AL).registerValue("hex_get")) // not BCD
        assertEquals(RegisterValue.Unknown, reading(6 to 5L).registerValue("broken_get")) // division by zero
    }

    @Test fun knownValueKeepsRawAndAppliesMask() {
        val known = reading(5 to 0x1234L).registerValue("masked_get") as RegisterValue.Known
        assertEquals(0, BigDecimal(0x34).compareTo(known.value))
        assertEquals(0x1234L, known.raw)
        assertEquals(0, BigDecimal(23).compareTo(reading(4 to 0x23L).value("hex_get")))
    }

    @Test fun outOfRangeRawValuesDoNotCrash() {
        assertEquals(0, BigDecimal(0xFFFF).compareTo(reading(3 to 0xFFFFL).value("flag_get")))
        assertEquals(0, BigDecimal(0).compareTo(reading(3 to 0L).value("flag_get")))
        // raw words beyond 16 bit are masked, negative words too
        reading(3 to 0x1_0000L, 5 to -1L).also {
            assertEquals(0, BigDecimal(0).compareTo(it.value("flag_get")))
            assertEquals(0, BigDecimal(0xFF).compareTo(it.value("masked_get")))
        }
    }

    @Test fun temperatureDetection() {
        // format_string is only "{0}": the flag decides
        assertTrue(map["temp_water_get"]!!.isTemperature)
        assertEquals(0, BigDecimal("21.5").compareTo(reading(1 to 43L).value("temp_water_get")))
        // without flag: degree sign in the unit or temp_ prefix
        assertTrue(map["temp_flue_get"]!!.isTemperature)
        assertEquals("°C", map["temp_flue_get"]!!.unit)
        assertFalse(map["flag_get"]!!.isTemperature)
        assertNull(map["flag_get"]!!.unit)
        assertFalse(RegisterDef("x_get", 0, isTemperatureFlag = false, formatString = "{0} °C").isTemperature)
        assertTrue(RegisterDef("y_get", 0, formatString = "{0} °C").isTemperature)
    }

    @Test fun descriptionFallsBackToEnglish() {
        val r = reading(7 to 1L)
        assertEquals("ACCESO", r.description("mode_get", "ita"))
        assertEquals("ON", r.description("mode_get", "DEU"))
        assertNull(reading(7 to 9L).description("mode_get", "ENG"))
    }

    @Test fun enableRegister() {
        assertTrue(reading().isEnabled("flag_get")) // no enable register → active
        assertFalse(reading().isEnabled("sub_set")) // enable register unreadable → inactive
        assertTrue(reading(8 to 2L).isEnabled("sub_set"))
        assertFalse(reading().isEnableRegisterSatisfied(map["sub_enable"]!!)) // missing → inactive
        assertFalse(reading(8 to ValueCodec.READING_ERROR).isEnableRegisterSatisfied(map["sub_enable"]!!))
        assertFalse(reading(8 to 1L).isEnableRegisterSatisfied(map["sub_enable"]!!))
        assertTrue(reading(8 to 3L).isEnableRegisterSatisfied(map["sub_enable"]!!))
    }

    @Test fun withReplacesBufferOnly() {
        val next = reading(3 to 1L).with(mapOf(3 to 7L), Instant.ofEpochSecond(5))
        assertEquals(0, BigDecimal(7).compareTo(next.value("flag_get")))
        assertEquals(Instant.ofEpochSecond(5), next.timestamp)
    }
}
