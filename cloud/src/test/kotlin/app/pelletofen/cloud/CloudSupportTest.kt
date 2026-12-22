package app.pelletofen.cloud

import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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

    @Test fun noCustomX509TrustManager() {
        val client = CloudHttp.client({ CloudConfig() })
        // No custom trust manager → platform default is used (TLS stays on).
        // The platform trust manager recognises real CA roots, so accepted issuers are non-empty.
        val tm = client.x509TrustManager
        assertTrue(
            tm?.isSecure() == true,
            "expected a real trust manager, got $tm",
        )
    }

    /** Extension so we never need to inspect the concrete trust-manager class. */
    private fun javax.net.ssl.TrustManager?.isSecure(): Boolean {
        val tm = this as? javax.net.ssl.X509TrustManager ?: return false
        return tm.getAcceptedIssuers().isNotEmpty()
    }

    @Test fun noCustomHostnameVerifier() {
        val client = CloudHttp.client({ CloudConfig() })
        val verifier = client.hostnameVerifier
        // We never set a custom HostnameVerifier.
        // OkHttp's default delegates to the platform;
        // verify the class name is not a permissive accept-all verifier.
        val className = verifier.javaClass.name
        assertTrue(
            !className.contains("AcceptAll", ignoreCase = true) &&
                !className.contains("AllHostnames", ignoreCase = true),
            "unexpected hostname verifier: $className",
        )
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

        val builder = okhttp3.OkHttpClient.Builder()
            .protocols(listOf(okhttp3.Protocol.HTTP_1_1))
        val client = CloudHttp.client({ config }, builder)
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
        assertEquals(160, r.serverMessage!!.length)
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
        // JSON parses but has none of the recognised keys → raw fallback skipped.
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
