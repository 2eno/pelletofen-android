package app.pelletofen.cloud

import app.pelletofen.core.backend.LoadedRegisterMap
import app.pelletofen.core.backend.StoveBackend
import app.pelletofen.core.backend.StoveDevice
import app.pelletofen.core.backend.StoveException
import app.pelletofen.core.command.RegisterWrite
import app.pelletofen.core.register.RegisterMapException
import app.pelletofen.core.register.RegisterMapParser
import java.io.IOException
import java.math.BigDecimal
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

/**
 * Client for the cloud API. Flow: appSignup → userLogin → deviceList/deviceGetInfo →
 * deviceGetRegistersMap; reads and writes are asynchronous jobs polled with deviceJobStatus.
 *
 * Writes are never repeated automatically: a write request is posted exactly once, then only
 * its job status is polled.
 */
class AguaCloudClient(
    private val api: AguaApi,
    private val config: () -> CloudConfig,
    private val sessions: SessionStore,
    private val credentials: CredentialsSource,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val logger: CloudLogger = CloudLogger.NONE,
) : StoveBackend {
    override val isDemo: Boolean = false

    private val sessionMutex = Mutex()

    /** Signs up the app id if needed and logs in with the given credentials. */
    suspend fun login(email: String, password: String) {
        sessionMutex.withLock {
            var session = loadOrCreateSession()
            session = registerIfNeeded(session)
            doLogin(session, Credentials(email, password))
        }
    }

    override suspend fun devices(): List<StoveDevice> {
        val response = authed("deviceList") { api.deviceList(LOCAL_FALSE, it, JsonObject(emptyMap())) }
        val list = (response as? JsonObject)?.get("device") as? JsonArray
            ?: throw StoveException.Protocol("deviceList without device array")
        // one malformed entry (e.g. from a new API version) must not hide the usable stoves
        val usable = list.mapNotNull { entry ->
            val dev = entry as? JsonObject
            val idDevice = dev?.text("id_device")
            val idProduct = dev?.text("id_product")
            if (dev == null || idDevice == null || idProduct == null) null else Triple(dev, idDevice, idProduct)
        }
        val skipped = list.size - usable.size
        if (skipped > 0) logger.log("deviceList: skipped $skipped of ${list.size} entries without id_device/id_product")
        if (usable.isEmpty() && list.isNotEmpty()) throw StoveException.Protocol("deviceList without a usable device (id_device/id_product missing)")
        return usable.map { (dev, idDevice, idProduct) ->
            var idRegistersMap = dev.text("id_registers_map")
            var mac = dev.text("mac")
            try {
                val info = authed("deviceGetInfo") { api.deviceGetInfo(LOCAL_FALSE, it, DeviceRequest(idDevice, idProduct)) }
                val first = ((info as? JsonObject)?.get("device_info") as? JsonArray)?.firstOrNull() as? JsonObject
                idRegistersMap = first?.text("id_registers_map") ?: idRegistersMap
                mac = mac ?: first?.text("mac")
            } catch (e: CancellationException) {
                throw e
            } catch (e: StoveException) {
                logger.log("deviceGetInfo failed (${e.message}), using device list data")
            }
            StoveDevice(
                id = dev.text("id") ?: idDevice,
                idDevice = idDevice,
                idProduct = idProduct,
                name = dev.text("name") ?: idDevice,
                serial = dev.text("product_serial"),
                productName = dev.text("name_product"),
                isOnline = (dev["is_online"] as? JsonPrimitive)?.let { it.booleanOrNull ?: it.contentOrNull?.let { c -> c == "1" } },
                idRegistersMap = idRegistersMap,
                mac = mac,
            )
        }
    }

    override suspend fun registerMap(device: StoveDevice): LoadedRegisterMap {
        val response = authed("deviceGetRegistersMap") {
            api.deviceGetRegistersMap(LOCAL_FALSE, it, RegistersMapRequest(device.idDevice, device.idProduct))
        }
        val obj = response as? JsonObject ?: throw StoveException.Protocol("register map is not an object")
        try {
            val registers = RegisterMapParser.selectRegisters(obj, device.idRegistersMap)
            val map = RegisterMapParser.parse(registers)
            return LoadedRegisterMap(map, registers.toString(), device.idRegistersMap)
        } catch (e: RegisterMapException) {
            throw StoveException.Protocol(e.message ?: "invalid register map")
        }
    }

    override suspend fun readBuffer(device: StoveDevice): Map<Int, Long> {
        val request = authed("deviceGetBufferReading") {
            api.deviceGetBufferReading(LOCAL_FALSE, it, BufferReadingRequest(device.idDevice, device.idProduct))
        }
        val id = (request as? JsonObject)?.text("idRequest") ?: throw StoveException.Protocol("buffer read without idRequest")
        val timeoutMs = config().bufferReadTimeoutSeconds * 1000L
        val started = nowMillis()
        var wait = 1000L
        while (true) {
            sleep(wait)
            val status = jobStatusOrNull(id)
            val state = status?.text("jobAnswerStatus")
            if (status != null && state != "waiting") {
                if (state == "completed") return parseBuffer(status)
                throw StoveException.Protocol("buffer read failed (status '$state')")
            }
            // like the app: the wait between polls increases
            wait = (wait + 1000).coerceAtMost(5000)
            if (nowMillis() - started + wait > timeoutMs) throw StoveException.StoveNotResponding(config().bufferReadTimeoutSeconds)
        }
    }

    override suspend fun write(device: StoveDevice, writes: List<RegisterWrite>) {
        require(writes.isNotEmpty()) { "nothing to write" }
        val body = WriteRequest(
            idDevice = device.idDevice,
            idProduct = device.idProduct,
            bitData = writes.map { 8 },
            endianess = writes.map { "L" },
            items = writes.map { it.offset },
            masks = writes.map { it.mask },
            values = writes.map { it.raw },
        )
        val request = authedOnce("deviceRequestWriting") { api.deviceRequestWriting(LOCAL_FALSE, it, body) }
        val id = (request as? JsonObject)?.text("idRequest") ?: throw StoveException.Protocol("write without idRequest")
        var status = writeStatusOrNull(id)
        var retries = 0
        while (status?.text("jobAnswerStatus") != "completed" && retries < WRITE_STATUS_RETRIES) {
            sleep(1000)
            status = writeStatusOrNull(id)
            retries++
        }
        val state = status?.text("jobAnswerStatus")
        val data = status?.get("jobAnswerData") as? JsonObject
        if (state != "completed" || data == null || !data.containsKey("Cmd")) {
            throw StoveException.WriteNotConfirmed(state)
        }
    }

    private suspend fun jobStatusOrNull(id: String): JsonObject? = try {
        authed("deviceJobStatus") { api.deviceJobStatus(LOCAL_FALSE, it, id) } as? JsonObject
    } catch (e: StoveException.Http) {
        logger.log("deviceJobStatus -> HTTP ${e.code}, still waiting")
        null
    }

    /**
     * Status poll after an accepted write: the command may already have reached the stove, so an
     * error here never counts as a failed send. A rejected or missing login ends the poll, so that
     * the same credentials are not sent again; any other error counts as a missing answer.
     */
    private suspend fun writeStatusOrNull(id: String): JsonObject? = try {
        jobStatusOrNull(id)
    } catch (e: StoveException.InvalidCredentials) {
        throw unconfirmedWithoutSession(e)
    } catch (e: StoveException.NotLoggedIn) {
        throw unconfirmedWithoutSession(e)
    } catch (e: StoveException) {
        logger.log("write status poll failed (${e.javaClass.simpleName}), still waiting")
        null
    }

    private fun unconfirmedWithoutSession(e: StoveException): StoveException.WriteNotConfirmed {
        logger.log("write status poll stopped (${e.javaClass.simpleName})")
        return StoveException.WriteNotConfirmed(null)
    }

    private fun parseBuffer(status: JsonObject): Map<Int, Long> {
        val data = status["jobAnswerData"] as? JsonObject ?: throw StoveException.Protocol("buffer without jobAnswerData")
        val items = data["Items"] as? JsonArray ?: throw StoveException.Protocol("buffer without Items")
        val values = data["Values"] as? JsonArray ?: throw StoveException.Protocol("buffer without Values")
        val result = HashMap<Int, Long>(items.size)
        items.forEachIndexed { i, item ->
            val rawOffset = item.asWholeNumber() ?: return@forEachIndexed
            // never truncate: a wrong register key is worse than a clean error
            if (rawOffset < MIN_OFFSET || rawOffset > MAX_OFFSET) throw StoveException.Protocol("buffer offset out of range")
            val offset = rawOffset.toInt()
            // a value that does not fit is treated like a missing one: the register reads as unknown
            val value = values.getOrNull(i)?.asWholeNumber()?.takeIf { it >= MIN_VALUE && it <= MAX_VALUE }?.toLong()
                ?: return@forEachIndexed
            result[offset] = value
        }
        return result
    }

    // ------------------------------------------------------------------ session

    private suspend fun loadOrCreateSession(): CloudSession =
        sessions.loadSession() ?: CloudSession(appId = UUID.randomUUID().toString()).also { sessions.saveSession(it) }

    private suspend fun registerIfNeeded(session: CloudSession): CloudSession {
        if (session.appRegistered) return session
        val response = call("appSignup") {
            api.appSignup(AppSignupRequest(phoneId = session.appId, idApp = session.appId, pushToken = session.appId))
        }
        // the reference clients expect 201; any 2xx is accepted (the body is not used)
        if (response.code !in 200..299) throw StoveException.Http(response.code, "/appSignup", response.serverMessage)
        return session.copy(appRegistered = true).also { sessions.saveSession(it) }
    }

    private suspend fun doLogin(session: CloudSession, creds: Credentials): CloudSession {
        val response = call("userLogin") { api.userLogin(LOCAL_TRUE, session.appId, LoginRequest(creds.email, creds.password)) }
        val body = response.json as? JsonObject
        val token = body?.text("token")
        if (response.code !in 200..299 || token == null) {
            // like the reference clients: register a new app id on the next attempt
            sessions.saveSession(session.copy(appRegistered = false, token = null, refreshToken = null, tokenExpiresAt = null))
            throw when {
                response.code in setOf(401, 403, 404) -> StoveException.InvalidCredentials()
                response.code in 200..299 -> StoveException.Protocol("login answer without token (${response.describe()})")
                else -> StoveException.Http(response.code, "/userLogin", response.serverMessage)
            }
        }
        val updated = session.copy(token = token, refreshToken = body.text("refresh_token"), tokenExpiresAt = Jwt.expiry(token))
        sessions.saveSession(updated)
        return updated
    }

    /** Returns a valid token: login if needed, refresh shortly before expiry. */
    private suspend fun token(forceRenew: Boolean = false): String = sessionMutex.withLock {
        var session = registerIfNeeded(loadOrCreateSession())
        val exp = session.tokenExpiresAt
        val expiring = exp != null && nowMillis() / 1000 > exp - TOKEN_RENEW_MARGIN_SECONDS
        session = when {
            session.token == null -> doLogin(session, storedCredentials())
            forceRenew || expiring -> renew(session)
            else -> session
        }
        session.token ?: throw StoveException.NotLoggedIn()
    }

    private suspend fun renew(session: CloudSession): CloudSession {
        val refresh = session.refreshToken
        if (refresh != null) {
            val response = call("refreshToken") { api.refreshToken(RefreshRequest(refresh)) }
            val token = (response.json as? JsonObject)?.text("token")
            if (response.code in 200..299 && token != null) {
                logger.log("token renewed")
                return session.copy(token = token, tokenExpiresAt = Jwt.expiry(token)).also { sessions.saveSession(it) }
            }
            logger.log("token renewal failed (${response.code}), logging in again")
        }
        return doLogin(session, storedCredentials())
    }

    private suspend fun storedCredentials(): Credentials = credentials.credentials() ?: throw StoveException.NotLoggedIn()

    /**
     * Authorized call for writes: posted exactly once. A 401 does not prove the command was not
     * executed, so it is never repeated here: only the token is renewed (for the next call) and
     * [StoveException.WriteAuthRejected] is thrown; the caller must read the state before any new attempt.
     */
    private suspend fun authedOnce(name: String, block: suspend (String) -> Response<ResponseBody>): JsonElement? {
        val response = call(name) { block(token()) }
        if (response.code == 401) {
            logger.log("$name -> 401, renewing token, write NOT repeated")
            try {
                token(forceRenew = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: StoveException) {
                logger.log("token renewal after 401 failed: ${e.message}")
            }
            throw StoveException.WriteAuthRejected()
        }
        if (response.code != 200) throw StoveException.Http(response.code, "/$name", response.serverMessage)
        return response.json
    }

    /** Authorized call for reads: on 401 the token is renewed once and the call repeated. */
    private suspend fun authed(name: String, block: suspend (String) -> Response<ResponseBody>): JsonElement? {
        var response = call(name) { block(token()) }
        if (response.code == 401) {
            logger.log("$name -> 401, renewing token")
            response = call(name) { block(token(forceRenew = true)) }
        }
        if (response.code != 200) throw StoveException.Http(response.code, "/$name", response.serverMessage)
        return response.json
    }

    /** A response with its body read once: lenient JSON (empty or non-JSON bodies are allowed). */
    class CloudResponse(val code: Int, val text: String?) {
        val json: JsonElement? = text?.takeIf { it.isNotBlank() }?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() }

        /** Short server message for error texts (never the request, never tokens). */
        val serverMessage: String?
            get() {
                val obj = json as? JsonObject
                val msg = listOf("message", "error", "msg", "detail", "description").firstNotNullOfOrNull { obj?.text(it) }
                return (msg ?: text?.takeIf { json == null })?.replace(Regex("\\s+"), " ")?.trim()?.take(160)?.takeIf { it.isNotEmpty() }
            }

        fun describe(): String = when (val j = json) {
            is JsonObject -> "keys " + j.keys.sorted().joinToString(",")
            null -> if (text.isNullOrBlank()) "empty body" else "non-JSON body"
            else -> "JSON ${j::class.simpleName}"
        }
    }

    private suspend fun call(name: String, block: suspend () -> Response<ResponseBody>): CloudResponse {
        val start = nowMillis()
        val response = try {
            val r = block()
            CloudResponse(r.code(), (r.body() ?: r.errorBody())?.use { it.string() })
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            logger.log("$name failed: ${e.javaClass.simpleName}: ${e.message}")
            throw StoveException.Network(e)
        } catch (e: RuntimeException) {
            // unexpected runtime errors from the HTTP/serializer layer: clean error, never retried here
            logger.log("$name failed: ${e.javaClass.simpleName}")
            throw StoveException.Network(e)
        }
        logger.log("$name -> ${response.code} (${nowMillis() - start} ms, ${response.describe()})")
        return response
    }

    /** A finite number without fraction (`22`, `22.0`, `"22"`), otherwise null: never rounded or made up. */
    private fun JsonElement.asWholeNumber(): BigDecimal? =
        (this as? JsonPrimitive)?.contentOrNull?.toBigDecimalOrNull()?.takeIf { it.stripTrailingZeros().scale() <= 0 }

    companion object {
        const val LOCAL_TRUE = "true"
        const val LOCAL_FALSE = "false"
        const val WRITE_STATUS_RETRIES = 10
        const val TOKEN_RENEW_MARGIN_SECONDS = 60

        private val MIN_OFFSET = Int.MIN_VALUE.toBigDecimal()
        private val MAX_OFFSET = Int.MAX_VALUE.toBigDecimal()
        private val MIN_VALUE = Long.MIN_VALUE.toBigDecimal()
        private val MAX_VALUE = Long.MAX_VALUE.toBigDecimal()

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        fun api(baseUrl: String, client: OkHttpClient): AguaApi = Retrofit.Builder()
            .baseUrl(baseUrl.trimEnd('/') + "/")
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(AguaApi::class.java)
    }
}
