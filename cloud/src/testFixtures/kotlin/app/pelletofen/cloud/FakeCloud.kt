package app.pelletofen.cloud

import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy

/** MockWebServer dispatcher that behaves like the cloud (state machine per scenario). */
class FakeCloud(private val nowSeconds: () -> Long) : Dispatcher() {
    var email = "user@example.com"
    var password = "secret"
    var tokenLifetimeSeconds = 3600L
    var readWaitingPolls = 2
    var writeWaitingPolls = 2
    var stoveResponds = true
    var writeAnswerHasCmd = true

    /** The connection drops instead of answering this many deviceJobStatus polls. */
    var droppedStatusPolls = 0

    /** The connection drops after deviceRequestWriting was received. */
    var dropWriteRequest = false
    var refreshWorks = true
    var signupCode = 201
    var signupBody = "{}"
    var loginFailure: MockResponse? = null

    /** Replaces the default deviceList answer when set. */
    var deviceListBody: String? = null

    /** Replaces the default deviceGetRegistersMap answer when set. */
    var registersBody: String? = null

    /** Replaces the comma-separated `Items` of a buffer answer (raw JSON), e.g. to inject out-of-range offsets. */
    var bufferItemsOverride: String? = null

    /** Like [bufferItemsOverride], for the `Values` of a buffer answer. */
    var bufferValuesOverride: String? = null
    val buffer = mutableMapOf(33 to 4L, 3 to 62L, 32896 to 65L, 32828 to 1L, 32895 to 3L)

    val requests = CopyOnWriteArrayList<RecordedRequest>()
    val bodies = CopyOnWriteArrayList<Pair<String, String>>()
    var validToken: String? = null
    var revoked = false
    private var tokenCounter = 0
    private val jobs = HashMap<String, Int>()
    private var jobCounter = 0

    val registersJson: String =
        FakeCloud::class.java.getResourceAsStream("/registers_response.json")!!.bufferedReader().use { it.readText() }

    fun count(path: String) = requests.count { it.path?.startsWith(path) == true }

    fun lastBody(path: String): JsonObject = Json.parseToJsonElement(bodies.last { it.first.startsWith(path) }.second).jsonObject

    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    private fun newToken(): String {
        tokenCounter++
        val payload = """{"exp":${nowSeconds() + tokenLifetimeSeconds},"n":$tokenCounter}"""
        val enc = Base64.getUrlEncoder().withoutPadding()
        val t = enc.encodeToString("""{"alg":"HS256"}""".toByteArray()) + "." + enc.encodeToString(payload.toByteArray()) + ".sig$tokenCounter"
        validToken = t
        revoked = false
        return t
    }

    override fun dispatch(request: RecordedRequest): MockResponse {
        requests += request
        val body = request.body.readUtf8()
        val path = request.path ?: ""
        bodies += path to body
        return when {
            path == "/appSignup" -> json(signupCode, signupBody)
            path == "/userLogin" && loginFailure != null -> loginFailure!!
            path == "/userLogin" -> {
                val o = Json.parseToJsonElement(body).jsonObject
                if (o["email"]?.jsonPrimitive?.content == email && o["password"]?.jsonPrimitive?.content == password) {
                    json(200, """{"token":"${newToken()}","refresh_token":"refresh-$tokenCounter"}""")
                } else {
                    json(401, """{"message":"invalid credentials"}""")
                }
            }
            path == "/refreshToken" -> if (refreshWorks) json(201, """{"token":"${newToken()}"}""") else json(400, "{}")
            !authorized(request) -> json(401, """{"message":"token expired"}""")
            path == "/deviceList" -> json(
                200,
                deviceListBody ?: """{"device":[{"id":11,"id_device":"DEV1","id_product":"PROD1","product_serial":"AABBCC","name":"Wohnzimmer",
                   "is_online":true,"name_product":"New York 22","extra":{"x":1}}]}""",
            )
            path == "/deviceGetInfo" -> json(200, """{"device_info":[{"id_registers_map":99,"mac":"AA:BB"}]}""")
            path == "/deviceGetRegistersMap" -> json(200, registersBody ?: registersJson)
            path == "/deviceGetBufferReading" -> json(200, """{"idRequest":"${newJob("r")}"}""")
            path == "/deviceRequestWriting" && dropWriteRequest -> dropped()
            path == "/deviceRequestWriting" -> {
                val o = Json.parseToJsonElement(body).jsonObject
                if (stoveResponds && writeAnswerHasCmd) {
                    val items = o["Items"]!!.toString().trim('[', ']').split(',').map { it.trim().toInt() }
                    val values = o["Values"]!!.toString().trim('[', ']').split(',').map { it.trim().toLong() }
                    items.zip(values).forEach { (i, v) -> buffer[i] = v }
                }
                json(200, """{"idRequest":"${newJob("w")}"}""")
            }
            path.startsWith("/deviceJobStatus/") && droppedStatusPolls > 0 -> dropped().also { droppedStatusPolls-- }
            path.startsWith("/deviceJobStatus/") -> jobStatus(path.removePrefix("/deviceJobStatus/"))
            else -> json(404, "{}")
        }
    }

    private fun dropped() = MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)

    private fun authorized(request: RecordedRequest): Boolean =
        !revoked && request.getHeader("Authorization") == validToken && request.getHeader("local") == "false"

    private fun newJob(prefix: String): String = "$prefix${++jobCounter}".also { jobs[it] = 0 }

    private fun jobStatus(id: String): MockResponse {
        val polls = (jobs[id] ?: return json(404, "{}")) + 1
        jobs[id] = polls
        val waiting = if (id.startsWith("r")) readWaitingPolls else writeWaitingPolls
        if (!stoveResponds || polls <= waiting) return json(200, """{"jobAnswerStatus":"waiting"}""")
        return if (id.startsWith("r")) {
            val items = bufferItemsOverride ?: buffer.keys.joinToString(",")
            val values = bufferValuesOverride ?: buffer.values.joinToString(",")
            json(200, """{"jobAnswerStatus":"completed","jobAnswerData":{"Items":[$items],"Values":[$values]}}""")
        } else if (writeAnswerHasCmd) {
            json(200, """{"jobAnswerStatus":"completed","jobAnswerData":{"Cmd":"RWMSmaster","Items":[1]}}""")
        } else {
            json(200, """{"jobAnswerStatus":"completed","jobAnswerData":{"Error":"timeout"}}""")
        }
    }
}
