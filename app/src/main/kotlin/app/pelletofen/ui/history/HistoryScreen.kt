package app.pelletofen.ui.history

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.pelletofen.R
import app.pelletofen.core.formula.toPlainNumber
import app.pelletofen.core.history.Downsample
import app.pelletofen.core.history.HistoryCsv
import app.pelletofen.core.history.Measurement
import app.pelletofen.core.history.finiteOnly
import app.pelletofen.data.history.HistoryRecorder
import app.pelletofen.data.repo.StoveRepository
import app.pelletofen.data.repo.StoveUiState
import app.pelletofen.data.settings.AppSettings
import app.pelletofen.data.settings.SettingsRepository
import app.pelletofen.data.settings.TemperatureUnit
import app.pelletofen.ui.components.StoveTopBar
import app.pelletofen.ui.components.Times
import app.pelletofen.ui.components.Units
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Clock
import java.time.Duration
import java.time.Instant
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class HistoryRange(val duration: Duration) { DAY(Duration.ofHours(24)), WEEK(Duration.ofDays(7)) }

data class HistoryUi(
    val stove: StoveUiState = StoveUiState(),
    val settings: AppSettings = AppSettings(),
    val range: HistoryRange = HistoryRange.DAY,
    val from: Instant = Instant.EPOCH,
    val to: Instant = Instant.EPOCH,
    val rows: List<Measurement> = emptyList(),
)

@HiltViewModel
class HistoryViewModel @Inject constructor(
    private val repository: StoveRepository,
    private val history: HistoryRecorder,
    settings: SettingsRepository,
    private val clock: Clock,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    private val range = MutableStateFlow(HistoryRange.DAY)
    private val key = repository.uiState.map { it.selectedKey }.distinctUntilChanged()

    private val rows = combine(key, range) { k, r -> k to r }.flatMapLatest { (k, r) ->
        if (k == null) flowOf(emptyList()) else history.observe(k, clock.instant().minus(r.duration))
    }

    val state: StateFlow<HistoryUi> = combine(repository.uiState, settings.settings, range, rows) { stove, s, r, list ->
        val now = clock.instant()
        HistoryUi(stove, s, r, now.minus(r.duration), now, list)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HistoryUi())

    fun setRange(r: HistoryRange) {
        range.value = r
    }

    fun selectDevice(key: String) {
        viewModelScope.launch { repository.selectDevice(key) }
    }

    fun exportCsv(uri: Uri) {
        val key = repository.state.selectedKey ?: return
        viewModelScope.launch {
            val all = history.load(key, Instant.EPOCH)
            val csv = HistoryCsv.format(all, clock.zone)
            withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(csv.toByteArray()) } }
            }
        }
    }
}

@Composable
fun HistoryScreen(viewModel: HistoryViewModel = hiltViewModel()) {
    val ui by viewModel.state.collectAsStateWithLifecycle()
    var table by rememberSaveable { mutableStateOf(false) }
    val csvLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri -> uri?.let(viewModel::exportCsv) }
    Scaffold(
        topBar = {
            StoveTopBar(
                title = stringResource(R.string.nav_history),
                devices = ui.stove.devices,
                selected = ui.stove.selected,
                onSelect = viewModel::selectDevice,
                actions = {
                    IconButton(onClick = { csvLauncher.launch("pelletofen-verlauf.csv") }) {
                        Icon(Icons.Outlined.FileDownload, contentDescription = stringResource(R.string.history_export))
                    }
                },
            )
        },
    ) { padding ->
        HistoryContent(ui, table, onTable = { table = it }, onRange = viewModel::setRange, modifier = Modifier.padding(padding))
    }
}

