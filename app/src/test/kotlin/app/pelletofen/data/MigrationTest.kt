package app.pelletofen.data

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import app.pelletofen.data.db.AppDatabase
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Existing installations keep their data when the database schema changes. */
@RunWith(RobolectricTestRunner::class)
class MigrationTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java)

    @Test fun migrate1To2KeepsMeasurementsAndSchedules() {
        helper.createDatabase(DB, 1).use { db ->
            db.execSQL(
                "INSERT INTO measurement (deviceKey, timestamp, waterTemp, waterSetpoint, flueTemp, powerLevel, realPower, roomTemp, state) " +
                    "VALUES ('d/p', 1000, 60.0, 65.0, 120.0, 3.0, 3.0, 20.5, 'HEATING')",
            )
            db.execSQL("INSERT INTO profile (id, deviceKey, name, active, sortIndex) VALUES (1, 'd/p', 'Werktag', 1, 0)")
        }
        helper.runMigrationsAndValidate(DB, 2, true).use { db ->
            db.query("SELECT waterTemp, state, roomSetpoint, statusText, tempsJson FROM measurement").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(60.0, c.getDouble(0))
                assertEquals("HEATING", c.getString(1))
                assertTrue(c.isNull(2) && c.isNull(3) && c.isNull(4))
            }
            db.query("SELECT name FROM profile").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("Werktag", c.getString(0))
            }
        }
    }

    companion object {
        const val DB = "migration-test"
    }
}
