package app.pelletofen.ui.login

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.pelletofen.data.repo.SessionManager
import app.pelletofen.data.repo.StoveRepository
import app.pelletofen.data.settings.AppSettings
import app.pelletofen.data.settings.SettingsRepository
import app.pelletofen.work.WorkScheduler
import app.pelletofen.work.runIgnoringFailures
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class LoginUiState(
    val busy: Boolean = false,
    val error: Throwable? = null,
    val baseUrl: String = AppSettings.DEFAULT_BASE_URL,
    val customerCode: String = AppSettings.DEFAULT_CUSTOMER_CODE,
    val debugLog: Boolean = false,
    val logText: String? = null,
) {
    val baseUrlValid: Boolean get() = AppSettings.isValidBaseUrl(baseUrl)
}

@HiltViewModel
class LoginViewModel @Inject constructor(
    private val session: SessionManager,
    private val settings: SettingsRepository,
    private val log: app.pelletofen.util.DebugLog,
    private val repository: StoveRepository,
    private val work: WorkScheduler,
) : ViewModel() {
    private val _state = MutableStateFlow(LoginUiState())
    val state: StateFlow<LoginUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val s = settings.current()
            _state.update { it.copy(baseUrl = s.baseUrl, customerCode = s.customerCode, debugLog = s.debugLog) }
        }
    }

    fun setBaseUrl(url: String) = _state.update { it.copy(baseUrl = url) }

    fun setCustomerCode(code: String) = _state.update { it.copy(customerCode = code) }

    fun login(email: String, password: String) {
        if (_state.value.busy || email.isBlank() || password.isBlank() || !_state.value.baseUrlValid) return
        run {
            settings.update { it.copy(baseUrl = _state.value.baseUrl, customerCode = _state.value.customerCode) }
            session.login(email.trim(), password)
            // logout removed the devices and with them the schedule alarm: set it again once they are back.
            // A failed device list does not fail the login; the dashboard shows it and offers a reload.
            runIgnoringFailures("device list after login failed", log::e) {
                repository.loadDevices()
                work.runSchedulesNow("login")
            }
        }
    }

    fun startDemo() = run { session.startDemo() }

    fun setDebugLog(enabled: Boolean) {
        _state.update { it.copy(debugLog = enabled) }
        viewModelScope.launch { settings.update { it.copy(debugLog = enabled) } }
    }

    /** Loads the log text for sharing; the screen opens the share sheet and calls [logShared]. */
    fun prepareLog() {
        viewModelScope.launch { _state.update { it.copy(logText = log.export().ifBlank { "(empty)" }) } }
    }

    fun logShared() = _state.update { it.copy(logText = null) }

    private fun run(block: suspend () -> Unit) {
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(error = e) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }
}
