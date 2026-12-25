package app.pelletofen.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import app.pelletofen.core.backend.StoveDevice

@Entity(tableName = "device")
data class DeviceEntity(
    @PrimaryKey val key: String,
    val id: String,
    val idDevice: String,
    val idProduct: String,
    val name: String,
    val serial: String?,
    val productName: String?,
    val isOnline: Boolean?,
    val idRegistersMap: String?,
    val mac: String?,
    val demo: Boolean,
    val sortIndex: Int,
) {
    fun toDevice() = StoveDevice(id, idDevice, idProduct, name, serial, productName, isOnline, idRegistersMap, mac)

    companion object {
        fun of(d: StoveDevice, demo: Boolean, index: Int) = DeviceEntity(
            key = d.key,
            id = d.id,
            idDevice = d.idDevice,
            idProduct = d.idProduct,
            name = d.name,
            serial = d.serial,
            productName = d.productName,
            isOnline = d.isOnline,
            idRegistersMap = d.idRegistersMap,
            mac = d.mac,
            demo = demo,
            sortIndex = index,
        )
    }
}

/** Cached register map (the `registers` array as JSON). */
@Entity(tableName = "register_map")
data class RegisterMapEntity(
    @PrimaryKey val deviceKey: String,
    val idRegistersMap: String?,
    val json: String,
    val fetchedAt: Long,
) {
    fun isValidFor(deviceMapId: String?) = isMapValid(idRegistersMap, deviceMapId)
}

/**
 * A cached map may only be used if its id is the one the cloud reports for the stove. An unknown
 * device id (deviceGetInfo failed) does not invalidate the cache.
 */
fun isMapValid(cachedMapId: String?, deviceMapId: String?): Boolean = deviceMapId == null || deviceMapId == cachedMapId

/** Last raw buffer per device, so the app and widget show values right after start. */
@Entity(tableName = "last_reading")
data class LastReadingEntity(
    @PrimaryKey val deviceKey: String,
    val rawJson: String,
    val timestamp: Long,
)

@Entity(tableName = "measurement", indices = [Index(value = ["deviceKey", "timestamp"])])
data class MeasurementEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val deviceKey: String,
    val timestamp: Long,
    val waterTemp: Double?,
    val waterSetpoint: Double?,
    val flueTemp: Double?,
    val powerLevel: Double?,
    val realPower: Double?,
    val roomTemp: Double?,
    val state: String,
    val roomSetpoint: Double? = null,
    val statusText: String? = null,
    /** JSON object of all enabled temperature registers (key → value). */
    val tempsJson: String? = null,
)

@Entity(tableName = "profile", indices = [Index("deviceKey")])
data class ProfileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val deviceKey: String,
    val name: String,
    val active: Boolean,
    val sortIndex: Int = 0,
)

@Entity(
    tableName = "schedule_entry",
    foreignKeys = [
        ForeignKey(
            entity = ProfileEntity::class,
            parentColumns = ["id"],
            childColumns = ["profileId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("profileId")],
)
data class ScheduleEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val profileId: Long,
    /** Bit 0 = Monday … bit 6 = Sunday. */
    val daysMask: Int,
    val minuteOfDay: Int,
    val actionsJson: String,
    val enabled: Boolean = true,
)

@Entity(tableName = "schedule_exception", indices = [Index(value = ["deviceKey", "epochDay"])])
data class ScheduleExceptionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val deviceKey: String,
    val epochDay: Long,
    /** null = all profiles. */
    val profileId: Long?,
    /** SKIP or REPLACE. */
    val kind: String,
    val replaceProfileId: Long? = null,
    /** 1 = Monday … 7 = Sunday. */
    val replaceDayOfWeek: Int? = null,
    val note: String? = null,
)

/** One row per schedule occurrence; the unique key prevents double execution. */
@Entity(
    tableName = "execution_log",
    indices = [Index(value = ["occurrenceKey"], unique = true), Index(value = ["deviceKey", "scheduledAt"])],
)
data class ExecutionLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val deviceKey: String,
    val occurrenceKey: String,
    val entryId: Long,
    val profileName: String,
    val scheduledAt: Long,
    val executedAt: Long?,
    val actions: String,
    val result: String,
    val message: String?,
    val attempts: Int = 0,
)

@Entity(tableName = "eeprom_write", indices = [Index(value = ["deviceKey", "timestamp"])])
data class EepromWriteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val deviceKey: String,
    val timestamp: Long,
    val source: String,
)

/** Last notified condition per device, to avoid repeated notifications. */
@Entity(tableName = "alert_state")
data class AlertStateEntity(
    @PrimaryKey val deviceKey: String,
    val alarmCode: String? = null,
    val pelletLow: Boolean = false,
    val offline: Boolean = false,
    val consecutiveFailures: Int = 0,
)

@Entity(tableName = "debug_log", indices = [Index("timestamp")])
data class DebugLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestamp: Long,
    val level: String,
    val message: String,
)

/** Last point in time up to which the schedules of a device were evaluated. */
@Entity(tableName = "schedule_state")
data class ScheduleStateEntity(
    @PrimaryKey val deviceKey: String,
    val checkpoint: Long,
)
