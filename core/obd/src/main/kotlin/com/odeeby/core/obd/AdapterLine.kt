package com.odeeby.core.obd

/**
 * Turns one line printed by an adapter into the bytes of the message it holds.
 *
 * With headers on, an ELM-style adapter prints an 11-bit CAN id in three hex
 * digits ("7E8") and a 29-bit id in eight ("18DAF110"). With headers off it
 * prints the payload alone. Legacy protocols print a two-digit key-byte pair
 * or a three-byte J1850 header, both of which are also handled.
 */
object AdapterLine {

    /** The message bytes, or null when the line is not hex (NO DATA, "?", ...). */
    fun payload(line: String): ByteArray? {
        val cleaned = line.replace(" ", "").replace(":", "").uppercase()
        if (cleaned.length < 4 || !cleaned.all { it.isHexDigit() }) return null
        for (candidate in candidates(cleaned)) {
            if (candidate.length >= 2 && candidate.length % 2 == 0) {
                runCatching { Hex.decode(candidate) }.getOrNull()?.let { return it }
            }
        }
        return null
    }

    private fun candidates(cleaned: String): List<String> = buildList {
        // J1850 VPW/PWM and ISO 9141 print three header bytes starting with 48 6B.
        if (cleaned.startsWith("486B")) add(cleaned.drop(6))
        if (cleaned.length % 2 == 1) add(cleaned.drop(3))
        if (cleaned.length % 2 == 0 && cleaned.startsWith("18")) add(cleaned.drop(8))
        if (cleaned.length % 2 == 0) add(cleaned)
    }

    private fun Char.isHexDigit() = this in '0'..'9' || this in 'A'..'F'
}
