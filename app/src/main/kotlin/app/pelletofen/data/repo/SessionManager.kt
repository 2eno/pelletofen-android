package app.pelletofen.data.repo

import app.pelletofen.data.settings.SettingsRepository
import javax.inject.Inject
import javax.inject.Singleton

/** Login, logout and demo mode. */
@Singleton
class SessionManager @Inject constructor(
    private val settings: SettingsRepository,
    private val repository: StoveRepository,
) {
    suspend fun startDemo() {
        repository.clearSessionData()
        settings.update { it.copy(demoMode = true, selectedDeviceKey = null) }
        repository.reloadLocal()
        repository.loadDevices()
    }

    /** Cloud login, see milestone 2. */
    suspend fun login(email: String, password: String) {
        require(email.isNotBlank() && password.isNotBlank())
        throw UnsupportedOperationException("cloud login follows in milestone 2")
    }

    suspend fun leaveDemo() {
        repository.clearSessionData()
        settings.update { it.copy(demoMode = false, selectedDeviceKey = null) }
        repository.reloadLocal()
    }
}
