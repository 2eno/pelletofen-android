package app.pelletofen.ui.dashboard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.pelletofen.R
import app.pelletofen.core.command.StoveCommand
import app.pelletofen.core.register.RegisterDef
import app.pelletofen.core.stove.StoveKeys
import app.pelletofen.core.stove.StoveState
import app.pelletofen.core.stove.StoveView
import app.pelletofen.core.stove.TemperatureValue
import app.pelletofen.data.repo.CommandProgress
import app.pelletofen.data.repo.Session
import app.pelletofen.data.settings.TemperatureUnit
import app.pelletofen.ui.components.StoveTopBar
import app.pelletofen.ui.components.Times
import app.pelletofen.ui.components.Units
import app.pelletofen.ui.components.errorText
import app.pelletofen.ui.components.relativeTime
import app.pelletofen.ui.components.stateColors
import app.pelletofen.ui.components.stateLabel
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.delay

@Composable
fun DashboardScreen(
    confirmToggleRequested: Boolean,
    onToggleRequestHandled: () -> Unit,
    onOpenSchedules: () -> Unit,
    viewModel: DashboardViewModel = hiltViewModel(),
) {
    val ui by viewModel.state.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    val minutes = ui.settings.pollIntervalMinutes
    LaunchedEffect(minutes, ui.stove.selectedKey) {
        if (ui.stove.selectedKey == null) return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val interval = if (minutes > 0) Duration.ofMinutes(minutes.toLong()) else Duration.ofDays(3650)
            viewModel.refreshIfStale(interval)
            while (minutes > 0) {
                delay(interval.toMillis())
                viewModel.refreshIfStale(interval)
            }
        }
    }
    DashboardContent(ui, viewModel, confirmToggleRequested, onToggleRequestHandled, onOpenSchedules)
}

