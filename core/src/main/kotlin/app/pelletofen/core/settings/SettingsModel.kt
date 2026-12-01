package app.pelletofen.core.settings

import app.pelletofen.core.formula.toPlainNumber
import app.pelletofen.core.register.RegisterDef
import app.pelletofen.core.register.RegisterMap
import app.pelletofen.core.register.RegisterValue
import app.pelletofen.core.register.StoveReading
import app.pelletofen.core.safety.Protection
import app.pelletofen.core.safety.RegisterGroups
import app.pelletofen.core.safety.RegisterProtection
import app.pelletofen.core.stove.StoveKeys
import app.pelletofen.core.stove.ValueOption
import java.math.BigDecimal

/** How a register is edited on the generic settings pages. */
sealed interface Control {
    data object ReadOnly : Control

    data class Toggle(val off: BigDecimal, val on: BigDecimal) : Control

    data class Choice(val options: List<ValueOption>) : Control

    data class Number(val min: BigDecimal, val max: BigDecimal, val step: BigDecimal) : Control
}

data class SettingItem(
    val def: RegisterDef,
    val value: RegisterValue,
    val protection: Protection,
    val control: Control,
) {
    val key: String get() = def.key

    val known: BigDecimal? get() = (value as? RegisterValue.Known)?.value

    /** Writable now: SAFE registers always, EXPERT registers only in expert mode. */
    fun editable(expertMode: Boolean): Boolean =
        control != Control.ReadOnly && known != null && (protection == Protection.SAFE || (protection == Protection.EXPERT && expertMode))
}

data class SettingGroup(val id: String, val items: List<SettingItem>)

/**
 * Builds the generic settings pages from the register map at runtime: every writable register
 * (`…_set`), grouped by prefix. Registers whose enable register is not satisfied are hidden.
 */
object SettingsModel {
    /** Registers with dedicated controls elsewhere (dashboard). */
    private val excluded = setOf(StoveKeys.STATUS_MANAGED)

    fun groups(reading: StoveReading, language: String): List<SettingGroup> {
        val items = reading.map.registers.values
            .filter { it.isWritable && it.key !in excluded }
            .filter { reading.isEnabled(it.key) }
            .map { item(it, reading, language) }
        val order = RegisterGroups.ORDER
        return items.groupBy { RegisterGroups.groupOf(it.key) }
            .map { (id, list) -> SettingGroup(id, list.sortedBy { it.key }) }
            .sortedWith(compareBy({ order.indexOf(it.id).let { i -> if (i < 0) Int.MAX_VALUE else i } }, { it.id }))
    }

    fun item(def: RegisterDef, reading: StoveReading, language: String): SettingItem {
        val protection = RegisterProtection.classify(def)
        return SettingItem(def, reading.registerValue(def.key), protection, control(def, protection, language))
    }

    fun control(def: RegisterDef, protection: Protection, language: String): Control {
        if (protection == Protection.READ_ONLY) return Control.ReadOnly
        val min = def.setMin ?: return Control.ReadOnly
        val max = def.setMax ?: return Control.ReadOnly
        val step = def.step ?: BigDecimal.ONE
        val names = def.options(language).filterKeys { it in min..max }
        val count = (max - min).divide(step, 0, java.math.RoundingMode.DOWN).toInt() + 1
        return when {
            min.compareTo(BigDecimal.ZERO) == 0 && max.compareTo(BigDecimal.ONE) == 0 && step.compareTo(BigDecimal.ONE) == 0 ->
                Control.Toggle(BigDecimal.ZERO, BigDecimal.ONE)
            names.isNotEmpty() && names.size == count -> Control.Choice(names.map { (v, t) -> ValueOption(v, t) })
            else -> Control.Number(min, max, step)
        }
    }
}

/** Text and JSON exports of the register map (to share the register list, see README). */
object RegisterExport {
    fun text(map: RegisterMap, reading: StoveReading?, language: String, header: List<String>): String = buildString {
        header.forEach { appendLine("# $it") }
        appendLine("# ${map.size} registers, languages: ${map.languages.joinToString(", ")}")
        appendLine()
        map.registers.values.sortedBy { it.key }.forEach { def ->
            append(def.key)
            append(" [offset ${def.offset}, ${def.type ?: "-"}, ")
            append("${def.setMin?.toPlainNumber() ?: "-"}..${def.setMax?.toPlainNumber() ?: "-"}")
            def.step?.let { append(", step ${it.toPlainNumber()}") }
            append(", mask 0x${def.mask.toString(16).uppercase()}")
            if (def.isEeprom) append(", eeprom")
            if (def.isHex) append(", hex")
            append(", ${RegisterProtection.classify(def).name.lowercase()}")
            append("]")
            if (reading != null) {
                when (val v = reading.registerValue(def.key)) {
                    is RegisterValue.Known -> {
                        append(" = ${v.value.toPlainNumber()} (raw ${v.raw})")
                        def.describe(v.value, language)?.let { append(" \"$it\"") }
                    }
                    RegisterValue.Unknown -> append(" = unknown")
                    RegisterValue.Missing -> append(" = -")
                }
                if (!reading.isEnabled(def.key)) append(" (disabled)")
            }
            def.name?.let { append(" | name: $it") }
            if (def.formula != "#" || def.formulaInverse != "#") append(" | formula: ${def.formula} / inverse: ${def.formulaInverse}")
            def.formatString?.takeIf { it != "{0}" }?.let { append(" | format: $it") }
            val options = def.options(language)
            if (options.isNotEmpty()) append(" | enc: " + options.entries.joinToString(", ") { "${it.key.toPlainNumber()}=${it.value}" })
            def.enableVal?.let { append(" | enable_val: " + it.joinToString(",") { v -> v.toPlainNumber() }) }
            appendLine()
        }
    }
}
