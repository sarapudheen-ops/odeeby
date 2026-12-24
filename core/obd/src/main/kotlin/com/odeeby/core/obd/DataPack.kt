package com.odeeby.core.obd

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Data pack model and all-or-nothing import validation.
 *
 * Rules:
 * - The entire file is validated before anything is saved.
 * - Errors name the JSON path (for example `pids[3].formula`).
 * - Any error rejects the whole file; user data is never partially imported.
 * - Every definition carries provenance; unknown items stay raw.
 */
@Serializable
data class DataPack(
    val schemaVersion: String,
    val id: String,
    val version: String,
    val displayName: String? = null,
    val brand: String? = null,
    val provenance: Provenance,
    val pids: List<PidDefinition> = emptyList(),
    val dtcs: List<DtcDefinition> = emptyList(),
    val modules: List<ModuleDefinition> = emptyList(),
)

@Serializable
data class Provenance(
    val source: String,
    val license: String,
    val date: String,
    val verification: String,
    val notes: String? = null,
)

@Serializable
data class PidDefinition(
    val id: String,
    val mode: String,
    val pid: String,
    val name: String,
    val unit: String? = null,
    val bytes: Int,
    val formula: String,
    val ecu: String? = null,
    val minValue: Double? = null,
    val maxValue: Double? = null,
    val provenance: Provenance,
)

@Serializable
data class DtcDefinition(
    val code: String,
    val description: String,
    val severity: String? = null,
    val provenance: Provenance,
)

@Serializable
data class ModuleDefinition(
    val id: String,
    val name: String,
    val address: String,
    val bus: String? = null,
    val protocol: String? = null,
    val provenance: Provenance,
)

data class ImportError(val path: String, val message: String) {
    override fun toString(): String = "$path: $message"
}

sealed interface ImportResult {
    data class Success(val pack: DataPack) : ImportResult
    data class Rejected(val errors: List<ImportError>) : ImportResult
}

object DataPackValidator {

    /** Returns null when [condition] holds, otherwise the validation message. */
    private fun expect(condition: Boolean, message: String): String? = when {
        condition -> null
        else -> message
    }

    private val json = Json {
        ignoreUnknownKeys = false
        isLenient = false
    }

