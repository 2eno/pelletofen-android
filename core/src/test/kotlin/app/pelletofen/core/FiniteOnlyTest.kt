package app.pelletofen.core

import app.pelletofen.core.history.Measurement
import app.pelletofen.core.history.finiteOnly
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test

class FiniteOnlyTest {
    @Test fun nonFiniteValuesBecomeNull() {
        val m = Measurement(
            Instant.EPOCH, Double.NaN, Double.POSITIVE_INFINITY, 1.5, Double.NEGATIVE_INFINITY, null, 20.0, "X",
            roomSetpoint = Double.NaN, temps = mapOf("a" to Double.NaN, "b" to 2.0),
        ).finiteOnly()
        assertNull(m.waterTemp)
        assertNull(m.waterSetpoint)
        assertEquals(1.5, m.flueTemp)
        assertNull(m.powerLevel)
        assertEquals(20.0, m.roomTemp)
        assertNull(m.roomSetpoint)
        assertEquals(mapOf("b" to 2.0), m.temps)
    }
}
