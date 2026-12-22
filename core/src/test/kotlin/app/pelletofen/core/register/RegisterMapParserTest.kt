package app.pelletofen.core.register

import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Test

class RegisterMapParserTest {
    private fun obj(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun response(maps: String) = obj("""{"device_registers_map":{"registers_map":$maps}}""")

    @Test fun parsesRealMapSubset() {
        val text = javaClass.getResource("/maps/water_stove_subset.json")!!.readText()
        val registers = obj(text)["registers"].toString()
        val map = RegisterMapParser.parse(registers)
        assertTrue("alarms_get" in map)
        assertNotNull(map["alarms_enable"])
    }

    @Test fun selectRegistersWrongTypesThrowRegisterMapException() {
        listOf(
            """{"device_registers_map":"x"}""",
            """{"device_registers_map":{"registers_map":{}}}""",
            """{"device_registers_map":{"registers_map":["x"]}}""",
            """{"device_registers_map":{"registers_map":[1]}}""",
            """{"device_registers_map":{"registers_map":[null]}}""",
            """{"device_registers_map":{"registers_map":[{"id":"1","registers":"x"}]}}""",
            """{"device_registers_map":{"registers_map":[{"id":"1"}]}}""",
            """{"device_registers_map":{"registers_map":[]}}""",
            """{}""",
        ).forEach { text ->
            assertFailsWith<RegisterMapException>(text) { RegisterMapParser.selectRegisters(obj(text), "1") }
        }
    }

    @Test fun selectsSingleMapWhenIdUnknown() {
        val r = RegisterMapParser.selectRegisters(response("""[{"id":"5","registers":[]}]"""), "9")
        assertEquals(0, r.size)
    }

    @Test fun multipleMapsWithoutMatchFail() {
        assertFailsWith<RegisterMapException> {
            RegisterMapParser.selectRegisters(response("""[{"id":"5","registers":[]},{"id":"6","registers":[]}]"""), "9")
        }
    }

    @Test fun parseStringWrongTypesThrowRegisterMapException() {
        listOf("{}", "\"x\"", "42", "null", "[", "not json", "").forEach { text ->
            assertFailsWith<RegisterMapException>(text) { RegisterMapParser.parse(text) }
        }
    }

    @Test fun emptyOrUnusableListsFail() {
        assertFailsWith<RegisterMapException> { RegisterMapParser.parse("[]") }
        assertFailsWith<RegisterMapException> { RegisterMapParser.parse("""[1,"x",null,{"reg_key":"a"},{"offset":3}]""") }
    }

    @Test fun partialResultSkipsBrokenEntries() {
        val map = RegisterMapParser.parse(
            """[1,{"reg_key":"ok_get","offset":"7","enc_val":"bad","enable_val":[{"value":"x"},3],"readonly":"maybe"},{"offset":1}]""",
        )
        val def = assertNotNull(map["ok_get"])
        assertEquals(7, def.offset)
        assertNull(def.readonly)
        assertTrue(def.encVal.isEmpty())
    }

    @Test fun fractionalOrOverflowingOffsetAndMaskMakeRegisterUnusable() {
        listOf(
            """{"reg_key":"x_set","offset":10.5,"set_min":1,"set_max":5}""",
            """{"reg_key":"x_set","offset":4294967306,"set_min":1,"set_max":5}""",
            """{"reg_key":"x_set","offset":10,"mask":255.9,"set_min":1,"set_max":5}""",
            """{"reg_key":"x_set","offset":10,"mask":18446744073709551871,"set_min":1,"set_max":5}""",
        ).forEach { assertNull(RegisterMapParser.parseRegister(obj(it)), it) }
    }

    @Test fun malformedLimitsKeepRegisterReadableButNotWritable() {
        listOf(
            """{"reg_key":"x_set","offset":10,"set_min":"abc","set_max":5}""",
            """{"reg_key":"x_set","offset":10,"set_min":1,"set_max":"1e999999999999"}""",
            """{"reg_key":"x_set","offset":10,"set_min":1,"set_max":5,"step":"x"}""",
            """{"reg_key":"x_set","offset":10,"set_min":1,"set_max":5,"step":""}""",
            """{"reg_key":"x_set","offset":10,"set_min":1,"set_max":5,"step":0}""",
            """{"reg_key":"x_set","offset":10,"set_min":1,"set_max":5,"step":-1}""",
            """{"reg_key":"temp_x","offset":10,"set_min":"-","set_max":5,"step":0}""",
        ).forEach {
            val def = assertNotNull(RegisterMapParser.parseRegister(obj(it)), it)
            assertEquals(10, def.offset, it)
            assertTrue(def.readonly == true && !def.isWritable, it)
            assertNull(def.setMin, it)
            assertNull(def.setMax, it)
            assertNull(def.step, it)
        }
    }

    @Test fun integralDecimalOffsetAndFractionalLimitsStillParse() {
        val def = assertNotNull(
            RegisterMapParser.parseRegister(
                obj("""{"reg_key":"x_set","offset":"10.0","mask":255,"set_min":0.5,"set_max":5.5,"step":0.5}"""),
            ),
        )
        assertEquals(10, def.offset)
        assertEquals(255L, def.mask)
    }

    @Test fun skippedRegisterIsNotInMap() {
        val map = RegisterMapParser.parse(
            """[{"reg_key":"ok_set","offset":1,"set_min":1,"set_max":5},
               {"reg_key":"bad_set","offset":2.5,"set_min":1,"set_max":5}]""",
        )
        assertNull(map["bad_set"])
        assertNotNull(map["ok_set"])
    }
}
