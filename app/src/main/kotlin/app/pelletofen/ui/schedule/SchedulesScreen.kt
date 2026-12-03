package app.pelletofen.ui.schedule

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.pelletofen.R
import app.pelletofen.core.schedule.DayException
import app.pelletofen.core.schedule.ExceptionKind
import app.pelletofen.core.schedule.Profile
import app.pelletofen.core.schedule.ScheduleAction
import app.pelletofen.data.db.ExecutionLogEntity
import app.pelletofen.ui.components.StoveTopBar
import app.pelletofen.ui.components.Times
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.TemporalAdjusters

private enum class ScheduleTab(val label: Int) {
    PROFILES(R.string.tab_profiles),
    WEEK(R.string.tab_week),
    EXCEPTIONS(R.string.tab_exceptions),
    LOG(R.string.tab_log),
    STOVE_TIMER(R.string.tab_stove_timer),
}

private sealed interface ProfileDialog {
    data object New : ProfileDialog

    data class Rename(val profile: Profile) : ProfileDialog

    data class Copy(val profile: Profile) : ProfileDialog

    data class Delete(val profile: Profile) : ProfileDialog
}

@Composable
fun SchedulesScreen(onEditEntry: (Long, Long) -> Unit, viewModel: SchedulesViewModel = hiltViewModel()) {
    val ui by viewModel.state.collectAsStateWithLifecycle()
    val permissions by viewModel.permissionState.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(ScheduleTab.PROFILES) }
    var dialog by remember { mutableStateOf<ProfileDialog?>(null) }
    var addException by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var exportFormat by remember { mutableStateOf(ExportFormat.HOME_ASSISTANT) }
    val context = LocalContext.current
    val unit = ui.settings.temperatureUnit
    val language = ui.settings.language

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refreshPermissions() }
    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { viewModel.refreshPermissions() }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        uri?.let { viewModel.export(it, exportFormat) }
    }
    val templates = listOf(
        stringResource(R.string.profile_template_workday),
        stringResource(R.string.profile_template_weekend),
        stringResource(R.string.profile_template_holiday),
    )

    Scaffold(
        topBar = {
            StoveTopBar(
                title = stringResource(R.string.nav_schedules),
                devices = ui.stove.devices,
                selected = ui.stove.selected,
                onSelect = viewModel::selectDevice,
                actions = {
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.more_actions)) }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.export_ha)) }, onClick = {
                                menu = false
                                exportFormat = ExportFormat.HOME_ASSISTANT
                                exportLauncher.launch("pelletofen-automations.yaml")
                            })
                            DropdownMenuItem(text = { Text(stringResource(R.string.export_rules_text)) }, onClick = {
                                menu = false
                                exportFormat = ExportFormat.TEXT
                                exportLauncher.launch("pelletofen-zeitplaene.txt")
                            })
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            if (tab == ScheduleTab.PROFILES && ui.stove.selected != null) {
                ExtendedFloatingActionButton(
                    onClick = { dialog = ProfileDialog.New },
                    icon = { Icon(Icons.Outlined.Add, contentDescription = null) },
                    text = { Text(stringResource(R.string.profile_new)) },
                )
            } else if (tab == ScheduleTab.EXCEPTIONS) {
                ExtendedFloatingActionButton(
                    onClick = { addException = true },
                    icon = { Icon(Icons.Outlined.Add, contentDescription = null) },
                    text = { Text(stringResource(R.string.exception_new)) },
                )
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            PrimaryScrollableTabRow(selectedTabIndex = tab.ordinal, edgePadding = 8.dp) {
                ScheduleTab.entries.forEach { t ->
                    Tab(selected = tab == t, onClick = { tab = t }, text = { Text(stringResource(t.label)) })
                }
            }
            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize().testTag("schedules_list"),
            ) {
                statusCards(
                    ui = ui,
                    permissions = permissions,
                    needsExact = viewModel.needsExactAlarmPermission,
                    onPause = viewModel::setPaused,
                    onSkipToday = viewModel::toggleSkipToday,
                    onRequestNotifications = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    },
                    onOpenExactAlarmSettings = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            context.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, "package:${context.packageName}".toUri()))
                        }
                    },
                    onOpenBatterySettings = { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) },
                )
                when (tab) {
                    ScheduleTab.PROFILES -> profilesTab(ui, onEditEntry, viewModel, onDialog = {
                        dialog = it
                    }, onTemplates = { viewModel.addTemplates(templates) })
                    ScheduleTab.WEEK -> item {
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp)) {
                                Text(stringResource(R.string.week_title), style = MaterialTheme.typography.titleMedium)
                                Spacer(Modifier.padding(4.dp))
                                WeekTimeline(ui.set, ui.today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)), ui.today, unit, ui.targets, language)
                                Text(stringResource(R.string.week_legend), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    ScheduleTab.EXCEPTIONS -> exceptionsTab(ui, viewModel::deleteException)
                    ScheduleTab.LOG -> logTab(ui)
                    ScheduleTab.STOVE_TIMER -> stoveTimerTab(ui)
                }
            }
        }
    }

    dialog?.let { d -> ProfileDialogs(d, onDismiss = { dialog = null }, viewModel) }
    if (addException) {
        ExceptionDialog(ui.set.profiles, onDismiss = { addException = false }) {
            addException = false
            viewModel.addException(it)
        }
    }
}

