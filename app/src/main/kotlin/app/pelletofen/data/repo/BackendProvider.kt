package app.pelletofen.data.repo

import app.pelletofen.cloud.AguaCloudClient
import app.pelletofen.cloud.CloudConfig
import app.pelletofen.cloud.CloudHttp
import app.pelletofen.core.backend.StoveBackend
import app.pelletofen.core.backend.StoveException
import app.pelletofen.core.demo.DemoBackend
import app.pelletofen.data.secure.SecretStore
import app.pelletofen.data.settings.AppSettings
import app.pelletofen.data.settings.SettingsRepository
import app.pelletofen.util.DebugLog
import java.time.Clock
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Creates cloud clients; replaceable in tests (MockWebServer). */
fun interface CloudClientFactory {
    fun create(config: CloudConfig, configProvider: () -> CloudConfig): AguaCloudClient
}

/** Chooses the backend: simulated demo stove or the cloud. */
@Singleton
class BackendProvider @Inject constructor(
    private val settings: SettingsRepository,
    private val secrets: SecretStore,
    val demo: DemoBackend,
    private val factory: CloudClientFactory,
) {
    private val mutex = Mutex()
    private var cloud: Pair<CloudConfig, AguaCloudClient>? = null

    @Volatile
    private var currentConfig = CloudConfig()

    suspend fun backend(): StoveBackend {
        val s = settings.current()
        if (s.demoMode) return demo
        if (secrets.credentials() == null) throw StoveException.NotLoggedIn()
        return cloudClient(s)
    }

    /** The cloud client for the current settings (also used for the login itself). */
    suspend fun cloudClient(s: AppSettings? = null): AguaCloudClient {
        val config = (s ?: settings.current()).cloudConfig()
        return mutex.withLock {
            currentConfig = config
            cloud?.takeIf { it.first == config }?.second
                ?: factory.create(config) { currentConfig }.also { cloud = config to it }
        }
    }

    suspend fun session(): Session {
        if (settings.current().demoMode) return Session.Demo
        return secrets.email()?.takeIf { secrets.credentials() != null }?.let { Session.Cloud(it) } ?: Session.LoggedOut
    }

    companion object {
        fun AppSettings.cloudConfig() = CloudConfig(baseUrl, customerCode, brandId, bufferReadTimeoutSeconds)

        fun defaultFactory(secrets: SecretStore, clock: Clock, log: DebugLog) = CloudClientFactory { config, provider ->
            AguaCloudClient(
                api = AguaCloudClient.api(config.baseUrl, CloudHttp.client(provider)),
                config = provider,
                sessions = secrets,
                credentials = secrets,
                nowMillis = clock::millis,
                logger = { log.i(it) },
            )
        }
    }
}
