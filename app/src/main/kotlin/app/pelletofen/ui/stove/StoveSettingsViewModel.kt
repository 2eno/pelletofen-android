package app.pelletofen.ui.stove

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.pelletofen.core.command.StoveCommand
import app.pelletofen.core.register.StoveReading
import app.pelletofen.core.settings.RegisterExport
import app.pelletofen.core.settings.SettingGroup
import app.pelletofen.core.settings.SettingItem
import app.pelletofen.core.settings.SettingsModel
import app.pelletofen.data.db.AppDatabase
import app.pelletofen.data.repo.StoveRepository
import app.pelletofen.data.repo.StoveUiState
import app.pelletofen.data.settings.AppSettings
import app.pelletofen.data.settings.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.math.BigDecimal
import java.time.Clock
import java.time.LocalDateTime
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class StoveClockInfo(val stoveTime: LocalDateTime?, val phoneTime: LocalDateTime)

data class StoveSettingsUi(
    val stove: StoveUiState = StoveUiState(),
    val settings: AppSettings = AppSettings(),
    val groups: List<SettingGroup> = emptyList(),
    val clock: StoveClockInfo? = null,
)

/** Result of an export, shown as a message. */
enum class ExportResult { SAVED, FAILED }

@HiltViewModel
class StoveSettingsViewModel @Inject constructor(
    private val repository: StoveRepository,
    private val settingsRepository: SettingsRepository,
    private val db: AppDatabase,
    private val clock: Clock,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    val state: StateFlow<StoveSettingsUi> = combine(repository.uiState, settingsRepository.settings) { stove, s ->
        val reading = stove.reading
        StoveSettingsUi(
            stove = stove,
            settings = s,
            groups = reading?.let { SettingsModel.groups(it, s.language) }.orEmpty(),
            clock = reading?.let { clockInfo(it) },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), StoveSettingsUi())

    private val _exportResult = MutableStateFlow<ExportResult?>(null)
    val exportResult: StateFlow<ExportResult?> = _exportResult.asStateFlow()

    private fun clockInfo(reading: StoveReading): StoveClockInfo? {
        if ("clock_hour_set" !in reading.map) return null
        fun v(key: String) = reading.value(key)?.toInt()
        val stoveTime = runCatching {
            LocalDateTime.of(v("calendar_year_set")!!, v("calendar_month_set")!!, v("calendar_day_set")!!, v("clock_hour_set")!!, v("clock_minute_set")!!)
        }.getOrNull()
        return StoveClockInfo(stoveTime, LocalDateTime.now(clock))
    }

    fun refresh() {
        viewModelScope.launch { runCatching { repository.refresh() } }
    }

    fun selectDevice(key: String) {
        viewModelScope.launch { repository.selectDevice(key) }
    }

    fun setValue(item: SettingItem, value: BigDecimal, expertConfirmed: Boolean) {
        viewModelScope.launch { repository.execute(StoveCommand.SetValue(item.key, value, expertConfirmed)) }
    }

    fun syncClock() {
        viewModelScope.launch { repository.execute(StoveCommand.SetClock(LocalDateTime.now(clock).withSecond(0).withNano(0))) }
    }

    fun setExpertMode(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.update { it.copy(expertMode = enabled) } }
    }

    fun reloadRegisterMap() {
        val device = repository.state.selected ?: return
        viewModelScope.launch {
            runCatching {
                repository.registerMap(device, forceReload = true)
                repository.refresh()
            }
        }
    }

    fun dismissCommand() = repository.clearCommand()

    fun clearExportResult() {
        _exportResult.value = null
    }

    /** Register list as text (like listRegisters of the Hubitat driver, with more fields). */
    fun exportText(uri: Uri) = export(uri) {
        val ui = state.value
        val map = ui.stove.map ?: error("no register map")
        val device = ui.stove.selected
        RegisterExport.text(
            map,
            ui.stove.reading,
            ui.settings.language,
            listOf(
                "Pelletofen register list",
                "Model: ${device?.productName ?: "-"}",
                "Map id: ${device?.idRegistersMap ?: "-"}",
                "Exported: ${LocalDateTime.now(clock)}",
            ),
        )
    }

    /** Complete register map (cloud JSON) plus the current raw buffer. */
    fun exportJson(uri: Uri) = export(uri) {
        val ui = state.value
        val device = ui.stove.selected ?: error("no device")
        val cached = db.cache().registerMap(device.key) ?: error("no register map")
        val raw = ui.stove.reading?.raw.orEmpty()
        val doc: JsonObject = buildJsonObject {
            put("model", device.productName)
            put("id_registers_map", cached.idRegistersMap)
            put("exported", LocalDateTime.now(clock).toString())
            put("registers", Json.parseToJsonElement(cached.json))
            put("buffer", JsonObject(raw.toSortedMap().mapKeys { it.key.toString() }.mapValues { JsonPrimitive(it.value) }))
        }
        Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), doc)
    }

    private fun export(uri: Uri, content: suspend () -> String) {
        viewModelScope.launch {
            _exportResult.value = runCatching {
                val text = content()
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray()) }
                }
            }.fold({ ExportResult.SAVED }, { ExportResult.FAILED })
        }
    }
}
