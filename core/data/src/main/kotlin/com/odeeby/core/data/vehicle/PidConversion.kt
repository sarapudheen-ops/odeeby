package com.odeeby.core.data.vehicle

/**
 * Applies a catalog PID's conversion metadata to raw response bytes.
 *
 * Only the three fields whose meaning is established from the bundled data are
 * used: the response bytes are read as one unsigned integer in the catalog's
 * data length, then multiplied, divided and offset. Everything else in a PID
 * record (bit masks, function strings, text value tables, ABRP roles) is
 * preserved and displayed but deliberately not applied, because its semantics
 * are not established. A value is never invented: when the input cannot be
 * decoded, [Result.failure] is returned and the screen shows a problem.
 */
object PidConversion {

    /** What a conversion produced, or why it could not be produced. */
    data class Result(val value: Double?, val problem: String?, val raw: ByteArray) {
        val ok: Boolean get() = problem == null
    }

    /**
     * Decodes [response] for [record].
     *
     * [response] is the payload after the service/PID echo as assembled by the
     * read path. [dataLength] is the catalog's DL field when present; otherwise
     * every remaining byte is used, which is what a plain OBD-II answer needs.
     * A zero or negative multiplier is treated as absent: the catalog uses
     * `MUL = 0.0` as a placeholder on several thousand rows, and applying it
     * would turn every reading into zero.
     */
    fun apply(record: PidRecord, response: ByteArray): Result {
        val details = record.details
        var length = details.dataLength ?: response.size
        if (length <= 0) length = response.size
        if (response.size < length) {
            val answer = plural(response.size)
            return Result(null, "The answer is $answer but the catalog expects ${plural(length)}.", response)
        }
        if (length > 8) {
            return Result(null, "The catalog asks for a $length-byte value, which is not a number.", response)
        }
        val bytes = response.copyOfRange(0, length)
        val raw = unsignedInteger(bytes)
        val multiplier = details.multiplier?.takeIf { it > 0.0 }
        val divisor = details.divisor?.takeIf { it != 0.0 }
        var value = if (details.signed == true && length in 1..4) signedInteger(bytes).toDouble() else raw.toDouble()
        multiplier?.let { value *= it }
        divisor?.let { value /= it }
        details.offset?.let { value += it }
        if (!value.isFinite()) return Result(null, "The conversion produced a non-finite number.", response)
        return Result(value, null, bytes)
    }

    /** "1 byte" / "3 bytes", so the error messages read as sentences. */
    private fun plural(count: Int): String = if (count == 1) "1 byte" else "$count bytes"

    /** The unsigned big-endian integer in [bytes]. */
    fun unsignedInteger(bytes: ByteArray): Long {
        var value = 0L
        for (byte in bytes) value = (value shl 8) or (byte.toLong() and 0xFF)
        return value
    }

    /** The signed big-endian integer in [bytes], two's complement. */
    fun signedInteger(bytes: ByteArray): Long {
        val unsigned = unsignedInteger(bytes)
        val bits = bytes.size * 8
        if (bits == 0 || bits >= 64) return unsigned
        val signBit = 1L shl (bits - 1)
        return if (unsigned and signBit != 0L) unsigned - (1L shl bits) else unsigned
    }

    /**
     * Formats a value for the custom dashboard.
     *
     * The unit is rendered only when the catalog carries one, and it is the raw
     * unit code rather than a guessed name: the code-to-unit mapping is not part
     * of the bundled data.
     */
    fun format(result: Result, record: PidRecord): String {
        val value = result.value
        if (value == null) {
            return result.problem ?: "unavailable"
        }
        val text = if (value == value.toLong().toDouble() && kotlin.math.abs(value) < 1e12) {
            "%.0f".format(value)
        } else {
            "%.3f".format(value).trimEnd('0').trimEnd('.')
        }
        val unit = record.details.unit?.let { " (unit $it)" } ?: ""
        return text + unit
    }
}
