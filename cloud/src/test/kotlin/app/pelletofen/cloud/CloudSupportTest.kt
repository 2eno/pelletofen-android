package app.pelletofen.cloud

import java.io.IOException
import java.security.KeyStore
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * Tests for CloudHttp, CloudHeaders and CloudResponse.serverMessage.
 *
 * The safety rules require that OkHttp retries stay off so a write is never
 * repeated without reading first, and that TLS checking is never disabled.
 * Nothing pins those defaults today, so we assert them explicitly here.
 */
class CloudSupportTest {

    private val server = MockWebServer()

    @Before fun setUp() {
        server.start()
    }

    @After fun tearDown() = server.shutdown()

    // ── CloudHttp ──────────────────────────────────────────────────

    @Test fun retryOnConnectionFailureIsFalse() {
        val client = CloudHttp.client({ CloudConfig() })
        // OkHttp defaults to true; we must have set it false.
        assertEquals(false, client.retryOnConnectionFailure)
    }

    @Test fun usesDefaultTlsVerification() {
        // Checks the configuration only (no handshake): neither the hostname verifier nor the
        // trust manager may differ from what a plain OkHttpClient / the platform uses.
        val client = CloudHttp.client({ CloudConfig() })
        assertSame(OkHttpClient().hostnameVerifier, client.hostnameVerifier)

        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(null as KeyStore?)
        val platform = factory.trustManagers.filterIsInstance<X509TrustManager>().single()
        val actual = assertNotNull(client.x509TrustManager)
        assertEquals(platform.javaClass, actual.javaClass)
        assertEquals(platform.acceptedIssuers.toSet(), actual.acceptedIssuers.toSet())
    }

    @Test fun timeOutsAreSet() {
        val client = CloudHttp.client({ CloudConfig() })
        assertEquals(30_000, client.connectTimeoutMillis)
        assertEquals(30_000, client.readTimeoutMillis)
        assertEquals(30_000, client.writeTimeoutMillis)
        assertEquals(60_000, client.callTimeoutMillis)
    }

    @Test fun noRedirects() {
        val client = CloudHttp.client({ CloudConfig() })
        assertEquals(false, client.followRedirects)
        assertEquals(false, client.followSslRedirects)
    }

    @Test fun droppedPooledConnectionDoesNotRepeatThePost() {
        // Safety rule: no automatic repeat of a write. OkHttp's default would silently send the
        // POST again when a reused connection drops, so the first call only fills the pool.
        server.enqueue(MockResponse().setBody("{}"))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(MockResponse().setBody("{}")) // would answer a forbidden retry
        val client = CloudHttp.client({ CloudConfig() })
        val request = Request.Builder()
            .url(server.url("/"))
            .post("{}".toRequestBody(CloudHeaders.JSON))
            .build()

        client.newCall(request).execute().use { it.body?.string() }
        assertFailsWith<IOException> { client.newCall(request).execute().close() }

        assertEquals(2, server.requestCount, "the dropped POST must not be sent again")
    }

    // ── CloudHeaders ───────────────────────────────────────────────

