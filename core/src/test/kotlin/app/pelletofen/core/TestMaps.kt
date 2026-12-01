package app.pelletofen.core

import app.pelletofen.core.register.RegisterMap
import app.pelletofen.core.register.RegisterMapParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

object TestMaps {
    fun responseText(): String = TestMaps::class.java.getResourceAsStream("/registers_response.json")!!.bufferedReader().use { it.readText() }

    fun sample(): RegisterMap {
        val response = Json.parseToJsonElement(responseText()).jsonObject
        return RegisterMapParser.parse(RegisterMapParser.selectRegisters(response, "99"))
    }
}