private fun LazyListScope.statusCards(
    ui: SchedulesUi,
    permissions: SchedulesViewModel.PermissionState,
    needsExact: Boolean,
    onPause: (Boolean) -> Unit,
    onSkipToday: () -> Unit,
    onRequestNotifications: () -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
) {
    item(key = "summary") {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.schedules_enabled), style = MaterialTheme.typography.titleMedium)
                        val next = ui.next
                        Text(
                            when {
                                ui.settings.schedulesPaused -> stringResource(R.string.schedules_paused)
                                next != null -> stringResource(
                                    R.string.schedules_next,
                                    Times.dateTime(next.instant),
                                    next.profile.name,
                                    actionsLabel(next.entry.actions, ui.settings.temperatureUnit, ui.targets, ui.settings.language),
                                )
                                else -> stringResource(R.string.schedules_none)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.testTag("next_action"),
                        )
                    }
                    Switch(checked = !ui.settings.schedulesPaused, onCheckedChange = { onPause(!it) }, modifier = Modifier.testTag("schedules_switch"))
                }
                OutlinedButton(onClick = onSkipToday, modifier = Modifier.testTag("skip_today")) {
                    Text(stringResource(if (ui.skippedToday) R.string.schedules_unskip_today else R.string.schedules_skip_today))
                }
            }
        }
    }
    if (ui.stove.view?.alarmActive == true) {
        item(key = "alarm") { HintCard(Icons.Outlined.WarningAmber, stringResource(R.string.schedules_alarm_paused), error = true) }
    }
    if (ui.chrono?.active == true && ui.hasActiveEntries) {
        item(key = "both") { HintCard(Icons.Outlined.WarningAmber, stringResource(R.string.schedules_both_active), error = true) }
    }
    if (!permissions.exactAlarms && needsExact) {
        item(key = "exact") {
            HintCard(
                Icons.Outlined.WarningAmber,
                stringResource(R.string.perm_exact_text),
                error = true,
                action = stringResource(R.string.perm_open),
                onAction = onOpenExactAlarmSettings,
            )
        }
    }
    if (!permissions.notifications) {
        item(key = "notif") {
            HintCard(
                Icons.Outlined.Info,
                stringResource(R.string.perm_notifications_text),
                action = stringResource(R.string.perm_allow),
                onAction = onRequestNotifications,
            )
        }
    }
    if (!permissions.batteryUnrestricted && ui.hasActiveEntries) {
        item(key = "battery") {
            HintCard(
                Icons.Outlined.Info,
                stringResource(R.string.perm_battery_text),
                action = stringResource(R.string.perm_open),
                onAction = onOpenBatterySettings,
            )
        }
    }
    item(key = "honest") { HonestHint() }
    ui.conflicts.takeIf { it.isNotEmpty() }?.let { conflicts ->
        item(key = "conflicts") {
            HintCard(
                Icons.Outlined.WarningAmber,
                stringResource(R.string.schedules_conflicts) + "\n" + conflicts.joinToString("\n") { c ->
                    "${dayShort(c.day)} ${c.time}: " + c.entries.joinToString(", ") { it.first.name }
                },
                error = true,
            )
        }
    }
    if (ui.eepromPerDay * 2 > ui.settings.eepromDailyLimit) {
        item(key = "eeprom") {
            HintCard(Icons.Outlined.WarningAmber, stringResource(R.string.schedules_eeprom_warning, ui.eepromPerDay, ui.settings.eepromDailyLimit))
        }
    }
}

