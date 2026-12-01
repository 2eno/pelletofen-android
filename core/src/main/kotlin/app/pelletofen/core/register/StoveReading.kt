package app.pelletofen.core.register

import java.math.BigDecimal
import java.time.Instant

/** State of one register in a reading. */
sealed interface RegisterValue {
    /** The register was not part of the buffer. */
    data object Missing : RegisterValue

    /** The module reported a read error (0x8000) or the value could not be decoded. */
    data object Unknown : RegisterValue

    data class Known(val value: BigDecimal, val raw: Long) : RegisterValue
}

/** A buffer read (offset → raw word) interpreted with the register map. */
class StoveReading(
    val map: RegisterMap,
    val raw: Map<Int, Long>,
    val timestamp: Instant,
) {
    fun registerValue(key: String): RegisterValue {
        val def = map[key] ?: return RegisterValue.Missing
        val rawWord = raw[def.offset] ?: return RegisterValue.Missing
        val value = ValueCodec.decode(def, rawWord) ?: return RegisterValue.Unknown
        return RegisterValue.Known(value, rawWord)
    }

    /** Display value or null (missing, read error, undecodable). */
    fun value(key: String): BigDecimal? = (registerValue(key) as? RegisterValue.Known)?.value

    /** Clear text from `enc_val` in [lang] (fallback ENG) or null if not described. */
    fun description(key: String, lang: String): String? {
        val def = map[key] ?: return null
        val v = value(key) ?: return null
        return def.describe(v, lang)
    }

    /**
     * A register is active if its enable register (`…_enable`, type ENABLE) has a value in
     * `enable_val` (or 1 without `enable_val`). Registers without enable register are active.
     * An unreadable enable register counts as inactive.
     */
    fun isEnabled(key: String): Boolean {
        val enable = map.enableRegisterFor(key) ?: return true
        if (!enable.isEnableRegister) return true
        return isEnableRegisterSatisfied(enable)
    }

    fun isEnableRegisterSatisfied(enable: RegisterDef): Boolean {
        val v = value(enable.key) ?: return false
        val allowed = enable.enableVal
        return if (allowed != null) allowed.any { it.compareTo(v) == 0 } else v.compareTo(BigDecimal.ONE) == 0
    }

    fun with(raw: Map<Int, Long>, timestamp: Instant) = StoveReading(map, raw, timestamp)
}
