package app.pelletofen.ui

import android.net.Uri
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import app.pelletofen.TestGraph
import app.pelletofen.ui.schedule.ExportFormat
import app.pelletofen.ui.schedule.SchedulesScreen
import app.pelletofen.ui.theme.PelletTheme
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.OutputStream
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The user sees whether the schedule export was written to the chosen location. */
@RunWith(RobolectricTestRunner::class)
class SchedulesExportTest {
    @get:Rule val compose = createComposeRule()

    private val uri = Uri.parse("content://app.pelletofen.test/export.txt")
    private lateinit var graph: TestGraph

    @Before fun setUp() {
        graph = TestGraph()
    }

    @After fun tearDown() = graph.close()

    private fun exportShows(message: String, open: () -> OutputStream) {
        shadowOf(graph.context.contentResolver).registerOutputStreamSupplier(uri, open)
        val vm = graph.schedulesViewModel()
        compose.setContent { PelletTheme { SchedulesScreen({ _, _ -> }, vm) } }
        vm.export(uri, ExportFormat.HOME_ASSISTANT)
        val status = hasText(message) and hasAnyAncestor(hasTestTag("schedules_export_status"))
        compose.waitReal(message = { "\"$message\" is not shown" }) { compose.onAllNodes(status).fetchSemanticsNodes().size == 1 }
    }

    @Test
    @Config(qualifiers = "de-w411dp-h891dp")
    fun `failed export shows a message in German`() = exportShows("Export fehlgeschlagen.") { throw FileNotFoundException("cannot open") }

    @Test
    @Config(qualifiers = "en-w411dp-h891dp")
    fun `failed export shows a message in English`() = exportShows("Export failed.") { throw FileNotFoundException("cannot open") }

    @Test
    @Config(qualifiers = "de-w411dp-h891dp")
    fun `successful export writes the file and confirms it`() {
        val out = ByteArrayOutputStream()
        exportShows("Datei gespeichert.") { out }
        assert(out.size() > 0) { "nothing was written" }
    }
}
