package com.odeeby.core.obd

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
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

    private fun withDuplicatedItem(key: String): String {
        val root = Json.parseToJsonElement(valid).jsonObject
        val item = root.getValue(key).jsonArray.single()
        return JsonObject(root.toMap() + (key to JsonArray(listOf(item, item)))).toString()
    }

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
    fun `duplicate definition identifiers are rejected`() {
        listOf("pids" to "id", "dtcs" to "code", "modules" to "id").forEach { (key, identifier) ->
            val result = DataPackValidator.validate(withDuplicatedItem(key))
            assertTrue("$key must be rejected", result is ImportResult.Rejected)
            val errors = (result as ImportResult.Rejected).errors
            assertTrue(errors.any { it.path == "$.$key[1].$identifier" && "Duplicates" in it.message })
        }
    }

    @Test
    fun `PID width must match its mode`() {
        val shortUdsPid = valid.replace("\"mode\": \"01\"", "\"mode\": \"22\"")
        val result = DataPackValidator.validate(shortUdsPid)
        assertTrue(result is ImportResult.Rejected)
        assertTrue((result as ImportResult.Rejected).errors.any { it.path == "$.pids[0].pid" })

        val longObdPid = valid.replace("\"pid\": \"0C\"", "\"pid\": \"F190\"")
        val obdResult = DataPackValidator.validate(longObdPid)
        assertTrue(obdResult is ImportResult.Rejected)
        assertTrue((obdResult as ImportResult.Rejected).errors.any { it.path == "$.pids[0].pid" })
    }

    @Test
    fun `inverted PID limits are rejected`() {
        val invalid = valid.replace(
            "\"formula\": \"((A*256)+B)/4\",",
            "\"formula\": \"((A*256)+B)/4\", \"minValue\": 100, \"maxValue\": 50,",
        )
        val result = DataPackValidator.validate(invalid)
        assertTrue(result is ImportResult.Rejected)
        assertTrue((result as ImportResult.Rejected).errors.any { it.path == "$.pids[0].minValue" })
    }

    @Test
    fun `formula accepts arithmetic but rejects executable or malformed text`() {
        listOf("A;DELETE", "Runtime.exec(A)", "((A+B)", "1234").forEach { formula ->
            val invalid = valid.replace("\"formula\": \"((A*256)+B)/4\"", "\"formula\": \"$formula\"")
            val result = DataPackValidator.validate(invalid)
            assertTrue("$formula must be rejected", result is ImportResult.Rejected)
            assertTrue((result as ImportResult.Rejected).errors.any { it.path == "$.pids[0].formula" })
        }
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
    fun `the report escapes every JSON control character`() {
        val adapter = (0..31).map { it.toChar() }.joinToString("") + "\"\\"
        val root = Json.parseToJsonElement(report().copy(adapter = adapter).toJson()).jsonObject
        assertEquals(adapter, root.getValue("adapter").jsonPrimitive.content)
    }

    @Test
    fun `the report matches the checked-in schema`() {
        val schema = Json.parseToJsonElement(SelfTestJsonTest::class.java.getResource("/self-test-report.schema.json")!!.readText())
            .jsonObject
        val root = Json.parseToJsonElement(report().toJson()).jsonObject

        // Required keys at the root.
        val required = schema.getValue("required").jsonArray.map { it.jsonPrimitive.content }
        assertTrue("missing root keys: ${required - root.keys}", root.keys.containsAll(required))

        // additionalProperties: false at the root, allowed only by the schema.
        val allowed = schema.getValue("properties").jsonObject.keys
        assertEquals(emptySet<String>(), root.keys - allowed)

        // Every capture object obeys the same two rules.
        val captureSchema = schema.getValue("properties").jsonObject.getValue("captures").jsonObject
            .getValue("items").jsonObject
        val captureAllowed = captureSchema.getValue("properties").jsonObject.keys
        val captureRequired = captureSchema.getValue("required").jsonArray.map { it.jsonPrimitive.content }
        for (capture in root.getValue("captures").jsonArray) {
            val keys = capture.jsonObject.keys
            assertTrue("capture is missing $captureRequired", keys.containsAll(captureRequired))
            assertEquals(emptySet<String>(), keys - captureAllowed)
            // state is a free-form map of adapter setting to value, all strings.
            val stateSchema = captureSchema.getValue("properties").jsonObject.getValue("state").jsonObject
            val stateValues = stateSchema.getValue("additionalProperties").jsonObject
            assertEquals("string", stateValues.getValue("type").jsonPrimitive.content)
        }
    }
}
