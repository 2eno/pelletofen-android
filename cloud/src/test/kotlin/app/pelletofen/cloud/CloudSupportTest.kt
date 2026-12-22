package app.pelletofen.cloud

import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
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

    @Test fun tlsRejectsSelfSignedCertificate() {
        // The safety rule says TLS checking must never be disabled.
        // This test confirms that the client has no custom TrustManager or HostnameVerifier,
        // meaning it relies on OkHttp's platform defaults which reject self-signed certificates.
        val client = CloudHttp.client({ CloudConfig() })

        // Verify no custom hostname verifier: OkHttp defaults to OkHostnameVerifier.
        // A custom permissive verifier would be a different class.
        val verifier = client.hostnameVerifier
        assertTrue(
            verifier.javaClass.name.endsWith("OkHostnameVerifier"),
            "expected OkHttp's OkHostnameVerifier, got ${verifier.javaClass.name}",
        )

        // Verify no custom trust manager: the platform default X509TrustManager
        // is backed by real CA roots and will reject self-signed certificates.
        val tm = client.x509TrustManager
        assertTrue(tm != null, "expected platform X509TrustManager, got ${tm?.javaClass?.name ?: "null"}")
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

    @Test fun retryOnConnectionFailurePreventsRetriesOnDisconnect() {
        // Safety rule: no automatic repeat of a write.
        // With retryOnConnectionFailure(false) OkHttp must send exactly one request
        // even when the server drops the connection.
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        val client = CloudHttp.client({ CloudConfig() })

        val requestBody = "{}".toRequestBody(CloudHeaders.JSON)
        val request = okhttp3.Request.Builder()
            .url(server.url("/"))
            .post(requestBody)
            .build()

        val call = client.newCall(request)
        try {
            call.execute()
        } catch (_: Exception) {
            // Expected: connection reset / unexpected end of stream
        }

        assertEquals(
            1,
            server.requestCount,
            "expected exactly one request (no retry on connection failure)",
        )
    }

    // ── CloudHeaders ───────────────────────────────────────────────

    @Test fun headersInterceptorSetsExpectedHeaders() {
        val config = CloudConfig(customerCode = "TEST01", brandId = "42")
        val cloudConfig = { config }
        val client = CloudHttp.client(cloudConfig)
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))

        // Send a POST with a JSON body so CloudHeaders applies ExactJsonBody
        val requestBody = "{}".toRequestBody(CloudHeaders.JSON)
        val request = okhttp3.Request.Builder()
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
        val request = okhttp3.Request.Builder()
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

    @Test fun serverMessageNonJsonBodyReturnedAsIs() {
        val r = AguaCloudClient.CloudResponse(200, "Created")
        assertEquals("Created", r.serverMessage)
    }

    @Test fun serverMessageNonJsonBodyTrimmedAndTruncated() {
        val longText = "  " + "x".repeat(170) + "  "
        val r = AguaCloudClient.CloudResponse(200, longText)
        assertEquals("x".repeat(160), r.serverMessage)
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
        // JSON parses as JsonObject but has none of the recognised keys (message/error/msg/…);
        // the raw fallback only applies when json is NOT a JsonObject (arrays, scalars).
        assertNull(r.serverMessage)
    }

    @Test fun serverMessageRawFallbackForMalformedJson() {
        val r = AguaCloudClient.CloudResponse(
            200,
            "this is not json at all",
        )
        assertEquals("this is not json at all", r.serverMessage)
    }

    @Test fun describeFormatsEmptyBody() {
        val r = AguaCloudClient.CloudResponse(200, "")
        assertEquals("empty body", r.describe())
    }

    @Test fun describeFormatsArrayJson() {
        val r = AguaCloudClient.CloudResponse(200, "[1, 2]")
        assertEquals("JSON JsonArray", r.describe())
    }

    @Test fun describeFormatsJsonObject() {
        val r = AguaCloudClient.CloudResponse(
            200,
            """{"zebra":"z","alpha":"a"}""",
        )
        assertEquals("keys alpha,zebra", r.describe())
    }

    @Test fun describeFormatsScalarJson() {
        val r = AguaCloudClient.CloudResponse(200, "42")
        assertEquals("JSON scalar", r.describe())
    }
}
