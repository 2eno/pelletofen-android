package app.pelletofen.core.stove

import java.math.BigDecimal
import kotlin.test.assertEquals
import org.junit.Test

class StatusClassifierTest {
    private fun c(text: String?, code: Int? = 1) = StatusClassifier.classify(code?.let(::BigDecimal), text)

    @Test fun texts() {
        assertEquals(StoveState.OFF, c("OFF", 0))
        assertEquals(StoveState.OFF, c("Off", 0))
        assertEquals(StoveState.STARTING, c("CHECK UP"))
        assertEquals(StoveState.STARTING, c("LOAD PELLET"))
        assertEquals(StoveState.STARTING, c("AWAITING FLAME"))
        assertEquals(StoveState.STARTING, c("FLAME LIGHT"))
        assertEquals(StoveState.HEATING, c("WORK"))
        assertEquals(StoveState.HEATING, c("On"))
        assertEquals(StoveState.HEATING, c("CLEANING FIRE-POT"))
        assertEquals(StoveState.HEATING, c("PELLET WORKING"))
        assertEquals(StoveState.SHUTTING_DOWN, c("FINAL CLEANING"))
        assertEquals(StoveState.SHUTTING_DOWN, c("Shut Off"))
        assertEquals(StoveState.IDLE, c("ECO STOP"))
        assertEquals(StoveState.IDLE, c("STAND-BY"))
        assertEquals(StoveState.IDLE, c("WAITING RESTART"))
        assertEquals(StoveState.ALARM, c("ALARM"))
        assertEquals(StoveState.ALARM, c("Allarm"))
        assertEquals(StoveState.ALARM, c("MEM.ALM"))
        assertEquals(StoveState.ALARM, c("MEMORY ALARM"))
        assertEquals(StoveState.ALARM, c("PELLETS DEPLETED"))
        assertEquals(StoveState.ALARM, c("IGNITION FAILED"))
        assertEquals(StoveState.UNKNOWN, c("SOMETHING NEW", 42))
    }

    @Test fun codesWithoutText() {
        assertEquals(StoveState.OFF, c(null, 0))
        assertEquals(StoveState.HEATING, c(null, 4))
        assertEquals(StoveState.ALARM, c(null, 10))
        assertEquals(StoveState.UNKNOWN, c(null, null))
    }
}