/** The honest hint (schedules run on the phone), collapsed to one line by default. */
@Composable
private fun HonestHint() {
    var open by rememberSaveable { mutableStateOf(false) }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { open = !open },
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
            Icon(Icons.Outlined.Info, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(
                if (open) stringResource(R.string.schedules_honest_hint) else stringResource(R.string.schedules_honest_short),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun HintCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String,
    error: Boolean = false,
    action: String? = null,
    onAction: () -> Unit = {},
) {
    Card(
        colors = if (error) {
            CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer)
        } else {
            CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
            Icon(icon, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(text, style = MaterialTheme.typography.bodyMedium)
                action?.let { TextButton(onClick = onAction) { Text(it) } }
            }
        }
    }
}

private fun LazyListScope.profilesTab(
    ui: SchedulesUi,
    onEditEntry: (Long, Long) -> Unit,
    viewModel: SchedulesViewModel,
    onDialog: (ProfileDialog) -> Unit,
    onTemplates: () -> Unit,
) {
    if (ui.stove.selected == null) {
        item { Text(stringResource(R.string.dash_no_device)) }
        return
    }
    if (ui.set.profiles.isEmpty()) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.profiles_empty))
                Button(onClick = onTemplates, modifier = Modifier.testTag("profile_templates")) { Text(stringResource(R.string.profiles_templates)) }
            }
        }
    }
    items(ui.set.profiles, key = { "p${it.id}" }) { profile ->
        ProfileCard(profile, ui, onEditEntry, viewModel, onDialog)
    }
    if (ui.targets != null) item(key = "preset") { EfficiencyPresetCard(viewModel) }
}

@Composable
private fun EfficiencyPresetCard(viewModel: SchedulesViewModel) {
    val name = stringResource(R.string.preset_efficiency_name)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.preset_efficiency_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.preset_efficiency_text), style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(onClick = { viewModel.addEfficiencyPreset(name) }, modifier = Modifier.testTag("preset_efficiency")) {
                Text(stringResource(R.string.preset_efficiency_button))
            }
        }
    }
}

@Composable
private fun ProfileCard(
    profile: Profile,
    ui: SchedulesUi,
    onEditEntry: (Long, Long) -> Unit,
    viewModel: SchedulesViewModel,
    onDialog: (ProfileDialog) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val entries = ui.set.entries.filter { it.profileId == profile.id }.sortedBy { it.time }
    Card(Modifier.fillMaxWidth().testTag("profile_${profile.name}")) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(profile.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                    Text(
                        stringResource(if (profile.active) R.string.profile_active else R.string.profile_inactive),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(
                    checked = profile.active,
                    onCheckedChange = { viewModel.setProfileActive(profile.id, it) },
                    modifier = Modifier.testTag("profile_active_${profile.name}"),
                )
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.more_actions)) }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.profile_rename)) }, onClick = {
                            menu = false
                            onDialog(ProfileDialog.Rename(profile))
                        })
                        DropdownMenuItem(text = { Text(stringResource(R.string.profile_copy)) }, onClick = {
                            menu = false
                            onDialog(ProfileDialog.Copy(profile))
                        })
                        DropdownMenuItem(text = { Text(stringResource(R.string.action_delete)) }, onClick = {
                            menu = false
                            onDialog(ProfileDialog.Delete(profile))
                        })
                    }
                }
            }
            entries.forEach { e ->
                HorizontalDivider()
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button) { onEditEntry(profile.id, e.id) }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(e.time.toString(), style = MaterialTheme.typography.titleLarge, modifier = Modifier.width(72.dp))
                    Column(Modifier.weight(1f)) {
                        Text(daysLabel(e.days), style = MaterialTheme.typography.labelLarge)
                        Text(
                            actionsLabel(e.actions, ui.settings.temperatureUnit, ui.targets, ui.settings.language),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    Switch(checked = e.enabled, onCheckedChange = { viewModel.setEntryEnabled(e.id, it) })
                }
            }
            TextButton(onClick = { onEditEntry(profile.id, 0) }, modifier = Modifier.testTag("add_entry_${profile.name}")) {
                Icon(Icons.Outlined.Add, contentDescription = null)
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.entry_add))
            }
        }
    }
}

