package app.pelletofen.core.history

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One stored measurement (values in °C / register units, null = not available). */
data class Measurement(
    val timestamp: Instant,
    val waterTemp: Double?,
    val waterSetpoint: Double?,
    val flueTemp: Double?,
    val powerLevel: Double?,
    val realPower: Double?,
    val roomTemp: Double?,
    val state: String,
    val roomSetpoint: Double? = null,
    /** Clear text of the status register at that time (e.g. "WORK"). */
    val statusText: String? = null,
    /** All enabled temperature registers (temp_*_get / temp_*_set) at that time. */
    val temps: Map<String, Double> = emptyMap(),
)

/** Replaces NaN and infinite values (corrupt data) with "no value", so display code never has to handle them. */
fun Measurement.finiteOnly(): Measurement {
    fun Double?.ok() = this?.takeIf { it.isFinite() }
    return copy(
        waterTemp = waterTemp.ok(),
        waterSetpoint = waterSetpoint.ok(),
        flueTemp = flueTemp.ok(),
        powerLevel = powerLevel.ok(),
        realPower = realPower.ok(),
        roomTemp = roomTemp.ok(),
        roomSetpoint = roomSetpoint.ok(),
        temps = temps.filterValues { it.isFinite() },
    )
}

object HistoryCsv {
    private val header = listOf(
        "timestamp", "local_time", "state", "status_text", "water_c", "water_setpoint_c", "flue_gas_c", "power_level", "real_power",
        "room_c", "room_setpoint_c", "temperatures",
    )

    /** RFC 4180 CSV with a header line, decimal point and ISO timestamps. */
    fun format(rows: List<Measurement>, zone: ZoneId): String = buildString {
        append(header.joinToString(",")).append("\r\n")
        val local = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT).withZone(zone)
        rows.forEach { m ->
            val fields = listOf(
                m.timestamp.toString(),
                local.format(m.timestamp),
                quote(m.state),
                quote(m.statusText ?: ""),
                num(m.waterTemp),
                num(m.waterSetpoint),
                num(m.flueTemp),
                num(m.powerLevel),
                num(m.realPower),
                num(m.roomTemp),
                num(m.roomSetpoint),
                quote(m.temps.entries.sortedBy { it.key }.joinToString(";") { "${it.key}=${num(it.value)}" }),
            )
            append(fields.joinToString(",")).append("\r\n")
        }
    }

    private fun num(v: Double?): String =
        v?.let { if (it == Math.floor(it) && !it.isInfinite()) it.toLong().toString() else String.format(Locale.ROOT, "%.2f", it) } ?: ""

    private fun quote(s: String): String = if (s.any {
            it == ',' || it == '"' || it == ';' || it == '\n' || it == '\r'
        }
    ) {
        "\"" + s.replace("\"", "\"\"") + "\""
    } else {
        s
    }
}

/** Reduces a series for drawing: at most [maxPoints] points, keeping min and max of each bucket. */
object Downsample {
    fun <T> buckets(points: List<T>, maxPoints: Int, value: (T) -> Double?): List<T> {
        if (points.size <= maxPoints || maxPoints < 4) return points
        val size = points.size.toDouble() / (maxPoints / 2)
        val result = ArrayList<T>(maxPoints)
        var start = 0
        var b = 1
        while (start < points.size) {
            val end = minOf(points.size, (b * size).toInt().coerceAtLeast(start + 1))
            val bucket = points.subList(start, end)
            val withValue = bucket.filter { value(it) != null }
            if (withValue.isEmpty()) {
                result += bucket.first()
            } else {
                val min = withValue.minBy { value(it)!! }
                val max = withValue.maxBy { value(it)!! }
                if (points.indexOf(min) <= points.indexOf(max)) {
                    result += min
                    if (max !== min) result += max
                } else {
                    result += max
                    result += min
                }
            }
            start = end
            b++
        }
        return result
    }
}

/** Burn starts and alarms, to see whether frequent re-ignition (stand-by cycling) goes down. */
object BurnStats {
    private val running = setOf("STARTING", "HEATING")

    /** Changes from a not-running state (off, stand-by, shutting down, alarm) to starting/heating. */
    fun starts(rows: List<Measurement>): Int = rows.zipWithNext().count { (a, b) -> a.state !in running && b.state in running }

    /** Changes into the alarm state. */
    fun alarms(rows: List<Measurement>): Int = rows.zipWithNext().count { (a, b) -> a.state != "ALARM" && b.state == "ALARM" }
}

/** Time spent per operating state (for the state timeline and its description). */
object StateDurations {
    /** Each measurement's state lasts until the next one, at most [maxGap] (longer gaps = no data). */
    fun of(rows: List<Measurement>, until: java.time.Instant, maxGap: java.time.Duration): Map<String, java.time.Duration> {
        val result = LinkedHashMap<String, java.time.Duration>()
        rows.forEachIndexed { i, m ->
            val end = rows.getOrNull(i + 1)?.timestamp ?: until
            val d = java.time.Duration.between(m.timestamp, end).coerceIn(java.time.Duration.ZERO, maxGap)
            result[m.state] = (result[m.state] ?: java.time.Duration.ZERO) + d
        }
        return result
    }
}
