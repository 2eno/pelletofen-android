package app.pelletofen.core.settings

import app.pelletofen.core.demo.DemoStove
import app.pelletofen.core.register.StoveReading
import app.pelletofen.core.safety.Protection
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.junit.Test

class SettingsModelTest {
    private val t0 = Instant.parse("2026-12-01T06:00:00Z")
    private val stove = DemoStove(t0, ZoneOffset.UTC)
    private val reading = StoveReading(stove.map, stove.read(t0), t0)
    private val groups = SettingsModel.groups(reading, "GER")
    private fun item(key: String) = groups.flatMap { it.items }.first { it.key == key }

    @Test fun onlyWritableEnabledRegistersGroupedByPrefix() {
        val keys = groups.flatMap { it.items }.map { it.key }
        assertTrue(keys.all { it.endsWith("_set") })
        assertFalse("temp_water_get" in keys)
        // puffer registers are disabled by the hydraulic type → hidden
        assertFalse("temp_water_puffer_set" in keys)
        assertTrue("temp_water_set" in keys)
        assertEquals(listOf("temp", "power", "chrono", "clock"), groups.map { it.id }.take(4))
        assertEquals(
            listOf("calendar_day_set", "calendar_day_week_set", "calendar_month_set", "calendar_year_set", "clock_hour_set", "clock_minute_set"),
            groups.first { it.id == "clock" }.items.map { it.key },
        )
    }

    @Test fun controlsFromRegisterMap() {
        assertIs<Control.Number>(item("temp_water_set").control)
        assertEquals(BigDecimal("0.5"), (item("temp_air_set").control as Control.Number).step)
        val power = item("power_set").control
        assertIs<Control.Choice>(power)
        assertEquals(listOf("Stufe 1", "Stufe 2", "Stufe 3", "Stufe 4", "Stufe 5"), power.options.map { it.label })
        assertIs<Control.Toggle>(item("chrono_general_enable_set").control)
        assertIs<Control.Toggle>(item("cicalino_set").control)
    }

    @Test fun protectionLevels() {
        assertTrue(item("temp_water_set").editable(expertMode = false))
        assertEquals(Protection.EXPERT, item("coclea_load_set").protection)
        assertFalse(item("coclea_load_set").editable(expertMode = false))
        assertTrue(item("coclea_load_set").editable(expertMode = true))
        assertFalse(item("chrono_p1_start_set").editable(expertMode = false))
    }

    @Test fun textExportListsAllRegisters() {
        val text = RegisterExport.text(stove.map, reading, "ENG", listOf("Test"))
        assertTrue(text.startsWith("# Test"))
        assertTrue(text.contains("temp_water_set [offset 32896, SET, 55..80, step 1, mask 0xFF, eeprom, safe] = 65 (raw 65)"))
        assertTrue(text.contains("status_get [offset 33, GET, 0..255, step 1, mask 0xFFFF, read_only] = 0 (raw 0) \"OFF\""))
        assertTrue(text.contains("temp_water_puffer_set") && text.contains("(disabled)"))
        assertEquals(stove.map.size, text.lines().count { it.contains(" [offset ") })
    }
}
