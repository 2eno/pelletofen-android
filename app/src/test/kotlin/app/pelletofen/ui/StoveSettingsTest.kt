package app.pelletofen.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import app.pelletofen.TestGraph
import app.pelletofen.ui.stove.StoveSettingsScreen
import app.pelletofen.ui.stove.StoveSettingsViewModel
import app.pelletofen.ui.theme.PelletTheme
import java.math.BigDecimal
import java.time.LocalDateTime
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "de-w411dp-h891dp")
class StoveSettingsTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var graph: TestGraph
    private lateinit var vm: StoveSettingsViewModel

    @Before fun setUp() = runBlocking<Unit> {
        graph = TestGraph()
        graph.session.startDemo()
        val start = System.currentTimeMillis()
        while (graph.repository.state.devices.isEmpty() && System.currentTimeMillis() - start < 10_000) Thread.sleep(20)
        graph.repository.refresh()
        vm = StoveSettingsViewModel(graph.repository, graph.settings, graph.db, graph.clock, graph.context)
        compose.setContent { PelletTheme(dynamicColor = false) { StoveSettingsScreen(onOpenRegisters = {}, viewModel = vm) } }
    }

    @After fun tearDown() = graph.close()

    private fun scrollTo(tag: String) = compose.onNodeWithTag("stove_settings").performScrollToNode(hasTestTag(tag))

    private fun demoValue(key: String): BigDecimal? {
        val device = graph.repository.state.selected!!
        return runBlocking { graph.repository.refresh(device.key) }.reading.value(key)
    }

    @Test fun safeRegisterCanBeChangedDirectly() {
        compose.waitReal { vm.state.value.groups.isNotEmpty() }
        scrollTo("num_temp_water_set_plus")
        compose.onNodeWithTag("num_temp_water_set_plus").performClick()
        scrollTo("num_temp_water_set_apply")
        compose.onNodeWithTag("num_temp_water_set_apply").performClick()
        compose.waitReal(message = { "cmd=${graph.repository.state.command}" }) { demoValue("temp_water_set")?.compareTo(BigDecimal(66)) == 0 }
    }

    @Test fun expertRegisterIsLockedWithoutExpertMode() {
        compose.waitReal { vm.state.value.groups.isNotEmpty() }
        compose.onNodeWithTag("stove_settings").performScrollToNode(hasText("COCLEA (1)"))
        compose.onNodeWithText("COCLEA (1)").performClick()
        scrollTo("setting_coclea_load_set")
        compose.onAllNodesWithText("Nur Expertenansicht").onFirst().assertExists()
        compose.onNodeWithTag("num_coclea_load_set_plus").assertDoesNotExist()
    }

    @Test fun expertWriteShowsOldAndNewValueAndNeedsConfirmation() {
        compose.waitReal { vm.state.value.groups.isNotEmpty() }
        compose.onNodeWithTag("expert_switch").performClick()
        compose.onNodeWithText("Expertenansicht aktivieren?").assertIsDisplayed()
        compose.onNodeWithTag("expert_confirm").performClick()
        compose.waitReal { vm.state.value.settings.expertMode }
        compose.onNodeWithTag("stove_settings").performScrollToNode(hasText("COCLEA (1)"))
        compose.onNodeWithText("COCLEA (1)").performClick()
        scrollTo("num_coclea_load_set_plus")
        compose.onNodeWithTag("num_coclea_load_set_plus").performClick()
        scrollTo("num_coclea_load_set_apply")
        compose.onNodeWithTag("num_coclea_load_set_apply").performClick()
        compose.onNodeWithText("Alter Wert: 0").assertIsDisplayed()
        compose.onNodeWithTag("expert_new_value").assertTextContains("Neuer Wert: 1")
        assertEquals(0, BigDecimal.ZERO.compareTo(demoValue("coclea_load_set")))
        compose.onNodeWithTag("expert_write_confirm").performClick()
        compose.waitReal { demoValue("coclea_load_set")?.compareTo(BigDecimal.ONE) == 0 }
    }

    @Test fun clockSync() {
        compose.waitReal { vm.state.value.clock != null }
        compose.onNodeWithTag("clock_sync").performClick()
        val expected = LocalDateTime.now().withSecond(0).withNano(0)
        compose.waitReal {
            val v = demoValue("clock_minute_set")?.toInt()
            v == expected.minute || v == expected.plusMinutes(1).minute
        }
    }
}
