package app.pelletofen.core.safety

import java.time.Instant
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test

class EepromBudgetTest {
    private val zone = ZoneId.of("Europe/Berlin")

    @Test fun countsLocalDayOnly() {
        val budget = EepromBudget(3)
        val now = Instant.parse("2026-03-10T10:00:00Z")
        val history = listOf(
            Instant.parse("2026-03-09T22:59:00Z"), // 23:59 local, previous day
            Instant.parse("2026-03-09T23:01:00Z"), // 00:01 local, today
            Instant.parse("2026-03-10T09:00:00Z"),
        )
        assertEquals(2, budget.usedToday(history, now, zone))
        assertTrue(budget.allows(history, now, zone))
        assertFalse(budget.allows(history + now, now, zone))
    }

    @Test fun futureTimestampsCountWhenClockMovedBack() {
        val budget = EepromBudget(1)
        val now = Instant.parse("2026-03-10T10:00:00Z")
        assertFalse(budget.allows(listOf(Instant.parse("2026-03-12T10:00:00Z")), now, zone))
    }
}
