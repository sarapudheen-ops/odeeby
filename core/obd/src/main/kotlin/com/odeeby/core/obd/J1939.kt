package com.odeeby.core.obd

/**
 * SAE J1939 support.
 *
 * J1939 uses 29-bit CAN identifiers with priority, PGN and source address.
 * These helpers decode individual messages and TP transfers, not a live OBD
 * transport. J1939 TP is distinct from ISO-TP.
 */
data class J1939Id(
    val priority: Int,
    val pgn: Int,
    val destination: Int?,
    val source: Int,
) {
    init {
        require(priority in 0..7 && source in 0..0xFF && pgn in 0..0x3FFFF)
        val addressed = ((pgn ushr 8) and 0xFF) < 240
        if (addressed) {
            require(destination != null && destination in 0..0xFF && (pgn and 0xFF) == 0)
        } else {
            require(destination == null)
        }
    }

    // Bits 25 and 24 are the extended/reserved page and data page, in
    // that order. Both are part of the 18-bit PGN, not the priority.
    val raw: Int
        get() = (priority shl 26) or (pgn shl 8) or ((destination ?: 0) shl 8) or source

    companion object {
        fun parse(raw: Int): J1939Id {
            require(raw in 0..0x1FFFFFFF) { "Expected a 29-bit identifier" }
            val addressed = ((raw ushr 16) and 0xFF) < 240
            val mask = if (addressed) 0x3FF00 else 0x3FFFF
            val destination = if (addressed) (raw ushr 8) and 0xFF else null
            return J1939Id(raw ushr 26, (raw ushr 8) and mask, destination, raw and 0xFF)
        }
    }
}

/** Parameter Group Numbers used by diagnostics. */
object J1939Pgn {
    const val REQUEST = 0x00EA00
    const val ACKNOWLEDGEMENT = 0x00E800
    const val TP_CM = 0x00EC00
    const val TP_DT = 0x00EB00
    const val DM1_ACTIVE_DTC = 0x00FECA
    const val DM2_PREVIOUSLY_ACTIVE_DTC = 0x00FECB
    const val DM3_CLEAR_DTC = 0x00FEC1
    const val DM4_FREEZE_FRAME = 0x00FECC
    const val DM11_CLEAR_DTC = 0x00FEDA
    const val DM12_EMISSIONS_DTC = 0x00FEDB
    const val VEHICLE_SPEED = 0x00FEF1
    const val ENGINE_SPEED = 0x00F004
    const val ENGINE_TEMPERATURE = 0x00FEEE
    const val FUEL_ECONOMY = 0x00FEF2
}

/** Suspect Parameter Number + Failure Mode Identifier DTC encoding. */
data class J1939Dtc(
    val spn: Int,
    val fmi: Int,
    val occurrence: Int,
) {
    companion object {
        /**
         * True when this four-byte slot carries no fault.
         *
         * J1939-73 has two encodings in the field and both appear in real
         * traffic: an unused slot is sometimes all ones (SPN 0x7FFFF, FMI 31)
         * and sometimes all zeros (SPN 0, FMI 0). Treating either as a
         * real fault shows phantom codes on a healthy ECU.
         */
        fun isPlaceholder(spn: Int, fmi: Int): Boolean =
            (spn == 0x7FFFF && fmi == 31) || (spn == 0 && fmi == 0)

        fun parse(bytes: ByteArray, offset: Int = 0): J1939Dtc {
            require(offset in 0..(bytes.size - 4))
            val b0 = bytes[offset].toInt() and 0xFF
            val b1 = bytes[offset + 1].toInt() and 0xFF
            val b2 = bytes[offset + 2].toInt() and 0xFF
            val b3 = bytes[offset + 3].toInt() and 0xFF
            // SPN is 19 bits: byte 1 (LSB), byte 2, and the top 3 bits of
            // byte 3. The low 5 bits of byte 3 are the FMI, which is read
            // alongside the SPN rather than gating it. The top bit of byte 4
            // is the conversion method and is masked off the occurrence count.
            val fmi = b2 and 0x1F
            val spn = b0 or (b1 shl 8) or (((b2 ushr 5) and 0x07) shl 16)
            val occurrence = b3 and 0x7F
            return J1939Dtc(spn, fmi, occurrence)
        }
    }
}

data class J1939Dm1(
    val malfunctionIndicatorLamp: Boolean,
    val redStopLamp: Boolean,
    val amberWarningLamp: Boolean,
    val engineProtectLamp: Boolean,
    val dtcs: List<J1939Dtc>,
) {
    companion object {
        fun parse(data: ByteArray): J1939Dm1 {
            val padded = data.size == 8 && data.takeLast(2).all { it.toInt() == 0 || it.toInt() == -1 }
            require(data.size % 4 == 2 || padded) { "Incomplete DM1 message" }
            val lampByte = data[0].toInt() and 0xFF
            val dtcs = mutableListOf<J1939Dtc>()
            var offset = 2
            while (offset + 3 < data.size) {
                val dtc = J1939Dtc.parse(data, offset)
                if (!J1939Dtc.isPlaceholder(dtc.spn, dtc.fmi)) dtcs.add(dtc)
                offset += 4
            }
            // Byte 1 holds four 2-bit lamp fields, least significant first:
            // 00 = off, 01 = on, 10 = reserved, 11 = not available. Only "on"
            // lights a lamp; reserved and not-available do not.
            fun lit(shift: Int): Boolean = (lampByte shr shift) and 0x03 == 1
            return J1939Dm1(
                malfunctionIndicatorLamp = lit(6),
                redStopLamp = lit(4),
                amberWarningLamp = lit(2),
                engineProtectLamp = lit(0),
                dtcs = dtcs,
            )
        }
    }
}

