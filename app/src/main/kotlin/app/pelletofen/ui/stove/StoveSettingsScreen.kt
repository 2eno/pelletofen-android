package app.pelletofen.ui.stove

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.pelletofen.R
import app.pelletofen.core.register.RegisterValue
import app.pelletofen.core.safety.Protection
import app.pelletofen.core.safety.RegisterGroups
import app.pelletofen.core.settings.Control
import app.pelletofen.core.settings.SettingItem
import app.pelletofen.data.settings.TemperatureUnit
import app.pelletofen.ui.components.ChoiceEditor
import app.pelletofen.ui.components.CommandStatus
import app.pelletofen.ui.components.NumberEditor
import app.pelletofen.ui.components.StoveTopBar
import app.pelletofen.ui.components.Units
import app.pelletofen.ui.components.errorText
import java.math.BigDecimal
import java.time.Duration
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** A pending write that needs the expert confirmation dialog. */
private data class PendingExpertWrite(val item: SettingItem, val value: BigDecimal)

@Composable
fun StoveSettingsScreen(onOpenRegisters: (String?) -> Unit, viewModel: StoveSettingsViewModel = hiltViewModel()) {
    val ui by viewModel.state.collectAsStateWithLifecycle()
    val expert = ui.settings.expertMode
    val unit = ui.settings.temperatureUnit
    var expanded by rememberSaveable { mutableStateOf(setOf("temp", "power", RegisterGroups.CLOCK)) }
    var pending by remember { mutableStateOf<PendingExpertWrite?>(null) }
    var askExpert by remember { mutableStateOf(false) }
    val busy = ui.stove.command?.isFinished == false

    fun write(item: SettingItem, value: BigDecimal) {
        if (item.protection == Protection.EXPERT) pending = PendingExpertWrite(item, value) else viewModel.setValue(item, value, false)
    }

    Scaffold(
        topBar = {
            StoveTopBar(stringResource(R.string.stove_title), ui.stove.devices, ui.stove.selected, viewModel::selectDevice)
        },
    ) { padding ->
        PullToRefreshBox(ui.stove.refreshing, viewModel::refresh, Modifier.fillMaxSize().padding(padding)) {
            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize().testTag("stove_settings"),
            ) {
                item {
                    ExpertCard(expert, onToggle = { if (it) askExpert = true else viewModel.setExpertMode(false) })
                }
                ui.stove.command?.let { command ->
                    item {
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp)) { CommandStatus(command, unit, viewModel::dismissCommand) }
                        }
                    }
                }
                ui.stove.error?.let { item { Text(errorText(it), color = MaterialTheme.colorScheme.error) } }
                ui.clock?.let { clock -> item { ClockCard(clock, busy, viewModel::syncClock) } }
                if (ui.stove.reading == null) {
                    item { Text(stringResource(R.string.dash_loading_values)) }
                }
                ui.groups.forEach { group ->
                    val open = group.id in expanded
                    item(key = "group_${group.id}") {
                        GroupHeader(group.id, group.items.size, open) {
                            expanded = if (open) expanded - group.id else expanded + group.id
                        }
                    }
                    if (open) {
                        if (group.id == "chrono") item(key = "chrono_hint") { ChronoHint() }
                        items(group.items, key = { it.key }) { item ->
                            SettingRow(item, expert, unit, busy, ui.settings.language) { write(item, it) }
                        }
                    }
                }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { onOpenRegisters(null) }) { Text(stringResource(R.string.stove_register_browser)) }
                        TextButton(onClick = viewModel::reloadRegisterMap) { Text(stringResource(R.string.stove_reload_map)) }
                    }
                }
            }
        }
    }

    if (askExpert) {
        AlertDialog(
            onDismissRequest = { askExpert = false },
            icon = { Icon(Icons.Outlined.WarningAmber, contentDescription = null) },
            title = { Text(stringResource(R.string.expert_enable_title)) },
            text = { Text(stringResource(R.string.expert_enable_text)) },
            confirmButton = {
                Button(
                    onClick = {
                        askExpert = false
                        viewModel.setExpertMode(true)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("expert_confirm"),
                ) { Text(stringResource(R.string.expert_enable_confirm)) }
            },
            dismissButton = { TextButton(onClick = { askExpert = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }

    pending?.let { p ->
        val old = p.item.known
        AlertDialog(
            onDismissRequest = { pending = null },
            icon = { Icon(Icons.Outlined.WarningAmber, contentDescription = null) },
            title = { Text(stringResource(R.string.expert_write_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.expert_write_register, p.item.def.name ?: p.item.key, p.item.key), fontWeight = FontWeight.SemiBold)
                    Text(stringResource(R.string.expert_write_old, Units.value(p.item.def, old, unit)))
                    Text(stringResource(R.string.expert_write_new, Units.value(p.item.def, p.value, unit)), modifier = Modifier.testTag("expert_new_value"))
                    Text(stringResource(R.string.expert_write_text), style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        pending = null
                        viewModel.setValue(p.item, p.value, expertConfirmed = true)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("expert_write_confirm"),
                ) { Text(stringResource(R.string.expert_write_confirm)) }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
private fun ExpertCard(expert: Boolean, onToggle: (Boolean) -> Unit) {
    Card(
        colors = if (expert) {
            CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer)
        } else {
            CardDefaults.cardColors()
        },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.expert_title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(if (expert) R.string.expert_on_text else R.string.expert_off_text), style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = expert, onCheckedChange = onToggle, modifier = Modifier.testTag("expert_switch"))
        }
    }
}

@Composable
private fun ClockCard(clock: StoveClockInfo, busy: Boolean, onSync: () -> Unit) {
    val fmt = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Schedule, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.clock_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            }
            Text(stringResource(R.string.clock_stove, clock.stoveTime?.let { fmt.format(it) } ?: "–"), modifier = Modifier.testTag("stove_clock"))
            Text(stringResource(R.string.clock_phone, fmt.format(clock.phoneTime)))
            clock.stoveTime?.let {
                val minutes = Duration.between(it, clock.phoneTime).toMinutes()
                if (kotlin.math.abs(minutes) > 2) {
                    Text(pluralStringResource(R.plurals.clock_difference, minutes.toInt(), minutes), color = MaterialTheme.colorScheme.error)
                }
            }
            Button(onClick = onSync, enabled = !busy, modifier = Modifier.testTag("clock_sync")) { Text(stringResource(R.string.clock_sync)) }
            Text(stringResource(R.string.clock_hint), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun GroupHeader(id: String, count: Int, open: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { stateDescription = if (open) "open" else "closed" }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "${groupTitle(id)} ($count)",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null)
    }
}

@Composable
fun groupTitle(id: String): String = when (id) {
    "temp" -> stringResource(R.string.group_temp)
    "power" -> stringResource(R.string.group_power)
    "chrono" -> stringResource(R.string.group_chrono)
    RegisterGroups.CLOCK -> stringResource(R.string.group_clock)
    "es", "eco" -> stringResource(R.string.group_eco)
    "vent", "fan" -> stringResource(R.string.group_fan)
    "canalization" -> stringResource(R.string.group_canalization)
    "status" -> stringResource(R.string.group_status)
    "alarms" -> stringResource(R.string.group_alarms)
    "ore" -> stringResource(R.string.group_hours)
    "pellet" -> stringResource(R.string.group_pellet)
    RegisterGroups.OTHER -> stringResource(R.string.group_other)
    else -> id.uppercase()
}

@Composable
private fun ChronoHint() {
    Text(stringResource(R.string.chrono_generic_hint), style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun SettingRow(item: SettingItem, expert: Boolean, unit: TemperatureUnit, busy: Boolean, language: String, onWrite: (BigDecimal) -> Unit) {
    val editable = item.editable(expert)
    val current = item.known
    Card(Modifier.fillMaxWidth().testTag("setting_${item.key}")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(item.def.name ?: item.key, style = MaterialTheme.typography.titleSmall)
            Text(item.key, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (item.protection == Protection.EXPERT) {
                    AssistChip(
                        onClick = {},
                        label = { Text(stringResource(if (expert) R.string.chip_expert else R.string.chip_expert_locked)) },
                        leadingIcon = { Icon(Icons.Outlined.Lock, contentDescription = null) },
                    )
                }
                if (item.def.isEeprom) {
                    AssistChip(onClick = {}, label = { Text(stringResource(R.string.chip_eeprom)) }, leadingIcon = {
                        Icon(Icons.Outlined.Memory, contentDescription = null)
                    })
                }
            }
            val valueText = when (val v = item.value) {
                is RegisterValue.Known -> item.def.describe(v.value, language) ?: Units.value(item.def, v.value, unit)
                RegisterValue.Unknown -> stringResource(R.string.value_unknown)
                RegisterValue.Missing -> "–"
            }
            Text(stringResource(R.string.setting_current, valueText), style = MaterialTheme.typography.bodyMedium)
            if (current != null && item.control != Control.ReadOnly) {
                when (val control = item.control) {
                    is Control.Toggle -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.setting_active), modifier = Modifier.weight(1f))
                        Switch(
                            checked = current.compareTo(control.on) == 0,
                            onCheckedChange = { onWrite(if (it) control.on else control.off) },
                            enabled = editable && !busy,
                            modifier = Modifier.testTag("toggle_${item.key}"),
                        )
                    }
                    is Control.Choice -> ChoiceEditor(control.options, current, editable && !busy, item.def.name ?: item.key, "choice_${item.key}", onWrite)
                    is Control.Number -> if (editable) {
                        Column(Modifier.widthIn(max = 520.dp)) { NumberEditor(item.def, current, unit, busy, "num_${item.key}", onApply = onWrite) }
                    } else {
                        Text(
                            stringResource(
                                R.string.dash_range,
                                Units.value(item.def, control.min, unit),
                                Units.value(item.def, control.max, unit),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Control.ReadOnly -> Unit
                }
            }
            if (!editable && item.protection == Protection.EXPERT) {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.setting_locked), style = MaterialTheme.typography.bodySmall) },
                    leadingContent = { Icon(Icons.Outlined.Lock, contentDescription = null) },
                    colors = androidx.compose.material3.ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                )
            }
        }
    }
}
