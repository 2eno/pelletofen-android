package app.pelletofen.ui.schedule

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pelletofen.R
import app.pelletofen.core.schedule.DayPlan
import app.pelletofen.core.schedule.DaySegment
import app.pelletofen.core.schedule.Occurrence
import app.pelletofen.core.schedule.Profile
import app.pelletofen.core.schedule.ScheduleAction
import app.pelletofen.core.schedule.ScheduleEntry
import java.math.BigDecimal
import java.time.Instant

private const val MINUTES_PER_DAY = 24 * 60

private fun DaySegment.minutes(): Int = ((to?.toSecondOfDay() ?: 86_400) - from.toSecondOfDay()) / 60

/** "Heute": the planned course of today as blocks, a "now" line and today's entries with their result. */
fun LazyListScope.todayTab(ui: SchedulesUi, onEditEntry: (Long, Long) -> Unit) {
    if (ui.stove.selected == null) {
        item { Text(stringResource(R.string.dash_no_device)) }
        return
    }
    val segments = DayPlan.segments(ui.today, ui.set)
    val entries = DayPlan.entries(ui.today, ui.set)
    item(key = "today_plan") {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(R.string.today_title, "${dayLong(ui.today.dayOfWeek)}, ${ui.today.dayOfMonth}.${ui.today.monthValue}."),
                    style = MaterialTheme.typography.titleMedium,
                )
                val current = segments.lastOrNull { !it.from.isAfter(ui.now) } ?: segments.firstOrNull()
                if (current != null) {
                    Text(
                        stringResource(R.string.today_now, segmentText(current, ui, withEnd = true)),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.testTag("today_now_text"),
                    )
                }
                DayBar(segments, ui, onEditEntry)
                Text(stringResource(R.string.today_plan_hint), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    if (entries.isEmpty()) {
        item(key = "today_empty") { Text(stringResource(R.string.today_empty), modifier = Modifier.testTag("today_empty")) }
    }
    items(entries, key = { "t${it.second.id}" }) { (profile, entry) -> TodayEntryRow(profile, entry, ui, onEditEntry) }
}

@Composable
private fun segmentText(segment: DaySegment, ui: SchedulesUi, withEnd: Boolean): String {
    val unit = ui.settings.temperatureUnit
    val state = when (segment.on) {
        null -> stringResource(R.string.today_unknown)
        false -> stringResource(R.string.today_off)
        true -> listOfNotNull(
            stringResource(R.string.today_heating),
            segment.level?.let { actionLabel(ScheduleAction.PowerLevel(it), unit, ui.targets, ui.settings.language) },
            segment.water?.let { actionLabel(ScheduleAction.WaterSetpoint(it), unit, ui.targets, ui.settings.language) },
        ).joinToString(" · ")
    }
    val end = segment.to
    return if (withEnd && end != null) stringResource(R.string.today_until, state, end.toString()) else state
}

@Composable
private fun DayBar(segments: List<DaySegment>, ui: SchedulesUi, onEditEntry: (Long, Long) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column {
        Box(Modifier.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(8.dp)).testTag("today_bar")) {
            Row(Modifier.fillMaxWidth().fillMaxHeight()) {
                segments.forEachIndexed { i, s ->
                    val (background, content) = when (s.on) {
                        true -> colors.primary to colors.onPrimary
                        false -> colors.surfaceVariant to colors.onSurfaceVariant
                        null -> Color.Transparent to colors.onSurfaceVariant
                    }
                    val label = when (s.on) {
                        // short label (level only), the full text is in the content description
                        true -> s.level?.let { level ->
                            ui.targets?.power?.describe(BigDecimal(level), ui.settings.language) ?: level
                        } ?: stringResource(R.string.today_heating)
                        false -> stringResource(R.string.today_off)
                        null -> ""
                    }
                    val description = "${s.from}–${s.to ?: "24:00"}: ${segmentText(s, ui, withEnd = false)}"
                    val entry = s.entry
                    val profile = s.profile
                    Box(
                        Modifier
                            .weight(s.minutes().coerceAtLeast(1).toFloat())
                            .fillMaxHeight()
                            .background(background)
                            .then(if (s.on == null) Modifier.border(BorderStroke(1.dp, colors.outlineVariant)) else Modifier)
                            .then(
                                if (entry != null && profile != null) {
                                    Modifier.clickable(role = Role.Button) { onEditEntry(profile.id, entry.id) }
                                } else {
                                    Modifier
                                },
                            )
                            .testTag("today_segment_$i")
                            .clearAndSetSemantics { contentDescription = description },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(label, color = content, style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip)
                    }
                    if (i < segments.lastIndex) Box(Modifier.width(1.dp).fillMaxHeight().background(colors.surface))
                }
            }
            val nowBias = -1f + 2f * (ui.now.toSecondOfDay() / 60) / MINUTES_PER_DAY
            Box(
                Modifier
                    .align(BiasAlignment(horizontalBias = nowBias, verticalBias = 0f))
                    .width(3.dp)
                    .fillMaxHeight()
                    .background(colors.error)
                    .testTag("today_now_line"),
            )
        }
        Box(Modifier.fillMaxWidth().padding(top = 2.dp).clearAndSetSemantics { }) {
            listOf(0, 6, 12, 18, 24).forEach { h ->
                Text(
                    "$h",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.align(BiasAlignment(horizontalBias = -1f + 2f * h / 24f, verticalBias = 0f)),
                )
            }
        }
    }
}

@Composable
private fun TodayEntryRow(profile: Profile, entry: ScheduleEntry, ui: SchedulesUi, onEditEntry: (Long, Long) -> Unit) {
    val key = Occurrence(entry, profile, ui.today, Instant.EPOCH).key
    val logged = ui.log.firstOrNull { it.occurrenceKey == key }
    val past = !entry.time.isAfter(ui.now)
    Card(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) { onEditEntry(profile.id, entry.id) }
            .semantics(mergeDescendants = true) { }
            .testTag("today_entry_${entry.id}"),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                entry.time.toString(),
                style = MaterialTheme.typography.titleMedium,
                color = if (past) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.width(64.dp),
            )
            Column(Modifier.weight(1f)) {
                Text(actionsLabel(entry.actions, ui.settings.temperatureUnit, ui.targets, ui.settings.language), style = MaterialTheme.typography.bodyLarge)
                Text(profile.name, style = MaterialTheme.typography.bodySmall)
            }
            when {
                logged != null -> Text(
                    resultLabel(logged.result),
                    color = resultColor(logged.result),
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.labelLarge,
                )
                past -> Text(
                    stringResource(R.string.today_not_logged),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> Text(stringResource(R.string.today_planned), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}