/** J1939 transport protocol connection management. */
sealed interface J1939Tp {
    data class RequestToSend(
        val messageSize: Int,
        val packets: Int,
        val maxPacketsPerCts: Int,
        val pgn: Int,
    ) : J1939Tp

    data class ClearToSend(
        val packets: Int,
        val nextPacket: Int,
        val pgn: Int,
    ) : J1939Tp

    data class EndOfMsgAck(val messageSize: Int, val packets: Int, val pgn: Int) : J1939Tp

    data class Bam(
        val messageSize: Int,
        val packets: Int,
        val pgn: Int,
    ) : J1939Tp

    data class Abort(val reason: Int, val pgn: Int) : J1939Tp
}

object J1939TpCodec {
    const val CONTROL_BYTE_RTS = 0x10
    const val CONTROL_BYTE_CTS = 0x11
    const val CONTROL_BYTE_EOMA = 0x13
    const val CONTROL_BYTE_BAM = 0x20
    const val CONTROL_BYTE_ABORT = 0xFF

    fun parse(data: ByteArray): J1939Tp? {
        if (data.size != 8) return null
        val control = data[0].toInt() and 0xFF
        val pgn = pgnFromBytes(data)
        if (pgn > 0x3FFFF) return null
        val size = (data[1].toInt() and 0xFF) or ((data[2].toInt() and 0xFF) shl 8)
        val count = data[3].toInt() and 0xFF
        val declaresSize = control == CONTROL_BYTE_RTS || control == CONTROL_BYTE_BAM || control == CONTROL_BYTE_EOMA
        if (declaresSize && !validTransfer(size, count)) return null
        return when (control) {
            CONTROL_BYTE_RTS -> J1939Tp.RequestToSend(
                messageSize = size,
                packets = count,
                maxPacketsPerCts = data[4].toInt() and 0xFF,
                pgn = pgn,
            )
            CONTROL_BYTE_CTS -> J1939Tp.ClearToSend(
                packets = data[1].toInt() and 0xFF,
                nextPacket = data[2].toInt() and 0xFF,
                pgn = pgn,
            )
            CONTROL_BYTE_EOMA -> J1939Tp.EndOfMsgAck(
                messageSize = size,
                packets = count,
                pgn = pgn,
            )
            CONTROL_BYTE_BAM -> J1939Tp.Bam(
                messageSize = size,
                packets = count,
                pgn = pgn,
            )
            CONTROL_BYTE_ABORT -> J1939Tp.Abort(
                reason = data[1].toInt() and 0xFF,
                pgn = pgn,
            )
            else -> null
        }
    }

    /** Builds the 3-byte PGN payload for a J1939 request message. */
    fun requestPgn(pgn: Int): ByteArray {
        require(pgn in 0..0x3FFFF) { "PGN out of range: $pgn" }
        return byteArrayOf(
            (pgn and 0xFF).toByte(),
            ((pgn ushr 8) and 0xFF).toByte(),
            ((pgn ushr 16) and 0xFF).toByte(),
        )
    }

    private fun pgnFromBytes(data: ByteArray): Int =
        (data[5].toInt() and 0xFF) or
            ((data[6].toInt() and 0xFF) shl 8) or
            ((data[7].toInt() and 0xFF) shl 16)
}

private const val TP_BYTES = 7

private fun validTransfer(size: Int, count: Int): Boolean =
    size in 9..(255 * TP_BYTES) && count == (size + TP_BYTES - 1) / TP_BYTES

/** Reassemble one announced TP transfer, never filling gaps with invented zero bytes. */
class J1939Reassembler(private val expectedPackets: Int, private val totalBytes: Int) {
    init {
        require(validTransfer(totalBytes, expectedPackets)) { "Inconsistent TP length and packet count" }
    }

    private val packets = mutableMapOf<Int, ByteArray>()
    private var invalid = false

    fun accept(sequence: Int, data: ByteArray): Boolean {
        if (invalid || sequence !in 1..expectedPackets) return false
        val required = minOf(TP_BYTES, totalBytes - (sequence - 1) * TP_BYTES)
        if (data.size !in required..TP_BYTES) {
            invalid = true
            return false
        }
        val payload = data.copyOf(required)
        val previous = packets[sequence]
        if (previous != null && !previous.contentEquals(payload)) invalid = true
        packets[sequence] = payload
        return !invalid && packets.size == expectedPackets
    }

    fun assemble(): ByteArray? {
        if (invalid || packets.size != expectedPackets) return null
        val result = ByteArray(totalBytes)
        for ((sequence, payload) in packets) payload.copyInto(result, (sequence - 1) * TP_BYTES)
        return result
    }

    val receivedPackets: Int get() = packets.size
}
