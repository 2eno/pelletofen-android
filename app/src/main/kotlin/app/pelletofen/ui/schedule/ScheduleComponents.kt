package app.pelletofen.ui.schedule

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import app.pelletofen.R
import app.pelletofen.core.schedule.ScheduleAction
import app.pelletofen.core.schedule.ScheduleCalculator
import app.pelletofen.core.schedule.ScheduleEntry
import app.pelletofen.core.schedule.ScheduleSet
import app.pelletofen.core.schedule.ScheduleTargets
import app.pelletofen.data.schedule.ExecResult
import app.pelletofen.data.settings.TemperatureUnit
import app.pelletofen.ui.components.Units
import app.pelletofen.ui.theme.LocalStatusColors
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

fun dayShort(day: DayOfWeek): String = day.getDisplayName(TextStyle.SHORT, Locale.getDefault()).removeSuffix(".")

fun dayLong(day: DayOfWeek): String = day.getDisplayName(TextStyle.FULL, Locale.getDefault())

/** "Mo–Fr", "Sa, So", "täglich" … */
@Composable
fun daysLabel(days: Set<DayOfWeek>): String {
    val sorted = DayOfWeek.entries.filter { it in days }
    return when {
        sorted.size == 7 -> stringResource(R.string.days_daily)
        sorted.isEmpty() -> stringResource(R.string.days_none)
        sorted.size > 2 && sorted.zipWithNext().all { (a, b) -> b.value == a.value + 1 } -> "${dayShort(sorted.first())}–${dayShort(sorted.last())}"
        else -> sorted.joinToString(", ") { dayShort(it) }
    }
}

@Composable
private fun invalidActionLabel(): String = stringResource(R.string.action_invalid_short)

@Composable
fun actionLabel(action: ScheduleAction, unit: TemperatureUnit, targets: ScheduleTargets?, language: String): String = when (action) {
    is ScheduleAction.Power -> stringResource(if (action.on) R.string.action_on_short else R.string.action_off_short)
    is ScheduleAction.WaterSetpoint -> action.decimal?.let { stringResource(R.string.action_water_short, Units.temperature(it, unit)) } ?: invalidActionLabel()
    is ScheduleAction.RoomSetpoint -> action.decimal?.let { stringResource(R.string.action_room_short, Units.roomSetpoint(it, unit)) } ?: invalidActionLabel()
    is ScheduleAction.PowerLevel -> action.decimal?.let {
        stringResource(R.string.action_level_short, targets?.power?.describe(it, language) ?: it.stripTrailingZeros().toPlainString())
    } ?: invalidActionLabel()
    is ScheduleAction.SetMode -> action.decimal?.let {
        val def = targets?.modes?.firstOrNull { m -> m.key == action.key }
        "${def?.name ?: action.key}: ${def?.describe(it, language) ?: action.value}"
    } ?: invalidActionLabel()
}

@Composable
fun actionsLabel(actions: List<ScheduleAction>, unit: TemperatureUnit, targets: ScheduleTargets?, language: String): String =
    actions.sortedBy { it.type.ordinal }.map { actionLabel(it, unit, targets, language) }.joinToString(" · ")

@Composable
fun resultLabel(result: String): String = stringResource(
    when (runCatching { ExecResult.valueOf(result) }.getOrNull()) {
        ExecResult.RUNNING -> R.string.result_running
        ExecResult.SUCCESS -> R.string.result_success
        ExecResult.ALREADY_SET -> R.string.result_already
        ExecResult.PARTIAL -> R.string.result_partial
        ExecResult.FAILED -> R.string.result_failed
        ExecResult.UNCONFIRMED -> R.string.result_unconfirmed
        ExecResult.SKIPPED -> R.string.result_skipped
        ExecResult.PAUSED_ALARM -> R.string.result_paused_alarm
        ExecResult.PAUSED_USER -> R.string.result_paused_user
        ExecResult.MISSED -> R.string.result_missed
        ExecResult.SUPERSEDED -> R.string.result_superseded
        ExecResult.RETRY -> R.string.result_retry
        null -> R.string.stove_state_unknown
    },
)

