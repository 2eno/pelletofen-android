package app.pelletofen.core.register

import java.math.BigDecimal
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import org.junit.Test

class ValueCodecTest {
    private fun def(
        key: String = "temp_water_set",
        mask: Long = 0xFFFF,
        formula: String = "#",
        inverse: String = "#",
        min: Int? = 0,
        max: Int? = 255,
        hex: Boolean = false,
    ) = RegisterDef(
        key = key,
        offset = 32896,
        mask = mask,
        formula = formula,
        formulaInverse = inverse,
        setMin = min?.let(::BigDecimal),
        setMax = max?.let(::BigDecimal),
        isHex = hex,
    )

    private fun dec(v: String) = BigDecimal(v)

    @Test fun decodeAppliesMaskBeforeFormula() {
        val d = def(mask = 0x00FF, formula = "#/2")
        assertEquals(dec("20.5"), ValueCodec.decode(d, 0x1229))
    }

    @Test fun decodeModFormula() {
        val d = def(formula = "# Mod 16")
        assertEquals(0, BigDecimal(3).compareTo(ValueCodec.decode(d, 19)))
    }

    @Test fun decodeReadErrorIsUnknown() {
        assertNull(ValueCodec.decode(def(), 0x8000))
        // checked on the raw word, before mask and formula hide it
        assertNull(ValueCodec.decode(def(mask = 0x00FF), 0x8000))
    }

    @Test fun decodeSignedTemperature() {
        val d = def(formula = "IF(#>32767,(#-65536)/10,#/10)")
        assertEquals(0, dec("30").compareTo(ValueCodec.decode(d, 300)))
        assertEquals(0, dec("-2.5").compareTo(ValueCodec.decode(d, 65511)))
        assertEquals(0, dec("21.7").compareTo(ValueCodec.decode(d, 217)))
    }

    @Test fun decodeHexIsBcd() {
        val hour = def(key = "clock_hour_set", hex = true)
        assertEquals(0, BigDecimal(23).compareTo(ValueCodec.decode(hour, 0x23)))
        val year = def(key = "calendar_year_set", formula = "#+2000", inverse = "#-2000", min = 15, max = 50, hex = true)
        assertEquals(0, BigDecimal(2026).compareTo(ValueCodec.decode(year, 0x26)))
        // 0x1A has a non-decimal digit: cannot be decoded
        assertNull(ValueCodec.decode(hour, 0x1A))
    }

    @Test fun encodeRoundTripWithFormula() {
        val d = def(key = "temp_air_set", formula = "#/2", inverse = "#*2", min = 10, max = 30)
        val raw = ValueCodec.encode(d, dec("21.5"))
        assertEquals(43L, raw)
        assertEquals(0, dec("21.5").compareTo(ValueCodec.decode(d, raw)))
    }

    @Test fun encodeTruncatesTowardsZero() {
        val d = def(inverse = "#*10/3", min = 0, max = 100)
        assertEquals(33L, ValueCodec.encode(d, dec("10"))) // 33.33 → 33
        val signed = def(inverse = "#*10/3", min = -100, max = 100, mask = 0xFFFF)
        assertFailsWith<WriteRejection.DoesNotFit> { ValueCodec.encode(signed, dec("-10")) } // -33 is not a 16 bit word
    }

    @Test fun encodeSignedTwoComplement() {
        val d = def(formula = "IF(#>32767,(#-65536)/10,#/10)", inverse = "IF(#<0,#*10+65536,#*10)", min = -20, max = 50)
        val raw = ValueCodec.encode(d, dec("-2.5"))
        assertEquals(65511L, raw)
        assertEquals(0, dec("-2.5").compareTo(ValueCodec.decode(d, raw)))
    }

    @Test fun encodeHexWritesDecimalDigitsAsHex() {
        val hour = def(key = "clock_hour_set", hex = true, min = 0, max = 23)
        assertEquals(0x23L, ValueCodec.encode(hour, dec("23"), limitValueRaw = true))
        val year = def(key = "calendar_year_set", formula = "#+2000", inverse = "#-2000", min = 15, max = 50, hex = true)
        assertEquals(0x26L, ValueCodec.encode(year, dec("2026"), limitValueRaw = true))
    }

    @Test fun encodeHexTooLargeForBcdIsRejectedNotThrown() {
        val d = def(hex = true).copy(setMax = dec("1000000000000000000"))
        // 10^17 as decimal digits does not fit into a Long when read as hex digits
        assertFailsWith<WriteRejection.DoesNotFit> { ValueCodec.encode(d, dec("100000000000000000"), limitValueRaw = true) }
    }

    @Test fun decodeNonBcdHexDigitsIsUnknown() {
        assertNull(ValueCodec.decode(def(hex = true), 0x1A))
    }

    @Test fun rawLimitsForClockRegisters() {
        val year = def(key = "calendar_year_set", formula = "#+2000", inverse = "#-2000", min = 15, max = 50, hex = true)
        // 2026 is outside 15..50 as input value, but the raw value 26 is inside
        assertFailsWith<WriteRejection.OutOfRange> { ValueCodec.encode(year, dec("2026")) }
        assertFailsWith<WriteRejection.OutOfRange> { ValueCodec.encode(year, dec("2051"), limitValueRaw = true) }
        val minute = def(key = "clock_minute_set", hex = true, min = 1, max = 59)
        assertFailsWith<WriteRejection.OutOfRange> { ValueCodec.encode(minute, dec("0"), limitValueRaw = true) }
    }

    @Test fun neverEncodeOutsideLimits() {
        val d = def(min = 55, max = 80)
        assertFailsWith<WriteRejection.OutOfRange> { ValueCodec.encode(d, dec("54")) }
        assertFailsWith<WriteRejection.OutOfRange> { ValueCodec.encode(d, dec("80.5")) }
        assertEquals(55L, ValueCodec.encode(d, dec("55")))
        assertEquals(80L, ValueCodec.encode(d, dec("80")))
    }

    @Test fun registersWithoutLimitsAreNotWritable() {
        assertFailsWith<WriteRejection.NoLimits> { ValueCodec.encode(def(min = null, max = null), dec("1")) }
    }

    @Test fun valueMustFitIntoMask() {
        val d = def(mask = 0x00FF, min = 0, max = 1000)
        assertFailsWith<WriteRejection.DoesNotFit> { ValueCodec.encode(d, dec("300")) }
        val bit = def(mask = 16, formula = "#/16", inverse = "#*16", min = 0, max = 1)
        assertEquals(16L, ValueCodec.encode(bit, dec("1")))
    }

    @Test fun hexDigits() {
        assertEquals(23L, ValueCodec.hexDigitsAsDecimal(0x23))
        assertNull(ValueCodec.hexDigitsAsDecimal(0x2F))
    }
}
