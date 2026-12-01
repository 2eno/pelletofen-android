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
)

object HistoryCsv {
    private val header = listOf("timestamp", "local_time", "state", "water_c", "water_setpoint_c", "flue_gas_c", "power_level", "real_power", "room_c")

    /** RFC 4180 CSV with a header line, decimal point and ISO timestamps. */
    fun format(rows: List<Measurement>, zone: ZoneId): String = buildString {
        append(header.joinToString(",")).append("\r\n")
        val local = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT).withZone(zone)
        rows.forEach { m ->
            val fields = listOf(
                m.timestamp.toString(),
                local.format(m.timestamp),
                quote(m.state),
                num(m.waterTemp),
                num(m.waterSetpoint),
                num(m.flueTemp),
                num(m.powerLevel),
                num(m.realPower),
                num(m.roomTemp),
            )
            append(fields.joinToString(",")).append("\r\n")
        }
    }

    private fun num(v: Double?): String =
        v?.let { if (it == Math.floor(it) && !it.isInfinite()) it.toLong().toString() else String.format(Locale.ROOT, "%.2f", it) } ?: ""

    private fun quote(s: String): String = if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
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
