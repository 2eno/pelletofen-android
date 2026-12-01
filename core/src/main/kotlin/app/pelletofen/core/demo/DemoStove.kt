package app.pelletofen.core.demo

import app.pelletofen.core.formula.Formula
import app.pelletofen.core.register.RegisterDef
import app.pelletofen.core.register.RegisterMap
import app.pelletofen.core.register.RegisterMapParser
import app.pelletofen.core.register.ValueCodec
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/**
 * A simulated water stove for the demo mode and UI tests. The state lives in a raw register
 * buffer exactly like a real stove, so the whole read/convert/write path is exercised.
 * Time is passed in, which keeps the simulation deterministic in tests.
 */
class DemoStove(
    start: Instant,
    private val zone: ZoneId = ZoneId.systemDefault(),
    initialWater: Double = 38.0,
) {
    val map: RegisterMap = loadMap()
    private val raw = HashMap<Int, Long>()
    private var lastUpdate: Instant = start
    private var phaseStarted: Instant = start
    private var status = OFF
    private var water = initialWater
    private var room = 19.5
    private var flue = 25.0
    private var clockOffset: Duration = Duration.ZERO
    private var workingSeconds = 1_234L * 3600

    var alarmCode = 0
        private set

    /** Remaining simulated pellet reserve flag. */
    var pelletReserve = false

    init {
        set("temp_water_set", 65)
        set("temp_water_puffer_set", 60)
        set("temp_air_set", 21)
        set("power_set", 3)
        set("hydro_system_type_get", 1)
        set("ore_service_get", 412)
        set("chrono_general_enable_set", 0)
        set("chrono_week_enable_set", 0)
        set("chrono_p1_start_set", 36)
        set("chrono_p1_stop_set", 54)
        set("chrono_p2_start_set", 102)
        set("chrono_p2_stop_set", 132)
        listOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday").forEach {
            set("chrono_p1_day_${it}_set", 1)
            set("chrono_p2_day_${it}_set", 1)
        }
        set("coclea_load_set", 0)
        set("probe_correct_set", 0)
        set("cicalino_set", 1)
        set("temp_pump_start_set", 55)
        set("eco_stop_set", 0)
        set("standby_set", 0)
        writeOutputs(start)
    }

    val statusCode: Int get() = status

    /** Advances the simulation and returns the buffer. */
    fun read(now: Instant): Map<Int, Long> {
        advance(now)
        return HashMap(raw)
    }

    /** Applies a write request (parallel lists like the cloud). */
    fun write(now: Instant, offsets: List<Int>, masks: List<Long>, values: List<Long>) {
        advance(now)
        val statusManaged = map["status_managed_get"]!!.offset
        offsets.indices.forEach { i ->
            val offset = offsets[i]
            val value = values[i]
            if (offset == statusManaged) {
                when (value) {
                    85L -> turnOn(now)
                    170L -> turnOff(now)
                }
                raw[offset] = value
            } else {
                val mask = masks[i]
                raw[offset] = (raw[offset] ?: 0L) and mask.inv() and 0xFFFF or (value and mask)
            }
        }
        applyClockWrite(now)
        writeOutputs(now)
    }

    fun triggerAlarm(now: Instant, code: Int) {
        advance(now)
        alarmCode = code
        enter(ALARM, now)
        writeOutputs(now)
    }

    fun resetAlarm(now: Instant) {
        advance(now)
        alarmCode = 0
        enter(OFF, now)
        writeOutputs(now)
    }

    private fun turnOn(now: Instant) {
        if (status == OFF) enter(CHECK_UP, now)
    }

    private fun turnOff(now: Instant) {
        if (status in listOf(CHECK_UP, LOAD_PELLET, FLAME_LIGHT, WORK, CLEANING, ECO_STOP)) enter(FINAL_CLEANING, now)
    }

    private fun enter(newStatus: Int, now: Instant) {
        status = newStatus
        phaseStarted = now
    }

    private fun advance(now: Instant) {
        if (!now.isAfter(lastUpdate)) return
        var t = lastUpdate
        while (t.isBefore(now)) {
            val next = minOf(t.plusSeconds(STEP_SECONDS), now)
            step(next, Duration.between(t, next).toMillis() / 1000.0)
            t = next
        }
        lastUpdate = now
        writeOutputs(now)
    }

    private fun step(now: Instant, dt: Double) {
        val inPhase = Duration.between(phaseStarted, now).seconds
        val setpoint = value("temp_water_set") ?: 65.0
        val power = value("power_set") ?: 3.0
        when (status) {
            CHECK_UP -> if (inPhase >= 10) enter(LOAD_PELLET, now)
            LOAD_PELLET -> if (inPhase >= 15) enter(FLAME_LIGHT, now)
            FLAME_LIGHT -> if (inPhase >= 20) enter(WORK, now)
            WORK -> if (water >= setpoint + 2) {
                enter(ECO_STOP, now)
            } else if (inPhase >= 600) {
                enter(CLEANING, now)
            }
            CLEANING -> if (inPhase >= 20) enter(WORK, now)
            ECO_STOP -> if (water <= setpoint - 5) enter(CHECK_UP, now)
            FINAL_CLEANING -> if (inPhase >= 30) enter(OFF, now)
        }
        val burning = status in listOf(FLAME_LIGHT, WORK, CLEANING)
        val flueTarget = when {
            status == FLAME_LIGHT -> 80.0
            burning -> 70.0 + power * 22
            status == FINAL_CLEANING -> 60.0
            else -> 22.0
        }
        flue += (flueTarget - flue) * (dt / 40.0).coerceAtMost(1.0)
        if (burning) {
            water += dt * (0.004 + power * 0.003)
            if (status == WORK) workingSeconds += dt.toLong()
        } else {
            water += (20.0 - water) * (dt / 3600.0).coerceAtMost(1.0)
        }
        room += ((if (burning) 22.5 else 18.0) - room) * (dt / 1800.0).coerceAtMost(1.0)
    }

    private fun applyClockWrite(now: Instant) {
        val hour = value("clock_hour_set")?.toInt() ?: return
        val minute = value("clock_minute_set")?.toInt() ?: return
        val day = value("calendar_day_set")?.toInt() ?: return
        val month = value("calendar_month_set")?.toInt() ?: return
        val year = value("calendar_year_set")?.toInt() ?: return
        val written = runCatching { LocalDateTime.of(year, month, day, hour, minute) }.getOrNull() ?: return
        val shown = stoveTime(now).withSecond(0).withNano(0)
        if (written != shown) clockOffset = clockOffset.plus(Duration.between(shown, written))
    }

    private fun stoveTime(now: Instant): LocalDateTime = LocalDateTime.ofInstant(now.plus(clockOffset), zone)

    private fun writeOutputs(now: Instant) {
        set("status_get", status)
        set("alarms_get", alarmCode)
        val power = value("power_set") ?: 3.0
        set(
            "real_power_get",
            when (status) {
                WORK, CLEANING -> power.toInt()
                CHECK_UP, LOAD_PELLET, FLAME_LIGHT -> 1
                else -> 0
            },
        )
        set("temp_water_get", water.toInt())
        set("temp_water_puffer_get", water - 4)
        set("temp_air_get", room)
        set("temp_gas_flue_get", flue.toInt())
        set("ris_pellet_ris_get", if (pelletReserve) 1 else 0)
        set("giri_estrattore_get", if (status == OFF || status == ALARM) 0 else (900 + power * 150).toInt())
        set("pascal_get", if (status == OFF || status == ALARM) 0 else 60 + power.toInt() * 8)
        set("ore_lavoro_tot_get", (workingSeconds / 3600).toInt())
        val clock = stoveTime(now)
        set("clock_hour_set", clock.hour)
        set("clock_minute_set", clock.minute)
        set("calendar_day_set", clock.dayOfMonth)
        set("calendar_month_set", clock.monthValue)
        set("calendar_year_set", clock.year)
        set("calendar_day_week_set", clock.dayOfWeek.value)
    }

    private fun value(key: String): Double? {
        val def = map[key] ?: return null
        val word = raw[def.offset] ?: return null
        return ValueCodec.decode(def, word)?.toDouble()
    }

    /** Simulation only: stores a display value without range checks (the stove's own outputs). */
    private fun set(key: String, value: Number) {
        val def: RegisterDef = map[key] ?: return
        var word = Formula.evaluateToLong(def.formulaInverse, BigDecimal(value.toString()))
        if (def.isHex) word = word.toString().toLong(16)
        val previous = raw[def.offset] ?: 0L
        raw[def.offset] = (previous and def.mask.inv() and 0xFFFF) or (word and def.mask)
    }

    companion object {
        const val OFF = 0
        const val CHECK_UP = 1
        const val LOAD_PELLET = 2
        const val FLAME_LIGHT = 3
        const val WORK = 4
        const val CLEANING = 5
        const val FINAL_CLEANING = 6
        const val ECO_STOP = 7
        const val ALARM = 8
        private const val STEP_SECONDS = 5L
        private const val RESOURCE = "/app/pelletofen/core/demo/demo_register_map.json"

        val registersJson: String by lazy {
            val text = DemoStove::class.java.getResourceAsStream(RESOURCE)!!.bufferedReader().use { it.readText() }
            Json.parseToJsonElement(text).jsonObject["registers"]!!.jsonArray.toString()
        }

        fun loadMap(): RegisterMap = RegisterMapParser.parse(registersJson)
    }
}
