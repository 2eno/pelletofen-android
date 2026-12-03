package app.pelletofen.core.schedule

import app.pelletofen.core.register.RegisterMapParser
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalTime
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Test

class EfficiencyPresetTest {
    private val map = RegisterMapParser.parse(
        Json.parseToJsonElement(javaClass.getResource("/maps/water_stove_subset.json")!!.readText()).jsonObject["registers"]!!.jsonArray.toString(),
    )
    private val targets = ScheduleTargets.resolve(map, null)

    @Test fun ownerStoveGetsWarmupDayLevelAndNightOff() {
        val entries = EfficiencyPreset.entries(7, targets)
        assertEquals(listOf(LocalTime.of(5, 30), LocalTime.of(9, 0), LocalTime.of(22, 30)), entries.map { it.time })
        assertEquals(listOf(ScheduleAction.PowerLevel("3"), ScheduleAction.Power(true)), entries[0].actions)
        assertEquals(listOf(ScheduleAction.PowerLevel("2")), entries[1].actions)
        assertEquals(listOf(ScheduleAction.Power(false)), entries[2].actions)
        entries.forEach {
            assertEquals(DayOfWeek.entries.toSet(), it.days)
            assertEquals(7, it.profileId)
            assertEquals(emptyList(), ScheduleValidator.validate(it, targets), "${it.time}")
        }
        // the water setpoint is not touched
        assertTrue(entries.flatMap { it.actions }.none { it is ScheduleAction.WaterSetpoint })
    }

    @Test fun levelsStayWithinTheRegisterMap() {
        val small = targets.copy(power = targets.power!!.copy(setMin = BigDecimal(1), setMax = BigDecimal(2)))
        val entries = EfficiencyPreset.entries(1, small)
        assertEquals(ScheduleAction.PowerLevel("2"), entries[0].actions.first())
        entries.forEach { assertEquals(emptyList(), ScheduleValidator.validate(it, small)) }
    }

    @Test fun withoutPowerLevelOnlyOnOff() {
        val entries = EfficiencyPreset.entries(1, targets.copy(power = null))
        assertEquals(listOf(LocalTime.of(5, 30), LocalTime.of(22, 30)), entries.map { it.time })
        assertTrue(EfficiencyPreset.entries(1, targets.copy(power = null, onOff = false)).isEmpty())
    }
}
