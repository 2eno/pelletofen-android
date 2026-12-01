package app.pelletofen.core.register

import java.math.BigDecimal

/** A clear-text value of a register in one language (`enc_val` entry). */
data class EncodedValue(
    val lang: String,
    val value: BigDecimal,
    val description: String,
)

/**
 * One register of the cloud register map. Keys are normalized to lower case.
 * The register map is the only source of truth for offsets, masks, formulas and limits.
 */
data class RegisterDef(
    val key: String,
    val offset: Int,
    val mask: Long = 0xFFFF,
    val formula: String = "#",
    val formulaInverse: String = "#",
    val type: String? = null,
    val name: String? = null,
    val group: String? = null,
    val setMin: BigDecimal? = null,
    val setMax: BigDecimal? = null,
    val step: BigDecimal? = null,
    val formatString: String? = null,
    val isHex: Boolean = false,
    val encVal: List<EncodedValue> = emptyList(),
    val enableVal: List<BigDecimal>? = null,
    val eepromFlag: Boolean? = null,
    val readonly: Boolean? = null,
    val isTemperatureFlag: Boolean? = null,
) {
    /** Registers with an offset from 0x8000 live in the EEPROM of the controller (wear!). */
    val isEeprom: Boolean get() = eepromFlag ?: (offset >= EEPROM_OFFSET_THRESHOLD)

    val isEnableRegister: Boolean get() = type.equals("ENABLE", ignoreCase = true)

    /** Writable registers end with `_set` (the on/off register is handled separately). */
    val isWritable: Boolean get() = key.endsWith("_set") && readonly != true && !isEnableRegister

    val unit: String?
        get() = formatString
            ?.replace(PLACEHOLDER, "")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    val isTemperature: Boolean
        get() = isTemperatureFlag ?: (unit?.contains("°") == true || key.startsWith("temp_"))

    val languages: Set<String> get() = encVal.mapTo(sortedSetOf()) { it.lang }

    /** Clear-text options for [lang], falling back to ENG (value → text). */
    fun options(lang: String): Map<BigDecimal, String> {
        if (encVal.isEmpty()) return emptyMap()
        val wanted = lang.uppercase()
        val chosen = when {
            encVal.any { it.lang.equals(wanted, ignoreCase = true) } -> wanted
            encVal.any { it.lang.equals(FALLBACK_LANGUAGE, ignoreCase = true) } -> FALLBACK_LANGUAGE
            else -> encVal.first().lang.uppercase()
        }
        val result = LinkedHashMap<BigDecimal, String>()
        encVal.filter { it.lang.equals(chosen, ignoreCase = true) }
            .sortedBy { it.value }
            .forEach { result.putIfAbsent(it.value.stripTrailingZeros(), it.description) }
        return result
    }

    /** Clear text for [value] in [lang] (fallback ENG), or null. */
    fun describe(value: BigDecimal, lang: String): String? = options(lang)[value.stripTrailingZeros()]

    /** Numeric value for a clear text (e.g. "ON"), searched in [lang], ENG and all languages. */
    fun valueForText(text: String, lang: String = FALLBACK_LANGUAGE): BigDecimal? {
        val needle = text.trim()
        listOf(lang.uppercase(), FALLBACK_LANGUAGE).forEach { l ->
            encVal.firstOrNull { it.lang.equals(l, ignoreCase = true) && it.description.trim().equals(needle, ignoreCase = true) }
                ?.let { return it.value }
        }
        return encVal.firstOrNull { it.description.trim().equals(needle, ignoreCase = true) }?.value
    }

    companion object {
        const val EEPROM_OFFSET_THRESHOLD = 0x8000
        const val FALLBACK_LANGUAGE = "ENG"

        /**
         * Placeholders such as `{0}` in `format_string`. Braces are escaped everywhere: Android's ICU
         * regex engine rejects an unescaped `}` that the JVM accepts (see RegexPortabilityTest).
         */
        private val PLACEHOLDER = Regex("\\{[^\\}]*\\}")
    }
}
