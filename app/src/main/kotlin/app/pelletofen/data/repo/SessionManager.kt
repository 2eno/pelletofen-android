package app.pelletofen.data.repo

import app.pelletofen.cloud.Credentials
import app.pelletofen.data.schedule.ScheduleRunner
import app.pelletofen.data.secure.SecretStore
import app.pelletofen.data.settings.SettingsRepository
import app.pelletofen.util.DebugLog
import javax.inject.Inject
import javax.inject.Singleton

/** Login, logout and demo mode. */
@Singleton
class SessionManager @Inject constructor(
    private val settings: SettingsRepository,
    private val repository: StoveRepository,
    private val backends: BackendProvider,
    private val secrets: SecretStore,
    private val log: DebugLog,
    private val runner: ScheduleRunner,
) {
    suspend fun startDemo() {
        repository.clearSessionData()
        settings.update { it.copy(demoMode = true, selectedDeviceKey = null) }
        repository.reloadLocal()
    }

    /** Signs up the app (once per installation) and logs in. Credentials are stored encrypted. */
    suspend fun login(email: String, password: String) {
        settings.update { it.copy(demoMode = false) }
        backends.cloudClient().login(email, password)
        // before the credentials are stored and the devices are loaded, so that no run can catch up
        runner.skipUntilNow()
        secrets.saveCredentials(Credentials(email, password))
        log.i("login successful")
        repository.clearSessionData()
        settings.update { it.copy(selectedDeviceKey = null) }
        repository.reloadLocal()
    }

    suspend fun logout() {
        secrets.clear()
        repository.removeCloudDevices()
        repository.clearSessionData()
        settings.update { it.copy(demoMode = false, selectedDeviceKey = null) }
        repository.reloadLocal()
        log.i("logged out")
    }

    suspend fun leaveDemo() = logout()
}
