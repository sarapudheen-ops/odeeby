package com.odeeby.core.obd

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DataPackTest {

    private val valid = """
        {
          "schemaVersion": "1.0",
          "id": "toyota-generic",
          "version": "1.0.0",
          "displayName": "Toyota generic",
          "brand": "Toyota",
          "provenance": {
            "source": "OBDex",
            "license": "CC0-1.0",
            "date": "2026-01-01",
            "verification": "source-documented"
          },
          "pids": [
            {
              "id": "engine-rpm",
              "mode": "01",
              "pid": "0C",
              "name": "Engine RPM",
              "unit": "rpm",
              "bytes": 2,
              "formula": "((A*256)+B)/4",
              "provenance": {
                "source": "OBDex",
                "license": "CC0-1.0",
                "date": "2026-01-01",
                "verification": "source-documented"
              }
            }
          ],
          "dtcs": [
            {
              "code": "P0301",
              "description": "Cylinder 1 misfire detected",
              "provenance": {
                "source": "OBDex",
                "license": "CC0-1.0",
                "date": "2026-01-01",
                "verification": "source-documented"
              }
            }
          ],
          "modules": [
            {
              "id": "ecm",
              "name": "Engine control module",
              "address": "7E0",
              "bus": "HS-CAN",
              "protocol": "stn-33",
              "provenance": {
                "source": "owner",
                "license": "private",
                "date": "2026-01-01",
                "verification": "unverified"
              }
            }
          ]
        }
    """.trimIndent()

    @Test
    fun `valid pack imports`() {
        val result = DataPackValidator.validate(valid)
        assertTrue(result is ImportResult.Success)
        val pack = (result as ImportResult.Success).pack
        assertEquals("toyota-generic", pack.id)
        assertEquals(1, pack.pids.size)
        assertEquals("P0301", pack.dtcs.single().code)
        assertEquals("7E0", pack.modules.single().address)
    }

    @Test
    fun `any error rejects the whole file`() {
        val invalid = valid.replace("\"bytes\": 2", "\"bytes\": 99")
        val result = DataPackValidator.validate(invalid)
        assertTrue(result is ImportResult.Rejected)
        val errors = (result as ImportResult.Rejected).errors
        assertTrue(errors.any { it.path == "$.pids[0].bytes" })
    }

    @Test
    fun `unknown property rejected with path`() {
        val invalid = valid.replace("\"unit\": \"rpm\",", "\"unit\": \"rpm\", \"bogus\": 1,")
        val result = DataPackValidator.validate(invalid)
        assertTrue(result is ImportResult.Rejected)
        assertTrue((result as ImportResult.Rejected).errors.any { it.path == "$.pids[0].bogus" })
    }

    @Test
    fun `missing provenance rejected`() {
        val withoutProvenance = """
            {
              "schemaVersion": "1.0",
              "id": "toyota-generic",
              "version": "1.0.0",
              "pids": [],
              "dtcs": []
            }
        """.trimIndent()
        val result = DataPackValidator.validate(withoutProvenance)
        assertTrue(result is ImportResult.Rejected)
        val errors = (result as ImportResult.Rejected).errors
        assertTrue(errors.any { it.path == "$.provenance" })
    }

    @Test
    fun `invalid verification rejected`() {
        val invalid = valid.replace("source-documented", "trust-me")
        val result = DataPackValidator.validate(invalid)
        assertTrue(result is ImportResult.Rejected)
        assertTrue((result as ImportResult.Rejected).errors.any { it.path.endsWith("verification") })
    }

    @Test
    fun `invalid DTC code rejected with path`() {
        val invalid = valid.replace("P0301", "X123")
        val result = DataPackValidator.validate(invalid)
        assertTrue(result is ImportResult.Rejected)
        assertTrue((result as ImportResult.Rejected).errors.any { it.path == "$.dtcs[0].code" })
    }

    @Test
    fun `invalid JSON rejected`() {
        val result = DataPackValidator.validate("{ not json")
        assertTrue(result is ImportResult.Rejected)
        assertTrue((result as ImportResult.Rejected).errors.single().path == "$")
    }

    @Test
    fun `unknown top-level property rejected`() {
        val withExtra = valid.replaceFirst("\"version\"", "\"extra\": true,\n  \"version\"")
        val result = DataPackValidator.validate(withExtra)
        assertTrue(result is ImportResult.Rejected)
        assertTrue((result as ImportResult.Rejected).errors.any { it.path == "$.extra" })
    }

    @Test
    fun `module address must be hex`() {
        val invalid = valid.replace("\"address\": \"7E0\"", "\"address\": \"xyz\"")
        val result = DataPackValidator.validate(invalid)
        assertTrue(result is ImportResult.Rejected)
        assertTrue((result as ImportResult.Rejected).errors.any { it.path == "$.modules[0].address" })
    }

    @Test
    fun `errors include JSON path for every failure`() {
        val invalid = """
            {
              "schemaVersion": "2.0",
              "id": "BAD ID",
              "version": "one",
              "provenance": {"source": "", "license": "", "date": "today", "verification": "nope"},
              "pids": [{"id": "x", "mode": "99", "pid": "GG", "name": "", "bytes": 0, "formula": "", "provenance": {}}],
              "dtcs": "not-an-array"
            }
        """.trimIndent()
        val result = DataPackValidator.validate(invalid)
        assertTrue(result is ImportResult.Rejected)
        val paths = (result as ImportResult.Rejected).errors.map { it.path }
        assertTrue(paths.any { it == "$.schemaVersion" })
        assertTrue(paths.any { it == "$.id" })
        assertTrue(paths.any { it == "$.version" })
        assertTrue(paths.any { it == "$.dtcs" })
        assertTrue(paths.any { it == "$.pids[0].mode" })
        assertTrue(paths.any { it == "$.pids[0].pid" })
        assertTrue(paths.any { it == "$.pids[0].bytes" })
    }
}