@Composable
fun DashboardContent(
    ui: DashboardUi,
    actions: DashboardActions,
    confirmToggleRequested: Boolean = false,
    onToggleRequestHandled: () -> Unit = {},
    onOpenSchedules: () -> Unit = {},
    now: Instant = Instant.now(),
) {
    val stove = ui.stove
    val view = stove.view
    val unit = ui.settings.temperatureUnit
    var confirm by remember { mutableStateOf<StoveCommand?>(null) }
    var menu by remember { mutableStateOf(false) }

    LaunchedEffect(confirmToggleRequested, view?.canTurnOn, view?.canTurnOff) {
        if (confirmToggleRequested && view != null) {
            confirm = when {
                view.canTurnOn -> StoveCommand.TurnOn
                view.canTurnOff -> StoveCommand.TurnOff
                else -> null
            }
            onToggleRequestHandled()
        }
    }

    Scaffold(
        topBar = {
            StoveTopBar(
                title = stringResource(R.string.nav_dashboard),
                devices = stove.devices,
                selected = stove.selected,
                onSelect = actions::selectDevice,
                actions = {
                    IconButton(onClick = actions::refresh, enabled = !stove.refreshing) {
                        Icon(Icons.Outlined.Refresh, contentDescription = stringResource(R.string.action_refresh))
                    }
                    if (stove.session == Session.Demo) {
                        Box {
                            IconButton(onClick = { menu = true }) {
                                Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.demo_menu))
                            }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.demo_alarm_on)) }, onClick = {
                                    menu = false
                                    actions.demoAlarm(true)
                                })
                                DropdownMenuItem(text = { Text(stringResource(R.string.demo_alarm_off)) }, onClick = {
                                    menu = false
                                    actions.demoAlarm(false)
                                })
                                DropdownMenuItem(text = { Text(stringResource(R.string.demo_pellets)) }, onClick = {
                                    menu = false
                                    actions.demoPelletReserve()
                                })
                                DropdownMenuItem(text = { Text(stringResource(R.string.demo_offline)) }, onClick = {
                                    menu = false
                                    actions.demoOffline()
                                })
                            }
                        }
                    }
                },
            )
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = stove.refreshing,
            onRefresh = actions::refresh,
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            LazyVerticalStaggeredGrid(
                columns = StaggeredGridCells.Adaptive(340.dp),
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalItemSpacing = 12.dp,
                modifier = Modifier.fillMaxSize().testTag("dashboard"),
            ) {
                if (stove.session == Session.Demo) {
                    item(span = StaggeredGridItemSpan.FullLine) { DemoHint() }
                }
                if (view?.alarmActive == true) {
                    item(span = StaggeredGridItemSpan.FullLine) { AlarmBanner(view, onOpenSchedules) }
                }
                if (stove.offline) {
                    item(span = StaggeredGridItemSpan.FullLine) {
                        Banner(
                            Icons.Outlined.CloudOff,
                            stringResource(R.string.dash_offline_title),
                            stringResource(R.string.dash_offline_text),
                            actions::refresh,
                        )
                    }
                } else if (stove.error != null) {
                    item(span = StaggeredGridItemSpan.FullLine) {
                        Banner(Icons.Outlined.ErrorOutline, stringResource(R.string.dash_error_title), errorText(stove.error), actions::refresh)
                    }
                }
                when {
                    stove.selected == null -> item(span = StaggeredGridItemSpan.FullLine) { NoDevice(stove.loadingDevices, actions::reloadDevices) }
                    view == null -> item(span = StaggeredGridItemSpan.FullLine) { Loading(stove.refreshing) }
                    else -> {
                        item {
                            StatusCard(view, stove.command, stove.lastSuccess, now, ui.settings.pollIntervalMinutes, unit, actions) {
                                confirm = it
                            }
                        }
                        view.waterTemperature?.let { water ->
                            item { TemperatureCard(stringResource(R.string.dash_water), water, view.waterSetpoint, unit, stove.command, actions, "water") }
                        } ?: view.waterSetpoint?.let { set ->
                            item { TemperatureCard(stringResource(R.string.dash_water), null, set, unit, stove.command, actions, "water") }
                        }
                        if (view.powerKey != null && view.powerOptions.isNotEmpty()) {
                            item { PowerCard(view, stove.command, actions) }
                        }
                        if (view.roomTemperature != null || view.roomSetpoint != null) {
                            item {
                                TemperatureCard(
                                    stringResource(R.string.dash_room),
                                    view.roomTemperature,
                                    view.roomSetpoint,
                                    unit,
                                    stove.command,
                                    actions,
                                    "room",
                                )
                            }
                        }
                        item { InfoCard(view, unit) }
                    }
                }
            }
        }
    }

    confirm?.let { command ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            icon = { Icon(Icons.Outlined.PowerSettingsNew, contentDescription = null) },
            title = { Text(stringResource(if (command == StoveCommand.TurnOn) R.string.confirm_on_title else R.string.confirm_off_title)) },
            text = { Text(stringResource(if (command == StoveCommand.TurnOn) R.string.confirm_on_text else R.string.confirm_off_text)) },
            confirmButton = {
                Button(
                    onClick = {
                        confirm = null
                        if (command == StoveCommand.TurnOn) actions.turnOn() else actions.turnOff()
                    },
                    modifier = Modifier.testTag("confirm_power"),
                ) {
                    Text(stringResource(if (command == StoveCommand.TurnOn) R.string.action_turn_on else R.string.action_turn_off))
                }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
private fun StatusCard(
    view: StoveView,
    command: CommandProgress?,
    lastSuccess: Instant?,
    now: Instant,
    pollMinutes: Int,
    unit: TemperatureUnit,
    actions: DashboardActions,
    onConfirm: (StoveCommand) -> Unit,
) {
    val (container, content) = stateColors(view.state)
    Card(colors = CardDefaults.cardColors(containerColor = container, contentColor = content), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stateLabel(view.state), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            Text(
                view.statusText ?: "–",
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.testTag("status_text"),
            )
            lastSuccess?.let {
                val stale = pollMinutes > 0 && Duration.between(it, now) > Duration.ofMinutes(pollMinutes * 2L + 1)
                Text(
                    stringResource(R.string.dash_last_update, Times.time(it), relativeTime(it, now)) +
                        if (stale) " · " + stringResource(R.string.dash_stale) else "",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            val busy = command != null && !command.isFinished
            val canToggle = view.canTurnOn || view.canTurnOff
            if (view.hasOnOff && canToggle) {
                Button(
                    onClick = { onConfirm(if (view.canTurnOn) StoveCommand.TurnOn else StoveCommand.TurnOff) },
                    enabled = !busy,
                    // inverted colors of the status card: readable on every status color
                    colors = ButtonDefaults.buttonColors(
                        containerColor = content,
                        contentColor = container,
                        disabledContainerColor = content.copy(alpha = 0.38f),
                        disabledContentColor = container,
                    ),
                    modifier = Modifier.fillMaxWidth().testTag("power_button"),
                ) {
                    Icon(Icons.Outlined.PowerSettingsNew, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(if (view.canTurnOn) R.string.action_turn_on else R.string.action_turn_off))
                }
            } else if (view.hasOnOff) {
                Text(
                    stringResource(R.string.dash_power_unavailable),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.testTag("power_unavailable"),
                )
                Text(stringResource(R.string.dash_power_unavailable_hint), style = MaterialTheme.typography.bodySmall)
            }
            command?.let { CommandStatus(it, unit, actions::dismissCommand) }
        }
    }
}

@Composable
private fun CommandStatus(progress: CommandProgress, unit: TemperatureUnit, onDismiss: () -> Unit) {
    val label = commandLabel(progress.command, unit)
    val (icon, text) = when (progress.phase) {
        CommandProgress.Phase.SENDING -> null to stringResource(R.string.cmd_sending, label)
        CommandProgress.Phase.ACCEPTED -> null to stringResource(R.string.cmd_accepted, label)
        CommandProgress.Phase.CONFIRMED -> Icons.Outlined.CheckCircle to stringResource(R.string.cmd_confirmed, label)
        CommandProgress.Phase.NOT_CONFIRMED -> Icons.Outlined.WarningAmber to stringResource(R.string.cmd_not_confirmed, label)
        CommandProgress.Phase.FAILED, CommandProgress.Phase.REJECTED ->
            Icons.Outlined.ErrorOutline to stringResource(R.string.cmd_failed, label, progress.error?.let { errorText(it) } ?: "")
    }
    HorizontalDivider()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }.testTag("command_status"),
    ) {
        if (icon == null) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Icon(icon, contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        if (progress.isFinished) {
            IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.action_close)) }
        }
    }
    if (progress.eepromOverBudget) {
        Text(stringResource(R.string.cmd_eeprom_over_budget), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun commandLabel(command: StoveCommand, unit: TemperatureUnit): String = when (command) {
    StoveCommand.TurnOn -> stringResource(R.string.action_turn_on)
    StoveCommand.TurnOff -> stringResource(R.string.action_turn_off)
    is StoveCommand.SetClock -> stringResource(R.string.cmd_clock)
    is StoveCommand.SetValue -> when {
        command.key.startsWith("temp_") -> stringResource(R.string.cmd_setpoint, Units.temperature(command.value, unit))
        command.key == StoveKeys.POWER_SET || command.key == StoveKeys.POWER_WOOD_SET ->
            stringResource(R.string.cmd_power, command.value.stripTrailingZeros().toPlainString())
        else -> "${command.key} = ${command.value.stripTrailingZeros().toPlainString()}"
    }
}

/** Current temperature and setpoint with −/+ and slider; the setpoint is sent only on "Übernehmen" (EEPROM). */
@Composable
private fun TemperatureCard(
    title: String,
    current: TemperatureValue?,
    setpoint: TemperatureValue?,
    unit: TemperatureUnit,
    command: CommandProgress?,
    actions: DashboardActions,
    tag: String,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            val currentText = Units.temperature(current?.value, unit)
            Text(
                currentText,
                style = MaterialTheme.typography.displayMedium,
                modifier = Modifier
                    .testTag("${tag}_current")
                    .clearAndSetSemantics { contentDescription = "$title: $currentText" },
            )
            if (setpoint != null) SetpointEditor(setpoint, unit, command, actions, tag)
        }
    }
}

