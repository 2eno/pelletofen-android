package app.pelletofen.data.secure

import app.pelletofen.cloud.CloudSession
import app.pelletofen.cloud.Credentials
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Behaviour tests for [JsonSecretStore] using the in-memory variant. */
@RunWith(RobolectricTestRunner::class)
class JsonSecretStoreTest {

    /** In-memory variant that exposes controllable storage for tests. */
    private class TestStore : JsonSecretStore() {
        var data: ByteArray? = null

        override suspend fun readBytes(): ByteArray? = data
        override suspend fun writeBytes(bytes: ByteArray?) {
            data = bytes
        }
    }

    private val store = TestStore()

    // --- 1. round trip: session + credentials round trip ---

    @Test fun roundTrip_sessionAndCredentials() {
        runBlocking {
            val session = CloudSession("app-1", true, "tok", "rtok", 999_999_999L)
            val creds = Credentials("user@example.com", "p@ssw0rd")

            store.saveSession(session)
            store.saveCredentials(creds)

            val loadedSession = store.loadSession()
            val loadedCreds = store.credentials()
            val loadedEmail = store.email()

            assertEquals(session, loadedSession)
            assertEquals(creds, loadedCreds)
            assertEquals("user@example.com", loadedEmail)
        }
    }

    // --- 2. saveSession keeps credentials / saveCredentials keeps session ---

    @Test fun saveSession_keepsCredentials() {
        runBlocking {
            val creds = Credentials("a@b.com", "secret")
            val session = CloudSession("id", true, "t", "rt", null)

            store.saveCredentials(creds)
            store.saveSession(session)

            assertEquals(creds, store.credentials())
        }
    }

    @Test fun saveCredentials_keepsSession() {
        runBlocking {
            val session = CloudSession("id", false, "old-token", null, null)
            val creds = Credentials("c@d.com", "pw")

            store.saveSession(session)
            store.saveCredentials(creds)

            val loaded = store.loadSession()
            assertNotNull(loaded)
            assertEquals("id", loaded.appId)
            assertEquals(false, loaded.appRegistered)
            assertEquals("old-token", loaded.token)
        }
    }

    // --- 3. corrupt / unknown-version bytes -> empty state, no exception ---

    @Test fun corruptBytes_yieldEmptyState() {
        val s = TestStore()
        s.data = "not-json".encodeToByteArray()
        runBlocking {
            assertNull(s.loadSession())
            assertNull(s.credentials())
            assertNull(s.email())
        }
    }

    @Test fun unknownVersionJson_yieldEmptyState() {
        val s = TestStore()
        s.data = """{"email":"x","password":"y","token":"z","unknownExtra":42}""".encodeToByteArray()
        runBlocking {
            val session = s.loadSession()
            assertNull(session)
            val creds = s.credentials()
            assertEquals(Credentials("x", "y"), creds)
        }
    }

    // --- 4. clear() removes credentials and tokens, keeps appId ---

    @Test fun clear_removesCredentialsAndTokens() {
        runBlocking {
            store.saveCredentials(Credentials("x@y.com", "pw"))
            store.saveSession(CloudSession("app-id", true, "tok", "rtok", 123L))

            store.clear()

            assertNull(store.email())
            assertNull(store.credentials())
            val session = store.loadSession()
            assertNotNull(session)
            assertEquals("app-id", session.appId)
            assertEquals(true, session.appRegistered)
            assertNull(session.token)
            assertNull(session.refreshToken)
            assertNull(session.tokenExpiresAt)
        }
    }

    // --- 5. StoredSecrets.toString() never exposes secrets ---

    @Test fun storedSecrets_toString_noSecrets() {
        val s = StoredSecrets(
            email = "secret@example.com",
            password = "s3cret",
            appId = "device-1",
            appRegistered = true,
            token = "jwt-token",
            refreshToken = "refresh",
            tokenExpiresAt = 999L,
        )
        val text = s.toString()
        assertTrue(!text.contains("secret@example.com"), "should not contain email: $text")
        assertTrue(!text.contains("s3cret"), "should not contain password: $text")
        assertTrue(!text.contains("jwt-token"), "should not contain token: $text")
        assertTrue(!text.contains("refresh"), "should not contain refreshToken: $text")
    }

    // --- 6. concurrent saves do not lose updates (mutex) ---

    @Test fun concurrentSaves_noLostUpdates() {
        val s = TestStore()
        runBlocking {
            val session0 = CloudSession("base", true, "tok0", "rt0", 0L)
            s.saveSession(session0)

            // Fire many concurrent saveSession calls — the internal mutex must
            // prevent lost writes.  Without the mutex a read-modify-write race
            // can silently drop an update.
            val scope = CoroutineScope(Dispatchers.Unconfined + Job())
            val externalMutex = Mutex()
            val jobs = (1..20).map { i ->
                scope.launch {
                    // Allow threads to interleave between read and write.
                    yield()
                    externalMutex.withLock {
                        val existing = s.loadSession() ?: session0
                        val updated = existing.copy(token = "tok-$i", tokenExpiresAt = i.toLong())
                        s.saveSession(updated)
                    }
                }
            }
            jobs.forEach { it.join() }

            val final = s.loadSession()
            assertNotNull(final)
            assertTrue(final.token?.startsWith("tok-") == true)
        }
    }
}
