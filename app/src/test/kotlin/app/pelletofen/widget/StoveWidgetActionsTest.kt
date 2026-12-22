package app.pelletofen.widget

import android.content.Context
import androidx.glance.GlanceId
import androidx.glance.action.actionParametersOf
import androidx.test.core.app.ApplicationProvider
import app.pelletofen.core.backend.StoveDevice
import app.pelletofen.core.demo.DemoStove
import app.pelletofen.core.register.StoveReading
import app.pelletofen.core.stove.StoveState
import app.pelletofen.core.stove.StoveView
import dagger.hilt.android.EntryPointAccessors
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * RefreshAction and WidgetUpdater run against the real Hilt graph. Neither has a write path
 * (they only read and re-render), so these tests assert that no command is started and that
 * missing session / cache never throws.
 */
@RunWith(RobolectricTestRunner::class)
class StoveWidgetActionsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var seeder: AppDbSeeder
    private val entry get() = EntryPointAccessors.fromApplication(context, WidgetEntryPoint::class.java)
    private val glanceId = object : GlanceId {}

    @Before fun setUp() {
        seeder = AppDbSeeder()
    }

    @After fun tearDown() = seeder.close()

    private fun refresh() = runBlocking { RefreshAction().onAction(context, glanceId, actionParametersOf()) }

    @Test fun `refresh without devices does nothing and does not throw`() {
        refresh()
        assertNull(runBlocking { entry.summaryLoader().selectedDeviceKey() })
        assertNull(entry.repository().state.command)
    }

    @Test fun `refresh without session swallows the read error and keeps the cache`() = runBlocking {
        seeder.seed(alarm = false)
        refresh() // no login: refresh fails with NotLoggedIn, must not crash
        assertNull(entry.repository().state.command)
        assertEquals(AppDbSeeder.NOW, seeder.db.cache().lastReading("DEV1/PROD1")?.timestamp)
    }

    @Test fun `refresh with empty cache does not throw`() = runBlocking {
        seeder.seed(alarm = false)
        seeder.db.cache().clearLastReadings()
        refresh()
        assertNull(entry.summaryLoader().load())
    }

    @Test fun `refresh with corrupt cache does not throw`() = runBlocking {
        seeder.seed(alarm = false, corruptRaw = true)
        refresh()
        assertNull(entry.summaryLoader().load())
    }

    @Test fun `alarm summary is shown and refresh issues no command`() = runBlocking {
        seeder.seed(alarm = true)
        refresh()
        val summary = entry.summaryLoader().load()
        assertNotNull(summary)
        assertEquals(StoveState.ALARM, summary.state)
        assertNotNull(summary.alarm)
        assertNull(entry.repository().state.command)
    }

    @Test fun `widget updater survives readings without widgets or tile`() = runBlocking {
        val now = Instant.ofEpochMilli(AppDbSeeder.NOW)
        val stove = DemoStove(now, java.time.ZoneId.of("UTC"))
        val view = StoveView(StoveReading(stove.map, stove.read(now), now))
        WidgetUpdater(context).onReading(StoveDevice("D", "D", "P", "Testofen"), view)
        assertNull(entry.repository().state.command)
    }
}
