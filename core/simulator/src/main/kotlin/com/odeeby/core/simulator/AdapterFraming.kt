package com.odeeby.core.simulator

/**
 * Synthetic examples of MC+ response formatting. Still needs hardware captures.
 *
 * Kept separate from [FakeAdapter] and free of any coroutine so the framing
 * itself can be tested directly, line for line, against the shapes a real
 * adapter produces. These are the shapes the app's [com.odeeby.core.obd.ResponseAssembler]
 * must accept, so the fake is only useful if this file stays faithful.
 */
object AdapterFraming {

    /** True when the protocol number speaks ISO-TP on CAN. */
    fun isCan(protocol: String): Boolean = when (protocol.trim().uppercase()) {
        "1", "2", "3", "4", "5" -> false
        else -> true
    }

    /**
     * ISO-TP framing with the padding a real adapter adds: a single frame is
     * `0N` then N data bytes, a first frame is `1L LL` then 6 data bytes, and
     * each consecutive frame is `2S` then 7 data bytes. Padding is not data.
     */
    fun canFrames(payload: ByteArray): List<ByteArray> {
        if (payload.isEmpty()) return emptyList()
        require(payload.size <= 0xFFF)
        if (payload.size <= 7) {
            val frame = ByteArray(8)
            frame[0] = payload.size.toByte()
            payload.copyInto(frame, 1)
            return listOf(frame.copyOf(payload.size + 1))
        }
        val frames = mutableListOf<ByteArray>()
        val first = ByteArray(8)
        first[0] = (0x10 or ((payload.size ushr 8) and 0x0F)).toByte()
        first[1] = (payload.size and 0xFF).toByte()
        payload.copyInto(first, 2, 0, 6)
        frames.add(first)
        var offset = 6
        var sequence = 1
        while (offset < payload.size) {
            val chunk = payload.copyOfRange(offset, minOf(offset + 7, payload.size))
            val frame = ByteArray(8)
            frame[0] = (0x20 or (sequence and 0x0F)).toByte()
            chunk.copyInto(frame, 1)
            frames.add(frame.copyOf(chunk.size + 1))
            offset += 7
            sequence = (sequence + 1) and 0x0F
        }
        return frames
    }

    /** The `n:` segments a real adapter prints when headers are off. */
    fun stnSegments(payload: ByteArray): List<String> {
        require(payload.size in 1..0xFFF)
        val lines = mutableListOf("%03X".format(payload.size))
        // The adapter has removed the ISO-TP PCI bytes before numbering segments.
        var offset = 0
        var index = 0
        while (offset < payload.size) {
            val end = minOf(offset + if (index == 0) 6 else 7, payload.size)
            lines.add("$index: ${hex(payload.copyOfRange(offset, end))}")
            index++
            offset = end
        }
        return lines
    }

    /**
     * The three header bytes for a legacy frame: `48 6B <addr>` for ISO 9141-2
     * and J1850 VPW, `41 6B <addr>` for J1850 PWM, and `8n F1 <addr>` for
     * KWP2000 where the first byte is 0x80 | data length.
     */
    fun legacyHeader(protocol: String, address: Int, dataLength: Int): ByteArray = when (protocol.trim()) {
        "1" -> byteArrayOf(0x41, 0x6B, address.toByte())
        "4", "5" -> {
            require(dataLength in 1..63)
            byteArrayOf((0x80 or dataLength).toByte(), 0xF1.toByte(), address.toByte())
        }
        else -> byteArrayOf(0x48, 0x6B, address.toByte())
    }

    /** K-line sums its bytes; J1850 uses CRC-8 (poly 0x1D, init/xor 0xFF). */
    fun legacyCheckByte(header: ByteArray, body: ByteArray, protocol: String): Int {
        val all = header + body
        val kLine = protocol !in setOf("1", "2")
        return if (kLine) all.fold(0) { acc, b -> (acc + (b.toInt() and 0xFF)) and 0xFF } else crc8(all)
    }

    private fun crc8(bytes: ByteArray): Int {
        var crc = 0xFF
        for (b in bytes) {
            crc = crc xor (b.toInt() and 0xFF)
            repeat(8) {
                crc = if (crc and 0x80 != 0) ((crc shl 1) xor 0x1D) and 0xFF else (crc shl 1) and 0xFF
            }
        }
        return crc xor 0xFF
    }

    /** One legacy frame, header included, as bytes. */
    fun legacyFrame(protocol: String, address: Int, payload: ByteArray): ByteArray {
        val header = legacyHeader(protocol, address, payload.size)
        return header + payload + byteArrayOf(legacyCheckByte(header, payload, protocol).toByte())
    }

    /**
     * The `ATDPN` answer. Under automatic search a real adapter prints "A" plus
     * the protocol number once it has found the bus, and "A0" before that.
     */
    fun dpn(auto: Boolean, detected: String?, preset: String, numeric: Boolean): String {
        if (!auto) return if (numeric) preset else "PROTO $preset"
        if (detected == null) return if (numeric) "A0" else "AUTO"
        return if (numeric) "A$detected" else (PROTOCOL_NAMES[detected] ?: "AUTO, $detected")
    }

    private val PROTOCOL_NAMES = mapOf(
        "1" to "SAE J1850 PWM",
        "2" to "SAE J1850 VPW",
        "3" to "ISO 9141-2",
        "4" to "ISO 14230-4 (KWP 5BAUD)",
        "5" to "ISO 14230-4 (KWP FAST)",
        "6" to "ISO 15765-4 (CAN 11/500)",
        "7" to "ISO 15765-4 (CAN 29/500)",
        "8" to "ISO 15765-4 (CAN 11/250)",
        "9" to "ISO 15765-4 (CAN 29/250)",
        "A" to "SAE J1939 (CAN 29/250)",
    )

    fun hex(bytes: ByteArray): String = com.odeeby.core.obd.Hex.encode(bytes)
}
