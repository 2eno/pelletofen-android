package app.pelletofen.data.db

import androidx.room.AutoMigration
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface DeviceDao {
    @Query("SELECT * FROM device WHERE demo = :demo ORDER BY sortIndex")
    fun observe(demo: Boolean): Flow<List<DeviceEntity>>

    @Query("SELECT * FROM device WHERE demo = :demo ORDER BY sortIndex")
    suspend fun all(demo: Boolean): List<DeviceEntity>

    @Query("SELECT * FROM device")
    suspend fun everything(): List<DeviceEntity>

    @Transaction
    suspend fun replace(demo: Boolean, devices: List<DeviceEntity>) {
        deleteAll(demo)
        insert(devices)
    }

    @Query("DELETE FROM device WHERE demo = :demo")
    suspend fun deleteAll(demo: Boolean)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(devices: List<DeviceEntity>)
}

@Dao
interface CacheDao {
    @Query("SELECT * FROM register_map WHERE deviceKey = :deviceKey")
    suspend fun registerMap(deviceKey: String): RegisterMapEntity?

    @Upsert
    suspend fun saveRegisterMap(entity: RegisterMapEntity)

    @Query("DELETE FROM register_map WHERE deviceKey = :deviceKey")
    suspend fun deleteRegisterMap(deviceKey: String)

    @Query("DELETE FROM last_reading WHERE deviceKey = :deviceKey")
    suspend fun deleteLastReading(deviceKey: String)

    @Query("DELETE FROM register_map")
    suspend fun clearRegisterMaps()

    @Query("SELECT * FROM last_reading WHERE deviceKey = :deviceKey")
    suspend fun lastReading(deviceKey: String): LastReadingEntity?

    @Upsert
    suspend fun saveLastReading(entity: LastReadingEntity)

    @Query("SELECT * FROM alert_state WHERE deviceKey = :deviceKey")
    suspend fun alertState(deviceKey: String): AlertStateEntity?

    @Upsert
    suspend fun saveAlertState(entity: AlertStateEntity)

    @Query("DELETE FROM last_reading")
    suspend fun clearLastReadings()
}

@Dao
interface MeasurementDao {
    @Insert
    suspend fun insert(m: MeasurementEntity)

    @Query("SELECT * FROM measurement WHERE deviceKey = :deviceKey AND timestamp >= :from ORDER BY timestamp")
    fun observeSince(deviceKey: String, from: Long): Flow<List<MeasurementEntity>>

    @Query("SELECT * FROM measurement WHERE deviceKey = :deviceKey AND timestamp >= :from ORDER BY timestamp")
    suspend fun since(deviceKey: String, from: Long): List<MeasurementEntity>

    /** Timestamp of the row inserted last; not the highest one if the system clock was set back. */
    @Query("SELECT timestamp FROM measurement WHERE deviceKey = :deviceKey ORDER BY id DESC LIMIT 1")
    suspend fun lastRecordedTimestamp(deviceKey: String): Long?

    @Query("DELETE FROM measurement WHERE timestamp < :before")
    suspend fun deleteOlderThan(before: Long)
}

@Dao
interface ScheduleDao {
    @Query("SELECT * FROM profile WHERE deviceKey = :deviceKey ORDER BY sortIndex, id")
    fun observeProfiles(deviceKey: String): Flow<List<ProfileEntity>>

    @Query("SELECT * FROM profile WHERE deviceKey = :deviceKey ORDER BY sortIndex, id")
    suspend fun profiles(deviceKey: String): List<ProfileEntity>

    @Query("SELECT * FROM profile")
    suspend fun allProfiles(): List<ProfileEntity>

    @Query("SELECT * FROM profile WHERE id = :id")
    suspend fun profile(id: Long): ProfileEntity?

    @Insert
    suspend fun insertProfile(p: ProfileEntity): Long

    @Update
    suspend fun updateProfile(p: ProfileEntity)

    @Query("DELETE FROM profile WHERE id = :id")
    suspend fun deleteProfile(id: Long)

    @Query("SELECT * FROM schedule_entry WHERE profileId IN (SELECT id FROM profile WHERE deviceKey = :deviceKey) ORDER BY minuteOfDay")
    fun observeEntries(deviceKey: String): Flow<List<ScheduleEntryEntity>>

    @Query("SELECT * FROM schedule_entry WHERE profileId IN (SELECT id FROM profile WHERE deviceKey = :deviceKey) ORDER BY minuteOfDay")
    suspend fun entries(deviceKey: String): List<ScheduleEntryEntity>

    @Query("SELECT * FROM schedule_entry WHERE profileId = :profileId ORDER BY minuteOfDay")
    suspend fun entriesOf(profileId: Long): List<ScheduleEntryEntity>

    @Query("SELECT * FROM schedule_entry WHERE id = :id")
    suspend fun entry(id: Long): ScheduleEntryEntity?

