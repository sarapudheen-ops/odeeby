package com.odeeby.core.obd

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
        val invalid = valid.replace(""""schemaVersion": "1.0",""", """schemaVersion": "1.0", "extra": true,""")
        val result = DataPackValidator.validate(invalid)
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

    @Test
    fun `self test report serializes to schema-shaped JSON`() {
        val report = SelfTestReport(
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
        )
        val json = report.toJson()
        assertTrue(json.contains("\"schemaVersion\": \"1.0\""))
        assertTrue(json.contains("\"protocolId\": \"stn-51\""))
        assertTrue(json.contains("\"request\": \"22F190\""))
        assertTrue(json.contains("\"answered\": true"))
    }
}
