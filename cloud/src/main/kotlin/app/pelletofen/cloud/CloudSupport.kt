package app.pelletofen.cloud

import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink

/** Cloud endpoint configuration (changeable in the expert settings). */
data class CloudConfig(
    val baseUrl: String = "https://stufepelletitalia.agua-iot.com",
    val customerCode: String = "015142",
    val brandId: String = "1",
    val bufferReadTimeoutSeconds: Int = 30,
)

/** Persisted session state. The app stores it encrypted. */
data class CloudSession(
    val appId: String,
    val appRegistered: Boolean = false,
    val token: String? = null,
    val refreshToken: String? = null,
    /** JWT `exp` claim in epoch seconds. */
    val tokenExpiresAt: Long? = null,
) {
    override fun toString() = "CloudSession(registered=$appRegistered, token=${if (token != null) "***" else "-"})"
}

data class Credentials(val email: String, val password: String) {
    override fun toString() = "Credentials(***)"
}

interface SessionStore {
    suspend fun loadSession(): CloudSession?

    suspend fun saveSession(session: CloudSession)
}

interface CredentialsSource {
    suspend fun credentials(): Credentials?
}

/** Log sink without secrets: only method, path, status and duration are passed. */
fun interface CloudLogger {
    fun log(message: String)

    companion object {
        val NONE = CloudLogger { }
    }
}

/** Adds the constant headers of every request (like the manufacturer app). */
class CloudHeaders(private val config: () -> CloudConfig) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val c = config()
        val original = chain.request()
        val builder = original.newBuilder()
            .header("Accept", "application/json, text/javascript, */*; q=0.01")
            .header("Origin", "file://")
            .header("id_brand", c.brandId)
            .header("customer_code", c.customerCode)
        original.body?.let { body ->
            // send exactly "application/json" like the reference clients (no charset suffix)
            builder.method(original.method, ExactJsonBody(body))
        }
        return chain.proceed(builder.build())
    }

    private class ExactJsonBody(private val delegate: RequestBody) : RequestBody() {
        override fun contentType(): MediaType = JSON

        override fun contentLength(): Long = delegate.contentLength()

        override fun writeTo(sink: BufferedSink) = delegate.writeTo(sink)
    }

    companion object {
        val JSON = "application/json".toMediaType()
    }
}

object CloudHttp {
    /**
     * 30 s timeouts, system TLS validation, and no silent retries: OkHttp must never repeat a
     * write request on its own.
     */
    fun client(config: () -> CloudConfig, builder: OkHttpClient.Builder = OkHttpClient.Builder()): OkHttpClient = builder
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor(CloudHeaders(config))
        .build()
}

object Jwt {
    /** Reads the `exp` claim (epoch seconds) without checking the signature. */
    fun expiry(token: String): Long? = runCatching {
        val payload = token.split('.')[1]
        val text = String(Base64.getUrlDecoder().decode(payload), Charsets.UTF_8)
        val claims = Json.parseToJsonElement(text).jsonObject
        claims["exp"]?.jsonPrimitive?.let { it.longOrNull ?: it.contentOrNull?.toDoubleOrNull()?.toLong() }
    }.getOrNull()
}

internal fun JsonObject.text(key: String): String? = (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
