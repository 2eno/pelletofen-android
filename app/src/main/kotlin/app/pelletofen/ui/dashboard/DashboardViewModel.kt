package app.pelletofen.ui.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.pelletofen.data.repo.StoveRepository
import app.pelletofen.data.repo.StoveUiState
import app.pelletofen.data.settings.AppSettings
import app.pelletofen.data.settings.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class DashboardViewModel @Inject constructor(
    private val repository: StoveRepository,
    settings: SettingsRepository,
) : ViewModel() {
    val state: StateFlow<StoveUiState> = repository.uiState
    val settings: StateFlow<AppSettings> = settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    fun refresh() {
        viewModelScope.launch { runCatching { repository.refresh() } }
    }

    fun selectDevice(key: String) {
        viewModelScope.launch { repository.selectDevice(key) }
    }
}
