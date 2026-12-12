package com.odeeby.core.obd

/**
 * ISO 15765-2 (ISO-TP) framing.
 *
 * Handles single frames, first frames, consecutive frames and flow-control
 * frames with either normal addressing or an extra target address byte.
 * Reassembly rejects gaps and overflow. The enclosing exchange owns timeouts.
 */
sealed interface IsoTpFrame {
    data class Single(
        val dataLength: Int,
        val data: ByteArray,
        val extendedAddress: Int? = null,
    ) : IsoTpFrame {
        override fun equals(other: Any?): Boolean =
            other is Single && dataLength == other.dataLength &&
                data.contentEquals(other.data) && extendedAddress == other.extendedAddress

        override fun hashCode(): Int =
            31 * (31 * dataLength + data.contentHashCode()) + (extendedAddress ?: 0)
    }

    data class First(
        val totalLength: Int,
        val data: ByteArray,
        val extendedAddress: Int? = null,
    ) : IsoTpFrame {
        override fun equals(other: Any?): Boolean =
            other is First && totalLength == other.totalLength &&
                data.contentEquals(other.data) && extendedAddress == other.extendedAddress

        override fun hashCode(): Int =
            31 * (31 * totalLength + data.contentHashCode()) + (extendedAddress ?: 0)
    }

    data class Consecutive(
        val sequence: Int,
        val data: ByteArray,
        val extendedAddress: Int? = null,
    ) : IsoTpFrame {
        override fun equals(other: Any?): Boolean =
            other is Consecutive && sequence == other.sequence &&
                data.contentEquals(other.data) && extendedAddress == other.extendedAddress

        override fun hashCode(): Int =
            31 * (31 * sequence + data.contentHashCode()) + (extendedAddress ?: 0)
    }

    data class FlowControl(
        val flag: FlowFlag,
        val blockSize: Int,
        val separationTimeMs: Int,
        val extendedAddress: Int? = null,
    ) : IsoTpFrame

    enum class FlowFlag { CONTINUE, WAIT, OVERFLOW }
}

object IsoTpCodec {

    const val MAX_CLASSIC_PAYLOAD = 4095
    const val MAX_CAN_FD_PAYLOAD = 4 * 1024 * 1024 // Not supported by MC+; documented limit only.

    /**
     * Parses one CAN data field into an ISO-TP frame.
     *
     * @param data CAN payload, 8 bytes for classic CAN.
     * @param extendedAddressing true for ISO-TP with the target address
     *        in the first payload byte (ISO 15765-2 extended addressing).
     */
    fun parse(
        data: ByteArray,
        extendedAddressing: Boolean = false,
    ): IsoTpFrame? {
        if (data.isEmpty() || data.size > 8) return null
        val offset = if (extendedAddressing) 1 else 0
        if (data.size <= offset) return null
        val ext = if (extendedAddressing) data[0].toInt() and 0xFF else null
        val pci = data[offset].toInt() and 0xFF
        return when (pci ushr 4) {
            0x0 -> parseSingle(data, offset, ext)
            0x1 -> parseFirst(data, offset, ext)
            0x2 -> parseConsecutive(data, offset, ext)
            0x3 -> parseFlowControl(data, offset, ext)
            else -> null
        }
    }

    private fun parseSingle(data: ByteArray, offset: Int, ext: Int?): IsoTpFrame? {
        val length = data[offset].toInt() and 0x0F
        if (length == 0) return null
        if (data.size < offset + 1 + length) return null
        return IsoTpFrame.Single(length, data.copyOfRange(offset + 1, offset + 1 + length), ext)
    }

    private fun parseFirst(data: ByteArray, offset: Int, ext: Int?): IsoTpFrame? {
        if (data.size != 8) return null
        val length = ((data[offset].toInt() and 0x0F) shl 8) or (data[offset + 1].toInt() and 0xFF)
        if (length < 8 - offset) return null
        val firstData = data.copyOfRange(offset + 2, data.size)
        return IsoTpFrame.First(length, firstData, ext)
    }

