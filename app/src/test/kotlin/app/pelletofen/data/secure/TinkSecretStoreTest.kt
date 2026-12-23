package app.pelletofen.data.secure

import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import app.pelletofen.cloud.CloudSession
import app.pelletofen.cloud.Credentials
import com.google.crypto.tink.Aead
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.TinkJsonProtoKeysetFormat
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLog

/**
 * The real encryption path of [TinkSecretStore]. Robolectric has no Android Keystore, so only the
 * keyset backend is faked: a real AES-256-GCM key, kept unwrapped in the same SharedPreferences.
 */
@RunWith(RobolectricTestRunner::class)
class TinkSecretStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val keysetPrefs = context.getSharedPreferences("pelletofen_keyset_prefs", Context.MODE_PRIVATE)
    private val file = File(context.noBackupFilesDir, "secrets.bin")

    private val credentials = Credentials("ofen@example.org", "s3cret-Passw0rd!")
    private val session = CloudSession("app-id-1", true, "token-abc", "refresh-xyz", 1_234L)

    /** A new instance reads the keyset and the file again, like after an app restart. */
    private fun store() = TinkSecretStore(context, ::fakeKeysetBackend)

    private fun fakeKeysetBackend(context: Context): Aead {
        val prefs = context.getSharedPreferences("pelletofen_keyset_prefs", Context.MODE_PRIVATE)
        val access = InsecureSecretKeyAccess.get()
        val handle = prefs.getString("pelletofen_keyset", null)
            ?.let { TinkJsonProtoKeysetFormat.parseKeyset(it, access) }
            ?: KeysetHandle.generateNew(KeyTemplates.get("AES256_GCM")).also {
                val serialized = TinkJsonProtoKeysetFormat.serializeKeyset(it, access)
                prefs.edit(commit = true) { putString("pelletofen_keyset", serialized) }
            }
        return handle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
    }

    private suspend fun saveAll() = store().run {
        saveCredentials(credentials)
        saveSession(session)
    }

    @Test
    fun roundTripSurvivesANewInstance() = runTest {
        saveAll()

        assertEquals(credentials, store().credentials())
        assertEquals(credentials.email, store().email())
        assertEquals(session, store().loadSession())
    }

    @Test
    fun overwriteReplacesTheCredentials() = runTest {
        saveAll()
        val changed = Credentials("neu@example.org", "other-password")

        store().saveCredentials(changed)

        assertEquals(changed, store().credentials())
        assertEquals(session, store().loadSession())
    }

    @Test
    fun clearRemovesCredentialsAndTokensButKeepsTheAppId() = runTest {
        saveAll()

        store().clear()

        assertNull(store().credentials())
        assertNull(store().email())
        assertEquals(CloudSession("app-id-1", true, null, null, null), store().loadSession())
    }

    @Test
    fun nothingInPlaintextInFilesPreferencesOrLog() = runTest {
        ShadowLog.clear()
        saveAll()
        store().credentials()

        val secrets = listOf(credentials.email, credentials.password, session.token!!, session.refreshToken!!)
        // ISO-8859-1 maps every byte to one char, so ASCII secrets are found in binary files too
        val files = context.dataDir.walk().plus(context.noBackupFilesDir.walk()).filter { it.isFile }
            .associate { it.path to it.readBytes().toString(Charsets.ISO_8859_1) }
        val prefs = keysetPrefs.all.toString()
        val log = ShadowLog.getLogs().joinToString("\n") { "${it.tag} ${it.msg} ${it.throwable}" }

        assertTrue(file.path in files, "secrets.bin must be part of the scan")
        for (secret in secrets) {
            files.forEach { (path, content) -> assertFalse(secret in content, "plaintext in $path") }
            assertFalse(secret in prefs, "plaintext in SharedPreferences")
            assertFalse(secret in log, "plaintext in log")
        }
    }

    @Test
    fun corruptCiphertextCountsAsNoCredentials() = runTest {
        saveAll()
        val valid = file.readBytes()
        val flipped = valid.copyOf().also { it[it.lastIndex] = (it.last() + 1).toByte() }

        for (corrupt in listOf(flipped, valid.copyOf(valid.size / 2), "garbage".toByteArray(), ByteArray(0))) {
            file.writeBytes(corrupt)

            assertNull(store().credentials())
            assertNull(store().email())
            assertNull(store().loadSession())
        }

        store().saveCredentials(credentials)
        assertEquals(credentials, store().credentials())
    }

    @Test
    fun missingKeysetCountsAsNoCredentials() = runTest {
        saveAll()

        keysetPrefs.edit(commit = true) { clear() }

        assertNull(store().credentials())
        assertNull(store().loadSession())
        store().saveCredentials(credentials)
        assertEquals(credentials, store().credentials())
    }

    @Test
    fun damagedKeysetIsResetInsteadOfCrashing() = runTest {
        saveAll()
        keysetPrefs.edit(commit = true) { putString("pelletofen_keyset", "damaged") }
        ShadowLog.clear()
        val store = store()

        assertNull(store.credentials())

        assertFalse(file.exists(), "undecryptable file is removed")
        assertTrue(ShadowLog.getLogs().any { it.msg.startsWith("secret store reset:") })
        store.saveCredentials(credentials)
        assertEquals(credentials, store().credentials())
    }
}
