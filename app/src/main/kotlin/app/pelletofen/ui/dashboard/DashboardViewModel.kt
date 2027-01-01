package app.pelletofen.ui.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.pelletofen.core.command.StoveCommand
import app.pelletofen.core.demo.DemoBackend
import app.pelletofen.core.schedule.Occurrence
import app.pelletofen.core.schedule.ScheduleCalculator
import app.pelletofen.core.schedule.ScheduleSet
import app.pelletofen.data.repo.StoveRepository
import app.pelletofen.data.repo.StoveUiState
import app.pelletofen.data.schedule.ScheduleRepository
import app.pelletofen.data.settings.AppSettings
import app.pelletofen.data.settings.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import java.math.BigDecimal
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class DashboardUi(
    val stove: StoveUiState = StoveUiState(),
    val settings: AppSettings = AppSettings(),
    /** Next scheduled action of the selected stove; null while paused or if nothing is coming up. */
    val next: Occurrence? = null,
    /** True if there is an upcoming action that is held back because all schedules are paused. */
    val schedulesPaused: Boolean = false,
    val today: LocalDate = LocalDate.now(),
)

private data class Upcoming(val deviceKey: String?, val next: Occurrence?, val paused: Boolean, val today: LocalDate)

/** Upper bound between two recomputations: catches midnight, clock changes and time spent in deep sleep. */
private const val UPCOMING_TICK_MILLIS = 60_000L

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
    schedules: ScheduleRepository,
    private val demo: DemoBackend,
    private val clock: Clock,
) : ViewModel(),
    DashboardActions {
    private val scheduleSet = repository.uiState.map { it.selectedKey }.distinctUntilChanged().flatMapLatest { key ->
        if (key == null) flowOf(null to ScheduleSet(emptyList(), emptyList())) else schedules.observe(key).map { key to it }
    }

    private val upcoming = combine(scheduleSet, settings.settings.map { it.schedulesPaused }.distinctUntilChanged(), ::Pair)
        .flatMapLatest { (data, paused) -> upcoming(data.first, data.second, paused) }
        .distinctUntilChanged()

    val state: StateFlow<DashboardUi> = combine(repository.uiState, settings.settings, upcoming) { stove, s, u ->
        // right after a stove change the schedules of the previous one must not be shown
        val current = u.takeIf { it.deviceKey == stove.selectedKey }
        DashboardUi(
            stove = stove,
            settings = s,
            next = current?.next?.takeUnless { current.paused },
            schedulesPaused = current != null && current.paused && current.next != null,
            today = u.today,
        )
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DashboardUi())

    /** Emits again once the next action is due and, at the latest, every [UPCOMING_TICK_MILLIS]. */
    private fun upcoming(deviceKey: String?, set: ScheduleSet, paused: Boolean) = flow {
        while (true) {
            val now = clock.instant()
            val next = ScheduleCalculator.next(set, now, clock.zone)
            emit(Upcoming(deviceKey, next, paused, now.atZone(clock.zone).toLocalDate()))
            val untilDue = next?.let { Duration.between(now, it.instant).toMillis() + 1 } ?: UPCOMING_TICK_MILLIS
            delay(untilDue.coerceAtMost(UPCOMING_TICK_MILLIS))
        }
    }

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
