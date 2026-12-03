package app.pelletofen.core

import app.pelletofen.core.history.BurnStats
import app.pelletofen.core.history.Downsample
import app.pelletofen.core.history.HistoryCsv
import app.pelletofen.core.history.Measurement
import java.time.Instant
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

class HistoryTest {
    @Test fun csvFormat() {
        val rows = listOf(
            Measurement(
                Instant.parse("2026-12-01T05:00:00Z"), 62.0, 65.0, 135.5, 3.0, 3.0, 21.25, "HEATING", 21.5, "WORK",
                mapOf(
                    "temp_water_get" to 62.0,
                    "temp_water_set" to 65.0,
                ),
            ),
            Measurement(Instant.parse("2026-12-01T05:01:00Z"), null, 65.0, null, null, null, null, "OFF, \"x\""),
        )
        val csv = HistoryCsv.format(rows, ZoneId.of("Europe/Berlin"))
        val lines = csv.split("\r\n")
        assertEquals(
            "timestamp,local_time,state,status_text,water_c,water_setpoint_c,flue_gas_c,power_level,real_power,room_c,room_setpoint_c,temperatures",
            lines[0],
        )
        assertEquals("2026-12-01T05:00:00Z,2026-12-01 06:00:00,HEATING,WORK,62,65,135.50,3,3,21.25,21.50,\"temp_water_get=62;temp_water_set=65\"", lines[1])
        assertEquals("2026-12-01T05:01:00Z,2026-12-01 06:01:00,\"OFF, \"\"x\"\"\",,,65,,,,,,", lines[2])
    }

    @Test fun downsampleKeepsExtremes() {
        val values = (0 until 1000).map { if (it == 500) 99.0 else (it % 10).toDouble() }
        val reduced = Downsample.buckets(values, 100) { it }
        assertTrue(reduced.size <= 102)
        assertTrue(99.0 in reduced)
        assertEquals(values, Downsample.buckets(values, 2000) { it })
    }

    @Test fun stateDurations() {
        val t = Instant.parse("2026-12-01T05:00:00Z")
        fun m(min: Long, state: String) = Measurement(t.plusSeconds(min * 60), null, null, null, null, null, null, state)
        val rows = listOf(m(0, "OFF"), m(10, "STARTING"), m(15, "HEATING"), m(200, "HEATING"))
        val d = app.pelletofen.core.history.StateDurations.of(rows, t.plusSeconds(210 * 60), java.time.Duration.ofMinutes(60))
        assertEquals(10L, d["OFF"]!!.toMinutes())
        assertEquals(5L, d["STARTING"]!!.toMinutes())
        // 15..200 is a gap of 185 min → capped at 60, plus 10 min until the end
        assertEquals(70L, d["HEATING"]!!.toMinutes())
    }

    @Test fun burnStartsAndAlarms() {
        // night of 2 Dec from the owner's history: stand-by cycling, then AL6 and a restart
        val states = listOf(
            "HEATING", "IDLE", "IDLE", "STARTING", "HEATING", "IDLE", "HEATING", "HEATING", "IDLE",
            "STARTING", "HEATING", "ALARM", "ALARM", "SHUTTING_DOWN", "OFF", "STARTING", "HEATING",
        )
        val rows = states.mapIndexed { i, s -> Measurement(Instant.parse("2026-12-02T00:00:00Z").plusSeconds(900L * i), null, null, null, null, null, null, s) }
        assertEquals(4, BurnStats.starts(rows))
        assertEquals(1, BurnStats.alarms(rows))
        assertEquals(0, BurnStats.starts(emptyList()))
    }
}
