package app.pelletofen.util

import java.time.Clock
import java.time.Instant
import java.time.ZoneId

/** System clock that follows time zone changes of the device (Clock.systemDefaultZone() does not). */
class DeviceClock : Clock() {
    override fun getZone(): ZoneId = ZoneId.systemDefault()

    override fun withZone(zone: ZoneId): Clock = system(zone)

    override fun instant(): Instant = Instant.now()

    override fun millis(): Long = System.currentTimeMillis()
}
