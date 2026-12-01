package app.pelletofen.data.history

import app.pelletofen.core.backend.StoveDevice
import app.pelletofen.core.history.Measurement
import app.pelletofen.core.stove.StoveView
import app.pelletofen.data.db.AppDatabase
import app.pelletofen.data.db.MeasurementEntity
import app.pelletofen.data.repo.ReadingListener
import java.time.Clock
import java.time.Duration
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json

/** Stores measurements of every reading locally (at most one per minute, kept for 90 days). */
@Singleton
class HistoryRecorder @Inject constructor(
    private val db: AppDatabase,
    private val clock: Clock,
) : ReadingListener {
    private var lastCleanup: Instant = Instant.EPOCH

    override suspend fun onReading(device: StoveDevice, view: StoveView) {
        val now = view.reading.timestamp
        val last = db.measurements().latestTimestamp(device.key)
        if (last != null && now.toEpochMilli() - last < MIN_INTERVAL.toMillis()) return
        db.measurements().insert(
            MeasurementEntity(
                deviceKey = device.key,
                timestamp = now.toEpochMilli(),
                waterTemp = view.waterTemperature?.value?.toDouble(),
                waterSetpoint = view.waterSetpoint?.value?.toDouble(),
                flueTemp = view.flueGasTemperature?.value?.toDouble(),
                powerLevel = view.powerLevel?.toDouble(),
                realPower = view.realPower?.toDouble(),
                roomTemp = view.roomTemperature?.value?.toDouble(),
                state = view.state.name,
                roomSetpoint = view.roomSetpoint?.value?.toDouble(),
                statusText = view.statusText,
                tempsJson = Json.encodeToString(temperatures(view)),
            ),
        )
        if (Duration.between(lastCleanup, clock.instant()) > Duration.ofDays(1)) {
            lastCleanup = clock.instant()
            db.measurements().deleteOlderThan(clock.instant().minus(RETENTION).toEpochMilli())
            db.log().deleteOlderThan(clock.instant().minus(RETENTION).toEpochMilli())
            db.log().deleteEepromBefore(clock.instant().minus(Duration.ofDays(3)).toEpochMilli())
        }
    }

    /** All enabled temperature registers with a value (actual and set values). */
    private fun temperatures(view: StoveView): Map<String, Double> = view.reading.map.keys
        .filter { it.startsWith("temp_") && (it.endsWith("_get") || it.endsWith("_set")) }
        .filter { view.reading.isEnabled(it) }
        .mapNotNull { key -> view.reading.value(key)?.let { key to it.toDouble() } }
        .toMap(sortedMapOf())

    fun observe(deviceKey: String, since: Instant): Flow<List<Measurement>> =
        db.measurements().observeSince(deviceKey, since.toEpochMilli()).map { list -> list.map { it.toModel() } }

    suspend fun load(deviceKey: String, since: Instant): List<Measurement> = db.measurements().since(deviceKey, since.toEpochMilli()).map { it.toModel() }

    companion object {
        val MIN_INTERVAL: Duration = Duration.ofSeconds(55)
        val RETENTION: Duration = Duration.ofDays(90)
    }
}

fun MeasurementEntity.toModel() = Measurement(
    timestamp = Instant.ofEpochMilli(timestamp),
    waterTemp = waterTemp,
    waterSetpoint = waterSetpoint,
    flueTemp = flueTemp,
    powerLevel = powerLevel,
    realPower = realPower,
    roomTemp = roomTemp,
    state = state,
    roomSetpoint = roomSetpoint,
    statusText = statusText,
    temps = tempsJson?.let { runCatching { Json.decodeFromString<Map<String, Double>>(it) }.getOrNull() }.orEmpty(),
)
