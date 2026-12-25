package app.pelletofen.data

import app.pelletofen.TestGraph
import app.pelletofen.cloud.FakeCloud
import app.pelletofen.core.command.StoveCommand
import app.pelletofen.data.repo.CommandResult
import app.pelletofen.data.repo.CommandSource
import java.math.BigDecimal
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The cached register map is only used while its id matches the id the cloud reports for the stove. */
@RunWith(RobolectricTestRunner::class)
class RegisterMapChangeTest {
    private val server = MockWebServer()
    private val cloud = FakeCloud { System.currentTimeMillis() / 1000 }
    private lateinit var graph: TestGraph

    /** Map id in the deviceGetInfo answer; null = the request fails and the id stays unknown. */
    @Volatile private var mapId: String? = MAP_A

    @Volatile private var mapRequestFails = false

    /** Holds back the deviceGetInfo answer while set. */
    @Volatile private var infoGate: CountDownLatch? = null

    private val setWater = StoveCommand.SetValue("temp_water_set", BigDecimal(70))

    @Before fun setUp() {
        cloud.readWaitingPolls = 1
        cloud.writeWaitingPolls = 1
        cloud.buffer[OFFSET_B] = 65
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/deviceGetInfo" -> {
                    infoGate?.await(10, TimeUnit.SECONDS)
                    mapId?.let { MockResponse().setBody("""{"device_info":[{"id_registers_map":"$it"}]}""") }
                        ?: MockResponse().setResponseCode(500).setBody("{}")
                }
                request.path == "/deviceGetRegistersMap" && mapRequestFails -> MockResponse().setResponseCode(500).setBody("{}")
                else -> cloud.dispatch(request)
            }
        }
        server.start()
        graph = TestGraph(cloudUrl = server.url("/").toString())
    }

    @After fun tearDown() {
        graph.close()
        server.shutdown()
    }

    private suspend fun loggedInAndRead() {
        graph.session.login(cloud.email, cloud.password)
        withTimeout(10_000) { while (graph.repository.state.devices.isEmpty()) delay(20) }
        graph.repository.refresh()
        assertEquals(OFFSET_A, graph.repository.state.map?.get("temp_water_set")?.offset)
    }

    /** The cloud assigns map B, in which the water setpoint has another offset. */
    private fun assignMapB() {
        mapId = MAP_B
        val body = cloud.registersJson
            .replace(Regex("(\"id\"\\s*:\\s*\"?)$MAP_A\\b"), "$1$MAP_B")
            .replace(Regex("(\"offset\"\\s*:\\s*\"?)$OFFSET_A\\b"), "$1$OFFSET_B")
        assertTrue(body.contains("$OFFSET_B") && body.contains(MAP_B))
        cloud.registersBody = body
    }

    private fun writtenOffsets() = cloud.lastBody("/deviceRequestWriting")["Items"]!!.jsonArray.map { it.jsonPrimitive.content.toInt() }

    @Test fun changedIdLoadsTheNewMapAndWritesItsOffset() = runBlocking<Unit> {
        loggedInAndRead()
        assignMapB()
        graph.repository.loadDevices()
        val view = graph.repository.refresh()
        assertEquals(OFFSET_B, view.reading.map["temp_water_set"]?.offset)
        assertEquals(MAP_B, graph.db.cache().registerMap(graph.repository.state.selectedKey!!)?.idRegistersMap)
        assertIs<CommandResult.Confirmed>(graph.repository.execute(setWater, CommandSource.SCHEDULE))
        assertEquals(listOf(OFFSET_B), writtenOffsets())
    }

    @Test fun writeRightAfterTheChangeDoesNotUseTheOldView() = runBlocking<Unit> {
        loggedInAndRead()
        assignMapB()
        graph.repository.loadDevices()
        assertIs<CommandResult.Confirmed>(graph.repository.execute(setWater, CommandSource.SCHEDULE))
        assertEquals(listOf(OFFSET_B), writtenOffsets())
    }

    @Test fun nothingIsSentIfTheNewMapCannotBeLoaded() = runBlocking<Unit> {
        loggedInAndRead()
        assignMapB()
        mapRequestFails = true
        graph.repository.loadDevices()
        val state = graph.repository.state
        assertNull(state.map)
        assertNull(state.view)
        assertNull(graph.repository.lastView(state.selectedKey!!))
        assertIs<CommandResult.Failed>(graph.repository.execute(setWater, CommandSource.SCHEDULE))
        assertIs<CommandResult.Failed>(graph.repository.execute(StoveCommand.TurnOff))
        assertEquals(0, cloud.count("/deviceRequestWriting"))
    }

    @Test fun unknownIdDoesNotBringBackAMapKnownToBeOutdated() = runBlocking<Unit> {
        loggedInAndRead()
        assignMapB()
        mapRequestFails = true
        graph.repository.loadDevices()
        mapId = null
        graph.repository.loadDevices()
        assertIs<CommandResult.Failed>(graph.repository.execute(setWater, CommandSource.SCHEDULE))
        assertEquals(0, cloud.count("/deviceRequestWriting"))
    }

    @Test fun readInFlightDuringTheChangeLeavesNoOldMapInUse() = runBlocking<Unit> {
        loggedInAndRead()
        val reads = cloud.count("/deviceGetBufferReading")
        val lists = cloud.count("/deviceList")
        val key = graph.repository.state.selectedKey!!
        cloud.readWaitingPolls = 10
        val read = async { graph.repository.refresh() }
        withTimeout(5_000) { while (cloud.count("/deviceGetBufferReading") == reads) delay(5) }
        assignMapB()
        graph.repository.loadDevices()
        read.await()
        assertEquals(lists + 1, cloud.count("/deviceList"))
        assertTrue(graph.repository.lastView(key)?.reading?.map?.get("temp_water_set")?.offset != OFFSET_A)
        assertIs<CommandResult.Confirmed>(graph.repository.execute(setWater, CommandSource.SCHEDULE))
        assertEquals(listOf(OFFSET_B), writtenOffsets())
    }

    @Test fun writePlannedWithTheOldMapIsNotSentAfterTheChange() = runBlocking<Unit> {
        loggedInAndRead()
        val key = graph.repository.state.selectedKey!!
        assignMapB()
        val gate = CountDownLatch(1).also { infoGate = it }
        val lists = cloud.count("/deviceList")
        val list = async { graph.repository.loadDevices() }
        withTimeout(5_000) { while (cloud.count("/deviceList") == lists) delay(5) }
        // planned with map A, then waits for the device list request
        val result = async { graph.repository.execute(setWater, CommandSource.SCHEDULE) }
        withTimeout(5_000) { while (graph.db.log().eepromSince(key, 0).isEmpty()) delay(5) }
        delay(100)
        gate.countDown()
        list.await()
        assertIs<CommandResult.Failed>(result.await())
        assertEquals(0, cloud.count("/deviceRequestWriting"))
    }

    @Test fun unknownIdKeepsTheCachedMap() = runBlocking<Unit> {
        loggedInAndRead()
        val requests = cloud.count("/deviceGetRegistersMap")
        mapId = null
        graph.repository.loadDevices()
        assertNull(graph.repository.state.selected?.idRegistersMap)
        assertNotNull(graph.repository.state.view)
        graph.repository.refresh()
        assertIs<CommandResult.Confirmed>(graph.repository.execute(setWater, CommandSource.SCHEDULE))
        assertEquals(listOf(OFFSET_A), writtenOffsets())
        assertEquals(requests, cloud.count("/deviceGetRegistersMap"))
    }

    @Test fun unchangedIdNeedsNoFurtherMapRequest() = runBlocking<Unit> {
        loggedInAndRead()
        val requests = cloud.count("/deviceGetRegistersMap")
        graph.repository.loadDevices()
        assertNotNull(graph.repository.state.view)
        graph.repository.refresh()
        assertEquals(1, requests)
        assertEquals(requests, cloud.count("/deviceGetRegistersMap"))
    }

    @Test fun outdatedMapInTheDatabaseIsNotRestored() = runBlocking<Unit> {
        loggedInAndRead()
        val key = graph.repository.state.selectedKey!!
        val map = graph.db.cache().registerMap(key)!!
        val reading = graph.db.cache().lastReading(key)!!
        graph.repository.clearSessionData()
        graph.db.cache().saveRegisterMap(map.copy(idRegistersMap = "old"))
        graph.db.cache().saveLastReading(reading)
        graph.repository.reloadLocal()
        assertEquals(key, graph.repository.state.selectedKey)
        assertNull(graph.repository.state.map)
        assertNull(graph.repository.state.view)
        // the old buffer must not be decoded with the new map later either
        assertNull(graph.db.cache().lastReading(key))
    }

    companion object {
        private const val MAP_A = "99"
        private const val MAP_B = "100"
        private const val OFFSET_A = 32896
        private const val OFFSET_B = 32900
    }
}
