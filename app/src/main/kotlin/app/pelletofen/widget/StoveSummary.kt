package app.pelletofen.widget

import app.pelletofen.core.register.RegisterMapParser
import app.pelletofen.core.register.StoveReading
import app.pelletofen.core.stove.StoveState
import app.pelletofen.core.stove.StoveView
import app.pelletofen.data.db.AppDatabase
import app.pelletofen.data.settings.SettingsRepository
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.json.Json

/** What widget and tile show: the last known reading of the selected stove. */
data class StoveSummary(
    val name: String,
    val statusText: String?,
    val state: StoveState,
    val water: java.math.BigDecimal?,
    val setpoint: java.math.BigDecimal?,
    val updated: Instant,
    val canToggle: Boolean,
    val alarm: String?,
)

@Singleton
class SummaryLoader @Inject constructor(
    private val db: AppDatabase,
    private val settings: SettingsRepository,
) {
    suspend fun selectedDeviceKey(): String? {
        val s = settings.current()
        val devices = db.devices().all(s.demoMode)
        return (devices.firstOrNull { it.key == s.selectedDeviceKey } ?: devices.firstOrNull())?.key
    }

    suspend fun load(): StoveSummary? {
        val s = settings.current()
        val devices = db.devices().all(s.demoMode)
        val device = devices.firstOrNull { it.key == s.selectedDeviceKey } ?: devices.firstOrNull() ?: return null
        val mapEntity = db.cache().registerMap(device.key)?.takeIf { it.isValidFor(device.idRegistersMap) } ?: return null
        val last = db.cache().lastReading(device.key) ?: return null
        val map = runCatching { RegisterMapParser.parse(mapEntity.json) }.getOrNull() ?: return null
        val raw = runCatching { Json.decodeFromString<Map<Int, Long>>(last.rawJson) }.getOrNull() ?: return null
        val view = StoveView(StoveReading(map, raw, Instant.ofEpochMilli(last.timestamp)), s.language)
        return StoveSummary(
            name = device.name,
            statusText = view.statusText,
            state = view.state,
            water = view.waterTemperature?.value,
            setpoint = view.waterSetpoint?.value,
            updated = view.reading.timestamp,
            canToggle = view.canTurnOn || view.canTurnOff,
            alarm = view.alarmText,
        )
    }
}
