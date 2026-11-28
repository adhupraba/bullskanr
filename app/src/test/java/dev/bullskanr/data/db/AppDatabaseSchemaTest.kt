package dev.bullskanr.data.db

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AppDatabaseSchemaTest {
    private fun schema(version: Int): JsonObject {
        val rel = "schemas/dev.bullskanr.data.db.AppDatabase/$version.json"
        val file = File(rel).takeIf { it.exists() } ?: File("app/$rel")
        assertTrue(file.exists(), "Schema file not found: $rel")
        return Json.parseToJsonElement(file.readText()).jsonObject["database"]!!.jsonObject
    }

    @Test fun `v6 keeps all v5 tables and adds index_signals_symbol_id`() {
        val v5 = schema(5)
        val v6 = schema(6)
        assertEquals(5, v5["version"]?.jsonPrimitive?.int)
        assertEquals(6, v6["version"]?.jsonPrimitive?.int)

        val v5Tables = v5["entities"]!!.jsonArray.map { it.jsonObject["tableName"]!!.jsonPrimitive.content }.toSet()
        val v6Entities = v6["entities"]!!.jsonArray.map { it.jsonObject }
        val v6Tables = v6Entities.map { it["tableName"]!!.jsonPrimitive.content }.toSet()
        assertTrue(v6Tables.containsAll(v5Tables), "Missing v5 tables in v6: ${v5Tables - v6Tables}")

        val signals = v6Entities.firstOrNull { it["tableName"]?.jsonPrimitive?.content == "signals" }
        assertNotNull(signals, "signals table missing in v6")
        val idx =
            signals["indices"]
                ?.jsonArray
                ?.map { it.jsonObject }
                ?.firstOrNull { it["name"]?.jsonPrimitive?.content == "index_signals_symbol_id" }
        assertNotNull(idx, "index_signals_symbol_id missing on signals table")
        val cols = idx["columnNames"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("symbol", "id"), cols)
    }

    @Test fun `v7 keeps all v6 tables and adds sectorUserChosen on stocks`() {
        val v6 = schema(6)
        val v7 = schema(7)
        assertEquals(6, v6["version"]?.jsonPrimitive?.int)
        assertEquals(7, v7["version"]?.jsonPrimitive?.int)

        val v6Tables = v6["entities"]!!.jsonArray.map { it.jsonObject["tableName"]!!.jsonPrimitive.content }.toSet()
        val v7Entities = v7["entities"]!!.jsonArray.map { it.jsonObject }
        val v7Tables = v7Entities.map { it["tableName"]!!.jsonPrimitive.content }.toSet()
        assertTrue(v7Tables.containsAll(v6Tables), "Missing v6 tables in v7: ${v6Tables - v7Tables}")

        val stocks = v7Entities.firstOrNull { it["tableName"]?.jsonPrimitive?.content == "stocks" }
        assertNotNull(stocks, "stocks table missing in v7")
        val sectorUserChosen =
            stocks["fields"]
                ?.jsonArray
                ?.map { it.jsonObject }
                ?.firstOrNull { it["columnName"]?.jsonPrimitive?.content == "sectorUserChosen" }
        assertNotNull(sectorUserChosen, "sectorUserChosen column missing on stocks table")
        assertEquals("0", sectorUserChosen["defaultValue"]?.jsonPrimitive?.content)
    }
}
