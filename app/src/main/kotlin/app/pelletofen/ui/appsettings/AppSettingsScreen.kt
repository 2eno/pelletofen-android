package app.pelletofen.ui.appsettings

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.pelletofen.BuildConfig
import app.pelletofen.R
import app.pelletofen.data.repo.Session
import app.pelletofen.data.settings.AppSettings
import app.pelletofen.data.settings.NotificationType
import app.pelletofen.data.settings.TemperatureUnit
import app.pelletofen.data.settings.ThemeMode
import app.pelletofen.ui.components.Times
import java.time.Instant

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppSettingsScreen(viewModel: AppSettingsViewModel = hiltViewModel()) {
    val ui by viewModel.state.collectAsStateWithLifecycle()
    val s = ui.settings
    val context = LocalContext.current
    var showLog by remember { mutableStateOf(false) }
    var confirmLogout by remember { mutableStateOf(false) }
    val logLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri -> uri?.let(viewModel::exportLog) }

    Scaffold(topBar = { TopAppBar(title = { Text(stringResource(R.string.nav_settings)) }) }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp).widthIn(max = 720.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Section(stringResource(R.string.settings_account)) {
                Text(
                    when (val session = ui.session) {
                        is Session.Cloud -> stringResource(R.string.settings_logged_in, session.email)
                        Session.Demo -> stringResource(R.string.settings_demo_active)
                        Session.LoggedOut -> stringResource(R.string.error_not_logged_in)
                    },
                )
                OutlinedButton(onClick = { confirmLogout = true }, modifier = Modifier.testTag("logout")) {
                    Text(stringResource(if (ui.session == Session.Demo) R.string.settings_leave_demo else R.string.settings_logout))
                }
            }

            Section(stringResource(R.string.settings_refresh)) {
                Text(stringResource(R.string.settings_poll_interval), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    AppSettings.POLL_INTERVALS.forEach { m ->
                        FilterChip(
                            selected = s.pollIntervalMinutes == m,
                            onClick = { viewModel.update { it.copy(pollIntervalMinutes = m) } },
                            label = { Text(if (m == 0) stringResource(R.string.settings_manual) else stringResource(R.string.settings_minutes, m)) },
                        )
                    }
                }
                SwitchRow(stringResource(R.string.settings_background), stringResource(R.string.settings_background_hint), s.backgroundMonitoring) { v ->
                    viewModel.update { it.copy(backgroundMonitoring = v) }
                }
            }

            Section(stringResource(R.string.settings_display)) {
                Text(stringResource(R.string.settings_language), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ui.languages.forEach { l ->
                        FilterChip(selected = s.language == l, onClick = { viewModel.update { it.copy(language = l) } }, label = { Text(l) })
                    }
                }
                Text(stringResource(R.string.settings_unit), style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TemperatureUnit.entries.forEach { u ->
                        FilterChip(
                            selected = s.temperatureUnit == u,
                            onClick = { viewModel.update { it.copy(temperatureUnit = u) } },
                            label = { Text(if (u == TemperatureUnit.CELSIUS) "°C" else "°F") },
                        )
                    }
                }
                Text(stringResource(R.string.settings_theme), style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ThemeMode.entries.forEach { t ->
                        FilterChip(
                            selected = s.themeMode == t,
                            onClick = { viewModel.update { it.copy(themeMode = t) } },
                            label = {
                                Text(
                                    stringResource(
                                        when (t) {
                                            ThemeMode.SYSTEM -> R.string.theme_system
                                            ThemeMode.LIGHT -> R.string.theme_light
                                            ThemeMode.DARK -> R.string.theme_dark
                                        },
                                    ),
                                )
                            },
                        )
                    }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    SwitchRow(stringResource(R.string.settings_dynamic_color), null, s.dynamicColor) { v -> viewModel.update { it.copy(dynamicColor = v) } }
                }
            }

            Section(stringResource(R.string.settings_notifications)) {
                NotificationType.entries.forEach { type ->
                    SwitchRow(notificationLabel(type), null, type in s.enabledNotifications) { v -> viewModel.toggleNotification(type, v) }
                }
                TextButton(onClick = {
                    context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                }) { Text(stringResource(R.string.settings_system_notifications)) }
            }

            Section(stringResource(R.string.settings_schedules)) {
                Text(stringResource(R.string.settings_catch_up), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(5, 15, 30, 60, 120, 240).forEach { m ->
                        FilterChip(
                            selected = s.catchUpMinutes == m,
                            onClick = { viewModel.update { it.copy(catchUpMinutes = m) } },
                            label = { Text(stringResource(R.string.settings_minutes, m)) },
                        )
                    }
                }
                Text(stringResource(R.string.settings_catch_up_hint), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.settings_eeprom_limit, s.eepromDailyLimit), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(10, 20, 30, 50).forEach { n ->
                        FilterChip(selected = s.eepromDailyLimit == n, onClick = { viewModel.update { it.copy(eepromDailyLimit = n) } }, label = { Text("$n") })
                    }
                }
                Text(stringResource(R.string.settings_eeprom_hint), style = MaterialTheme.typography.bodySmall)
            }

            CloudSection(s, viewModel::saveCloud)

            Section(stringResource(R.string.settings_debug)) {
                SwitchRow(stringResource(R.string.settings_debug_log), stringResource(R.string.settings_debug_hint), s.debugLog) { v ->
                    viewModel.update { it.copy(debugLog = v) }
                }
                val errors = remember(ui.debugLog) { app.pelletofen.util.CrashReporter.nonFatalErrors(context) }
                val shareTitle = stringResource(R.string.settings_errors_share)
                if (errors != null) {
                    Text(stringResource(R.string.settings_errors_present), style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            app.pelletofen.ui.components.shareText(context, shareTitle, errors)
                        }) { Text(stringResource(R.string.settings_errors_share)) }
                        TextButton(onClick = {
                            app.pelletofen.util.CrashReporter.clearNonFatal(context)
                        }) { Text(stringResource(R.string.settings_debug_clear)) }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { showLog = true }) { Text(stringResource(R.string.settings_debug_show)) }
                    OutlinedButton(onClick = { logLauncher.launch("pelletofen-log.txt") }) { Text(stringResource(R.string.settings_debug_export)) }
                    TextButton(onClick = viewModel::clearLog) { Text(stringResource(R.string.settings_debug_clear)) }
                }
            }

            Section(stringResource(R.string.settings_about)) {
                Text(stringResource(R.string.settings_version, BuildConfig.VERSION_NAME))
                Text(stringResource(R.string.disclaimer_long), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.settings_credits), style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    if (confirmLogout) {
        AlertDialog(
            onDismissRequest = { confirmLogout = false },
            title = { Text(stringResource(if (ui.session == Session.Demo) R.string.settings_leave_demo else R.string.settings_logout)) },
            text = { Text(stringResource(R.string.settings_logout_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmLogout = false
                    viewModel.logout()
                }, modifier = Modifier.testTag("logout_confirm")) { Text(stringResource(R.string.action_ok)) }
            },
            dismissButton = { TextButton(onClick = { confirmLogout = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    if (showLog) {
        AlertDialog(
            onDismissRequest = { showLog = false },
            title = { Text(stringResource(R.string.settings_debug_log)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (ui.debugLog.isEmpty()) Text(stringResource(R.string.settings_debug_empty))
                    ui.debugLog.forEach {
                        Text(
                            "${Times.time(Instant.ofEpochMilli(it.timestamp))} ${it.level} ${it.message}",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showLog = false }) { Text(stringResource(R.string.action_close)) } },
        )
    }
}

@Composable
private fun CloudSection(s: AppSettings, onSave: (String, String, String) -> Unit) {
    var url by rememberSaveable(s.baseUrl) { mutableStateOf(s.baseUrl) }
    var code by rememberSaveable(s.customerCode) { mutableStateOf(s.customerCode) }
    var brand by rememberSaveable(s.brandId) { mutableStateOf(s.brandId) }
    val valid = AppSettings.isValidBaseUrl(url)
    val changed = url.trim().trimEnd('/') != s.baseUrl || code.trim() != s.customerCode || brand.trim() != s.brandId
    Section(stringResource(R.string.settings_cloud)) {
        Text(stringResource(R.string.settings_cloud_hint), style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            label = { Text(stringResource(R.string.settings_base_url)) },
            isError = !valid,
            supportingText = { if (!valid) Text(stringResource(R.string.settings_base_url_invalid)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(value = code, onValueChange = { code = it }, label = { Text(stringResource(R.string.settings_customer_code)) }, singleLine = true)
        OutlinedTextField(value = brand, onValueChange = { brand = it }, label = { Text(stringResource(R.string.settings_brand_id)) }, singleLine = true)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onSave(url, code, brand) }, enabled = valid && changed) { Text(stringResource(R.string.action_save)) }
            TextButton(onClick = {
                url = AppSettings.DEFAULT_BASE_URL
                code = AppSettings.DEFAULT_CUSTOMER_CODE
                brand = AppSettings.DEFAULT_BRAND_ID
            }) { Text(stringResource(R.string.settings_defaults)) }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            content()
        }
    }
}

@Composable
private fun SwitchRow(title: String, hint: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        Column(Modifier.weight(1f)) {
            Text(title)
            hint?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun notificationLabel(type: NotificationType): String = stringResource(
    when (type) {
        NotificationType.ALARM -> R.string.channel_alarm
        NotificationType.PELLETS -> R.string.channel_pellets
        NotificationType.IGNITION -> R.string.channel_ignition
        NotificationType.OFFLINE -> R.string.channel_offline
        NotificationType.SCHEDULE_FAILED -> R.string.channel_schedule_failed
    },
)