@Composable
private fun SetpointEditor(setpoint: TemperatureValue, unit: TemperatureUnit, command: CommandProgress?, actions: DashboardActions, tag: String) {
    val def: RegisterDef = setpoint.def
    val min = def.setMin ?: return
    val max = def.setMax ?: return
    val step = def.step ?: BigDecimal.ONE
    val current = setpoint.value ?: return
    var draftText by rememberSaveable(setpoint.key, current.toPlainString()) { mutableStateOf(current.toPlainString()) }
    val draft = BigDecimal(draftText)
    val busy = command != null && !command.isFinished
    val changed = draft.compareTo(current) != 0
    fun set(v: BigDecimal) {
        draftText = v.coerceIn(min, max).toPlainString()
    }
    Text(
        stringResource(R.string.dash_setpoint, Units.temperature(current, unit)),
        style = MaterialTheme.typography.bodyLarge,
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = { set(draft - step) }, enabled = draft > min, modifier = Modifier.testTag("${tag}_minus")) {
            Text(
                "−",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.clearAndSetSemantics {
                    contentDescription = "minus"
                },
            )
        }
        Text(
            Units.temperature(draft, unit),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp).testTag("${tag}_draft"),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        OutlinedButton(onClick = { set(draft + step) }, enabled = draft < max, modifier = Modifier.testTag("${tag}_plus")) {
            Text(
                "+",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.clearAndSetSemantics {
                    contentDescription = "plus"
                },
            )
        }
    }
    Slider(
        value = draft.toFloat(),
        onValueChange = { v ->
            val snapped = (BigDecimal(v.toDouble()) - min).divide(step, 0, RoundingMode.HALF_UP) * step + min
            set(snapped)
        },
        valueRange = min.toFloat()..max.toFloat(),
        modifier = Modifier.semantics { stateDescription = Units.temperature(draft, unit) },
    )
    Text(
        stringResource(R.string.dash_range, Units.temperature(min, unit), Units.temperature(max, unit)),
        style = MaterialTheme.typography.bodySmall,
    )
    if (changed) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { actions.setValue(setpoint.key, draft) }, enabled = !busy, modifier = Modifier.testTag("${tag}_apply")) {
                Text(stringResource(R.string.dash_apply, Units.temperature(draft, unit)))
            }
            TextButton(onClick = { draftText = current.toPlainString() }) { Text(stringResource(R.string.action_reset)) }
        }
    }
}

