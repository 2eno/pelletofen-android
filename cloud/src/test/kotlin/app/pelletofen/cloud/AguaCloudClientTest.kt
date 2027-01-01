package app.pelletofen.cloud

import app.pelletofen.core.backend.StoveDevice
import app.pelletofen.core.backend.StoveException
import app.pelletofen.core.command.CommandPlanner
import app.pelletofen.core.command.RegisterWrite
import app.pelletofen.core.command.StoveCommand
import app.pelletofen.core.register.StoveReading
import app.pelletofen.core.stove.StoveState
import app.pelletofen.core.stove.StoveView
import java.math.BigDecimal
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test

class AguaCloudClientTest {
    private val server = MockWebServer()
    private var now = 1_800_000_000_000L
    private val sleeps = mutableListOf<Long>()
    private var onSleep: () -> Unit = {}
    private lateinit var cloud: FakeCloud
    private val store = MemoryStore()
    private var creds: Credentials? = null
    private lateinit var client: AguaCloudClient
    private val config = CloudConfig(customerCode = "015142", brandId = "1")

    class MemoryStore : SessionStore {
        var session: CloudSession? = null

        override suspend fun loadSession() = session

        override suspend fun saveSession(session: CloudSession) {
            this.session = session
        }
    }

    @Before fun setUp() {
        cloud = FakeCloud { now / 1000 }
        server.dispatcher = cloud
        server.start()
        val http = CloudHttp.client({ config })
        client = AguaCloudClient(
            api = AguaCloudClient.api(server.url("/").toString(), http),
            config = { config },
            sessions = store,
            credentials = object : CredentialsSource {
                override suspend fun credentials() = creds
            },
            nowMillis = { now },
            sleep = { ms ->
                sleeps += ms
                now += ms
                onSleep()
            },
        )
    }

    @After fun tearDown() = server.shutdown()

    private fun login() = runBlocking<Unit> {
        client.login(cloud.email, cloud.password)
        creds = Credentials(cloud.email, cloud.password)
    }

    private fun device() = runBlocking { client.devices().single() }

    @Test fun signupThenLoginWithRequiredHeaders() {
        login()
        val signup = cloud.requests.first { it.path == "/appSignup" }
        val loginRequest = cloud.requests.first { it.path == "/userLogin" }
        val session = store.session!!
        for (r in listOf(signup, loginRequest)) {
            assertEquals("POST", r.method)
            assertEquals("application/json, text/javascript, */*; q=0.01", r.getHeader("Accept"))
            assertEquals("file://", r.getHeader("Origin"))
            assertEquals("1", r.getHeader("id_brand"))
            assertEquals("015142", r.getHeader("customer_code"))
            assertEquals("application/json", r.getHeader("Content-Type"))
        }
        assertEquals("true", loginRequest.getHeader("local"))
        assertEquals(session.appId, loginRequest.getHeader("Authorization"))
        val body = cloud.lastBody("/appSignup")
        assertEquals("Android", body["phone_type"]!!.jsonPrimitive.content)
        assertEquals(session.appId, body["phone_id"]!!.jsonPrimitive.content)
        assertEquals(session.appId, body["id_app"]!!.jsonPrimitive.content)
        assertEquals(session.appId, body["push_notification_token"]!!.jsonPrimitive.content)
        assertEquals("false", body["push_notification_active"]!!.jsonPrimitive.content)
        assertTrue(session.appRegistered)
        assertEquals(cloud.validToken, session.token)
        assertEquals(now / 1000 + 3600, session.tokenExpiresAt)
    }

    @Test fun appIdIsCreatedOnceAndReused() {
        login()
        val id = store.session!!.appId
        login()
        assertEquals(id, store.session!!.appId)
        assertEquals(1, cloud.count("/appSignup"))
    }

    @Test fun wrongPassword() {
        val e = runCatching { runBlocking { client.login(cloud.email, "wrong") } }.exceptionOrNull()
        assertTrue(e is StoveException.InvalidCredentials, "got $e")
        assertNull(store.session!!.token)
        // next attempt registers the app again, like the reference clients
        assertEquals(false, store.session!!.appRegistered)
    }