    private val idPattern = Regex("^[a-z0-9][a-z0-9._-]{1,63}$")
    private val versionPattern = Regex("^[0-9]+\\.[0-9]+\\.[0-9]+$")
    private val pidPattern = Regex("^[0-9A-Fa-f]{2,4}$")
    private val dtcPattern = Regex("^[PCBU][0-9A-Fa-f]{4,6}$")
    private val formulaPattern = Regex("^[A-H0-9+\\-*/().\\s]+$")
    private val addressPattern = Regex("^[0-9A-Fa-f]{3,8}$")
    private val datePattern = Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}$")
    private val verifications = setOf("verified-on-vehicle", "source-documented", "unverified", "community-sourced")
    private val severities = setOf("info", "low", "medium", "high", "critical")
    private val modes = setOf("01", "02", "22")
    private val buses = setOf("HS-CAN", "MS-CAN", "SW-CAN", "K-LINE", "J1850", "J1939")

    /** Validates raw JSON. Nothing is returned unless the whole file passes. */
    fun validate(raw: String): ImportResult {
        val root = try {
            json.parseToJsonElement(raw)
        } catch (e: Exception) {
            return ImportResult.Rejected(listOf(ImportError("$", "Invalid JSON: ${e.message}")))
        }
        val errors = mutableListOf<ImportError>()
        if (root !is JsonObject) {
            return ImportResult.Rejected(listOf(ImportError("$", "Top-level value must be an object")))
        }

        val allowed = setOf("schemaVersion", "id", "version", "displayName", "brand", "provenance", "pids", "dtcs", "modules")
        for (key in root.keys) {
            if (key !in allowed) errors.add(ImportError("$.$key", "Unknown property"))
        }

        requireString(root, "schemaVersion", "$", errors) { value -> expect(value == "1.0", "must be '1.0'") }
        requireString(root, "id", "$", errors) { value -> expect(idPattern.matches(value), "must match $idPattern") }
        requireString(root, "version", "$", errors) { value ->
            expect(versionPattern.matches(value), "must be semantic version x.y.z")
        }
        optionalString(root, "displayName", "$", errors, maxLength = 120)
        optionalString(root, "brand", "$", errors, maxLength = 80)
        validateProvenance(root["provenance"], "$.provenance", errors)

        validateArray(root, "pids", "$", errors) { element, path -> validatePid(element, path, errors) }
        validateArray(root, "dtcs", "$", errors) { element, path -> validateDtc(element, path, errors) }
        validateArray(root, "modules", "$", errors) { element, path -> validateModule(element, path, errors) }
        rejectDuplicates(root, "pids", "id", errors)
        rejectDuplicates(root, "dtcs", "code", errors, normalize = true)
        rejectDuplicates(root, "modules", "id", errors)

        if (errors.isNotEmpty()) return ImportResult.Rejected(errors)
        return try {
            ImportResult.Success(json.decodeFromString(DataPack.serializer(), raw))
        } catch (e: Exception) {
            ImportResult.Rejected(listOf(ImportError("$", "Could not decode pack: ${e.message}")))
        }
    }

    private fun validatePid(element: JsonElement, path: String, errors: MutableList<ImportError>) {
        if (element !is JsonObject) {
            errors.add(ImportError(path, "PID must be an object"))
            return
        }
        val allowed = setOf("id", "mode", "pid", "name", "unit", "bytes", "formula", "ecu", "minValue", "maxValue", "provenance")
        rejectUnknown(element, allowed, path, errors)
        requireString(element, "id", path, errors) { value -> expect(idPattern.matches(value), "must match $idPattern") }
        requireString(element, "mode", path, errors) { value -> expect(value in modes, "must be one of $modes") }
        requireString(element, "pid", path, errors) { value -> expect(pidPattern.matches(value), "must be 2-4 hex digits") }
        requireString(element, "name", path, errors) { value -> expect(value.isNotEmpty(), "must not be empty") }
        requireString(element, "formula", path, errors) { value -> formulaProblem(value) }
        optionalString(element, "unit", path, errors)
        optionalString(element, "ecu", path, errors)
        requireInt(element, "bytes", path, errors, 1..8)
        optionalNumber(element, "minValue", path, errors)
        optionalNumber(element, "maxValue", path, errors)
        validatePidShape(element, path, errors)
        validateProvenance(element["provenance"], "$path.provenance", errors)
    }

    private fun validatePidShape(element: JsonObject, path: String, errors: MutableList<ImportError>) {
        val mode = (element["mode"] as? JsonPrimitive)?.contentOrNull
        val pid = (element["pid"] as? JsonPrimitive)?.contentOrNull
        val digits = when (mode) {
            "01", "02" -> 2
            "22" -> 4
            else -> null
        }
        if (digits != null && pid != null && pidPattern.matches(pid)) {
            if (pid.length != digits) {
                errors.add(ImportError("$path.pid", "Mode $mode requires exactly $digits hex digits"))
            }
        }
        val minimum = (element["minValue"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
        val maximum = (element["maxValue"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
        if (minimum != null && maximum != null && minimum > maximum) {
            errors.add(ImportError("$path.minValue", "Must not exceed maxValue"))
        }
    }

    private fun formulaProblem(value: String): String? {
        var depth = 0
        for (character in value) {
            when (character) {
                '(' -> depth++
                ')' -> if (--depth < 0) return "has an unmatched closing parenthesis"
            }
        }
        // The same parser that reads the car decides, so a pack that imports can
        // also be calculated: "A B" or "A + 1 2" used to import and never read.
        val valid = value.isNotEmpty() && formulaPattern.matches(value) && value.any { it in 'A'..'H' } &&
            depth == 0 && DataPidFormula.isWellFormed(value)
        return expect(valid, "must be a balanced arithmetic expression using A-H, numbers and + - * / parentheses")
    }

    private fun rejectDuplicates(
        root: JsonObject,
        key: String,
        identifier: String,
        errors: MutableList<ImportError>,
        normalize: Boolean = false,
    ) {
        val values = root[key] as? JsonArray ?: return
        val seen = mutableMapOf<String, Int>()
        values.forEachIndexed { index, element ->
            val raw = ((element as? JsonObject)?.get(identifier) as? JsonPrimitive)?.contentOrNull ?: return@forEachIndexed
            val value = if (normalize) raw.uppercase() else raw
            val first = seen.putIfAbsent(value, index)
            if (first != null) {
                errors.add(ImportError("$.$key[$index].$identifier", "Duplicates $.$key[$first].$identifier"))
            }
        }
    }

    private fun validateDtc(element: JsonElement, path: String, errors: MutableList<ImportError>) {
        if (element !is JsonObject) {
            errors.add(ImportError(path, "DTC must be an object"))
            return
        }
        rejectUnknown(element, setOf("code", "description", "severity", "provenance"), path, errors)
        requireString(element, "code", path, errors) { value ->
            expect(dtcPattern.matches(value), "must be P/C/B/U + 4-6 hex digits")
        }
        requireString(element, "description", path, errors) { value -> expect(value.isNotEmpty(), "must not be empty") }
        optionalString(element, "severity", path, errors) { value -> expect(value in severities, "must be one of $severities") }
        validateProvenance(element["provenance"], "$path.provenance", errors)
    }

    private fun validateModule(element: JsonElement, path: String, errors: MutableList<ImportError>) {
        if (element !is JsonObject) {
            errors.add(ImportError(path, "Module must be an object"))
            return
        }
        rejectUnknown(element, setOf("id", "name", "address", "bus", "protocol", "provenance"), path, errors)
        requireString(element, "id", path, errors) { value -> if (value.isNotEmpty()) null else "must not be empty" }
        requireString(element, "name", path, errors) { value -> expect(value.isNotEmpty(), "must not be empty") }
        requireString(element, "address", path, errors) { value -> expect(addressPattern.matches(value), "must be 3-8 hex digits") }
        optionalString(element, "bus", path, errors) { value -> expect(value in buses, "must be one of $buses") }
        optionalString(element, "protocol", path, errors)
        validateProvenance(element["provenance"], "$path.provenance", errors)
    }

    private fun validateProvenance(element: JsonElement?, path: String, errors: MutableList<ImportError>) {
        if (element == null) {
            errors.add(ImportError(path, "Provenance is required"))
            return
        }
        if (element !is JsonObject) {
            errors.add(ImportError(path, "Provenance must be an object"))
            return
        }
        rejectUnknown(element, setOf("source", "license", "date", "verification", "notes"), path, errors)
        requireString(element, "source", path, errors) { value -> expect(value.isNotEmpty(), "must not be empty") }
        requireString(element, "license", path, errors) { value -> expect(value.isNotEmpty(), "must not be empty") }
        requireString(element, "date", path, errors) { value -> expect(datePattern.matches(value), "must be YYYY-MM-DD") }
        requireString(element, "verification", path, errors) { value ->
            expect(value in verifications, "must be one of $verifications")
        }
        optionalString(element, "notes", path, errors)
    }

    private fun validateArray(
        obj: JsonObject,
        key: String,
        path: String,
        errors: MutableList<ImportError>,
        item: (JsonElement, String) -> Unit,
    ) {
        val value = obj[key]
        if (value == null) {
            if (key == "pids" || key == "dtcs") errors.add(ImportError("$path.$key", "Required array is missing"))
            return
        }
        if (value !is JsonArray) {
            errors.add(ImportError("$path.$key", "Must be an array"))
            return
        }
        value.forEachIndexed { index, element -> item(element, "$path.$key[$index]") }
    }

    private fun rejectUnknown(
        obj: JsonObject,
        allowed: Set<String>,
        path: String,
        errors: MutableList<ImportError>,
    ) {
        for (key in obj.keys) {
            if (key !in allowed) errors.add(ImportError("$path.$key", "Unknown property"))
        }
    }

    private fun requireString(
        obj: JsonObject,
        key: String,
        path: String,
        errors: MutableList<ImportError>,
        check: (String) -> String?,
    ) {
        val element = obj[key]
        if (element == null) {
            errors.add(ImportError("$path.$key", "Required string is missing"))
            return
        }
        val primitive = element as? JsonPrimitive
        if (primitive == null || !primitive.isString) {
            errors.add(ImportError("$path.$key", "Must be a string"))
            return
        }
        val value = primitive.content
        val result = check(value)
        if (result is String) errors.add(ImportError("$path.$key", result))
    }

    private fun optionalString(
        obj: JsonObject,
        key: String,
        path: String,
        errors: MutableList<ImportError>,
        maxLength: Int? = null,
        check: (String) -> String? = { null },
    ) {
        val element = obj[key] ?: return
        val primitive = element as? JsonPrimitive
        if (primitive == null || !primitive.isString) {
            errors.add(ImportError("$path.$key", "Must be a string"))
            return
        }
        val value = primitive.content
        if (maxLength != null && value.length > maxLength) {
            errors.add(ImportError("$path.$key", "Must be at most $maxLength characters"))
        }
        val result = check(value)
        if (result is String) errors.add(ImportError("$path.$key", result))
    }

    private fun requireInt(
        obj: JsonObject,
        key: String,
        path: String,
        errors: MutableList<ImportError>,
        range: IntRange,
    ) {
        val element = obj[key]
        if (element == null) {
            errors.add(ImportError("$path.$key", "Required integer is missing"))
            return
        }
        val primitive = element as? JsonPrimitive
        val value = primitive?.takeIf { !it.isString }?.contentOrNull?.toIntOrNull()
        if (primitive == null || value == null) {
            errors.add(ImportError("$path.$key", "Must be an integer"))
            return
        }
        if (value !in range) errors.add(ImportError("$path.$key", "Must be in ${range.first}..${range.last}"))
    }

    private fun optionalNumber(
        obj: JsonObject,
        key: String,
        path: String,
        errors: MutableList<ImportError>,
    ) {
        val element = obj[key] ?: return
        val primitive = element as? JsonPrimitive
        if (primitive == null || primitive.isString || primitive.contentOrNull?.toDoubleOrNull() == null) {
            errors.add(ImportError("$path.$key", "Must be a number"))
        }
    }
}
