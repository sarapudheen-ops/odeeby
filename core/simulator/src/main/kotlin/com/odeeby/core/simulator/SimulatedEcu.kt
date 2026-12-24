package com.odeeby.core.simulator

/**
 * A stateful simulated ECU.
 *
 * Models the behaviour the app must survive: sessions, security access
 * seed/key, negative response codes, response-pending (7F xx 78), busy (21),
 * silence, and correct ISO-TP / KWP framing.
 */
interface SimulatedEcu {
    val protocolId: String
    val name: String

    /** True when this ECU listens on [header] under the current routing. */
    fun accepts(header: String?): Boolean

    /** The header this ECU answers with under the current routing. */
    fun responseHeader(requestHeader: String?): String

    /**
     * Handles one request payload. Returns null when the ECU stays silent
     * (unknown service, wrong session, etc.).
     */
    fun handle(request: ByteArray, header: String?): ByteArray?
}

/**
 * The trouble codes a simulated ECU carries, one list per OBD mode.
 *
 * Grouped so the ECU constructor stays within detekt's parameter limit and so
 * a test can say exactly which list a code belongs to.
 */
data class Codes(
    val stored: List<String> = emptyList(),
    val pending: List<String> = emptyList(),
    val permanent: List<String> = emptyList(),
    /**
     * When set, the stored-codes request (03) is answered with these hex bytes
     * instead of [stored]. Lets a test drive a malformed or negative answer
     * through the whole read path.
     */
    val storedAnswer: String? = null,
)