    @Test fun signupFailure() {
        cloud.signupCode = 500
        val e = runCatching { runBlocking { client.login(cloud.email, cloud.password) } }.exceptionOrNull()
        assertTrue(e is StoveException.Http && e.code == 500)
    }

    @Test fun devicesWithInfoAndAuthHeaders() {
        login()
        val d = device()
        assertEquals("DEV1", d.idDevice)
        assertEquals("PROD1", d.idProduct)
        assertEquals("11", d.id)
        assertEquals("Wohnzimmer", d.name)
        assertEquals("AABBCC", d.serial)
        assertEquals("New York 22", d.productName)
        assertEquals(true, d.isOnline)
        assertEquals("99", d.idRegistersMap)
        val list = cloud.requests.first { it.path == "/deviceList" }
        assertEquals("false", list.getHeader("local"))
        assertEquals(cloud.validToken, list.getHeader("Authorization"))
        assertEquals("{}", cloud.bodies.first { it.first == "/deviceList" }.second)
    }

    @Test fun devicesSkipsEntriesWithoutIdDevice() = runBlocking<Unit> {
        login()
        cloud.deviceListBody = """{"device":[{"id":1,"id_product":"P0"},"junk",{"id_device":"DEV1","id_product":"PROD1"},{"id_device":"DEV2"}]}"""
        val list = client.devices()
        assertEquals(listOf("DEV1"), list.map { it.idDevice })
    }

    @Test fun devicesWithOnlyInvalidEntriesIsProtocolError() = runBlocking<Unit> {
        login()
        cloud.deviceListBody = """{"device":[{"id":1,"id_product":"P0"},{"id_device":"DEV2"}]}"""
        val e = runCatching { client.devices() }.exceptionOrNull()
        assertTrue(e is StoveException.Protocol, "got $e")
    }

    @Test fun registerMapSelectedById() = runBlocking<Unit> {
        login()
        val map = client.registerMap(device())
        assertNotNull(map.map["status_get"])
        assertEquals("2018-06-03T08:59:54.043", cloud.lastBody("/deviceGetRegistersMap")["last_update"]!!.jsonPrimitive.content)
        assertTrue(map.registersJson.contains("status_managed_get"))
    }

    @Test fun bufferReadPollsWithIncreasingWait() = runBlocking<Unit> {
        login()
        cloud.readWaitingPolls = 3
        val raw = client.readBuffer(device())
        assertEquals(4L, raw[33])
        assertEquals(65L, raw[32896])
        assertEquals(listOf(1000L, 2000L, 3000L, 4000L), sleeps)
        assertEquals(4, cloud.count("/deviceJobStatus/"))
        assertEquals("1", cloud.lastBody("/deviceGetBufferReading")["BufferId"]!!.jsonPrimitive.content)
    }

    @Test fun outOfRangeBufferOffsetIsRejectedNotTruncated() = runBlocking<Unit> {
        login()
        // 4294967329 = 2^32 + 33 would truncate to register 33
        cloud.bufferItemsOverride = "4294967329,3,32896,32828,32895"
        assertFailsWith<StoveException.Protocol> { client.readBuffer(device()) }
    }

    @Test fun nonIntegralBufferOffsetsAreSkippedNotTruncated() = runBlocking<Unit> {
        login()
        cloud.bufferItemsOverride = """22.5,"22.5","NaN","Infinity",32896"""
        cloud.bufferValuesOverride = "1,2,3,4,65"
        assertEquals(mapOf(32896 to 65L), client.readBuffer(device()))
    }

    @Test fun nonIntegralBufferValuesAreSkippedNotInvented() = runBlocking<Unit> {
        login()
        cloud.bufferItemsOverride = "1,2,3,4,5,6"
        cloud.bufferValuesOverride = """22.5,"22.5","NaN","Infinity",1e30,65"""
        assertEquals(mapOf(6 to 65L), client.readBuffer(device()))
    }

