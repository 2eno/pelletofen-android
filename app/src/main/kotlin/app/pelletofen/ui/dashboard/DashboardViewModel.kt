package app.pelletofen.ui.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.pelletofen.core.command.StoveCommand
import app.pelletofen.core.demo.DemoBackend
import app.pelletofen.data.repo.StoveRepository
import app.pelletofen.data.repo.StoveUiState
import app.pelletofen.data.settings.AppSettings
import app.pelletofen.data.settings.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import java.math.BigDecimal
import java.time.Clock
import java.time.Duration
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class DashboardUi(
    val stove: StoveUiState = StoveUiState(),
    val settings: AppSettings = AppSettings(),
)

/** User actions of the dashboard (also used by UI tests). */
interface DashboardActions {
    fun refresh()

    fun selectDevice(key: String)

    fun reloadDevices() {}

    fun turnOn()

    fun turnOff()

    fun setValue(key: String, value: BigDecimal)

    fun dismissCommand()

    fun demoAlarm(on: Boolean) {}

    fun demoPelletReserve() {}

    fun demoOffline() {}
}

@HiltViewModel
class DashboardViewModel @Inject constructor(
    private val repository: StoveRepository,
    settings: SettingsRepository,
    private val demo: DemoBackend,
    private val clock: Clock,
) : ViewModel(),
    DashboardActions {
    val state: StateFlow<DashboardUi> = combine(repository.uiState, settings.settings) { stove, s -> DashboardUi(stove, s) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DashboardUi())

    override fun refresh() {
        viewModelScope.launch { runCatching { repository.refresh() } }
    }

    /** Foreground polling: refresh if the last reading is older than [interval]. */
    fun refreshIfStale(interval: Duration) {
        val last = repository.state.lastSuccess
        if (repository.state.refreshing) return
        if (last == null || Duration.between(last, clock.instant()) >= interval.minusSeconds(5)) refresh()
    }

    override fun reloadDevices() {
        viewModelScope.launch { runCatching { repository.loadDevices() } }
    }

    override fun selectDevice(key: String) {
        viewModelScope.launch { repository.selectDevice(key) }
    }

    override fun turnOn() = command(StoveCommand.TurnOn)

    override fun turnOff() = command(StoveCommand.TurnOff)

    override fun setValue(key: String, value: BigDecimal) = command(StoveCommand.SetValue(key, value))

    override fun dismissCommand() = repository.clearCommand()

    private fun command(c: StoveCommand) {
        viewModelScope.launch { repository.execute(c) }
    }

    override fun demoAlarm(on: Boolean) {
        val device = repository.state.selected ?: return
        viewModelScope.launch {
            if (on) demo.triggerAlarm(device, 2) else demo.resetAlarm(device)
            refresh()
        }
    }

    override fun demoPelletReserve() {
        val device = repository.state.selected ?: return
        viewModelScope.launch {
            demo.setPelletReserve(device, !demo.stove(device).pelletReserve)
            refresh()
        }
    }

    override fun demoOffline() {
        demo.offline = !demo.offline
        refresh()
    }
}
