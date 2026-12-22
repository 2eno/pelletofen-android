package app.pelletofen.ui.history

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import app.pelletofen.R
import app.pelletofen.core.history.BurnStats
import app.pelletofen.core.history.Measurement
import app.pelletofen.core.history.StateDurations
import app.pelletofen.core.stove.StoveState
import app.pelletofen.ui.components.stateColors
import app.pelletofen.ui.components.stateLabel
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Operating state over time as colored bands, with the time per state as legend (text, not only color). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StateTimeline(rows: List<Measurement>, from: Instant, to: Instant, zone: ZoneId) {
    val span = Duration.between(from, to)
    val maxGap = if (span <= Duration.ofDays(1)) Duration.ofMinutes(45) else Duration.ofHours(3)
    val durations = StateDurations.of(rows, to, maxGap)
    val states = StoveState.entries.filter { (durations[it.name] ?: Duration.ZERO) > Duration.ZERO }
    val colors = StoveState.entries.associateWith { stateColors(it).first }
    val labels = StoveState.entries.associateWith { stateLabel(it) }
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val grid = MaterialTheme.colorScheme.outlineVariant
    val outline = MaterialTheme.colorScheme.outline
    val locale = LocalConfiguration.current.locales[0]
    val timeFmt = DateTimeFormatter.ofPattern(if (span <= Duration.ofDays(1)) "HH:mm" else "EEE", locale).withZone(zone)
    fun hm(d: Duration) = "${d.toHours()} h ${d.toMinutes() % 60} min"
    val summary = states.joinToString(", ") { "${labels[it]}: ${hm(durations[it.name] ?: Duration.ZERO)}" }
    Column {
        Canvas(Modifier.fillMaxWidth().height(56.dp).clearAndSetSemantics { contentDescription = summary }) {
            val left = 8.dp.toPx()
            val w = size.width - 2 * left
            val barTop = 4.dp.toPx()
            val barH = 28.dp.toPx()
            val total = span.toMillis().toFloat().coerceAtLeast(1f)
            fun x(t: Instant) = left + w * (Duration.between(from, t).toMillis() / total).coerceIn(0f, 1f)
            drawRect(grid, Offset(left, barTop), Size(w, barH))
            rows.forEachIndexed { i, m ->
                val end = rows.getOrNull(i + 1)?.timestamp ?: to
                val capped = if (Duration.between(m.timestamp, end) > maxGap) m.timestamp.plus(maxGap) else end
                val state = runCatching { StoveState.valueOf(m.state) }.getOrDefault(StoveState.UNKNOWN)
                val x0 = x(m.timestamp)
                val x1 = x(capped)
                if (x1 > x0) drawRect(colors.getValue(state), Offset(x0, barTop), Size(x1 - x0, barH))
            }
            drawRect(outline, Offset(left, barTop), Size(w, barH), style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
            val steps = if (span <= Duration.ofDays(1)) 4 else 7
            for (i in 0 until steps) {
                val t = from.plusMillis(span.toMillis() * i / steps)
                val label = measurer.measure(timeFmt.format(t), labelStyle)
                drawText(label, topLeft = Offset((x(t) - label.size.width / 2).coerceAtLeast(0f), barTop + barH + 4.dp.toPx()))
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            states.forEach { s ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(12.dp).clip(RoundedCornerShape(3.dp)).background(colors.getValue(s)))
                    Spacer(Modifier.width(4.dp))
                    Text("${labels[s]} ${hm(durations[s.name] ?: Duration.ZERO)}", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        if (states.isEmpty()) {
            Text(stringResource(R.string.history_empty), style = MaterialTheme.typography.bodySmall)
        } else {
            Text(
                stringResource(R.string.history_burn_stats, BurnStats.starts(rows), BurnStats.alarms(rows)),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("burn_stats"),
            )
        }
    }
}