    @Test fun headersInterceptorSetsExpectedHeaders() {
        val config = CloudConfig(customerCode = "TEST01", brandId = "42")
        val cloudConfig = { config }
        val client = CloudHttp.client(cloudConfig)
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))

        // Send a POST with a JSON body so CloudHeaders applies ExactJsonBody
        val requestBody = "{}".toRequestBody(CloudHeaders.JSON)
        val request = Request.Builder()
            .url(server.url("/"))
            .post(requestBody)
            .build()

        client.newCall(request).execute().close()

        val recorded = server.takeRequest()
        assertEquals("application/json, text/javascript, */*; q=0.01", recorded.getHeader("Accept"))
        assertEquals("file://", recorded.getHeader("Origin"))
        assertEquals("42", recorded.getHeader("id_brand"))
        assertEquals("TEST01", recorded.getHeader("customer_code"))
    }

    @Test fun headersInterceptorSetsJsonContentTypeNoCharset() {
        val config = CloudConfig(customerCode = "015142", brandId = "1")
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        val requestBody = "{}".toRequestBody(CloudHeaders.JSON)
        val request = Request.Builder()
            .url(server.url("/"))
            .post(requestBody)
            .build()

        val client = CloudHttp.client({ config })
        client.newCall(request).execute().close()

        val recorded = server.takeRequest()
        assertEquals("application/json", recorded.getHeader("Content-Type"))
    }

    @Test fun cloudHeadersJsonMediaTypeHasNoCharset() {
        assertEquals("application/json", CloudHeaders.JSON.toString())
    }

    // ── CloudResponse.serverMessage ────────────────────────────────

    @Test fun serverMessageEmptyBodyIsNull() {
        val r = AguaCloudClient.CloudResponse(200, "")
        assertNull(r.serverMessage)
    }

    @Test fun serverMessageWhitespaceBodyIsNull() {
        val r = AguaCloudClient.CloudResponse(200, "   \n  ")
        assertNull(r.serverMessage)
    }

    @Test fun serverMessageNonJsonBodyIsUsedAsText() {
        val r = AguaCloudClient.CloudResponse(200, "Bad  Gateway")
        assertEquals("Bad Gateway", r.serverMessage)
    }

    @Test fun serverMessageNonJsonBodyTrimmedAndTruncated() {
        val longText = "  a " + "x".repeat(170) + "  "
        val r = AguaCloudClient.CloudResponse(200, longText)
        assertEquals("a " + "x".repeat(158), r.serverMessage)
    }

    @Test fun serverMessageJsonExtractsMessageKey() {
        val r = AguaCloudClient.CloudResponse(500, """{"message":"Service unavailable"}""")
        assertEquals("Service unavailable", r.serverMessage)
    }

    @Test fun serverMessageJsonExtractsErrorKeyWhenNoMessage() {
        val r = AguaCloudClient.CloudResponse(500, """{"error":"Bad request"}""")
        assertEquals("Bad request", r.serverMessage)
    }

    @Test fun serverMessageJsonExtractsMsgKey() {
        val r = AguaCloudClient.CloudResponse(500, """{"msg":"Not found"}""")
        assertEquals("Not found", r.serverMessage)
    }

    @Test fun serverMessageJsonExtractsDetailKey() {
        val r = AguaCloudClient.CloudResponse(500, """{"detail":"Validation failed"}""")
        assertEquals("Validation failed", r.serverMessage)
    }

    @Test fun serverMessageJsonExtractsDescriptionKey() {
        val r = AguaCloudClient.CloudResponse(500, """{"description":"Timeout"}""")
        assertEquals("Timeout", r.serverMessage)
    }

    @Test fun serverMessageJsonPrefersMessageOverError() {
        val r = AguaCloudClient.CloudResponse(
            500,
            """{"message":"primary","error":"secondary"}""",
        )
        assertEquals("primary", r.serverMessage)
    }

    @Test fun serverMessageJsonCollapsesWhitespace() {
        val r = AguaCloudClient.CloudResponse(
            500,
            """{"message":"Line 1\n  Line 2\tLine 3"}""",
        )
        assertEquals("Line 1 Line 2 Line 3", r.serverMessage)
    }

    @Test fun serverMessageJsonTruncatedAt160Chars() {
        val longMsg = "x".repeat(200)
        val r = AguaCloudClient.CloudResponse(500, """{"message":"$longMsg"}""")
        assertEquals(160, r.serverMessage!!.length)
    }

    @Test fun serverMessageNullWhenNoMatchingKeyAndJsonParses() {
        val r = AguaCloudClient.CloudResponse(
            200,
            """{"foo":"bar"}""",
        )
        // None of the known keys: the raw body must not end up in the message.
        assertNull(r.serverMessage)
    }

    @Test fun serverMessageNeverExposesJsonArraysOrScalars() {
        // Such bodies could carry data (e.g. a bare token), so they must not reach error texts.
        // An unquoted single word also parses as a JSON scalar.
        for (body in listOf("""["secret"]""", "\"secret\"", "42", "secret")) {
            assertNull(AguaCloudClient.CloudResponse(500, body).serverMessage, "body $body")
        }
    }
}
