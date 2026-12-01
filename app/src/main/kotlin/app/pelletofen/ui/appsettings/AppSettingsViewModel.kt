package app.pelletofen.ui.appsettings

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.pelletofen.data.db.AppDatabase
import app.pelletofen.data.db.DebugLogEntity
import app.pelletofen.data.repo.Session
import app.pelletofen.data.repo.SessionManager
import app.pelletofen.data.repo.StoveRepository
import app.pelletofen.data.settings.AppSettings
import app.pelletofen.data.settings.NotificationType
import app.pelletofen.data.settings.SettingsRepository
import app.pelletofen.work.WorkScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AppSettingsUi(
    val settings: AppSettings = AppSettings(),
    val session: Session = Session.LoggedOut,
    val languages: List<String> = listOf("ENG"),
    val debugLog: List<DebugLogEntity> = emptyList(),
)

@HiltViewModel
class AppSettingsViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val session: SessionManager,
    repository: StoveRepository,
    private val db: AppDatabase,
    private val work: WorkScheduler,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    val state: StateFlow<AppSettingsUi> = combine(settingsRepository.settings, repository.uiState, db.debugLog().observe(200)) { s, stove, log ->
        AppSettingsUi(
            settings = s,
            session = stove.session,
            languages = (stove.map?.languages.orEmpty() + "ENG").sorted().distinct(),
            debugLog = log,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettingsUi())

    fun update(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch {
            settingsRepository.update(transform)
            work.ensurePeriodic()
        }
    }

    fun toggleNotification(type: NotificationType, enabled: Boolean) = update {
        it.copy(enabledNotifications = if (enabled) it.enabledNotifications + type else it.enabledNotifications - type)
    }

    /** Changing the cloud endpoint ends the session (tokens belong to the old endpoint). */
    fun saveCloud(baseUrl: String, customerCode: String, brandId: String) {
        if (!AppSettings.isValidBaseUrl(baseUrl)) return
        viewModelScope.launch {
            val old = settingsRepository.current()
            val changed = old.baseUrl != baseUrl.trim().trimEnd('/') || old.customerCode != customerCode.trim() || old.brandId != brandId.trim()
            if (changed && !old.demoMode) session.logout()
            settingsRepository.update { it.copy(baseUrl = baseUrl, customerCode = customerCode, brandId = brandId) }
        }
    }

    fun logout() {
        viewModelScope.launch { session.logout() }
    }

    fun clearLog() {
        viewModelScope.launch { db.debugLog().clear() }
    }

    fun exportLog(uri: Uri) {
        viewModelScope.launch {
            val text = db.debugLog().all().joinToString("\n") { "${Instant.ofEpochMilli(it.timestamp)} ${it.level} ${it.message}" }
            withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray()) } }
            }
        }
    }
}
