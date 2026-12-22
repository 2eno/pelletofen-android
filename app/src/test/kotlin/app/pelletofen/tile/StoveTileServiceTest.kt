package app.pelletofen.tile

import android.os.Looper
import android.service.quicksettings.Tile
import app.pelletofen.MainActivity
import app.pelletofen.widget.AppDbSeeder
import dagger.hilt.android.EntryPointAccessors
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * The tile only reads the cache; a tap just opens the app (confirmation there, the planner
 * does the writing). Hilt injects the real SummaryLoader.
 */
@RunWith(RobolectricTestRunner::class)
class StoveTileServiceTest {
    private lateinit var seeder: AppDbSeeder
    private lateinit var service: StoveTileService
    private lateinit var tile: Tile

    @Before fun setUp() {
        seeder = AppDbSeeder()
        service = Robolectric.buildService(StoveTileService::class.java).create().get()
        tile = service.qsTile
        tile.label = PENDING
    }

    @After fun tearDown() = seeder.close()

    private fun listen() {
        service.onStartListening()
        val deadline = System.currentTimeMillis() + 10_000
        while (tile.label == PENDING && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        assertTrue(tile.label != PENDING, "tile was not updated")
    }

    @Test fun `no devices shows unavailable tile`() {
        listen()
        assertEquals(Tile.STATE_UNAVAILABLE, tile.state)
    }

    @Test fun `corrupt cache shows unavailable tile`() {
        kotlinx.coroutines.runBlocking { seeder.seed(alarm = false, corruptRaw = true) }
        listen()
        assertEquals(Tile.STATE_UNAVAILABLE, tile.state)
    }

    @Test fun `alarm is shown on the tile and does not start anything`() {
        kotlinx.coroutines.runBlocking { seeder.seed(alarm = true, name = "Alarmofen") }
        listen()
        assertEquals("Alarmofen", tile.label)
        assertEquals(Tile.STATE_INACTIVE, tile.state)
        val entry = EntryPointAccessors.fromApplication(service, app.pelletofen.widget.WidgetEntryPoint::class.java)
        val summary = assertNotNull(kotlinx.coroutines.runBlocking { entry.summaryLoader().load() })
        val alarm = assertNotNull(summary.alarm)
        // Must differ from the status text, otherwise the subtitle fallback would satisfy the check.
        assertNotEquals(summary.statusText, alarm)
        assertEquals(alarm, tile.subtitle.toString())
        assertNull(entry.repository().state.command)
        assertNull(shadowOf(androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()).nextStartedActivity)
    }

    @Test fun `running stove shows active tile`() {
        kotlinx.coroutines.runBlocking { seeder.seed(alarm = false) }
        listen()
        assertEquals(Tile.STATE_ACTIVE, tile.state)
    }

    @Test fun `tap only opens the app with the toggle confirmation`() {
        // Robolectric has no tile binder: capture what the tile asks the system UI to start.
        val iqs = Class.forName("android.service.quicksettings.IQSService")
        var started: android.app.PendingIntent? = null
        val binder = java.lang.reflect.Proxy.newProxyInstance(iqs.classLoader, arrayOf(iqs)) { _, m, args ->
            if (m.name == "startActivity") started = args[1] as android.app.PendingIntent
            null
        }
        android.service.quicksettings.TileService::class.java.getDeclaredField("mService").apply { isAccessible = true }.set(service, binder)
        service.onClick()
        val intent = shadowOf(assertNotNull(started)).savedIntent
        assertEquals(MainActivity.ACTION_CONFIRM_TOGGLE, intent.action)
        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertNull(EntryPointAccessors.fromApplication(service, app.pelletofen.widget.WidgetEntryPoint::class.java).repository().state.command)
    }

    private companion object {
        const val PENDING = "PENDING"
    }
}