    @Test fun integralBufferNumbersInOtherNotationsStayValid() = runBlocking<Unit> {
        login()
        cloud.bufferItemsOverride = """22.0,"23","24.0""""
        cloud.bufferValuesOverride = """4.0,"-5","6.0""""
        assertEquals(mapOf(22 to 4L, 23 to -5L, 24 to 6L), client.readBuffer(device()))
    }

    @Test fun hugeBufferOffsetIsRejected() = runBlocking<Unit> {
        login()
        cloud.bufferItemsOverride = "1e30"
        cloud.bufferValuesOverride = "1"
        assertFailsWith<StoveException.Protocol> { client.readBuffer(device()) }
    }

    @Test fun runtimeExceptionFromHttpLayerIsMapped() = runBlocking<Unit> {
        login()
        val failing = CloudHttp.client(
            { config },
            okhttp3.OkHttpClient.Builder().addInterceptor { throw IllegalStateException("boom") },
        )
        val broken = AguaCloudClient(
            api = AguaCloudClient.api(server.url("/").toString(), failing),
            config = { config },
            sessions = store,
            credentials = object : CredentialsSource {
                override suspend fun credentials() = creds
            },
            nowMillis = { now },
            sleep = { },
        )
        val before = server.requestCount
        val e = runCatching { broken.devices() }.exceptionOrNull()
        assertTrue(e is StoveException.Network, "got $e")
        assertEquals(before, server.requestCount)
    }

    @Test fun stoveNotResponding() = runBlocking<Unit> {
        login()
        cloud.stoveResponds = false
        val e = assertFailsWith<StoveException.StoveNotResponding> { client.readBuffer(device()) }
        assertEquals(30, e.seconds)
        assertTrue(sleeps.sum() <= 30_000, "waited ${sleeps.sum()} ms")
    }

    @Test fun expiredTokenIsRefreshedOn401() = runBlocking<Unit> {
        login()
        val d = device()
        val oldToken = cloud.validToken
        cloud.revoked = true // server rejects the current token
        val raw = client.readBuffer(d)
        assertEquals(4L, raw[33])
        assertEquals(1, cloud.count("/refreshToken"))
        val refresh = cloud.requests.first { it.path == "/refreshToken" }
        assertNull(refresh.getHeader("Authorization"))
        assertTrue(cloud.lastBody("/refreshToken")["refresh_token"]!!.jsonPrimitive.content.startsWith("refresh-"))
        assertTrue(oldToken != store.session!!.token)
    }

    @Test fun tokenRenewedBeforeExpiry() = runBlocking<Unit> {
        login()
        val d = device()
        now += 3_590_000 // 10 s before expiry → within the 60 s margin
        client.readBuffer(d)
        assertEquals(1, cloud.count("/refreshToken"))
        assertEquals(1, cloud.count("/userLogin"))
    }

    @Test fun failedRefreshLeadsToNewLogin() = runBlocking<Unit> {
        login()
        val d = device()
        cloud.refreshWorks = false
        cloud.revoked = true
        client.readBuffer(d)
        assertEquals(2, cloud.count("/userLogin"))
    }

    @Test fun notLoggedInWithoutCredentials() {
        val e = runCatching { device() }.exceptionOrNull()
        assertTrue(e is StoveException.NotLoggedIn, "got $e")
    }