@Composable
fun HistoryContent(history: HistoryUi, table: Boolean, onTable: (Boolean) -> Unit, onRange: (HistoryRange) -> Unit, modifier: Modifier = Modifier) {
    val ui = remember(history) { history.copy(rows = history.rows.map { it.finiteOnly() }) }
    val unit = ui.settings.temperatureUnit
    val zone = java.time.ZoneId.systemDefault()
    val maxPoints = 400
    fun series(select: (Measurement) -> Double?, temperature: Boolean): List<Pair<Instant, Double>> =
        Downsample.buckets(ui.rows.filter { select(it) != null }, maxPoints, select).mapNotNull {
            val v = select(it) ?: return@mapNotNull null
            it.timestamp to if (temperature) Units.toDisplay(BigDecimal(v), unit).toDouble() else v
        }
    val tUnit = Units.symbol(unit)
    val fmt: (Double) -> String = { BigDecimal(it).setScale(1, RoundingMode.HALF_UP).toPlainNumber() }
    val blue = ChartColors.series(0)
    val orange = ChartColors.series(1)
    val actual = stringResource(R.string.history_actual)
    val setpoint = stringResource(R.string.history_setpoint)
    val flue = stringResource(R.string.dash_flue)
    val real = stringResource(R.string.history_real_power)
    val level = stringResource(R.string.dash_power_level)

    LazyVerticalGrid(
        columns = GridCells.Adaptive(360.dp),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier.fillMaxSize().testTag("history"),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                SingleChoiceSegmentedButtonRow(Modifier.weight(1f)) {
                    HistoryRange.entries.forEachIndexed { i, r ->
                        SegmentedButton(
                            selected = ui.range == r,
                            onClick = { onRange(r) },
                            shape = SegmentedButtonDefaults.itemShape(i, HistoryRange.entries.size),
                            label = { Text(stringResource(if (r == HistoryRange.DAY) R.string.history_24h else R.string.history_7d)) },
                        )
                    }
                }
                TextButton(onClick = { onTable(!table) }, modifier = Modifier.testTag("history_table_toggle")) {
                    Text(stringResource(if (table) R.string.history_show_charts else R.string.history_show_table))
                }
            }
        }
        if (ui.rows.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) { Text(stringResource(R.string.history_empty)) }
            return@LazyVerticalGrid
        }
        if (table) {
            item(span = { GridItemSpan(maxLineSpan) }) { HistoryTable(ui.rows.takeLast(200).reversed(), unit) }
            return@LazyVerticalGrid
        }
        item {
            ChartCard(stringResource(R.string.history_state_title)) {
                StateTimeline(ui.rows, ui.from, ui.to, zone)
            }
        }
        item {
            ChartCard(stringResource(R.string.history_water_title)) {
                val s = listOf(
                    ChartSeries(actual, blue, series({ it.waterTemp }, true)),
                    ChartSeries(setpoint, orange, series({ it.waterSetpoint }, true), dashed = true, step = true),
                )
                LineChart(s, ui.from, ui.to, tUnit, zone, summary(s, tUnit, fmt), fmt)
            }
        }
        if (ui.rows.any { it.roomTemp != null || it.roomSetpoint != null }) {
            item {
                ChartCard(stringResource(R.string.history_room_title)) {
                    val s = listOf(
                        ChartSeries(actual, blue, series({ it.roomTemp }, true)),
                        ChartSeries(setpoint, orange, series({ it.roomSetpoint }, true), dashed = true, step = true),
                    )
                    LineChart(s, ui.from, ui.to, tUnit, zone, summary(s, tUnit, fmt), fmt)
                }
            }
        }
        item {
            ChartCard(stringResource(R.string.history_power_title)) {
                val s = listOf(
                    ChartSeries(real, blue, series({ it.realPower }, false), step = true),
                    ChartSeries(level, orange, series({ it.powerLevel }, false), dashed = true, step = true),
                )
                LineChart(s, ui.from, ui.to, "", zone, summary(s, "", fmt), fmt)
            }
        }
        item {
            ChartCard(flue) {
                val s = listOf(ChartSeries(flue, blue, series({ it.flueTemp }, true)))
                LineChart(s, ui.from, ui.to, tUnit, zone, summary(s, tUnit, fmt), fmt)
            }
        }
        // further temperature registers (e.g. buffer, boiler), actual and set value per register pair
        val shown = setOfNotNull(
            ui.stove.view?.waterTemperature?.key,
            ui.stove.view?.waterSetpoint?.key,
            ui.stove.view?.roomTemperature?.key,
            ui.stove.view?.roomSetpoint?.key,
            ui.stove.view?.flueGasTemperature?.key,
        )
        val stems = ui.rows.flatMap { it.temps.keys }.filter { it !in shown }
            .map { it.removeSuffix("_get").removeSuffix("_set") }.distinct().sorted()
        stems.forEach { stem ->
            item(key = "temps_$stem") {
                val name = ui.stove.map?.get("${stem}_get")?.name ?: ui.stove.map?.get("${stem}_set")?.name ?: stem
                ChartCard(name) {
                    val s = listOfNotNull(
                        ChartSeries(actual, blue, series({ it.temps["${stem}_get"] }, true)).takeIf { it.points.isNotEmpty() },
                        ChartSeries(setpoint, orange, series({ it.temps["${stem}_set"] }, true), dashed = true, step = true).takeIf { it.points.isNotEmpty() },
                    )
                    LineChart(s, ui.from, ui.to, tUnit, zone, summary(s, tUnit, fmt), fmt)
                }
            }
        }
    }
}

@Composable
private fun summary(series: List<ChartSeries>, unit: String, fmt: (Double) -> String): String = series.map { s ->
    val v = s.points.map { it.second }
    if (v.isEmpty()) {
        "${s.label}: –"
    } else {
        stringResource(R.string.history_summary, s.label, "${fmt(v.min())} $unit", "${fmt(v.max())} $unit", "${fmt(v.last())} $unit")
    }
}.joinToString(". ")

@Composable
private fun ChartCard(title: String, content: @Composable () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = CardDefaults.outlinedCardBorder(),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            content()
        }
    }
}

@Composable
private fun HistoryTable(rows: List<Measurement>, unit: TemperatureUnit) {
    val headers = listOf(
        R.string.history_col_time,
        R.string.history_col_state,
        R.string.history_col_water,
        R.string.history_col_room,
        R.string.dash_power_level,
    )
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row {
                headers.forEachIndexed { i, id ->
                    Text(stringResource(id), style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(if (i <= 1) 1.3f else 1f))
                }
            }
            rows.forEach { m ->
                Row(Modifier.semantics(mergeDescendants = true) {}) {
                    fun t(v: Double?) = v?.let { Units.temperature(BigDecimal(it), unit) } ?: "–"
                    Text(Times.dateTime(m.timestamp), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1.3f))
                    Text(m.statusText ?: stateName(m.state), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1.3f))
                    Text("${t(m.waterTemp)} / ${t(m.waterSetpoint)}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    Text(
                        "${t(m.roomTemp)} / ${m.roomSetpoint?.let {
                            Units.roomSetpoint(BigDecimal(it), unit)
                        } ?: "–"}",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        m.powerLevel?.let {
                            BigDecimal(it).toPlainNumber()
                        } ?: "–",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun stateName(state: String): String = runCatching { app.pelletofen.core.stove.StoveState.valueOf(state) }.getOrNull()
    ?.let { app.pelletofen.ui.components.stateLabel(it) } ?: state
