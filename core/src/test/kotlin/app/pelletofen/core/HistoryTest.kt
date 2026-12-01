package app.pelletofen.core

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
            Measurement(Instant.parse("2026-12-01T05:00:00Z"), 62.0, 65.0, 135.5, 3.0, 3.0, 21.25, "HEATING"),
            Measurement(Instant.parse("2026-12-01T05:01:00Z"), null, 65.0, null, null, null, null, "OFF, \"x\""),
        )
        val csv = HistoryCsv.format(rows, ZoneId.of("Europe/Berlin"))
        val lines = csv.split("\r\n")
        assertEquals("timestamp,local_time,state,water_c,water_setpoint_c,flue_gas_c,power_level,real_power,room_c", lines[0])
        assertEquals("2026-12-01T05:00:00Z,2026-12-01 06:00:00,HEATING,62,65,135.50,3,3,21.25", lines[1])
        assertEquals("2026-12-01T05:01:00Z,2026-12-01 06:01:00,\"OFF, \"\"x\"\"\",,65,,,,", lines[2])
    }

    @Test fun downsampleKeepsExtremes() {
        val values = (0 until 1000).map { if (it == 500) 99.0 else (it % 10).toDouble() }
        val reduced = Downsample.buckets(values, 100) { it }
        assertTrue(reduced.size <= 102)
        assertTrue(99.0 in reduced)
        assertEquals(values, Downsample.buckets(values, 2000) { it })
    }
}
