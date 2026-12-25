package com.odeeby.core.obd

/**
 * SAE J1939 support.
 *
 * J1939 uses 29-bit CAN identifiers with priority, PGN and source address.
 * The app supports DM1/DM2/DM3/DM4/DM11/DM12 and PGN requests. Transport of
 * multi-packet messages is J1939 TP (RTS/CTS/EOMA), which is distinct from
 * ISO-TP and handled here.
 */
data class J1939Id(
    val priority: Int,
    val pgn: Int,
    val destination: Int?,
    val source: Int,
) {
    val raw: Int
        get() {
            val dp = (pgn ushr 16) and 0x01
            val pf = (pgn ushr 8) and 0xFF
            val ps = if (pf < 240) (destination ?: 0) else (pgn and 0xFF)
            return ((priority and 0x07) shl 26) or (dp shl DATA_PAGE_BIT) or (pf shl 16) or (ps shl 8) or source
        }

    companion object {
        /** Bit 25 above it is the extended data page, which J1939 keeps at zero. */
        private const val DATA_PAGE_BIT = 24

        fun parse(raw: Int): J1939Id {
            val priority = (raw ushr 26) and 0x07
            val dp = (raw ushr DATA_PAGE_BIT) and 0x01
            val pf = (raw ushr 16) and 0xFF
            val ps = (raw ushr 8) and 0xFF
            val source = raw and 0xFF
            val pgn = if (pf < 240) {
                (dp shl 16) or (pf shl 8)
            } else {
                (dp shl 16) or (pf shl 8) or ps
            }
            val destination = if (pf < 240) ps else null
            return J1939Id(priority, pgn, destination, source)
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

    /** Clears previously active codes when requested. Never request it as a read. */
    const val DM3_CLEAR_DTC = 0x00FECC
    const val DM4_FREEZE_FRAME = 0x00FECD

    /** Clears active codes when requested. Never request it as a read. */
    const val DM11_CLEAR_DTC = 0x00FED3
    const val DM12_EMISSIONS_DTC = 0x00FED4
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
         * and sometimes all zeros (SPN 0, FMI 0). The second byte is covered by
         * neither field, so it is not part of the test. Treating either as a
         * real fault shows phantom codes on a healthy ECU.
         */
        fun isPlaceholder(spn: Int, fmi: Int): Boolean =
            (spn == 0x7FFFF && fmi == 31) || (spn == 0 && fmi == 0)

        fun parse(bytes: ByteArray, offset: Int = 0): J1939Dtc {
            require(bytes.size >= offset + 4)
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
            val lampByte = data.getOrNull(0)?.toInt()?.and(0xFF) ?: 0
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
        if (data.size < 8) return null
        val control = data[0].toInt() and 0xFF
        return when (control) {
            CONTROL_BYTE_RTS -> J1939Tp.RequestToSend(
                messageSize = (data[1].toInt() and 0xFF) or ((data[2].toInt() and 0xFF) shl 8),
                packets = data[3].toInt() and 0xFF,
                maxPacketsPerCts = data[4].toInt() and 0xFF,
                pgn = pgnFromBytes(data),
            )
            CONTROL_BYTE_CTS -> J1939Tp.ClearToSend(
                packets = data[1].toInt() and 0xFF,
                nextPacket = data[2].toInt() and 0xFF,
                pgn = pgnFromBytes(data),
            )
            CONTROL_BYTE_EOMA -> J1939Tp.EndOfMsgAck(
                messageSize = (data[1].toInt() and 0xFF) or ((data[2].toInt() and 0xFF) shl 8),
                packets = data[3].toInt() and 0xFF,
                pgn = pgnFromBytes(data),
            )
            CONTROL_BYTE_BAM -> J1939Tp.Bam(
                messageSize = (data[1].toInt() and 0xFF) or ((data[2].toInt() and 0xFF) shl 8),
                packets = data[3].toInt() and 0xFF,
                pgn = pgnFromBytes(data),
            )
            CONTROL_BYTE_ABORT -> J1939Tp.Abort(
                reason = data[1].toInt() and 0xFF,
                pgn = pgnFromBytes(data),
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

/** Reassembles J1939 TP.DT packets for a multi-packet PGN. */
class J1939Reassembler(private val expectedPackets: Int, private val totalBytes: Int) {
    private val packets = mutableMapOf<Int, ByteArray>()

    fun accept(sequence: Int, data: ByteArray): Boolean {
        if (sequence !in 1..expectedPackets) return false
        packets[sequence] = data.copyOf()
        return packets.size >= expectedPackets
    }

    fun assemble(): ByteArray? {
        if (totalBytes <= 0 || expectedPackets != (totalBytes - 1) / 7 + 1) return null
        if (packets.size < expectedPackets) return null
        val out = mutableListOf<Byte>()
        for (seq in 1..expectedPackets) {
            val packet = packets[seq] ?: return null
            val requiredBytes = minOf(7, totalBytes - (seq - 1) * 7)
            if (packet.size < requiredBytes) return null
            out.addAll(packet.take(requiredBytes))
        }
        return out.toByteArray()
    }

    val receivedPackets: Int get() = packets.size
}