/** A minimal ELM OBD-II ECU: mode 01, 02, 03, 07, 09. */
class ObdEcu(
    override val protocolId: String = "elm-6",
    override val name: String = "Engine",
    private val vin: String = "1HGCM82633A004352",
    /** What this ECU stores as stored (03), pending (07) and permanent (0A) codes. */
    private val codes: Codes = Codes(stored = listOf("P0301")),
    private val rpm: Int = 750,
    private val speed: Int = 0,
    private val coolantC: Int = 90,
    /**
     * The id this ECU answers with: 7E8 for the engine, 7E9 for the
     * transmission. The adapter, not the ECU, turns it into a legacy header.
     */
    private val canResponseId: String = "7E8",
    private val mode06MoreMids: Boolean = false,
) : SimulatedEcu {

    /** Allows a test to vary fixed-field ECU-name responses without widening the constructor. */
    var reportedEcuName: String = "ECM"

    /** Keeps the MID bitmap available while withholding its test records. */
    var mode06ResultsAvailable: Boolean = true

    var unansweredPids: Set<Int> = emptySet()
    var supportedPidsAvailable: Boolean = true
    var storedCodesAvailable: Boolean = true
    var vehicleInfoAvailable: Boolean = true

    /**
     * Shorthand for the common case of naming only the stored codes, which most
     * tests care about. Use the primary constructor to set pending or permanent
     * codes as well.
     */
    constructor(
        protocolId: String = "elm-6",
        name: String = "Engine",
        dtc: List<String> = listOf("P0301"),
        rpm: Int = 750,
        speed: Int = 0,
        coolantC: Int = 90,
        canResponseId: String = "7E8",
    ) : this(protocolId, name, vin = "1HGCM82633A004352", codes = Codes(stored = dtc), rpm, speed, coolantC, canResponseId)

    /**
     * Legacy buses carry no count byte and may use one message per line. The
     * fixture names its protocol after the bus (`elm-3` is ISO 9141-2), so the
     * message shape follows the protocol rather than another constructor flag.
     */
    private val legacy: Boolean get() =
        protocolId.removePrefix("elm-").firstOrNull() in setOf('1', '2', '3', '4', '5')

    override fun accepts(header: String?): Boolean =
        header == null || header == "7E0" || header in FUNCTIONAL_HEADERS || header == "686AF101" || header == "686AF118"

    override fun responseHeader(requestHeader: String?): String = canResponseId

    override fun handle(request: ByteArray, header: String?): ByteArray? {
        if (request.isEmpty()) return null
        val mode = request[0].toInt() and 0xFF
        return when (mode) {
            0x01 -> handleMode01(request)
            0x02 -> handleMode02(request)
            0x03 -> if (storedCodesAvailable) {
                codes.storedAnswer?.let(com.odeeby.core.obd.Hex::decode) ?: encodeDtcs(0x43, codes.stored)
            } else {
                null
            }
            0x07 -> encodeDtcs(0x47, codes.pending)
            0x0A -> encodeDtcs(0x4A, codes.permanent)
            0x09 -> if (vehicleInfoAvailable) handleMode09(request) else null
            0x04 -> byteArrayOf(0x44)
            // 0600 advertises MID 0x01; the optional next page advertises
            // MID 0x21 so tests can prove per-ECU bitmap walking.
            0x06 -> when (request.getOrNull(1)?.toInt()?.and(0xFF)) {
                0x00 -> byteArrayOf(0x46, 0x00, 0x80.toByte(), 0x00, 0x00, if (mode06MoreMids) 1 else 0)
                0x20 -> if (mode06MoreMids) {
                    byteArrayOf(0x46, 0x20, 0x80.toByte(), 0x00, 0x00, 0x00)
                } else {
                    null
                }
                else -> if (mode06ResultsAvailable) {
                    byteArrayOf(0x46, 0x01, 0x01, 0x09, 0x00, 0x64, 0x00, 0x50, 0x00, 0xC8.toByte())
                } else {
                    null
                }
            }
            else -> null
        }
    }

    private fun handleMode01(request: ByteArray): ByteArray? {
        val pid = request.getOrNull(1)?.toInt()?.and(0xFF) ?: return null
        if (pid in unansweredPids || (!supportedPidsAvailable && pid and 0x1F == 0)) return null
        val data = when (pid) {
            // Advertises 01, 04, 05, 0C, 0D and 0F, then says "no more pages".
            0x00 -> byteArrayOf(0x98.toByte(), 0x18, 0x00, 0x00)
            0x20 -> byteArrayOf(0x00, 0x00, 0x00, 0x00)
            // MIL off, no stored codes, spark engine: A/B as the capture
            // 41 01 00 07 67 00. The three continuous monitors are supported
            // and complete (bits 4-6 of B clear), and every non-continuous
            // monitor in C is supported and complete (D is zero).
            0x01 -> byteArrayOf(0x00, 0x07, 0x67, 0x00)
            0x0C -> {
                val raw = rpm * 4
                byteArrayOf(((raw ushr 8) and 0xFF).toByte(), (raw and 0xFF).toByte())
            }
            0x0D -> byteArrayOf(speed.toByte())
            0x05 -> byteArrayOf((coolantC + 40).toByte())
            0x04 -> byteArrayOf(0x1A)
            0x0F -> byteArrayOf(0x32)
            else -> return null
        }
        return byteArrayOf(0x41, pid.toByte()) + data
    }

    /**
     * Mode 02 is "02 <PID> <frame>". PID 00 is the supported-PID bitmap,
     * PID 02 is the stored DTC, and the value PIDs reuse the mode 01 data.
     */
    private fun handleMode02(request: ByteArray): ByteArray? {
        val pid = request.getOrNull(1)?.toInt()?.and(0xFF) ?: return null
        val frame = request.getOrNull(2)?.toInt()?.and(0xFF) ?: return null
        if (frame != 0) return null
        val data = when (pid) {
            0x00 -> byteArrayOf(0x40.toByte(), 0x10, 0x00, 0x00)
            0x02 -> codes.stored.firstOrNull()?.let { encodeDtc(it) } ?: ByteArray(2)
            0x0C -> {
                val raw = rpm * 4
                byteArrayOf(((raw ushr 8) and 0xFF).toByte(), (raw and 0xFF).toByte())
            }
            else -> return null
        }
        return byteArrayOf(0x42, pid.toByte(), frame.toByte()) + data
    }

    private fun handleMode09(request: ByteArray): ByteArray? {
        val pid = request.getOrNull(1)?.toInt()?.and(0xFF) ?: return null
        if (pid == 0x00) return byteArrayOf(0x49, 0x00, 0x55, 0x55, 0x55, 0x55)
        if (legacy) return legacyMode09(pid)
        return when (pid) {
            0x02 -> {
                val vinBytes = vin.toByteArray(Charsets.US_ASCII)
                byteArrayOf(0x49, 0x02, 0x01) + vinBytes
            }
            0x04 -> {
                val cal = "CAL-001".toByteArray(Charsets.US_ASCII)
                byteArrayOf(0x49, 0x04, 0x01) + cal
            }
            0x06 -> byteArrayOf(0x49, 0x06, 0x01, 0x12, 0x34, 0x56, 0x78)
            0x0A -> {
                val name = reportedEcuName.toByteArray(Charsets.US_ASCII)
                byteArrayOf(0x49, 0x0A, 0x01) + name
            }
            else -> null
        }
    }

    /**
     * Legacy mode 09. The message-count PID answers with the number of data
     * messages; each data message is "49 <pid> <n> <bytes>" and holds at most
     * four bytes (VIN) or one 16-byte item (calibration id).
     *
     * One request can produce several messages, so this returns them joined
     * by the separators the adapter prints between them.
     */
    private fun legacyMode09(pid: Int): ByteArray? {
        val countPid = when (pid) {
            0x01, 0x02 -> 0x01
            0x03, 0x04 -> 0x03
            0x05, 0x06 -> 0x05
            0x09, 0x0A -> 0x09
            else -> return null
        }
        if (pid == countPid) {
            val count = when (pid) {
                0x01 -> (vin.length + 3) / 4
                0x03 -> 1
                0x05 -> 1
                else -> 1
            }
            return byteArrayOf(0x49, pid.toByte(), count.toByte())
        }
        return when (pid) {
            0x02 -> {
                val data = vin.toByteArray(Charsets.US_ASCII)
                val messages = data.toList().chunked(4).mapIndexed { index, chunk ->
                    byteArrayOf(0x49, 0x02, (index + 1).toByte()) + chunk.toByteArray()
                }
                joinMessages(messages)
            }
            0x04 -> byteArrayOf(0x49, 0x04, 0x01) + "CAL-001".toByteArray(Charsets.US_ASCII)
            0x06 -> byteArrayOf(0x49, 0x06, 0x01, 0x12, 0x34, 0x56, 0x78)
            0x0A -> byteArrayOf(0x49, 0x0A, 0x01) + "ECM".toByteArray(Charsets.US_ASCII)
            else -> null
        }
    }

    /** Separator the fake prints between the messages of one legacy answer. */
    private fun joinMessages(messages: List<ByteArray>): ByteArray =
        messages.flatMapIndexed { index, message ->
            val list = message.toList()
            if (index == messages.lastIndex) list else list + MESSAGE_SEPARATOR
        }.toByteArray()

    private fun encodeDtcs(service: Int, codes: List<String>): ByteArray {
        val bytes = mutableListOf<Byte>()
        bytes.add(service.toByte())
        if (!legacy) bytes.add(codes.size.toByte())
        for (code in codes) {
            val b = encodeDtc(code)
            bytes.add(b[0])
            bytes.add(b[1])
        }
        return bytes.toByteArray()
    }

    companion object {
        /** The functional OBD request address of each bus, as ATSH takes it. */
        private val FUNCTIONAL_HEADERS = setOf("7DF", "DB33F1", "18DB33F1", "686AF1", "616AF1", "C233F1")

        /** 0xFF cannot occur in a mode 09 message, so the fake uses it as a break. */
        internal const val MESSAGE_SEPARATOR = 0xFF.toByte()

        /** Splits the messages of one legacy answer back apart. */
        fun splitMessages(payload: ByteArray): List<ByteArray> {
            val out = mutableListOf<ByteArray>()
            var current = mutableListOf<Byte>()
            for (byte in payload) {
                if (byte == MESSAGE_SEPARATOR) {
                    out.add(current.toByteArray())
                    current = mutableListOf()
                } else {
                    current.add(byte)
                }
            }
            if (current.isNotEmpty()) out.add(current.toByteArray())
            return out
        }
    }

    private fun encodeDtc(code: String): ByteArray {
        val system = when (code[0]) {
            'P' -> 0x00
            'C' -> 0x40
            'B' -> 0x80
            'U' -> 0xC0
            else -> 0x00
        }
        // Codes are written P0301, but the wire form is system bits in the top
        // two bits and a 14-bit number in the rest: P0301 -> 0x0301.
        val number = code.substring(1).toInt(16) and 0x3FFF
        return byteArrayOf(
            (system or ((number ushr 8) and 0x3F)).toByte(),
            (number and 0xFF).toByte(),
        )
    }
}

