package com.odeeby.core.simulator

import com.networknt.schema.InputFormat
import com.networknt.schema.JsonSchemaFactory
import com.networknt.schema.SchemaValidatorsConfig
import com.networknt.schema.SpecVersion
import com.odeeby.core.obd.AdapterSelfTest
import com.odeeby.core.obd.AdapterSession
import com.odeeby.core.obd.DataPackValidator
import com.odeeby.core.obd.ImportResult
import com.odeeby.core.obd.Protocols
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SchemaContractTest {
    private fun schema(name: String) = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012).getSchema(
        requireNotNull(javaClass.getResource("/$name.schema.json")).readText(),
        SchemaValidatorsConfig.builder().formatAssertionsEnabled(true).build(),
    )

    @Test
    fun `the complete simulator report and the summary satisfy every report constraint`() = runTest {
        val fake = FakeAdapter()
        fake.connect()
        val session = AdapterSession(fake, backgroundScope)
        check(session.initialize())
        val report = AdapterSelfTest(session).run(Protocols.selfTestPresets).copy(adapter = "MC+\u0001\n\t")
        session.close()
        val contract = schema("self-test-report")
        for (document in listOf(report.toJson(), report.withoutRawData().toJson())) {
            val errors = contract.validate(document, InputFormat.JSON)
            assertTrue(errors.joinToString(), errors.isEmpty())
            val bad = document.replaceFirst("\"ELM\"", "\"unknown\"")
            assertTrue(contract.validate(bad, InputFormat.JSON).isNotEmpty())
        }
    }

    @Test
    fun `the schema and importer agree on optional labels and date validity`() {
        val valid = """
            {"schemaVersion":"1.0","id":"test","version":"1.0.0","displayName":"Example","brand":"Test brand",
             "provenance":{"source":"Demo","license":"Demo","date":"2024-02-29","verification":"unverified"},
             "pids":[],"dtcs":[]}
        """.trimIndent()
        val contract = schema("data-pack")
        val cases = listOf(
            valid to true,
            valid.replace("Example", "") to false,
            valid.replace("Test brand", "") to false,
            valid.replace("2024-02-29", "2025-02-29") to false,
            valid.replace("2024-02-29", "2026-13-01") to false,
            valid.replace("Example", "a".repeat(121)) to false,
        )
        for ((json, expected) in cases) {
            assertEquals(json, expected, contract.validate(json, InputFormat.JSON).isEmpty())
            assertEquals(json, expected, DataPackValidator.validate(json) is ImportResult.Success)
        }
    }
}
