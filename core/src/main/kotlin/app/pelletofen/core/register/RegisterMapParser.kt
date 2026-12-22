package app.pelletofen.core.register

import java.math.BigDecimal
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

class RegisterMapException(message: String) : Exception(message)

/** Parses the `registers` arrays of the cloud register map (unknown fields are ignored). */
object RegisterMapParser {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Selects the map with `id == idRegistersMap` from a `deviceGetRegistersMap` response and
     * returns its `registers` array. If the id is missing and there is only one map, that one is used.
     */
    fun selectRegisters(response: JsonObject, idRegistersMap: String?): JsonArray {
        val maps = (response["device_registers_map"] as? JsonObject)?.get("registers_map") as? JsonArray
            ?: throw RegisterMapException("response contains no registers_map")
        val objects = maps.map { it as? JsonObject ?: throw RegisterMapException("registers_map entry is not an object") }
        val selected = objects.firstOrNull { it["id"].asText() == idRegistersMap }
            ?: objects.singleOrNull()
            ?: throw RegisterMapException("register map $idRegistersMap missing from the response")
        return selected["registers"] as? JsonArray ?: throw RegisterMapException("register map has no registers")
    }

    fun parse(registers: JsonArray): RegisterMap {
        val defs = registers.mapNotNull { (it as? JsonObject)?.let(::parseRegister) }
        if (defs.isEmpty()) throw RegisterMapException("register map is empty")
        return RegisterMap(defs)
    }

    fun parse(registersJson: String): RegisterMap {
        val element = try {
            json.parseToJsonElement(registersJson)
        } catch (e: SerializationException) {
            throw RegisterMapException("register map is not valid JSON: ${e.message}")
        }
        return parse(element as? JsonArray ?: throw RegisterMapException("register map is not an array"))
    }

    fun parseRegister(o: JsonObject): RegisterDef? {
        val key = o["reg_key"].asText()?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        // A present but unusable number makes the register unusable; never truncate or guess.
        val offset = o["offset"].asDecimal()?.toIntOrNull() ?: return null
        val mask = if (o.has("mask")) o["mask"].asDecimal()?.toLongOrNull() ?: return null else 0xFFFF
        // Bad write limits only matter for writing: keep the register readable, but mark it read-only
        // (and drop the limits) so CommandPlanner refuses it.
        val setMin = o.optionalDecimal("set_min")
        val setMax = o.optionalDecimal("set_max")
        val step = o.optionalDecimal("step")
        val badLimits = setMin == null ||
            setMax == null ||
            step == null ||
            (step.value != null && step.value.signum() <= 0)
        return RegisterDef(
            key = key,
            offset = offset,
            mask = mask,
            formula = o["formula"].asText()?.takeIf { it.isNotBlank() } ?: "#",
            formulaInverse = o["formula_inverse"].asText()?.takeIf { it.isNotBlank() } ?: "#",
            type = o["reg_type"].asText()?.uppercase(),
            name = (o["reg_name_app"].asText() ?: o["reg_name"].asText())?.takeIf { it.isNotBlank() },
            group = o["reg_key_group"].asText(),
            setMin = if (badLimits) null else setMin?.value,
            setMax = if (badLimits) null else setMax?.value,
            step = if (badLimits) null else step?.value,
            formatString = o["format_string"].asText(),
            isHex = o["is_hex"].asBool() ?: false,
            encVal = (o["enc_val"] as? JsonArray).orEmpty().mapNotNull { e ->
                val obj = e as? JsonObject ?: return@mapNotNull null
                val lang = obj["lang"].asText() ?: return@mapNotNull null
                val value = obj["value"].asDecimal() ?: return@mapNotNull null
                EncodedValue(lang.uppercase(), value, obj["description"].asText() ?: value.toPlainString())
            },
            enableVal = (o["enable_val"] as? JsonArray)?.mapNotNull { e ->
                when (e) {
                    is JsonObject -> e["value"].asDecimal()
                    else -> e.asDecimal()
                }
            },
            eepromFlag = o["eeprom"].asBool(),
            readonly = if (badLimits) true else o["readonly"].asBool(),
            isTemperatureFlag = o["is_temperature"].asBool(),
        )
    }

    private fun JsonElement?.asText(): String? = when (this) {
        null, JsonNull -> null
        is JsonPrimitive -> contentOrNull
        else -> null
    }

    private class Optional(val value: BigDecimal?)

    private fun JsonObject.has(key: String): Boolean = this[key].asText() != null

    /** Absent (or null) → Optional(null); present but not a number → null (register unusable). */
    private fun JsonObject.optionalDecimal(key: String): Optional? = if (has(key)) this[key].asDecimal()?.let(::Optional) else Optional(null)

    private fun BigDecimal.toIntOrNull(): Int? = try {
        intValueExact()
    } catch (e: ArithmeticException) {
        null
    }

    private fun BigDecimal.toLongOrNull(): Long? = try {
        longValueExact()
    } catch (e: ArithmeticException) {
        null
    }

    private fun JsonElement?.asDecimal(): BigDecimal? {
        val text = asText()?.trim() ?: return null
        return text.toBigDecimalOrNull()
    }

    private fun JsonElement?.asBool(): Boolean? = when (this) {
        is JsonPrimitive -> booleanOrNull ?: contentOrNull?.let {
            when (it.trim().lowercase()) {
                "1", "true", "yes" -> true
                "0", "false", "no" -> false
                else -> null
            }
        }
        else -> null
    }
}