@Composable
private fun ProfileDialogs(dialog: ProfileDialog, onDismiss: () -> Unit, viewModel: SchedulesViewModel) {
    when (dialog) {
        is ProfileDialog.Delete -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.profile_delete_title, dialog.profile.name)) },
            text = { Text(stringResource(R.string.profile_delete_text)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteProfile(dialog.profile.id)
                    onDismiss()
                }) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
        )
        else -> {
            val initial = when (dialog) {
                is ProfileDialog.Rename -> dialog.profile.name
                is ProfileDialog.Copy -> stringResource(R.string.profile_copy_name, dialog.profile.name)
                else -> ""
            }
            var name by remember { mutableStateOf(initial) }
            AlertDialog(
                onDismissRequest = onDismiss,
                title = {
                    Text(
                        stringResource(
                            when (dialog) {
                                is ProfileDialog.Rename -> R.string.profile_rename
                                is ProfileDialog.Copy -> R.string.profile_copy
                                else -> R.string.profile_new
                            },
                        ),
                    )
                },
                text = {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it.take(40) },
                        label = { Text(stringResource(R.string.profile_name)) },
                        singleLine = true,
                        modifier = Modifier.testTag("profile_name"),
                    )
                },
                confirmButton = {
                    TextButton(
                        enabled = name.isNotBlank(),
                        onClick = {
                            when (dialog) {
                                is ProfileDialog.Rename -> viewModel.renameProfile(dialog.profile.id, name)
                                is ProfileDialog.Copy -> viewModel.copyProfile(dialog.profile.id, name)
                                else -> viewModel.addProfile(name)
                            }
                            onDismiss()
                        },
                        modifier = Modifier.testTag("profile_save"),
                    ) { Text(stringResource(R.string.action_save)) }
                },
                dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
            )
        }
    }
}

private fun LazyListScope.exceptionsTab(ui: SchedulesUi, onDelete: (Long) -> Unit) {
    if (ui.set.exceptions.isEmpty()) item { Text(stringResource(R.string.exceptions_empty)) }
    val fmt = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)
    items(ui.set.exceptions.sortedBy { it.date }, key = { "x${it.id}" }) { x ->
        Card(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(fmt.format(x.date), style = MaterialTheme.typography.titleSmall)
                    val profiles = ui.set.profiles.associateBy { it.id }
                    Text(
                        when (x.kind) {
                            ExceptionKind.SKIP -> x.profileId?.let { stringResource(R.string.exception_skip_profile, profiles[it]?.name ?: "?") }
                                ?: stringResource(R.string.exception_skip_all)
                            ExceptionKind.REPLACE -> stringResource(
                                R.string.exception_replace,
                                profiles[x.replaceProfileId]?.name ?: "?",
                                x.replaceDay?.let { dayLong(it) } ?: dayLong(x.date.dayOfWeek),
                            )
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    x.note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
                IconButton(onClick = { onDelete(x.id) }) { Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.action_delete)) }
            }
        }
    }
}

