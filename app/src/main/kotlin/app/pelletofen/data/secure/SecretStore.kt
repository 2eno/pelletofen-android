package app.pelletofen.data.secure

import android.content.Context
import androidx.core.content.edit
import app.pelletofen.cloud.CloudSession
import app.pelletofen.cloud.Credentials
import app.pelletofen.cloud.CredentialsSource
import app.pelletofen.cloud.SessionStore
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Credentials and cloud session, never logged and never backed up. */
interface SecretStore :
    SessionStore,
    CredentialsSource {
    suspend fun saveCredentials(credentials: Credentials)

    suspend fun email(): String?

    suspend fun clear()
}

@Serializable
internal data class StoredSecrets(
    val email: String? = null,
    val password: String? = null,
    val appId: String? = null,
    val appRegistered: Boolean = false,
    val token: String? = null,
    val refreshToken: String? = null,
    val tokenExpiresAt: Long? = null,
) {
    fun session(): CloudSession? = appId?.let { CloudSession(it, appRegistered, token, refreshToken, tokenExpiresAt) }

    fun with(session: CloudSession) = copy(
        appId = session.appId,
        appRegistered = session.appRegistered,
        token = session.token,
        refreshToken = session.refreshToken,
        tokenExpiresAt = session.tokenExpiresAt,
    )

    override fun toString() = "StoredSecrets(***)"
}

/** Base class: keeps the secrets as one JSON document, encryption is left to subclasses. */
abstract class JsonSecretStore : SecretStore {
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    protected abstract suspend fun readBytes(): ByteArray?

    protected abstract suspend fun writeBytes(bytes: ByteArray?)

    private suspend fun load(): StoredSecrets = readBytes()?.let {
        runCatching { json.decodeFromString<StoredSecrets>(it.decodeToString()) }.getOrNull()
    } ?: StoredSecrets()

    private suspend fun store(s: StoredSecrets) = writeBytes(json.encodeToString(s).encodeToByteArray())

    override suspend fun loadSession(): CloudSession? = mutex.withLock { load().session() }

    override suspend fun saveSession(session: CloudSession) = mutex.withLock { store(load().with(session)) }

    override suspend fun credentials(): Credentials? = mutex.withLock {
        val s = load()
        if (s.email != null && s.password != null) Credentials(s.email, s.password) else null
    }

    override suspend fun saveCredentials(credentials: Credentials) = mutex.withLock {
        store(load().copy(email = credentials.email, password = credentials.password))
    }

    override suspend fun email(): String? = mutex.withLock { load().email }

    /** Removes credentials and tokens but keeps the app id (one id per installation). */
    override suspend fun clear() = mutex.withLock {
        val s = load()
        store(StoredSecrets(appId = s.appId, appRegistered = s.appRegistered))
    }
}

/**
 * AES-256-GCM via Tink; the key lives in the Android Keystore. The ciphertext is stored in
 * the no-backup directory.
 */
@Singleton
class TinkSecretStore internal constructor(
    private val context: Context,
    /** Seam for tests: Robolectric has no Android Keystore. */
    private val createAead: (Context) -> Aead,
) : JsonSecretStore() {
    @Inject
    constructor(@ApplicationContext context: Context) : this(context, ::keystoreAead)

    private val file: File get() = File(context.noBackupFilesDir, "secrets.bin")

    private val aead: Aead by lazy {
        AeadConfig.register()
        try {
            createAead(context)
        } catch (e: Exception) {
            // Keystore key lost or keyset damaged (happens on some devices): start over with a new
            // key. The stored credentials cannot be decrypted anymore and must be entered again.
            android.util.Log.w("Pelletofen", "secret store reset: ${e.javaClass.simpleName}")
            context.getSharedPreferences(KEYSET_PREFS, Context.MODE_PRIVATE).edit(commit = true) { clear() }
            file.delete()
            createAead(context)
        }
    }

    override suspend fun readBytes(): ByteArray? = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext null
        runCatching { aead.decrypt(file.readBytes(), ASSOCIATED_DATA) }.getOrNull()
    }

    override suspend fun writeBytes(bytes: ByteArray?) = withContext(Dispatchers.IO) {
        if (bytes == null) {
            file.delete()
            return@withContext
        }
        val tmp = File(file.parentFile, "secrets.tmp")
        tmp.writeBytes(aead.encrypt(bytes, ASSOCIATED_DATA))
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    companion object {
        private const val KEYSET_NAME = "pelletofen_keyset"
        private const val KEYSET_PREFS = "pelletofen_keyset_prefs"
        private const val MASTER_KEY_URI = "android-keystore://pelletofen_master_key"
        private val ASSOCIATED_DATA = "pelletofen-secrets-v1".encodeToByteArray()

        private fun keystoreAead(context: Context): Aead = AndroidKeysetManager.Builder()
            .withSharedPref(context, KEYSET_NAME, KEYSET_PREFS)
            .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
            .withMasterKeyUri(MASTER_KEY_URI)
            .build()
            .keysetHandle
            .getPrimitive(RegistryConfiguration.get(), Aead::class.java)
    }
}

/** For tests (Robolectric has no Android Keystore). */
class InMemorySecretStore : JsonSecretStore() {
    private var bytes: ByteArray? = null

    override suspend fun readBytes(): ByteArray? = bytes

    override suspend fun writeBytes(bytes: ByteArray?) {
        this.bytes = bytes
    }
}