    private fun parseConsecutive(data: ByteArray, offset: Int, ext: Int?): IsoTpFrame? {
        if (data.size <= offset + 1) return null
        val seq = data[offset].toInt() and 0x0F
        return IsoTpFrame.Consecutive(seq, data.copyOfRange(offset + 1, data.size), ext)
    }

    private fun parseFlowControl(data: ByteArray, offset: Int, ext: Int?): IsoTpFrame? {
        if (data.size < offset + 3) return null
        val flag = when (data[offset].toInt() and 0x0F) {
            0 -> IsoTpFrame.FlowFlag.CONTINUE
            1 -> IsoTpFrame.FlowFlag.WAIT
            2 -> IsoTpFrame.FlowFlag.OVERFLOW
            else -> return null
        }
        return IsoTpFrame.FlowControl(
            flag = flag,
            blockSize = data[offset + 1].toInt() and 0xFF,
            separationTimeMs = data[offset + 2].toInt() and 0xFF,
            extendedAddress = ext,
        )
    }

    /** Builds a single-frame payload for a short request. */
    fun singleFrame(payload: ByteArray, extendedAddress: Int? = null): ByteArray {
        val prefix = addressPrefix(extendedAddress)
        require(payload.size in 1..(7 - prefix.size)) { "Payload does not fit a classic CAN single frame" }
        val pci = (payload.size and 0x0F).toByte()
        return prefix + byteArrayOf(pci) + payload
    }

    /** Builds the first frame of a multi-frame message. */
    fun firstFrame(payload: ByteArray, extendedAddress: Int? = null): ByteArray {
        val prefix = addressPrefix(extendedAddress)
        require(payload.size in (8 - prefix.size)..MAX_CLASSIC_PAYLOAD) { "Invalid classic CAN multi-frame length" }
        val length = payload.size
        val pci = byteArrayOf(
            (0x10 or ((length ushr 8) and 0x0F)).toByte(),
            (length and 0xFF).toByte(),
        )
        val firstDataLength = 6 - prefix.size
        return prefix + pci + payload.copyOfRange(0, minOf(firstDataLength, payload.size))
    }

    /** Builds consecutive frames for the remainder of a multi-frame message. */
    fun consecutiveFrames(payload: ByteArray, extendedAddress: Int? = null): List<ByteArray> {
        val prefix = addressPrefix(extendedAddress)
        require(payload.size in (8 - prefix.size)..MAX_CLASSIC_PAYLOAD) { "Invalid classic CAN multi-frame length" }
        val frames = mutableListOf<ByteArray>()
        var offset = 6 - prefix.size
        var sequence = 1
        while (offset < payload.size) {
            val end = minOf(offset + 7 - prefix.size, payload.size)
            val chunk = payload.copyOfRange(offset, end)
            frames.add(prefix + byteArrayOf((0x20 or (sequence and 0x0F)).toByte()) + chunk)
            offset = end
            sequence = (sequence + 1) and 0x0F
        }
        return frames
    }

    private fun addressPrefix(address: Int?): ByteArray {
        if (address == null) return ByteArray(0)
        require(address in 0..255)
        return byteArrayOf(address.toByte())
    }

    fun flowControlFrame(
        flag: IsoTpFrame.FlowFlag,
        blockSize: Int = 0,
        separationTimeMs: Int = 0,
        extendedAddress: Int? = null,
    ): ByteArray {
        val prefix = addressPrefix(extendedAddress)
        val flagByte = when (flag) {
            IsoTpFrame.FlowFlag.CONTINUE -> 0x30
            IsoTpFrame.FlowFlag.WAIT -> 0x31
            IsoTpFrame.FlowFlag.OVERFLOW -> 0x32
        }
        return prefix + byteArrayOf(flagByte.toByte(), blockSize.toByte(), separationTimeMs.toByte())
    }
}