    @Test fun writeIsPostedOnceAndConfirmedByCmd() = runBlocking<Unit> {
        login()
        val d = device()
        val map = client.registerMap(d).map
        val view = StoveView(StoveReading(map, client.readBuffer(d), Instant.EPOCH))
        val writes = CommandPlanner.plan(view, StoveCommand.SetValue("temp_water_set", BigDecimal(70))) +
            CommandPlanner.plan(view, StoveCommand.SetValue("power_set", BigDecimal(4)))
        client.write(d, writes)
        assertEquals(1, cloud.count("/deviceRequestWriting"))
        val body = cloud.lastBody("/deviceRequestWriting")
        assertEquals("RWMSmaster", body["Protocol"]!!.jsonPrimitive.content)
        assertEquals(listOf("8", "8"), body["BitData"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("L", "L"), body["Endianess"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("32896", "32895"), body["Items"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("255", "255"), body["Masks"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("70", "4"), body["Values"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("DEV1", body["id_device"]!!.jsonPrimitive.content)
        // read back
        val after = StoveView(StoveReading(map, client.readBuffer(d), Instant.EPOCH))
        assertEquals(0, BigDecimal(70).compareTo(after.waterSetpoint?.value))
    }

    @Test fun writeIsNotRepeatedOn401() = runBlocking<Unit> {
        login()
        val d = device()
        val map = client.registerMap(d).map
        val view = StoveView(StoveReading(map, client.readBuffer(d), Instant.EPOCH))
        val writes = CommandPlanner.plan(view, StoveCommand.SetValue("power_set", BigDecimal(2)))
        val oldToken = store.session!!.token
        val statusPolls = cloud.count("/deviceJobStatus/")
        cloud.revoked = true
        assertFailsWith<StoveException.WriteAuthRejected> { client.write(d, writes) }
        assertEquals(1, cloud.count("/deviceRequestWriting"), "the write must not be repeated")
        assertEquals(statusPolls, cloud.count("/deviceJobStatus/"), "no status polling after 401")
        assertTrue(oldToken != store.session!!.token, "token renewed for the next call")
    }

    @Test fun writeWithoutCmdIsAnError() = runBlocking<Unit> {
        login()
        val d = device()
        cloud.writeAnswerHasCmd = false
        val map = client.registerMap(d).map
        val view = StoveView(StoveReading(map, client.readBuffer(d), Instant.EPOCH))
        assertFailsWith<StoveException.WriteNotConfirmed> {
            client.write(d, CommandPlanner.plan(view, StoveCommand.SetValue("power_set", BigDecimal(2))))
        }
        assertEquals(1, cloud.count("/deviceRequestWriting"))
    }

    @Test fun writeTimesOutAfterTenStatusPolls() = runBlocking<Unit> {
        login()
        val d = device()
        val map = client.registerMap(d).map
        val view = StoveView(StoveReading(map, client.readBuffer(d), Instant.EPOCH))
        assertEquals(StoveState.HEATING, view.state)
        cloud.stoveResponds = false
        sleeps.clear()
        val writes = CommandPlanner.plan(view, StoveCommand.TurnOff)
        assertFailsWith<StoveException.WriteNotConfirmed> { client.write(d, writes) }
        assertEquals(1, cloud.count("/deviceRequestWriting"), "the write must not be repeated")
        assertEquals(10, sleeps.size)
        assertTrue(sleeps.all { it == 1000L })
    }

    @Test fun lostConnectionWhilePollingAWriteIsNotConfirmed() = runBlocking<Unit> {
        login()
        val d = device()
        val writes = powerWrite(d)
        cloud.droppedStatusPolls = Int.MAX_VALUE
        sleeps.clear()
        assertFailsWith<StoveException.WriteNotConfirmed> { client.write(d, writes) }
        assertEquals(1, cloud.count("/deviceRequestWriting"), "the write must not be repeated")
        assertEquals(10, sleeps.size)
    }

    @Test fun writeSucceedsWhenPollingRecoversAfterALostConnection() = runBlocking<Unit> {
        login()
        val d = device()
        val writes = powerWrite(d)
        cloud.writeWaitingPolls = 0
        cloud.droppedStatusPolls = 1
        client.write(d, writes)
        assertEquals(1, cloud.count("/deviceRequestWriting"))
        assertEquals(2, cloud.count("/deviceJobStatus/w"))
    }

    @Test fun lostConnectionOnTheWriteRequestStaysANetworkError() = runBlocking<Unit> {
        login()
        val d = device()
        val writes = powerWrite(d)
        cloud.dropWriteRequest = true
        assertFailsWith<StoveException.Network> { client.write(d, writes) }
        assertEquals(1, cloud.count("/deviceRequestWriting"), "the write must not be repeated")
        assertEquals(0, cloud.count("/deviceJobStatus/w"))
    }

    @Test fun rejectedLoginWhilePollingAWriteIsNotConfirmed() = runBlocking<Unit> {
        login()
        val d = device()
        val writes = powerWrite(d)
        onSleep = {
            now += 3_600_000 // the token expires during the status poll
            cloud.refreshWorks = false
            cloud.password = "changed"
        }
        assertFailsWith<StoveException.WriteNotConfirmed> { client.write(d, writes) }
        assertEquals(1, cloud.count("/deviceRequestWriting"), "the write must not be repeated")
        assertEquals(2, cloud.count("/userLogin"), "a rejected password must not be sent again")
    }

    @Test fun missingCredentialsWhilePollingAWriteIsNotConfirmed() = runBlocking<Unit> {
        login()
        val d = device()
        val writes = powerWrite(d)
        onSleep = {
            now += 3_600_000
            cloud.refreshWorks = false
            creds = null
        }
        assertFailsWith<StoveException.WriteNotConfirmed> { client.write(d, writes) }
        assertEquals(1, cloud.count("/deviceRequestWriting"), "the write must not be repeated")
    }

    @Test fun unusableLoginAnswerWhilePollingAWriteIsNotConfirmed() = runBlocking<Unit> {
        login()
        val d = device()
        val writes = powerWrite(d)
        onSleep = {
            now += 3_600_000
            cloud.refreshWorks = false
            cloud.loginFailure = okhttp3.mockwebserver.MockResponse().setResponseCode(200).setBody("{}")
        }
        assertFailsWith<StoveException.WriteNotConfirmed> { client.write(d, writes) }
        assertEquals(1, cloud.count("/deviceRequestWriting"), "the write must not be repeated")
    }

    private suspend fun powerWrite(d: StoveDevice): List<RegisterWrite> {
        val map = client.registerMap(d).map
        val view = StoveView(StoveReading(map, client.readBuffer(d), Instant.EPOCH))
        return CommandPlanner.plan(view, StoveCommand.SetValue("power_set", BigDecimal(2)))
    }

    @Test fun networkErrorIsMapped() = runBlocking<Unit> {
        login()
        server.shutdown()
        val e = runCatching { client.devices() }.exceptionOrNull()
        assertTrue(e is StoveException.Network, "got $e")
    }

    @Test fun jwtExpiry() {
        assertEquals(null, Jwt.expiry("not-a-jwt"))
        val enc = java.util.Base64.getUrlEncoder().withoutPadding()
        val token = "x." + enc.encodeToString("""{"exp":1234567890}""".toByteArray()) + ".y"
        assertEquals(1234567890L, Jwt.expiry(token))
    }

    @Test fun sessionToStringHasNoSecrets() {
        val s = CloudSession(appId = "a", token = "eyJsecret", refreshToken = "r").toString()
        assertTrue("eyJsecret" !in s && "r)" !in s)
        assertTrue("secret" !in Credentials("a@b.c", "secret").toString())
    }

    @Test fun signupWithEmptyOrNonJsonBodyAndStatus200() {
        cloud.signupBody = ""
        cloud.signupCode = 200
        login()
        assertTrue(store.session!!.appRegistered)
        assertEquals(cloud.validToken, store.session!!.token)
    }

    @Test fun signupWithPlainTextBody() {
        cloud.signupBody = "Created"
        login()
        assertTrue(store.session!!.appRegistered)
    }

    @Test fun serverErrorMessageIsShown() {
        cloud.loginFailure = okhttp3.mockwebserver.MockResponse().setResponseCode(500)
            .setHeader("Content-Type", "application/json").setBody("""{"message":"Maintenance until 10:00"}""")
        val e = runCatching { runBlocking { client.login(cloud.email, cloud.password) } }.exceptionOrNull()
        assertTrue(e is StoveException.Http && e.serverMessage == "Maintenance until 10:00", "got $e")
    }

    @Test fun htmlErrorPageDoesNotBreakLogin() {
        cloud.loginFailure =
            okhttp3.mockwebserver.MockResponse().setResponseCode(502).setHeader("Content-Type", "text/html").setBody("<html>Bad Gateway</html>")
        val e = runCatching { runBlocking { client.login(cloud.email, cloud.password) } }.exceptionOrNull()
        assertTrue(e is StoveException.Http && e.code == 502, "got $e")
    }
}