@Composable
fun resultColor(result: String): Color {
    val c = LocalStatusColors.current
    return when (runCatching { ExecResult.valueOf(result) }.getOrNull()) {
        ExecResult.SUCCESS, ExecResult.ALREADY_SET -> MaterialTheme.colorScheme.primary
        ExecResult.FAILED, ExecResult.UNCONFIRMED, ExecResult.PAUSED_ALARM, ExecResult.PARTIAL -> c.alarm.first
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
}

/** Kind of marker in the week view. */
private fun markerKind(entry: ScheduleEntry): Int = when {
    entry.actions.any { it is ScheduleAction.Power && it.on } -> 0
    entry.actions.any { it is ScheduleAction.Power && !it.on } -> 1
    else -> 2
}

/**
 * Week view (timeline) of the effective entries of the week of [weekStart], exceptions included.
 * Each day row has a text description for TalkBack.
 */
@Composable
fun WeekTimeline(set: ScheduleSet, weekStart: LocalDate, today: LocalDate, unit: TemperatureUnit, targets: ScheduleTargets?, language: String) {
    val onColor = MaterialTheme.colorScheme.primary
    val offColor = MaterialTheme.colorScheme.outline
    val valueColor = MaterialTheme.colorScheme.tertiary
    val grid = MaterialTheme.colorScheme.outlineVariant
    val todayColor = MaterialTheme.colorScheme.primary
    Column {
        Box(Modifier.fillMaxWidth().padding(start = 56.dp).clearAndSetSemantics { }) {
            listOf(0, 6, 12, 18, 24).forEach { h ->
                Text(
                    "$h",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.align(BiasAlignment(horizontalBias = -1f + 2f * h / 24f, verticalBias = 0f)),
                )
            }
        }
        for (offset in 0L..6L) {
            val date = weekStart.plusDays(offset)
            val entries = ScheduleCalculator.entriesFor(date, set).sortedBy { it.second.time }
            val description = "${dayLong(date.dayOfWeek)} ${date.dayOfMonth}.${date.monthValue}.: " +
                if (entries.isEmpty()) {
                    stringResource(R.string.week_no_actions)
                } else {
                    entries.map { (_, e) ->
                        "${e.time} ${actionsLabel(e.actions, unit, targets, language)}"
                    }.joinToString("; ")
                }
            Row(
                Modifier.fillMaxWidth().height(36.dp).clearAndSetSemantics { contentDescription = description },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${dayShort(date.dayOfWeek)} ${date.dayOfMonth}.",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (date == today) todayColor else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.width(56.dp),
                )
                Canvas(Modifier.weight(1f).height(28.dp)) {
                    val w = size.width
                    val y = size.height / 2
                    drawLine(grid, Offset(0f, y), Offset(w, y), strokeWidth = 2f)
                    for (h in 0..24 step 6) {
                        val x = w * h / 24f
                        drawLine(grid, Offset(x, 4f), Offset(x, size.height - 4f), strokeWidth = 1f)
                    }
                    // heating periods between ON and OFF of the day (visual hint)
                    var onAt: Float? = null
                    entries.forEach { (_, e) ->
                        val x = w * (e.time.toSecondOfDay() / 86_400f)
                        when (markerKind(e)) {
                            0 -> onAt = onAt ?: x
                            1 -> onAt?.let {
                                drawLine(onColor.copy(alpha = 0.35f), Offset(it, y), Offset(x, y), strokeWidth = 10f)
                                onAt = null
                            }
                        }
                    }
                    onAt?.let { drawLine(onColor.copy(alpha = 0.35f), Offset(it, y), Offset(w, y), strokeWidth = 10f) }
                    entries.forEach { (_, e) ->
                        val x = w * (e.time.toSecondOfDay() / 86_400f)
                        val color = when (markerKind(e)) {
                            0 -> onColor
                            1 -> offColor
                            else -> valueColor
                        }
                        drawCircle(color, radius = 9f, center = Offset(x, y))
                    }
                }
            }
        }
    }
}

fun BigDecimal.coerce(min: BigDecimal?, max: BigDecimal?): BigDecimal = when {
    min != null && this < min -> min
    max != null && this > max -> max
    else -> this
}
