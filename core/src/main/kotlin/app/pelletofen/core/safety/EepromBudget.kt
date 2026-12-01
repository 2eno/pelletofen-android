package app.pelletofen.core.safety

import java.time.Instant
import java.time.ZoneId

/**
 * Daily budget for commands that write EEPROM registers (offset ≥ 0x8000). The controller's
 * EEPROM wears out with frequent writes, so automatic writes (schedules) are limited per stove
 * and local calendar day, like the Home Assistant integration does (default 20).
 */
class EepromBudget(val dailyLimit: Int = DEFAULT_DAILY_LIMIT) {
    init {
        require(dailyLimit >= 1) { "limit must be positive" }
    }

    /** Number of EEPROM commands on the local day of [now]. Future timestamps count (clock moved back). */
    fun usedToday(history: List<Instant>, now: Instant, zone: ZoneId): Int {
        val today = now.atZone(zone).toLocalDate()
        return history.count { it.isAfter(now) || it.atZone(zone).toLocalDate() == today }
    }

    fun remaining(history: List<Instant>, now: Instant, zone: ZoneId): Int = (dailyLimit - usedToday(history, now, zone)).coerceAtLeast(0)

    fun allows(history: List<Instant>, now: Instant, zone: ZoneId): Boolean = remaining(history, now, zone) > 0

    companion object {
        const val DEFAULT_DAILY_LIMIT = 20
    }
}
