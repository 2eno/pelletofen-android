package app.pelletofen.core.register

import app.pelletofen.core.TestMaps
import java.math.BigDecimal
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Test

class RegisterMapTest {
    private val map = TestMaps.sample()

    @Test fun selectsMapByIdAndNormalizesKeys() {
        assertTrue("status_get" in map)
        assertTrue("STATUS_GET" in map)
        assertFalse("other_get" in map)
        // registers without key or offset are skipped
        assertNull(map["no_offset_get"])
    }

    @Test fun parsesNumbersGivenAsStrings() {
        val def = map["temp_water_set"]!!
        assertEquals(0, BigDecimal(55).compareTo(def.setMin))
        assertEquals(0, BigDecimal(80).compareTo(def.setMax))
        assertEquals("°C", def.unit)
        assertTrue(def.isEeprom)
        assertTrue(def.isWritable)
    }

    @Test fun missingMapIdFails() {
        val response = Json.parseToJsonElement(TestMaps.responseText()).jsonObject
        assertFailsWith<RegisterMapException> { RegisterMapParser.selectRegisters(response, "123") }
    }

    @Test fun eepromDerivedFromOffset() {
        assertTrue(map["power_set"]!!.isEeprom)
        assertFalse(map["temp_water_get"]!!.isEeprom)
    }

    @Test fun languagesAndOptions() {
        val status = map["status_get"]!!
        assertEquals(setOf("ENG", "GER"), status.languages)
        assertEquals("BETRIEB", status.describe(BigDecimal(4), "GER"))
        // ALARM has no German text in this map → language fallback is per register, not per value
        assertNull(status.describe(BigDecimal(8), "GER"))
        assertEquals("ALARM", status.describe(BigDecimal(8), "ENG"))
        // unknown language → ENG
        assertEquals("WORK", status.describe(BigDecimal(4), "ITA"))
        assertEquals(0, BigDecimal(85).compareTo(map["status_managed_get"]!!.valueForText("on")))
    }

    @Test fun enableRegisterWithEnableValues() {
        // hydraulic type 3 → puffer registers enabled, water registers disabled
        val reading = StoveReading(map, mapOf(32828 to 3L, 3 to 21L, 74 to 140L), Instant.EPOCH)
        assertFalse(reading.isEnabled("temp_water_get"))
        assertTrue(reading.isEnabled("temp_water_puffer_get"))
        assertTrue(reading.isEnabled("temp_water_puffer_set"))
        // registers without enable register are always enabled
        assertTrue(reading.isEnabled("power_set"))
    }

    @Test fun unreadableEnableRegisterDisables() {
        val reading = StoveReading(map, mapOf(32828 to 0x8000L), Instant.EPOCH)
        assertFalse(reading.isEnabled("temp_water_get"))
    }

    @Test fun readingValues() {
        val reading = StoveReading(map, mapOf(33 to 4L, 74 to 141L, 33017 to 0x8000L), Instant.EPOCH)
        assertEquals("WORK", reading.description("status_get", "ENG"))
        assertEquals(0, BigDecimal("70.5").compareTo(reading.value("temp_water_puffer_get")))
        assertEquals(RegisterValue.Unknown, reading.registerValue("clock_hour_set"))
        assertEquals(RegisterValue.Missing, reading.registerValue("temp_water_get"))
        assertEquals(RegisterValue.Missing, reading.registerValue("does_not_exist"))
        assertNotNull(reading.value("status_get"))
    }

    @Test fun aliasesAndCanonicalKeys() {
        assertEquals("temp_air_get", RegisterMap.canonicalKey("temp_air2_get"))
        assertEquals("vent_front_set", RegisterMap.canonicalKey("vent_front2_set"))
        assertEquals("canalization_dx_get", RegisterMap.canonicalKey("canalization_2dx_get"))
        // numeric segments are kept
        assertEquals("canalization_1_set", RegisterMap.canonicalKey("canalization_1_set"))
        assertEquals("fan2_mode_set", RegisterMap.canonicalKey("fan2_mode_set"))
        assertEquals("temp_water_enable", RegisterMap.withRole("temp_water_set", "enable"))
        val aliasMap = RegisterMap(
            listOf("temp_air2_get", "temp_air3_get", "temp_air_get").map { RegisterDef(it, 1) },
        )
        assertEquals(listOf("temp_air3_get", "temp_air_get", "temp_air2_get"), aliasMap.aliases("temp_air3_get"))
    }
}