class SelfTestJsonTest {

    /** The report the self-test builds, with one capture of each shape. */
    private fun report() = SelfTestReport(
        adapter = "vLinker MC+",
        firmware = "2.2.92",
        batteryVoltage = "12.6V",
        startedAtMs = 1000,
        finishedAtMs = 2000,
        entries = listOf(
            SelfTestEntry(
                protocolId = "stn-51",
                displayName = "STN MS-CAN 11/125 (official)",
                preset = "51",
                source = "STN",
                selected = true,
                stprs = "51",
                atdp = "ISO 15765-4 CAN 11/500",
                atdpn = "6",
                probe = ProbeResult(
                    kind = "uds-read",
                    request = "22F190",
                    response = listOf("7E8 10 14 62 F1 90 57 56 57"),
                    answered = true,
                    timedOut = false,
                    elapsedMs = 42,
                ),
                elapsedMs = 120,
            ),
        ),
        rawLog = emptyList(),
        captures = listOf(
            CaptureEntry(
                request = "010C",
                state = mapOf("ATDP" to "ISO 15765-4 (CAN 11/500)", "ATDPN" to "A6"),
                lines = listOf("7E8 04 41 0C 1A F8"),
            ),
            CaptureEntry(
                request = "03",
                state = mapOf("ATDP" to "ISO 15765-4 (CAN 11/500)", "ATDPN" to "A6"),
                lines = listOf("7E8 06 43 02 01 43 01 96"),
            ),
        ),
    )

    @Test
    fun `the report carries every raw capture and the schema version`() {
        val root = Json.parseToJsonElement(report().toJson()).jsonObject
        assertEquals("1.1", root.getValue("schemaVersion").jsonPrimitive.content)
        val captures = root.getValue("captures").jsonArray
        assertEquals(2, captures.size)
        val first = captures[0].jsonObject
        assertEquals("010C", first.getValue("request").jsonPrimitive.content)
        assertEquals("A6", first.getValue("state").jsonObject.getValue("ATDPN").jsonPrimitive.content)
        assertEquals(listOf("7E8 04 41 0C 1A F8"), first.getValue("lines").jsonArray.map { it.jsonPrimitive.content })
        // The old flat shape must be gone: it broke the schema.
        assertTrue(root.getValue("entries").jsonArray.single().jsonObject.containsKey("probe"))
    }