@Composable
private fun PowerCard(view: StoveView, command: CommandProgress?, actions: DashboardActions) {
    val key = view.powerKey ?: return
    val busy = command != null && !command.isFinished
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.dash_power_level), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            Text(view.powerLevelText ?: "–", style = MaterialTheme.typography.headlineSmall)
            val options = view.powerOptions
            if (options.size <= MAX_SEGMENTS) {
                val short = shortLabels(options.map { it.label })
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().testTag("power_levels")) {
                    options.forEachIndexed { index, option ->
                        SegmentedButton(
                            selected = view.powerLevel?.compareTo(option.value) == 0,
                            onClick = { if (view.powerLevel?.compareTo(option.value) != 0) actions.setValue(key, option.value) },
                            enabled = !busy,
                            shape = SegmentedButtonDefaults.itemShape(index, options.size),
                            label = { Text(short[index], maxLines = 1) },
                            modifier = Modifier.semantics { contentDescription = option.label },
                        )
                    }
                }
            } else {
                options.chunked(MAX_SEGMENTS).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        row.forEach { option ->
                            val selected = view.powerLevel?.compareTo(option.value) == 0
                            OutlinedButton(onClick = { if (!selected) actions.setValue(key, option.value) }, enabled = !busy && !selected) {
                                Text(option.label)
                            }
                        }
                    }
                }
            }
            view.realPower?.let {
                Text(stringResource(R.string.dash_real_power, it.stripTrailingZeros().toPlainString()), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun InfoCard(view: StoveView, unit: TemperatureUnit) {
    val rows = buildList {
        view.flueGasTemperature?.let { add(stringResource(R.string.dash_flue) to Units.temperature(it.value, unit)) }
        view.pelletReserveLow?.let {
            add(stringResource(R.string.dash_pellets) to stringResource(if (it) R.string.dash_pellets_low else R.string.dash_pellets_ok))
        }
        StoveKeys.EXTRA_NUMBERS.forEach { key ->
            val def = view.reading.map[key] ?: return@forEach
            if (!view.reading.isEnabled(key)) return@forEach
            val v = view.reading.value(key) ?: return@forEach
            add(extraLabel(key, def) to Units.value(def, v, unit))
        }
    }
    if (rows.isEmpty()) return
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.dash_more), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            rows.forEach { (label, value) ->
                Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
                    Text(label, modifier = Modifier.weight(1f))
                    Text(value, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
private fun extraLabel(key: String, def: RegisterDef): String = when (key) {
    "giri_estrattore_get" -> stringResource(R.string.extra_extractor)
    "pascal_get" -> stringResource(R.string.extra_pressure)
    "ore_lavoro_tot_get" -> stringResource(R.string.extra_hours_total)
    "ore_lavoro_par_get" -> stringResource(R.string.extra_hours_partial)
    "ore_service_get" -> stringResource(R.string.extra_hours_service)
    else -> def.name ?: key
}

@Composable
private fun AlarmBanner(view: StoveView, onOpenSchedules: () -> Unit) {
    val (container, content) = stateColors(StoveState.ALARM)
    Card(colors = CardDefaults.cardColors(containerColor = container, contentColor = content), modifier = Modifier.fillMaxWidth().testTag("alarm_banner")) {
        Column(Modifier.padding(16.dp).semantics { liveRegion = LiveRegionMode.Assertive }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.dash_alarm_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            Text(view.alarmText ?: view.statusText ?: "–", style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(R.string.dash_alarm_hint), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = onOpenSchedules, colors = ButtonDefaults.textButtonColors(contentColor = content)) {
                Text(stringResource(R.string.dash_alarm_schedules), textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline)
            }
        }
    }
}

@Composable
private fun Banner(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, text: String, onRetry: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer),
        modifier = Modifier.fillMaxWidth().testTag("error_banner"),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(text, style = MaterialTheme.typography.bodyMedium)
            }
            TextButton(onClick = onRetry) { Text(stringResource(R.string.action_retry)) }
        }
    }
}

@Composable
private fun DemoHint() {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Science, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.dash_demo_hint), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun NoDevice(loading: Boolean, onRetry: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (loading) {
            CircularProgressIndicator()
            Text(stringResource(R.string.dash_loading_devices))
        } else {
            Text(stringResource(R.string.dash_no_device))
            OutlinedButton(onClick = onRetry) { Text(stringResource(R.string.action_retry)) }
        }
    }
}

@Composable
private fun Loading(refreshing: Boolean) {
    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (refreshing) CircularProgressIndicator()
        Text(stringResource(R.string.dash_loading_values))
    }
}

private const val MAX_SEGMENTS = 6

/** "Stufe 1" … "Stufe 5" → "1" … "5" (the full name is shown above and read by TalkBack). */
internal fun shortLabels(labels: List<String>): List<String> {
    if (labels.size < 2) return labels
    val prefix = labels.reduce { a, b -> a.commonPrefixWith(b) }
    if (prefix.isEmpty() || labels.any { it.length == prefix.length }) return labels
    return labels.map { it.removePrefix(prefix).trim() }
}
