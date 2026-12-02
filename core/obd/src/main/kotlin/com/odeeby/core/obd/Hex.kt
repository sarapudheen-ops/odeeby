package com.odeeby.core.obd

/**
 * Hex/byte helpers shared by every protocol implementation.
 *
 * All parsing is strict: malformed adapter output fails loudly rather than
 * being silently coerced, so a misbehaving adapter or cable noise can never
 * be mistaken for a valid ECU answer.
 */
object Hex {

    private val HEX_CHARS = "0123456789ABCDEF".toCharArray()

    fun encode(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = HEX_CHARS[v ushr 4]
            out[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(out)
    }

    fun encode(bytes: Iterable<Int>): String =
        encode(bytes.map { (it and 0xFF).toByte() }.toByteArray())

    fun decode(hex: String): ByteArray {
        val clean = hex.filterNot { it.isWhitespace() || it == ':' || it == '-' || it == '.' }
        require(clean.length % 2 == 0) { "Odd number of hex digits: '$hex'" }
        require(clean.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            "Non-hex character in: '$hex'"
        }
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(clean[i * 2], 16)
            val lo = Character.digit(clean[i * 2 + 1], 16)
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    /** Parses a single token such as "7E8" or "18DB33F1" into an integer value. */
    fun parseId(token: String): Int {
        val clean = token.trim()
        require(clean.isNotEmpty()) { "Empty id" }
        require(clean.length <= 8) { "Id too long: '$token'" }
        require(clean.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            "Non-hex id: '$token'"
        }
        return clean.toLong(16).toInt()
    }

    /** True when [token] is a plain ASCII ELM status line such as "OK" or "NO DATA". */
    fun isPrintableAscii(token: String): Boolean =
        token.isNotEmpty() && token.all { it.code in 0x20..0x7E }
}
