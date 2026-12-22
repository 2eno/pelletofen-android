package app.pelletofen.core.register

import app.pelletofen.core.formula.Formula
import app.pelletofen.core.formula.FormulaException
import app.pelletofen.core.formula.toPlainNumber
import java.math.BigDecimal

/** Why a value must not be written. */
sealed class WriteRejection(message: String) : Exception(message) {
    class OutOfRange(val key: String, val value: BigDecimal, val min: BigDecimal?, val max: BigDecimal?, val raw: Boolean) :
        WriteRejection(
            "${if (raw) "raw value" else "value"} ${value.toPlainNumber()} of $key outside " +
                "${min?.toPlainNumber() ?: "-∞"}..${max?.toPlainNumber() ?: "∞"}",
        )

    class NotWritable(val key: String) : WriteRejection("register $key is not writable")
    class UnknownRegister(val key: String) : WriteRejection("register $key does not exist")
    class InvalidFormula(val key: String, cause: FormulaException) : WriteRejection("formula of $key: ${cause.message}")
    class DoesNotFit(val key: String, val raw: Long) : WriteRejection("raw value $raw does not fit into $key")
    class NoLimits(val key: String) : WriteRejection("register $key has no limits in the register map")
}

/** Converts between raw register words and display values. */
object ValueCodec {
    /** The Wi-Fi module reports this raw value when it could not read a register. */
    const val READING_ERROR: Long = 0x8000

    /**
     * Display value of a raw word: `raw AND mask`, BCD decoding for `is_hex` registers, then the
     * formula. Returns null for read errors or values that cannot be decoded.
     */
    fun decode(def: RegisterDef, raw: Long): BigDecimal? {
        if (raw == READING_ERROR) return null
        var value = raw and def.mask
        if (def.isHex) value = hexDigitsAsDecimal(value) ?: return null
        return try {
            Formula.evaluate(def.formula, BigDecimal.valueOf(value))
        } catch (e: FormulaException) {
            null
        }
    }

    /**
     * Raw value to write for [value]. Never returns a value outside `set_min..set_max`:
     * the limits apply to the input value, or with [limitValueRaw] (clock registers) to the raw value.
     * Registers without limits cannot be written.
     */
    @Throws(WriteRejection::class)
    fun encode(def: RegisterDef, value: BigDecimal, limitValueRaw: Boolean = false): Long {
        if (def.setMin == null || def.setMax == null) throw WriteRejection.NoLimits(def.key)
        if (!limitValueRaw) checkRange(def, value, raw = false)
        val raw = try {
            Formula.evaluateToLong(def.formulaInverse, value)
        } catch (e: FormulaException) {
            throw WriteRejection.InvalidFormula(def.key, e)
        }
        if (limitValueRaw) checkRange(def, BigDecimal.valueOf(raw), raw = true)
        val word = if (def.isHex) {
            if (raw < 0) throw WriteRejection.DoesNotFit(def.key, raw)
            // 23 → 0x23: the decimal digits are written as hex digits (BCD).
            raw.toString().toLongOrNull(16) ?: throw WriteRejection.DoesNotFit(def.key, raw)
        } else {
            raw
        }
        if (word < 0 || word > 0xFFFF || (word and def.mask.inv() and 0xFFFF) != 0L) {
            throw WriteRejection.DoesNotFit(def.key, word)
        }
        return word
    }

    private fun checkRange(def: RegisterDef, value: BigDecimal, raw: Boolean) {
        val min = def.setMin
        val max = def.setMax
        if ((min != null && value < min) || (max != null && value > max)) {
            throw WriteRejection.OutOfRange(def.key, value, min, max, raw)
        }
    }

    /** 0x23 → 23; null if a digit is not 0-9. */
    fun hexDigitsAsDecimal(value: Long): Long? {
        val digits = value.toString(16)
        return if (digits.all { it in '0'..'9' }) digits.toLong() else null
    }
}
