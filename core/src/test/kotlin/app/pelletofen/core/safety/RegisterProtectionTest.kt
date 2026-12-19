package app.pelletofen.core.safety

import app.pelletofen.core.register.RegisterDef
import java.math.BigDecimal
import kotlin.test.assertEquals
import org.junit.Test

class RegisterProtectionTest {
    private fun def(key: String, min: Int? = 1, max: Int? = 10, readonly: Boolean? = null, type: String? = null) = RegisterDef(
        key = key,
        offset = 100,
        setMin = min?.let { BigDecimal(it) },
        setMax = max?.let { BigDecimal(it) },
        readonly = readonly,
        type = type,
    )

    private fun classify(key: String) = RegisterProtection.classify(def(key))

    @Test fun onOffRegisterIsSafeEvenWithoutSetSuffixOrLimits() {
        assertEquals(Protection.SAFE, RegisterProtection.classify(def("status_managed_get", min = null, max = null)))
    }

    @Test fun powerClockAndTemperatureSetpointsAreSafe() {
        listOf(
            "power_set", "power_wood_set", "clock_hour_set", "clock_minute_set", "calendar_day_set",
            "calendar_month_set", "calendar_year_set", "calendar_day_week_set",
            "temp_air_set", "temp_air2_set", "temp_air3_set", "temp_air_palm_set", "temp_water_set",
            "temp_water_boiler_set", "temp_water_puffer_set", "temp_water_san_set", "temp_h2o_set",
            "temp_h2o_mandata_set", "temp_h2o_boiler_set", "temp_h2o_puffer_set",
        ).forEach { assertEquals(Protection.SAFE, classify(it), it) }
    }

    @Test fun unknownTemperatureVariantIsExpertOnly() {
        assertEquals(Protection.EXPERT, classify("temp_foo_set"))
        assertEquals(Protection.EXPERT, classify("temp_water_extra_set"))
    }

    @Test fun otherWritableRegistersAreExpertNeverSafe() {
        listOf("vent_front_set", "eco_delay_set", "pellet_load_set", "unknown_set").forEach {
            assertEquals(Protection.EXPERT, classify(it), it)
        }
    }

    @Test fun stoveTimerRegistersAreExpertOnly() {
        assertEquals(Protection.EXPERT, classify("chrono_start_set"))
        assertEquals(Protection.EXPERT, classify("chrono_mode_set"))
    }

    @Test fun getRegistersAreReadOnly() {
        assertEquals(Protection.READ_ONLY, classify("temp_water_get"))
        assertEquals(Protection.READ_ONLY, classify("alarms_get"))
        assertEquals(Protection.READ_ONLY, classify("status_get"))
    }

    @Test fun readonlyFlagMakesSetRegisterReadOnly() {
        assertEquals(Protection.READ_ONLY, RegisterProtection.classify(def("power_set", readonly = true)))
        assertEquals(Protection.SAFE, RegisterProtection.classify(def("power_set", readonly = false)))
    }

    @Test fun enableRegistersAreReadOnly() {
        assertEquals(Protection.READ_ONLY, RegisterProtection.classify(def("power_set", type = "ENABLE")))
        assertEquals(Protection.READ_ONLY, classify("status_managed_on_enable"))
        assertEquals(Protection.READ_ONLY, classify("status_managed_off_enable"))
    }

    @Test fun missingLimitsMakeRegisterReadOnly() {
        assertEquals(Protection.READ_ONLY, RegisterProtection.classify(def("power_set", min = null)))
        assertEquals(Protection.READ_ONLY, RegisterProtection.classify(def("power_set", max = null)))
        assertEquals(Protection.READ_ONLY, RegisterProtection.classify(def("vent_front_set", min = null, max = null)))
    }

    @Test fun keysAreMatchedExactlyNotByContains() {
        assertEquals(Protection.EXPERT, classify("xpower_set"))
        assertEquals(Protection.EXPERT, classify("power_set_extra_set"))
    }

    @Test fun clockRegisterDetection() {
        assertEquals(true, RegisterProtection.isClockRegister("clock_hour_set"))
        assertEquals(true, RegisterProtection.isClockRegister("calendar_day_week_set"))
        assertEquals(false, RegisterProtection.isClockRegister("power_set"))
    }

    @Test fun groupsByPrefix() {
        assertEquals(RegisterGroups.CLOCK, RegisterGroups.groupOf("calendar_year_set"))
        assertEquals("pellet", RegisterGroups.groupOf("ris_pellet_ris_get"))
        assertEquals("temp", RegisterGroups.groupOf("temp_water_set"))
        assertEquals(RegisterGroups.OTHER, RegisterGroups.groupOf("nounderscore"))
    }
}
