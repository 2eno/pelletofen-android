package app.pelletofen.ui.schedule

import android.net.Uri
import app.pelletofen.TestGraph
import app.pelletofen.ui.stove.StoveSettingsScreen
import app.pelletofen.ui.stove.StoveSettingsViewModel
import app.pelletofen.ui.theme.PelletTheme
import androidx.compose.ui.test.junit4.createComposeRule
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Unit tests for {@link SchedulesViewModel} export error handling. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "de-w411dp-h891dp")
class SchedulesViewModelTest {

    @get:Rule val compose = createComposeRule()

    private lateinit var graph: TestGraph
    private lateinit var vm: SchedulesViewModel

    @Before fun setUp() = runBlocking<Unit> {
        graph = TestGraph()
        graph.session.startDemo()
        val start = System.currentTimeMillis()
        while (graph.repository.state.devices.isEmpty() && System.currentTimeMillis() - start < 10_000) Thread.sleep(20)
        graph.repository.refresh()
        vm = SchedulesViewModel(
            repository = graph.repository,
            schedules = graph.schedules,
            settingsRepository = graph.settings,
            db = graph.db,
            alarms = graph.runner.alarms,
            work = graph.runner.workScheduler,
            notifier = graph.runner.notifier,
            clock = graph.clock,
            context = graph.context,
        )
    }

    @After fun tearDown() = graph.close()

    @Test fun exportFailsWhenOutputStreamIsNull() = runBlocking<Unit> {
        vm.addProfile("Test")
        // A clearly non-existent ContentProvider authority — on Robolectric this
        // causes openOutputStream to throw, which runCatching turns into FAILED.
        vm.export(Uri.parse("content://com.android.providers.userdata/test.txt"), ExportFormat.TEXT)
        assert(vm.exportResult.value == ExportResult.FAILED) {
            "Expected FAILED but got ${vm.exportResult.value}"
        }
    }

    @Test fun dismissExportResultClearsState() = runBlocking<Unit> {
        vm.addProfile("Test")
        vm.export(Uri.parse("content://com.android.providers.userdata/test.txt"), ExportFormat.TEXT)
        assert(vm.exportResult.value == ExportResult.FAILED)
        vm.dismissExportResult()
        assert(vm.exportResult.value == null)
    }
}
