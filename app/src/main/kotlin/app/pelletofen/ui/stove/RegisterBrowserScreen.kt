package app.pelletofen.ui.stove

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.pelletofen.R
import app.pelletofen.core.formula.toPlainNumber
import app.pelletofen.core.register.RegisterDef
import app.pelletofen.core.register.RegisterValue
import app.pelletofen.core.safety.Protection
import app.pelletofen.core.safety.RegisterGroups
import app.pelletofen.core.safety.RegisterProtection
import app.pelletofen.ui.components.StoveTopBar

private enum class RegisterFilter { ALL, WRITABLE, EXPERT, READ_ONLY }

/** All registers of the map with raw and converted values (read-only view, plus export). */
@Composable
fun RegisterBrowserScreen(group: String?, onBack: () -> Unit, viewModel: StoveSettingsViewModel = hiltViewModel()) {
    val ui by viewModel.state.collectAsStateWithLifecycle()
    val exportResult by viewModel.exportResult.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(RegisterFilter.ALL) }
    val snackbar = remember { SnackbarHostState() }
    val saved = stringResource(R.string.export_saved)
    val failed = stringResource(R.string.export_failed)
    val textLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        uri?.let(viewModel::exportText)
    }
    val jsonLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let(viewModel::exportJson)
    }
    LaunchedEffect(exportResult) {
        exportResult?.let {
            snackbar.showSnackbar(if (it == ExportResult.SAVED) saved else failed)
            viewModel.clearExportResult()
        }
    }
    val map = ui.stove.map
    val reading = ui.stove.reading
    val registers = map?.registers?.values.orEmpty()
        .filter { group == null || RegisterGroups.groupOf(it.key) == group }
        .filter { query.isBlank() || it.key.contains(query.trim(), true) || it.name?.contains(query.trim(), true) == true }
        .filter {
            when (filter) {
                RegisterFilter.ALL -> true
                RegisterFilter.WRITABLE -> RegisterProtection.classify(it) == Protection.SAFE
                RegisterFilter.EXPERT -> RegisterProtection.classify(it) == Protection.EXPERT
                RegisterFilter.READ_ONLY -> RegisterProtection.classify(it) == Protection.READ_ONLY
            }
        }
        .sortedBy { it.key }

    Scaffold(
        topBar = {
            StoveTopBar(
                title = stringResource(R.string.stove_register_browser),
                devices = ui.stove.devices,
                selected = ui.stove.selected,
                onSelect = viewModel::selectDevice,
                onBack = onBack,
                actions = {
                    IconButton(onClick = { textLauncher.launch("registerliste.txt") }, enabled = map != null) {
                        Icon(Icons.Outlined.Description, contentDescription = stringResource(R.string.export_text))
                    }
                    IconButton(onClick = { jsonLauncher.launch("registerkarte.json") }, enabled = map != null) {
                        Icon(Icons.Outlined.FileDownload, contentDescription = stringResource(R.string.export_json))
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxSize().padding(padding).testTag("register_list"),
        ) {
            item {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text(stringResource(R.string.registers_search)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("register_search"),
                )
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    RegisterFilter.entries.forEach { f ->
                        FilterChip(
                            selected = filter == f,
                            onClick = { filter = f },
                            label = {
                                Text(
                                    stringResource(
                                        when (f) {
                                            RegisterFilter.ALL -> R.string.filter_all
                                            RegisterFilter.WRITABLE -> R.string.filter_writable
                                            RegisterFilter.EXPERT -> R.string.filter_expert
                                            RegisterFilter.READ_ONLY -> R.string.filter_read_only
                                        },
                                    ),
                                )
                            },
                        )
                    }
                }
            }
            item {
                Text(
                    stringResource(R.string.registers_count, registers.size, map?.size ?: 0) + "  ·  " + stringResource(R.string.registers_export_hint),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            items(registers, key = { it.key }) { def ->
                RegisterCard(def, reading?.registerValue(def.key), reading?.isEnabled(def.key), ui.settings.language)
            }
        }
    }
}

@Composable
private fun RegisterCard(def: RegisterDef, value: RegisterValue?, enabled: Boolean?, language: String) {
    val protection = RegisterProtection.classify(def)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(def.key, style = MaterialTheme.typography.titleSmall, fontFamily = FontFamily.Monospace)
            def.name?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            val valueText = when (value) {
                is RegisterValue.Known -> {
                    val text = def.describe(value.value, language)
                    "${value.value.toPlainNumber()}${def.unit?.let { " $it" } ?: ""}${text?.let { " „$it“" } ?: ""}  (raw ${value.raw})"
                }
                RegisterValue.Unknown -> stringResource(R.string.value_unknown)
                RegisterValue.Missing, null -> "–"
            }
            Text(valueText, style = MaterialTheme.typography.bodyMedium)
            Text(
                listOfNotNull(
                    "offset ${def.offset}",
                    def.type,
                    "${def.setMin?.toPlainNumber() ?: "-"}…${def.setMax?.toPlainNumber() ?: "-"}",
                    "mask 0x${def.mask.toString(16).uppercase()}",
                    if (def.isEeprom) "EEPROM" else null,
                    if (def.isHex) "BCD" else null,
                    stringResource(
                        when (protection) {
                            Protection.SAFE -> R.string.protection_safe
                            Protection.EXPERT -> R.string.protection_expert
                            Protection.READ_ONLY -> R.string.protection_read_only
                        },
                    ),
                    if (enabled == false) stringResource(R.string.register_disabled) else null,
                ).joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (def.formula != "#" || def.formulaInverse != "#") {
                Text("f: ${def.formula}   f⁻¹: ${def.formulaInverse}", style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
            }
        }
    }
}
