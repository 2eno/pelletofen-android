package app.pelletofen.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import app.pelletofen.core.history.Measurement
import app.pelletofen.data.settings.AppSettings
import app.pelletofen.ui.history.HistoryContent
import app.pelletofen.ui.history.HistoryRange
import app.pelletofen.ui.history.HistoryUi
import app.pelletofen.ui.theme.PelletTheme
import java.time.Duration
import java.time.Instant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Unexpected history data (NaN, Infinity, unknown state) must never crash the history screen. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "de-w411dp-h1200dp")
class HistoryRobustnessTest {
    @get:Rule val compose = createComposeRule()

    private val t0 = Instant.parse("2026-12-02T10:00:00Z")

    private fun row(i: Int, value: Double?, state: String = "HEATING") = Measurement(
        timestamp = t0.plusSeconds(60L * i),
        waterTemp = value,
        waterSetpoint = value,
        flueTemp = value,
        powerLevel = value,
        realPower = value,
        roomTemp = value,
        state = state,
        roomSetpoint = value,
        temps = value?.let { mapOf("temp_water_puffer_get" to it) } ?: emptyMap(),
    )

    private fun show(rows: List<Measurement>, table: Boolean) {
        val ui = HistoryUi(Fixtures.state(), AppSettings(), HistoryRange.DAY, t0, t0.plus(Duration.ofHours(1)), rows)
        compose.setContent { PelletTheme { HistoryContent(ui, table = table, onTable = {}, onRange = {}) } }
        compose.waitForIdle()
        compose.onNodeWithTag("history").assertExists()
    }

    private val bad = listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)

    @Test fun nonFiniteValuesDoNotCrashCharts() = show(listOf(row(0, 50.0), row(1, Double.NaN), row(2, Double.POSITIVE_INFINITY), row(3, 51.0)), table = false)

    @Test fun nonFiniteValuesDoNotCrashTable() = show(bad.mapIndexed { i, v -> row(i, v) }, table = true)

    @Test fun unknownStateDoesNotCrash() = show(listOf(row(0, 50.0, "SOMETHING_NEW"), row(1, 51.0, "")), table = false)

    @Test fun manyRowsWithNonFiniteValuesDoNotCrashDownsampling() = show(List(900) { row(it, if (it % 7 == 0) Double.NaN else 40.0 + it % 5) }, table = false)

    @Test fun onlyNonFiniteValuesShowNoCrash() = show(List(5) { row(it, Double.NaN) }, table = false)
}