    @Test
    fun `the report matches the checked-in schema`() {
        val schema = Json.parseToJsonElement(
            SelfTestJsonTest::class.java.getResource("/self-test-report.schema.json")!!.readText(),
        ).jsonObject
        val root = Json.parseToJsonElement(report().toJson()).jsonObject

        // Root: every required key is present and nothing outside the schema.
        val required = schema.stringList("required")
        assertTrue("missing root keys: ${required - root.keys}", root.keys.containsAll(required))
        assertEquals(emptySet<String>(), root.keys - schema.properties().keys)

        // The whole document, not just the root, then each rule on its own so a
        // failure names the path that broke it.
        val violations = mutableListOf<String>()
        validate(schema, root, "$", violations)
        assertEquals("the report must validate against the schema: $violations", emptyList<String>(), violations)

        // Captures are the reason for schema 1.1: request, state and lines.
        val captureSchema = schema.properties().getValue("captures").jsonObject
            .getValue("items").jsonObject
        val captures = root.getValue("captures").jsonArray
        assertEquals(2, captures.size)
        for (capture in captures) {
            val keys = capture.jsonObject.keys
            assertTrue("capture is missing ${captureSchema.stringList("required")}", keys.containsAll(captureSchema.stringList("required")))
            assertEquals(emptySet<String>(), keys - captureSchema.properties().keys)
        }

        // 1.0 did not allow captures at all; the version the code writes is the
        // one the schema documents.
        assertEquals("1.1", root.getValue("schemaVersion").jsonPrimitive.content)
        assertTrue(
            "the schema pins the version the code writes",
            schema.properties().getValue("schemaVersion").jsonObject.getValue("pattern").jsonPrimitive.content.contains("1\\.1"),
        )

        // additionalProperties: false is what makes an extra key an error, so
        // prove the schema still says so at both levels that carry data.
        assertFalse(schema.getValue("additionalProperties").jsonPrimitive.boolean)
        assertFalse(captureSchema.getValue("additionalProperties").jsonPrimitive.boolean)
    }

    /**
     * Required keys, allowed keys, shape and the closed-object rule, recursively.
     * Split into one small function per rule so a failure names the path.
     */
    private fun validate(schema: JsonObject, value: JsonElement, path: String, errors: MutableList<String>) {
        if (!typeMatches(schema, value, path, errors)) return
        when (value) {
            is JsonObject -> validateObject(schema, value, path, errors)
            is JsonArray -> validateArray(schema, value, path, errors)
            else -> Unit
        }
    }

    /** False when the value's JSON type is not one the schema allows. */
    private fun typeMatches(schema: JsonObject, value: JsonElement, path: String, errors: MutableList<String>): Boolean {
        val types = schema["type"]?.let { element ->
            if (element is JsonArray) element.map { it.jsonPrimitive.content } else listOf(element.jsonPrimitive.content)
        }.orEmpty()
        if (types.isEmpty()) return true
        val actual = jsonTypeName(value)
        if (actual in types) return true
        errors.add("$path is $actual, schema wants $types")
        return false
    }

    private fun jsonTypeName(value: JsonElement): String = when (value) {
        is JsonObject -> "object"
        is JsonArray -> "array"
        is JsonNull -> "null"
        is JsonPrimitive -> when {
            value.isString -> "string"
            value.booleanOrNull != null -> "boolean"
            else -> "integer"
        }
    }

    /** A free-form map (the adapter state) is validated against its value schema. */
    private fun validateObject(schema: JsonObject, value: JsonObject, path: String, errors: MutableList<String>) {
        val properties = schema.properties()
        schema["required"]?.jsonArray?.map { it.jsonPrimitive.content }?.forEach { key ->
            if (key !in value.keys) errors.add("$path.$key is required")
        }
        val extra = schema["additionalProperties"]
        validateExtraKeys(properties, extra, value, path, errors)
        for ((key, child) in value) {
            val childSchema = properties[key] ?: extra?.takeIf { it is JsonObject }
            childSchema?.let { validate(it.jsonObject, child, "$path.$key", errors) }
        }
    }

    private fun validateExtraKeys(
        properties: Map<String, JsonElement>,
        extra: JsonElement?,
        value: JsonObject,
        path: String,
        errors: MutableList<String>,
    ) {
        if (extra !is JsonPrimitive || extra.booleanOrNull != false) return
        (value.keys - properties.keys).forEach { errors.add("$path.$it is not in the schema") }
    }

    private fun validateArray(schema: JsonObject, value: JsonArray, path: String, errors: MutableList<String>) {
        val itemSchema = schema["items"]?.jsonObject ?: return
        value.forEachIndexed { index, child -> validate(itemSchema, child, "$path[$index]", errors) }
    }

    /** Empty for a free-form map such as `state`, which declares no properties. */
    private fun JsonObject.properties(): Map<String, JsonElement> =
        (this["properties"] as? JsonObject)?.entries.orEmpty().associate { it.key to it.value }

    private fun JsonObject.stringList(key: String): Set<String> =
        getValue(key).jsonArray.map { it.jsonPrimitive.content }.toSet()
}
