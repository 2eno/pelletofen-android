package app.pelletofen.data.repo

import app.pelletofen.core.backend.StoveBackend
import app.pelletofen.core.backend.StoveException
import app.pelletofen.core.demo.DemoBackend
import app.pelletofen.data.settings.SettingsRepository
import javax.inject.Inject
import javax.inject.Singleton

/** Chooses the backend: simulated demo stove or the cloud. */
@Singleton
class BackendProvider @Inject constructor(
    private val settings: SettingsRepository,
    val demo: DemoBackend,
) {
    suspend fun backend(): StoveBackend {
        if (settings.current().demoMode) return demo
        throw StoveException.NotLoggedIn()
    }

    suspend fun session(): Session = if (settings.current().demoMode) Session.Demo else Session.LoggedOut
}
