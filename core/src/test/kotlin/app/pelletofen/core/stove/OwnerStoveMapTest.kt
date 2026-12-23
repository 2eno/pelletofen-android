package app.pelletofen.core.stove

import app.pelletofen.core.command.CommandPlanner
import app.pelletofen.core.command.CommandRejected
import app.pelletofen.core.command.StoveCommand
import app.pelletofen.core.register.RegisterMapParser
import app.pelletofen.core.register.StoveReading
import java.math.BigDecimal
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Test

/**
 * Registers from the owner's water stove (NEW YORK map). Its English status texts are wrong
 * ("START" for off, "OFF" for stand-by); the Italian ones are right.
 */
class OwnerStoveMapTest {
    private val map = RegisterMapParser.parse(
        Json.parseToJsonElement(javaClass.getResource("/maps/water_stove_subset.json")!!.readText()).jsonObject["registers"]!!.jsonArray.toString(),
    )
    private val status = map["status_get"]!!.offset
    private val roomSet = map["temp_air_set"]!!.offset

    private fun view(statusCode: Long, roomRaw: Long = 42, lang: String = "DEU") =
        StoveView(StoveReading(map, mapOf(status to statusCode, roomSet to roomRaw), Instant.EPOCH), lang)

    @Test fun statusFollowsItalianText() {
        assertEquals(StoveState.OFF, view(0).state)
        assertEquals(StoveState.STARTING, view(1).state)
        assertEquals(StoveState.STARTING, view(2).state)
        assertEquals(StoveState.STARTING, view(3).state)
        assertEquals(StoveState.HEATING, view(4).state)
        assertEquals(StoveState.HEATING, view(5).state)
        assertEquals(StoveState.SHUTTING_DOWN, view(6).state)
        assertEquals(StoveState.IDLE, view(7).state)
        assertEquals(StoveState.ALARM, view(8).state)
        assertEquals(StoveState.ALARM, view(9).state)
        // the shown text stays in the chosen language
        assertEquals("STAND-BY", view(7).statusText)
        assertEquals("AUS", view(0).statusText)
    }

    @Test fun turnOnAtOffIsNotTakenForAlreadyRunning() {
        val off = view(0)
        assertFalse(off.state.isRunning)
        assertTrue(off.canTurnOn)
        assertFalse(CommandPlanner.isConfirmed(StoveCommand.TurnOn, off))
        assertTrue(CommandPlanner.isConfirmed(StoveCommand.TurnOn, view(1)))
    }

    @Test fun onOffPlansTheValuesDefinedByTheMap() {
        assertEquals(85L, CommandPlanner.plan(view(0), StoveCommand.TurnOn).single().raw)
        assertEquals(170L, CommandPlanner.plan(view(7), StoveCommand.TurnOff).single().raw)
    }

    @Test fun turnOffInStandbyIsStillPossible() {
        val standby = view(7)
        assertTrue(standby.canTurnOff)
        assertFalse(CommandPlanner.isConfirmed(StoveCommand.TurnOff, standby))
        assertTrue(CommandPlanner.isConfirmed(StoveCommand.TurnOff, view(6)))
        assertTrue(CommandPlanner.isConfirmed(StoveCommand.TurnOff, view(0)))
    }

    @Test fun roomSetpointH2oIsReadButNeverWritten() {
        // raw 81 = 40.5 °C (formula #/2), which the stove shows as "H2O"
        val h2o = view(4, roomRaw = 81)
        assertEquals(0, StoveKeys.H2O_ROOM_SETPOINT.compareTo(h2o.roomSetpoint?.value))
        assertEquals(0, BigDecimal(40).compareTo(map["temp_air_set"]!!.setMax))
        val e = assertFailsWith<CommandRejected> { CommandPlanner.plan(h2o, StoveCommand.SetValue("temp_air_set", StoveKeys.H2O_ROOM_SETPOINT)) }
        assertEquals(CommandRejected.Reason.OUT_OF_RANGE, e.reason)
        CommandPlanner.plan(h2o, StoveCommand.SetValue("temp_air_set", BigDecimal("21.5")))
    }
}
