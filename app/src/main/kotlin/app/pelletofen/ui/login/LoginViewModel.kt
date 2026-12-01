package app.pelletofen.ui.login

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.pelletofen.data.repo.SessionManager
import app.pelletofen.data.settings.AppSettings
import app.pelletofen.data.settings.SettingsRepository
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
) {
    val baseUrlValid: Boolean get() = AppSettings.isValidBaseUrl(baseUrl)
}

@HiltViewModel
class LoginViewModel @Inject constructor(
    private val session: SessionManager,
    private val settings: SettingsRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(LoginUiState())
    val state: StateFlow<LoginUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val s = settings.current()
            _state.update { it.copy(baseUrl = s.baseUrl, customerCode = s.customerCode) }
        }
    }

    fun setBaseUrl(url: String) = _state.update { it.copy(baseUrl = url) }

    fun setCustomerCode(code: String) = _state.update { it.copy(customerCode = code) }

    fun login(email: String, password: String) {
        if (_state.value.busy || email.isBlank() || password.isBlank() || !_state.value.baseUrlValid) return
        run {
            settings.update { it.copy(baseUrl = _state.value.baseUrl, customerCode = _state.value.customerCode) }
            session.login(email.trim(), password)
        }
    }

    fun startDemo() = run { session.startDemo() }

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