    @Insert
    suspend fun insertEntry(e: ScheduleEntryEntity): Long

    @Update
    suspend fun updateEntry(e: ScheduleEntryEntity)

    @Query("DELETE FROM schedule_entry WHERE id = :id")
    suspend fun deleteEntry(id: Long)

    @Query("SELECT * FROM schedule_exception WHERE deviceKey = :deviceKey ORDER BY epochDay")
    fun observeExceptions(deviceKey: String): Flow<List<ScheduleExceptionEntity>>

    @Query("SELECT * FROM schedule_exception WHERE deviceKey = :deviceKey ORDER BY epochDay")
    suspend fun exceptions(deviceKey: String): List<ScheduleExceptionEntity>

    @Insert
    suspend fun insertException(e: ScheduleExceptionEntity): Long

    @Query("DELETE FROM schedule_exception WHERE id = :id")
    suspend fun deleteException(id: Long)

    @Query("DELETE FROM schedule_exception WHERE epochDay < :before")
    suspend fun deleteExceptionsBefore(before: Long)

    @Transaction
    suspend fun copyProfile(source: ProfileEntity, newName: String): Long {
        val id = insertProfile(source.copy(id = 0, name = newName, active = false, sortIndex = source.sortIndex + 1))
        entriesOf(source.id).forEach { insertEntry(it.copy(id = 0, profileId = id)) }
        return id
    }
}

@Dao
interface LogDao {
    /** Returns -1 if the occurrence is already logged (unique key). */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(e: ExecutionLogEntity): Long

    @Update
    suspend fun update(e: ExecutionLogEntity)

    @Query("SELECT * FROM execution_log WHERE occurrenceKey = :key")
    suspend fun byKey(key: String): ExecutionLogEntity?

    @Query("SELECT * FROM execution_log WHERE deviceKey = :deviceKey ORDER BY scheduledAt DESC LIMIT :limit")
    fun observe(deviceKey: String, limit: Int = 300): Flow<List<ExecutionLogEntity>>

    @Query("SELECT * FROM execution_log WHERE deviceKey = :deviceKey ORDER BY scheduledAt DESC LIMIT :limit")
    suspend fun recent(deviceKey: String, limit: Int = 300): List<ExecutionLogEntity>

    @Query("SELECT * FROM execution_log WHERE result = :result")
    suspend fun withResult(result: String): List<ExecutionLogEntity>

    @Query("SELECT * FROM execution_log WHERE deviceKey = :deviceKey AND result = :result")
    suspend fun withResult(deviceKey: String, result: String): List<ExecutionLogEntity>

    @Query("SELECT checkpoint FROM schedule_state WHERE deviceKey = :deviceKey")
    suspend fun checkpoint(deviceKey: String): Long?

    @Upsert
    suspend fun saveCheckpoint(state: ScheduleStateEntity)

    @Query("DELETE FROM execution_log WHERE scheduledAt < :before")
    suspend fun deleteOlderThan(before: Long)

    @Insert
    suspend fun insertEeprom(e: EepromWriteEntity)

    @Query("SELECT timestamp FROM eeprom_write WHERE deviceKey = :deviceKey AND timestamp >= :from")
    suspend fun eepromSince(deviceKey: String, from: Long): List<Long>

    @Query("DELETE FROM eeprom_write WHERE timestamp < :before")
    suspend fun deleteEepromBefore(before: Long)
}

@Dao
interface DebugLogDao {
    @Insert
    suspend fun insert(e: DebugLogEntity)

    @Query("SELECT * FROM debug_log ORDER BY id DESC LIMIT :limit")
    fun observe(limit: Int = 500): Flow<List<DebugLogEntity>>

    @Query("SELECT * FROM debug_log ORDER BY id")
    suspend fun all(): List<DebugLogEntity>

    @Query("DELETE FROM debug_log WHERE id <= (SELECT MAX(id) FROM debug_log) - :keep")
    suspend fun trim(keep: Int = 3000)

    @Query("DELETE FROM debug_log")
    suspend fun clear()
}

@Database(
    entities = [
        DeviceEntity::class,
        RegisterMapEntity::class,
        LastReadingEntity::class,
        MeasurementEntity::class,
        ProfileEntity::class,
        ScheduleEntryEntity::class,
        ScheduleExceptionEntity::class,
        ExecutionLogEntity::class,
        EepromWriteEntity::class,
        AlertStateEntity::class,
        DebugLogEntity::class,
        ScheduleStateEntity::class,
    ],
    version = 2,
    exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2)],
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun devices(): DeviceDao

    abstract fun cache(): CacheDao

    abstract fun measurements(): MeasurementDao

    abstract fun schedules(): ScheduleDao

    abstract fun log(): LogDao

    abstract fun debugLog(): DebugLogDao
}