sealed interface ReassemblyResult {
    data class Complete(val payload: ByteArray) : ReassemblyResult {
        override fun equals(other: Any?): Boolean =
            other is Complete && payload.contentEquals(other.payload)

        override fun hashCode(): Int = payload.contentHashCode()
    }

    data class InProgress(val receivedBytes: Int, val totalBytes: Int) : ReassemblyResult
    data class Failed(val reason: String) : ReassemblyResult
}

/**
 * Stateful reassembler for one ISO-TP message.
 *
 * Feed frames with [accept]. The first frame establishes the expected length;
 * consecutive frames must arrive with the correct sequence number and enough
 * bytes to finish. Sequence wrap 0x0F -> 0x00 is handled.
 */
class IsoTpReassembler(
    private val extendedAddressing: Boolean = false,
    private val maxPayload: Int = IsoTpCodec.MAX_CLASSIC_PAYLOAD,
) {
    private val dataCapacity = if (extendedAddressing) 6 else 7
    private var target: Int? = null
    private var expectedLength = -1
    private var buffer = ByteArray(0)
    private var nextSequence = 1

    fun reset() {
        target = null
        expectedLength = -1
        buffer = ByteArray(0)
        nextSequence = 1
    }

    fun accept(frame: IsoTpFrame): ReassemblyResult {
        return when (frame) {
            is IsoTpFrame.Single -> {
                reset()
                val valid = frame.dataLength in 1..minOf(maxPayload, dataCapacity) &&
                    (frame.extendedAddress != null) == extendedAddressing && frame.dataLength <= frame.data.size
                if (!valid) {
                    ReassemblyResult.Failed("Single frame declares ${frame.dataLength} bytes but carries ${frame.data.size}")
                } else {
                    ReassemblyResult.Complete(frame.data.copyOf(frame.dataLength))
                }
            }
            is IsoTpFrame.First -> startFirst(frame)
            is IsoTpFrame.Consecutive -> acceptConsecutive(frame)
            is IsoTpFrame.FlowControl -> ReassemblyResult.Failed("Unexpected flow-control frame during reassembly")
        }
    }

    private fun startFirst(frame: IsoTpFrame.First): ReassemblyResult {
        reset()
        val limit = minOf(maxPayload, IsoTpCodec.MAX_CLASSIC_PAYLOAD)
        if (frame.totalLength !in (dataCapacity + 1)..limit || frame.data.size != dataCapacity - 1 ||
            (frame.extendedAddress != null) != extendedAddressing
        ) {
            return ReassemblyResult.Failed("Invalid first frame for ${frame.totalLength} bytes (limit $limit)")
        }
        target = frame.extendedAddress
        expectedLength = frame.totalLength
        buffer = frame.data.copyOf()
        return ReassemblyResult.InProgress(buffer.size, expectedLength)
    }

    private fun acceptConsecutive(frame: IsoTpFrame.Consecutive): ReassemblyResult {
        if (expectedLength < 0) {
            return ReassemblyResult.Failed("Consecutive frame without a first frame")
        }
        if (frame.sequence != nextSequence) {
            val expected = nextSequence
            reset()
            return ReassemblyResult.Failed("Sequence error: expected $expected, got ${frame.sequence}")
        }
        val remaining = expectedLength - buffer.size
        if (frame.extendedAddress != target || frame.data.size !in minOf(remaining, dataCapacity)..dataCapacity) {
            reset()
            return ReassemblyResult.Failed("Address changed or consecutive frame is truncated")
        }
        nextSequence = (nextSequence + 1) and 0x0F
        val take = minOf(remaining, frame.data.size)
        buffer += frame.data.copyOf(take)
        return if (buffer.size >= expectedLength) {
            val complete = buffer.copyOf(expectedLength)
            reset()
            ReassemblyResult.Complete(complete)
        } else {
            ReassemblyResult.InProgress(buffer.size, expectedLength)
        }
    }
}