/**
 * A UDS ECU with session, security, response-pending and NRC modelling.
 *
 * The seed/key algorithm is a deliberately simple test algorithm. It is not
 * copied from any manufacturer and must never be used to write to a real ECU.
 */
class UdsEcu(
    override val protocolId: String = "stn-33",
    override val name: String = "ABS",
    private val physicalRequestHeader: String = "7E1",
    private val responseCanId: String = "7E9",
    private val functionalHeader: String = "7DF",
    private val dids: Map<Int, ByteArray> = mapOf(
        0xF190 to "WVWZZZ1JZXW000001".toByteArray(Charsets.US_ASCII),
        0xF187 to "5Q0907801".toByteArray(Charsets.US_ASCII),
        0xF191 to "HW01".toByteArray(Charsets.US_ASCII),
    ),
    val dtcStore: MutableList<UdsDtc> = mutableListOf(
        UdsDtc(0x012345, 0x01, 0x2F),
        UdsDtc(0x06789A, 0x08, 0x2F),
    ),
    var respondPendingOnSession: Boolean = false,
    var silentOnUnknown: Boolean = true,
) : SimulatedEcu {

    data class UdsDtc(val code: Int, val status: Int, val severity: Int)

    enum class Session(val id: Int) {
        DEFAULT(0x01),
        PROGRAMMING(0x02),
        EXTENDED(0x03),
    }

    var session: Session = Session.DEFAULT
        private set
    var securityUnlocked = false
        private set
    private var lastSeed: Int = 0
    private var sessionStartedAtMs: Long = 0
    private val routineResults = mutableMapOf<Int, ByteArray>()

    /** Every request that would have caused a physical write, for assertions. */
    val writesReceived = mutableListOf<ByteArray>()

    override fun accepts(header: String?): Boolean =
        header == null || header == functionalHeader || header == physicalRequestHeader || header == "18DB33F1"

    override fun responseHeader(requestHeader: String?): String = responseCanId

    override fun handle(request: ByteArray, header: String?): ByteArray? {
        if (request.isEmpty()) return null
        val sid = request[0].toInt() and 0xFF
        return when (sid) {
            0x10 -> handleSession(request)
            0x11 -> byteArrayOf(0x51, request.getOrElse(1) { 0 })
            0x3E -> if (request.getOrElse(1) { 0 }.toInt() and 0xFF == 0x00) byteArrayOf(0x7E, 0x00) else byteArrayOf(0x7E, 0x00)
            0x22 -> handleReadDid(request)
            0x2E -> handleWriteDid(request)
            0x19 -> handleReadDtc(request)
            0x14 -> handleClearDtc(request)
            0x27 -> handleSecurity(request)
            0x2F -> handleIoControl(request)
            0x31 -> handleRoutine(request)
            0x28 -> byteArrayOf(0x68, request.getOrElse(1) { 0 })
            0x85 -> byteArrayOf(0xC5.toByte(), request.getOrElse(1) { 0 })
            0x34, 0x35, 0x36, 0x37, 0x3D -> byteArrayOf(0x7F, sid.toByte(), 0x7F)
            else -> if (silentOnUnknown) null else byteArrayOf(0x7F, sid.toByte(), 0x11)
        }
    }

    private fun handleSession(request: ByteArray): ByteArray? {
        val target = request.getOrElse(1) { 0 }.toInt() and 0xFF
        val known = Session.values().firstOrNull { it.id == target }
        if (known == null) return byteArrayOf(0x7F, 0x10, 0x12)
        session = known
        sessionStartedAtMs = System.currentTimeMillis()
        val body = byteArrayOf(0x50, target.toByte(), 0x00, 0x32, 0x01, 0xF4.toByte())
        return if (respondPendingOnSession) {
            byteArrayOf(0x7F, 0x10, 0x78) + body
        } else {
            body
        }
    }

    private fun handleReadDid(request: ByteArray): ByteArray {
        if (request.size < 3) return byteArrayOf(0x7F, 0x22, 0x13)
        val did = ((request[1].toInt() and 0xFF) shl 8) or (request[2].toInt() and 0xFF)
        val data = dids[did]
        return if (data != null) {
            byteArrayOf(0x62, request[1], request[2]) + data
        } else {
            byteArrayOf(0x7F, 0x22, 0x31)
        }
    }

    private fun handleWriteDid(request: ByteArray): ByteArray {
        val did = ((request[1].toInt() and 0xFF) shl 8) or (request[2].toInt() and 0xFF)
        if (!securityUnlocked) return byteArrayOf(0x7F, 0x2E, 0x33)
        if (did in 0xF180..0xF19F && did != 0xF198 && did != 0xF199) {
            return byteArrayOf(0x7F, 0x2E, 0x31)
        }
        writesReceived.add(request.copyOf())
        return byteArrayOf(0x6E, request[1], request[2])
    }

    private fun handleReadDtc(request: ByteArray): ByteArray {
        return when (request.getOrElse(1) { 0 }.toInt() and 0xFF) {
            0x01 -> byteArrayOf(0x59, 0x01, 0x01, 0x00, 0x00, 0x00, dtcStore.size.toByte())
            0x02, 0x0A -> {
                val mask = request.getOrElse(2) { 0xFF.toByte() }.toInt() and 0xFF
                val matching = dtcStore.filter { it.status and mask != 0 }
                val body = mutableListOf<Byte>()
                body.add(0x59)
                body.add(request[1])
                body.add(0x01)
                for (d in matching) {
                    body.add(((d.code ushr 16) and 0xFF).toByte())
                    body.add(((d.code ushr 8) and 0xFF).toByte())
                    body.add((d.code and 0xFF).toByte())
                    body.add(d.status.toByte())
                }
                body.toByteArray()
            }
            0x06 -> {
                val body = mutableListOf<Byte>()
                body.add(0x59)
                body.add(0x06)
                body.add(((request.getOrElse(2) { 0 }.toInt() and 0xFF)).toByte())
                body.add(0x01)
                body.addAll(listOf<Byte>(0x12, 0x34, 0x56, 0x78, 0x01, 0x00, 0x28, 0x01, 0xF4.toByte()))
                body.toByteArray()
            }
            else -> byteArrayOf(0x7F, 0x19, 0x12)
        }
    }

    private fun handleClearDtc(request: ByteArray): ByteArray {
        if (session == Session.DEFAULT) return byteArrayOf(0x7F, 0x14, 0x7F)
        dtcStore.clear()
        writesReceived.add(request.copyOf())
        return byteArrayOf(0x54)
    }

    private fun handleSecurity(request: ByteArray): ByteArray {
        val sub = request.getOrElse(1) { 0 }.toInt() and 0xFF
        return when {
            sub % 2 == 1 -> {
                lastSeed = (0x1000..0xFFFF).random()
                byteArrayOf(0x67, sub.toByte(), (lastSeed ushr 8).toByte(), (lastSeed and 0xFF).toByte())
            }
            sub % 2 == 0 -> {
                val key = ((request.getOrElse(2) { 0 }.toInt() and 0xFF) shl 8) or
                    (request.getOrElse(3) { 0 }.toInt() and 0xFF)
                if (key == testKey(lastSeed)) {
                    securityUnlocked = true
                    byteArrayOf(0x67, sub.toByte())
                } else {
                    securityUnlocked = false
                    byteArrayOf(0x7F, 0x27, 0x35)
                }
            }
            else -> byteArrayOf(0x7F, 0x27, 0x12)
        }
    }

    private fun handleIoControl(request: ByteArray): ByteArray {
        if (!securityUnlocked) return byteArrayOf(0x7F, 0x2F, 0x33)
        writesReceived.add(request.copyOf())
        return byteArrayOf(0x6F, request.getOrElse(1) { 0 }, request.getOrElse(2) { 0 }, 0x00)
    }

    private fun handleRoutine(request: ByteArray): ByteArray {
        val sub = request.getOrElse(1) { 0 }.toInt() and 0xFF
        val routineId = ((request.getOrElse(2) { 0 }.toInt() and 0xFF) shl 8) or
            (request.getOrElse(3) { 0 }.toInt() and 0xFF)
        return when (sub) {
            0x01 -> {
                if (!securityUnlocked) return byteArrayOf(0x7F, 0x31, 0x33)
                writesReceived.add(request.copyOf())
                routineResults[routineId] = byteArrayOf(0x00)
                byteArrayOf(0x71, 0x01, request[2], request[3], 0x00)
            }
            0x03 -> byteArrayOf(0x71, 0x03, request[2], request[3], 0x00)
            0x02 -> {
                routineResults.remove(routineId)
                byteArrayOf(0x71, 0x02, request[2], request[3], 0x00)
            }
            else -> byteArrayOf(0x7F, 0x31, 0x12)
        }
    }

    companion object {
        /** Test-only seed/key. Never use for a real vehicle. */
        fun testKey(seed: Int): Int = (seed xor 0xA5A5) and 0xFFFF
    }
}
