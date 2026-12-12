package com.odeeby.core.data.vehicle

import android.content.ContentValues
import org.json.JSONObject
import java.util.UUID

private val COMMAND = Regex("([0-9A-F]{2}){1,32}")
private val HEADER = Regex("[0-9A-F]{3}|[0-9A-F]{6}|[0-9A-F]{8}")

/** Stored reference text only: this does not authorize sending anything to a vehicle. */
internal fun PidRecord.normalized(): PidRecord {
    val cmd = command.orEmpty().trim().uppercase()
    val title = name.orEmpty().trim()
    val address = header?.trim()?.uppercase()?.ifEmpty { null }
    require(COMMAND.matches(cmd)) { "Enter a command as 1–32 hex byte pairs, for example 010C." }
    require(title.isNotEmpty()) { "A PID name is required." }
    require(address == null || HEADER.matches(address)) { "Use a 3, 6 or 8 digit hex header, or leave it blank." }
    with(details) {
        require(unit == null || unit >= 0) { "Unit code cannot be negative." }
        val fields = listOfNotNull(multiplier, divisor, offset, minimum, maximum)
        require(fields.all { it.isFinite() }) { "Use finite numeric values." }
        require(divisor != 0.0) { "Divisor cannot be zero." }
        require(minimum == null || maximum == null || minimum <= maximum) { "Minimum must not exceed maximum." }
    }
    return copy(command = cmd, name = title, header = address, shortName = shortName?.trim()?.ifEmpty { null })
}

/** One source of values for SQL and JSON. Clearing fields removes their keys, not unknown metadata. */
internal fun pidValues(record: PidRecord, originalJson: String?): ContentValues {
    val json = if (originalJson == null) JSONObject() else JSONObject(originalJson)
    val values = ContentValues()
    fun field(column: String, key: String, value: Any?) {
        when (value) {
            null -> values.putNull(column)
            is String -> values.put(column, value)
            is Int -> values.put(column, value)
            is Long -> values.put(column, value)
            is Double -> values.put(column, value)
            else -> error("Unexpected PID field $key")
        }
        if (value == null) json.remove(key) else json.put(key, value)
    }
    values.put("shard", record.shard)
    values.put("doc_key", record.docKey)
    values.put("seq", record.seq)
    field("pid_id", "Id", record.details.pidId)
    field("cmd", "CMD", record.command)
    field("name", "NM", record.name)
    field("short_name", "SNM", record.shortName)
    field("header", "HDR", record.header)
    field("tp", "TP", record.details.type)
    field("unit", "UN", record.details.unit)
    field("max", "MAX", record.details.maximum)
    field("min", "MIN", record.details.minimum)
    field("mul", "MUL", record.details.multiplier)
    field("div", "DIV", record.details.divisor)
    field("ofs", "OFS", record.details.offset)
    values.put("raw_json", json.toString())
    values.put("edit_token", UUID.randomUUID().toString())
    return values
}
