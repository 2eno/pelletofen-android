package app.pelletofen.widget

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.pelletofen.core.command.CommandPlanner
import app.pelletofen.core.command.StoveCommand
import app.pelletofen.core.demo.DemoStove
import app.pelletofen.core.register.StoveReading
import app.pelletofen.core.stove.StoveView
import app.pelletofen.data.db.AppDatabase
import app.pelletofen.data.db.DeviceEntity
import app.pelletofen.data.db.LastReadingEntity
import app.pelletofen.data.db.RegisterMapEntity
import java.time.Instant
import java.time.ZoneId

/**
 * Seeds the database of the real Hilt app graph (same file as the app, "pelletofen.db") so that
 * widget, tile and RefreshAction can be tested through their real entry points.
 */
class AppDbSeeder {
    private val context: Context = ApplicationProvider.getApplicationContext()
    val db: AppDatabase = Room.databaseBuilder(context, AppDatabase::class.java, "pelletofen.db").allowMainThreadQueries().build()

    fun close() = db.close()

    suspend fun seed(alarm: Boolean, corruptRaw: Boolean = false, name: String = "Testofen"): String {
        val now = Instant.ofEpochMilli(NOW)
        val start = now.minusSeconds(300)
        val stove = DemoStove(start, ZoneId.of("UTC"), initialWater = 58.0)
        val writes = CommandPlanner.plan(StoveView(StoveReading(stove.map, stove.read(start), start)), StoveCommand.TurnOn)
        stove.write(start, writes.map { it.offset }, writes.map { it.mask }, writes.map { it.raw })
        if (alarm) stove.triggerAlarm(now, 1)
        val raw = if (corruptRaw) "not json" else stove.read(now).entries.joinToString(",", "{", "}") { "\"${it.key}\":${it.value}" }
        db.devices().insert(
            listOf(
                DeviceEntity(
                    key = "DEV1/PROD1", id = "DEV1", idDevice = "DEV1", idProduct = "PROD1", name = name, serial = "SN1",
                    productName = "TestStove", isOnline = true, idRegistersMap = "99", mac = "AA:BB", demo = false, sortIndex = 0,
                ),
            ),
        )
        db.cache().saveRegisterMap(RegisterMapEntity("DEV1/PROD1", "99", DemoStove.registersJson, NOW))
        db.cache().saveLastReading(LastReadingEntity("DEV1/PROD1", raw, NOW))
        return "DEV1/PROD1"
    }

    companion object {
        const val NOW = 1_732_000_000_000L
    }
}
