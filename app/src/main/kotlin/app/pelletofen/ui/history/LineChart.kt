package app.pelletofen.ui.history

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** Series colors (validated: categorical slots 1 and 2, light and dark steps). */
object ChartColors {
    @Composable
    fun series(index: Int): Color {
        val dark = isSystemInDarkTheme() || MaterialTheme.colorScheme.surface.luminanceApprox() < 0.3f
        return when (index) {
            0 -> if (dark) Color(0xFF338CED) else Color(0xFF257DE0)
            else -> if (dark) Color(0xFFE76624) else Color(0xFFF47230)
        }
    }

    private fun Color.luminanceApprox() = 0.2126f * red + 0.7152f * green + 0.0722f * blue
}

@Immutable
data class ChartSeries(
    val label: String,
    val color: Color,
    val points: List<Pair<Instant, Double>>,
    val dashed: Boolean = false,
    val step: Boolean = false,
)

/**
 * Line chart with one y axis, recessive grid, 2 dp lines, gaps where data is missing, direct
 * labels at the line ends, a legend for two series and a crosshair with values on touch.
 */
@Composable
fun LineChart(
    series: List<ChartSeries>,
    from: Instant,
    to: Instant,
    unit: String,
    zone: ZoneId,
    summary: String,
    formatValue: (Double) -> String,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer()
    val textColor = MaterialTheme.colorScheme.onSurface
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    val grid = MaterialTheme.colorScheme.outlineVariant
    val surface = MaterialTheme.colorScheme.surface
    val tooltipBg = MaterialTheme.colorScheme.inverseSurface
    val tooltipText = MaterialTheme.colorScheme.inverseOnSurface
    val labelStyle = MaterialTheme.typography.labelSmall
    var touchX by remember { mutableStateOf<Float?>(null) }
    val span = Duration.between(from, to)
    val locale = LocalConfiguration.current.locales[0]
    val timeFmt = DateTimeFormatter.ofPattern(if (span <= Duration.ofDays(1)) "HH:mm" else "EEE", locale).withZone(zone)
    val tipFmt = DateTimeFormatter.ofPattern("EEE HH:mm", locale).withZone(zone)
    val values = series.flatMap { s -> s.points.map { it.second } }

    Column(modifier) {
        if (series.size >= 2) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                series.forEach { s ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Canvas(Modifier.size(width = 16.dp, height = 8.dp)) {
                            drawLine(
                                s.color,
                                Offset(0f, size.height / 2),
                                Offset(size.width, size.height / 2),
                                strokeWidth = 2.dp.toPx(),
                                pathEffect = if (s.dashed) PathEffect.dashPathEffect(floatArrayOf(6f, 4f)) else null,
                            )
                        }
                        Spacer(Modifier.width(4.dp))
                        Text(s.label, style = MaterialTheme.typography.labelMedium, color = textColor)
                    }
                }
            }
        }
        if (values.isEmpty()) {
            Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) {
                Text("–", color = secondary)
            }
            return@Column
        }
        val (yMin, yMax, ticks) = niceScale(values.min(), values.max())
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(200.dp)
                .clearAndSetSemantics { contentDescription = summary }
                .pointerInput(series) {
                    detectTapGestures(onPress = {
                        touchX = it.x
                        tryAwaitRelease()
                    })
                }
                .pointerInput(series) {
                    detectDragGestures(onDragEnd = { touchX = null }, onDragCancel = { touchX = null }) { change, _ -> touchX = change.position.x }
                },
        ) {
            val left = 44.dp.toPx()
            val right = 56.dp.toPx()
            val top = 8.dp.toPx()
            val bottom = 20.dp.toPx()
            val w = size.width - left - right
            val h = size.height - top - bottom
            val total = span.toMillis().toFloat().coerceAtLeast(1f)
            fun x(t: Instant) = left + w * (Duration.between(from, t).toMillis() / total)
            fun y(v: Double) = top + h * (1f - ((v - yMin) / (yMax - yMin)).toFloat())

            // grid and y labels
            ticks.forEach { t ->
                val yy = y(t)
                drawLine(grid, Offset(left, yy), Offset(left + w, yy), strokeWidth = 1.dp.toPx())
                val label = measurer.measure(formatValue(t), labelStyle.copy(color = secondary))
                drawText(label, topLeft = Offset(left - label.size.width - 6.dp.toPx(), yy - label.size.height / 2))
            }
            val unitLabel = measurer.measure(unit, labelStyle.copy(color = secondary))
            drawText(unitLabel, topLeft = Offset(0f, 0f))
            // x labels
            val steps = if (span <= Duration.ofDays(1)) 4 else 7
            for (i in 0..steps) {
                val t = from.plusMillis(span.toMillis() * i / steps)
                val label = measurer.measure(timeFmt.format(t), labelStyle.copy(color = secondary))
                val xx = x(t) - label.size.width / 2
                if (i < steps || span > Duration.ofDays(1)) {
                    drawText(label, topLeft = Offset(xx.coerceIn(left - 12.dp.toPx(), left + w - label.size.width), top + h + 4.dp.toPx()))
                }
            }
            // lines with gaps where data is missing
            val gap = if (span <= Duration.ofDays(1)) Duration.ofMinutes(45) else Duration.ofHours(3)
            series.forEach { s ->
                val path = Path()
                var prev: Pair<Instant, Double>? = null
                s.points.forEach { p ->
                    val px = x(p.first)
                    val py = y(p.second)
                    val last = prev
                    when {
                        last == null || Duration.between(last.first, p.first) > gap -> path.moveTo(px, py)
                        s.step -> {
                            path.lineTo(px, y(last.second))
                            path.lineTo(px, py)
                        }
                        else -> path.lineTo(px, py)
                    }
                    prev = p
                }
                drawPath(
                    path,
                    s.color,
                    style = Stroke(
                        width = 2.dp.toPx(),
                        cap = StrokeCap.Round,
                        pathEffect = if (s.dashed) PathEffect.dashPathEffect(floatArrayOf(14f, 8f)) else null,
                    ),
                )
                // direct label at the end of the line (text in text color, swatch carries identity)
                s.points.lastOrNull()?.let { (t, v) ->
                    val lx = x(t)
                    val ly = y(v)
                    drawCircle(surface, radius = 6.dp.toPx(), center = Offset(lx, ly))
                    drawCircle(s.color, radius = 4.dp.toPx(), center = Offset(lx, ly))
                    val label = measurer.measure(formatValue(v), labelStyle.copy(color = textColor))
                    drawText(label, topLeft = Offset((lx + 6.dp.toPx()).coerceAtMost(size.width - label.size.width), ly - label.size.height / 2))
                }
            }
            // crosshair + tooltip
            touchX?.let { tx ->
                val clamped = tx.coerceIn(left, left + w)
                val t = from.plusMillis(((clamped - left) / w * total).toLong())
                drawLine(secondary, Offset(clamped, top), Offset(clamped, top + h), strokeWidth = 1.dp.toPx())
                val lines = series.mapNotNull { s ->
                    s.points.minByOrNull { abs(Duration.between(it.first, t).toMillis()) }?.let { (pt, v) ->
                        drawCircle(s.color, radius = 5.dp.toPx(), center = Offset(x(pt), y(v)))
                        "${s.label}: ${formatValue(v)} $unit"
                    }
                }
                val text = measurer.measure(
                    (listOf(tipFmt.format(t)) + lines).joinToString("\n"),
                    labelStyle.copy(color = tooltipText),
                )
                val boxW = text.size.width + 16.dp.toPx()
                val boxH = text.size.height + 12.dp.toPx()
                val bx = if (clamped + boxW + 8.dp.toPx() > size.width) clamped - boxW - 8.dp.toPx() else clamped + 8.dp.toPx()
                drawRoundRect(tooltipBg, Offset(bx, top), Size(boxW, boxH), CornerRadius(8.dp.toPx()))
                drawText(text, topLeft = Offset(bx + 8.dp.toPx(), top + 6.dp.toPx()))
            }
        }
    }
}

/** Rounded axis bounds and 4–6 ticks. */
fun niceScale(min: Double, max: Double): Triple<Double, Double, List<Double>> {
    var lo = min
    var hi = max
    if (hi - lo < 1e-9) {
        lo -= 1
        hi += 1
    }
    val raw = (hi - lo) / 4
    val magnitude = 10.0.pow(floor(log10(raw)))
    val step = listOf(1.0, 2.0, 2.5, 5.0, 10.0).map { it * magnitude }.first { it >= raw }
    val start = floor(lo / step) * step
    val end = ceil(hi / step) * step
    val ticks = generateSequence(start) { it + step }.takeWhile { it <= end + step / 2 }.toList()
    return Triple(start, end, ticks)
}