@Composable
private fun ExceptionDialog(profiles: List<Profile>, onDismiss: () -> Unit, onSave: (DayException) -> Unit) {
    val dateState = rememberDatePickerState(initialSelectedDateMillis = LocalDate.now().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
    var pickDate by remember { mutableStateOf(false) }
    var replace by remember { mutableStateOf(false) }
    var profileId by remember { mutableStateOf<Long?>(null) }
    var replaceProfile by remember { mutableStateOf(profiles.firstOrNull()?.id) }
    var replaceDay by remember { mutableStateOf(DayOfWeek.SUNDAY) }
    var note by remember { mutableStateOf("") }
    val date = dateState.selectedDateMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() } ?: LocalDate.now()
    if (pickDate) {
        DatePickerDialog(
            onDismissRequest = { pickDate = false },
            confirmButton = { TextButton(onClick = { pickDate = false }) { Text(stringResource(R.string.action_ok)) } },
        ) { DatePicker(dateState) }
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.exception_new)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { pickDate = true }) { Text(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).format(date)) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = !replace, onClick = { replace = false })
                    Text(stringResource(R.string.exception_kind_skip))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = replace, onClick = { replace = true }, enabled = profiles.isNotEmpty())
                    Text(stringResource(R.string.exception_kind_replace))
                }
                if (!replace) {
                    Text(stringResource(R.string.exception_for), style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        FilterChip(selected = profileId == null, onClick = {
                            profileId = null
                        }, label = { Text(stringResource(R.string.exception_all_profiles)) })
                    }
                    profiles.forEach { p ->
                        FilterChip(selected = profileId == p.id, onClick = { profileId = p.id }, label = { Text(p.name) })
                    }
                } else {
                    Text(stringResource(R.string.exception_use_profile), style = MaterialTheme.typography.labelLarge)
                    profiles.forEach { p -> FilterChip(selected = replaceProfile == p.id, onClick = { replaceProfile = p.id }, label = { Text(p.name) }) }
                    Text(stringResource(R.string.exception_as_day), style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        DayOfWeek.entries.forEach { d -> FilterChip(selected = replaceDay == d, onClick = { replaceDay = d }, label = { Text(dayShort(d)) }) }
                    }
                }
                OutlinedTextField(value = note, onValueChange = {
                    note = it.take(60)
                }, label = { Text(stringResource(R.string.exception_note)) }, singleLine = true)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(
                    if (replace) {
                        DayException(0, date, ExceptionKind.REPLACE, replaceProfileId = replaceProfile, replaceDay = replaceDay, note = note.ifBlank { null })
                    } else {
                        DayException(0, date, ExceptionKind.SKIP, profileId = profileId, note = note.ifBlank { null })
                    },
                )
            }) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

private fun LazyListScope.logTab(ui: SchedulesUi) {
    if (ui.log.isEmpty()) item { Text(stringResource(R.string.log_empty)) }
    items(ui.log, key = { "l${it.id}" }) { row -> LogRow(row, ui) }
}

@Composable
private fun LogRow(row: ExecutionLogEntity, ui: SchedulesUi) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(Times.dateTime(Instant.ofEpochMilli(row.scheduledAt)), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Text(resultLabel(row.result), color = resultColor(row.result), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge)
            }
            Text(
                row.profileName + " · " + actionsLabel(ScheduleAction.decode(row.actions), ui.settings.temperatureUnit, ui.targets, ui.settings.language),
                style = MaterialTheme.typography.bodyMedium,
            )
            val details = listOfNotNull(
                row.executedAt?.let { stringResource(R.string.log_executed, Times.time(Instant.ofEpochMilli(it))) },
                if (row.attempts > 1) pluralStringResource(R.plurals.log_attempts, row.attempts, row.attempts) else null,
                row.message,
            )
            if (details.isNotEmpty()) Text(details.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun LazyListScope.stoveTimerTab(ui: SchedulesUi) {
    val chrono = ui.chrono
    if (chrono == null) {
        item { Text(stringResource(R.string.chrono_none)) }
        return
    }
    item {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.chrono_title), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(
                        if (chrono.active) R.string.chrono_state_on else R.string.chrono_state_off,
                    ),
                    fontWeight = FontWeight.SemiBold,
                )
                Text(stringResource(R.string.chrono_read_only_hint), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    items(chrono.programs, key = { "c${it.first}" }) { (program, values) ->
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text(stringResource(R.string.chrono_program, program.uppercase()), style = MaterialTheme.typography.titleSmall)
                values.forEach { (name, value) ->
                    Row {
                        Text(name, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        Text(value, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
    if (chrono.other.isNotEmpty()) {
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    chrono.other.forEach { (key, value) ->
                        Row {
                            Text(key, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            Text(value, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}
