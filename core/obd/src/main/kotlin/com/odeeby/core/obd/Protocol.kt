package com.odeeby.core.obd

/**
 * Every protocol the vLinker MC+ can select.
 *
 * The STN preset numbering for MS-CAN and SW-CAN is *disputed*: OBDLink's
 * official reference says 51-54 = MS-CAN and 61-64 = SW-CAN, while an earlier
 * project used the opposite. Both maps are shipped as data; the correct one is
 * pinned by the owner after running the adapter self-test on real vehicles.
 * Nothing may assume one map is right.
 */
enum class BusFamily {
    J1850_PWM,
    J1850_VPW,
    ISO_9141_2,
    KWP2000,
    CAN_11BIT,
    CAN_29BIT,
    J1939,
    USER_CAN,
    MS_CAN,
    SW_CAN,
    UNKNOWN,
}

enum class ProtocolSource {
    /** ELM327 ATSP number (0-C). */
    ELM,

    /** STN/OBDLink STP preset number (31-64). */
    STN,

    /** Vgate VT macro preset. */
    VT,
}

/** How confident the project is that a preset number maps to this bus. */
data class PresetMapping(
    val bus: BusFamily,
    val source: ProtocolSource,
    val preset: String,
    val description: String,
    val verifiedOnVehicle: Boolean = false,
    val sourceDocumented: Boolean = true,
    val note: String? = null,
)

/**
 * One selectable protocol entry. A single [id] is what the app remembers per
 * VIN; it is stable across releases even if the human-readable text changes.
 */
data class Protocol(
    val id: String,
    val displayName: String,
    val bus: BusFamily,
    val source: ProtocolSource,
    val preset: String,
    val description: String,
    val verifiedOnVehicle: Boolean = false,
    val sourceDocumented: Boolean = true,
) {
    /**
     * True when the adapter puts the given bytes on the bus as they are. The
     * first byte is then the ISO-TP length, and the service only comes second.
     */
    val rawFrames: Boolean get() = Protocols.selectsRawFrames(Protocols.selectCommand(this)) == true
}

object Protocols {

    /** ELM327 ATSP presets from the official ELM327 datasheet. */
    val elmPresets: List<Protocol> = listOf(
        Protocol("elm-0", "Automatic", BusFamily.UNKNOWN, ProtocolSource.ELM, "0", "ATSP0 automatic search"),
        Protocol("elm-1", "SAE J1850 PWM", BusFamily.J1850_PWM, ProtocolSource.ELM, "1", "41.6 kbit/s"),
        Protocol("elm-2", "SAE J1850 VPW", BusFamily.J1850_VPW, ProtocolSource.ELM, "2", "10.4 kbit/s"),
        Protocol("elm-3", "ISO 9141-2", BusFamily.ISO_9141_2, ProtocolSource.ELM, "3", "5-baud init, K-line"),
        Protocol("elm-4", "ISO 14230-4 KWP (5 baud)", BusFamily.KWP2000, ProtocolSource.ELM, "4", "KWP2000 5-baud init"),
        Protocol("elm-5", "ISO 14230-4 KWP (fast)", BusFamily.KWP2000, ProtocolSource.ELM, "5", "KWP2000 fast init"),
        Protocol("elm-6", "ISO 15765-4 CAN 11/500", BusFamily.CAN_11BIT, ProtocolSource.ELM, "6", "11-bit, 500 kbit/s"),
        Protocol("elm-7", "ISO 15765-4 CAN 29/500", BusFamily.CAN_29BIT, ProtocolSource.ELM, "7", "29-bit, 500 kbit/s"),
        Protocol("elm-8", "ISO 15765-4 CAN 11/250", BusFamily.CAN_11BIT, ProtocolSource.ELM, "8", "11-bit, 250 kbit/s"),
        Protocol("elm-9", "ISO 15765-4 CAN 29/250", BusFamily.CAN_29BIT, ProtocolSource.ELM, "9", "29-bit, 250 kbit/s"),
        Protocol("elm-a", "SAE J1939", BusFamily.J1939, ProtocolSource.ELM, "A", "29-bit, 250 kbit/s"),
        Protocol("elm-b", "User CAN 1", BusFamily.USER_CAN, ProtocolSource.ELM, "B", "ATPB, default 125 kbit/s 11-bit"),
        Protocol("elm-c", "User CAN 2", BusFamily.USER_CAN, ProtocolSource.ELM, "C", "ATPP 2E/2F, default 50 kbit/s"),
    )

    /**
     * STN presets on HS-CAN: 31-36 and 41-42. OBDLink FRPM reference, 8.6.
     * 31 = ISO 11898 raw 11/500, 32 = ISO 11898 raw 29/500,
     * 33 = ISO 15765 11/500, 34 = ISO 15765 29/500,
     * 35 = ISO 15765 11/250, 36 = ISO 15765 29/250,
     * 41 = J1939 with 11-bit transmit, 42 = J1939 with 29-bit transmit.
     */
    val stnHsCanPresets: List<Protocol> = listOf(
        Protocol("stn-31", "STN ISO 11898 raw 11/500", BusFamily.CAN_11BIT, ProtocolSource.STN, "31", "raw CAN, 11-bit, 500 kbit/s"),
        Protocol("stn-32", "STN ISO 11898 raw 29/500", BusFamily.CAN_29BIT, ProtocolSource.STN, "32", "raw CAN, 29-bit, 500 kbit/s"),
        Protocol("stn-33", "STN ISO 15765 11/500", BusFamily.CAN_11BIT, ProtocolSource.STN, "33", "ISO-TP, 11-bit, 500 kbit/s"),
        Protocol("stn-34", "STN ISO 15765 29/500", BusFamily.CAN_29BIT, ProtocolSource.STN, "34", "ISO-TP, 29-bit, 500 kbit/s"),
        Protocol("stn-35", "STN ISO 15765 11/250", BusFamily.CAN_11BIT, ProtocolSource.STN, "35", "ISO-TP, 11-bit, 250 kbit/s"),
        Protocol("stn-36", "STN ISO 15765 29/250", BusFamily.CAN_29BIT, ProtocolSource.STN, "36", "ISO-TP, 29-bit, 250 kbit/s"),
        Protocol("stn-41", "STN J1939 (11-bit transmit)", BusFamily.J1939, ProtocolSource.STN, "41", "J1939, 250 kbit/s, 11-bit transmit"),
        Protocol("stn-42", "STN J1939 (29-bit transmit)", BusFamily.J1939, ProtocolSource.STN, "42", "J1939, 250 kbit/s, 29-bit transmit"),
    )

    /**
     * OBDLink's official FRPM mapping: 51-54 = MS-CAN (125 kbit/s, pins 3/11).
     * This is the documented mapping; [swCanFirstMapping] is the disputed
     * alternative kept so both can be exercised on the self-test screen.
     */
    val stnMsCanPresetsOfficial: List<Protocol> = listOf(
        stn("51", "STN MS-CAN 11/125 (official)", BusFamily.MS_CAN, "MS-CAN, 11-bit, 125 kbit/s, pins 3/11"),
        stn("52", "STN MS-CAN 29/125 (official)", BusFamily.MS_CAN, "MS-CAN, 29-bit, 125 kbit/s, pins 3/11"),
        stn("53", "STN MS-CAN 11/125 ISO-TP (official)", BusFamily.MS_CAN, "MS-CAN ISO-TP, 11-bit, 125 kbit/s"),
        stn("54", "STN MS-CAN 29/125 ISO-TP (official)", BusFamily.MS_CAN, "MS-CAN ISO-TP, 29-bit, 125 kbit/s"),
    )

    /** OBDLink's official FRPM mapping: 61-64 = SW-CAN/GMLAN (33.3 kbit/s, pin 1). */
    val stnSwCanPresetsOfficial: List<Protocol> = listOf(
        stn("61", "STN SW-CAN 11/33.3 (official)", BusFamily.SW_CAN, "SW-CAN/GMLAN, 11-bit, 33.3 kbit/s, pin 1"),
        stn("62", "STN SW-CAN 29/33.3 (official)", BusFamily.SW_CAN, "SW-CAN/GMLAN, 29-bit, 33.3 kbit/s, pin 1"),
        stn("63", "STN SW-CAN 11/33.3 ISO-TP (official)", BusFamily.SW_CAN, "SW-CAN ISO-TP, 11-bit, 33.3 kbit/s"),
        stn("64", "STN SW-CAN 29/33.3 ISO-TP (official)", BusFamily.SW_CAN, "SW-CAN ISO-TP, 29-bit, 33.3 kbit/s"),
    )

    /**
     * Disputed alternative: the earlier puthus project used 51-54 for
     * SW-CAN and 61-64 for MS-CAN. Kept as data so the self-test can compare
     * both on a real vehicle. These are explicitly marked unverified.
     */
    val stnMsCanPresetsSwapped: List<Protocol> = stnSwCanPresetsOfficial.map { p ->
        p.copy(
            id = p.id + "-swapped",
            displayName = p.displayName.replace("SW-CAN", "MS-CAN") + " [swapped map]",
            bus = BusFamily.MS_CAN,
            description = p.description.replace("SW-CAN", "MS-CAN"),
            verifiedOnVehicle = false,
            sourceDocumented = false,
        )
    }

    val stnSwCanPresetsSwapped: List<Protocol> = stnMsCanPresetsOfficial.map { p ->
        p.copy(
            id = p.id + "-swapped",
            displayName = p.displayName.replace("MS-CAN", "SW-CAN") + " [swapped map]",
            bus = BusFamily.SW_CAN,
            description = p.description.replace("MS-CAN", "SW-CAN"),
            verifiedOnVehicle = false,
            sourceDocumented = false,
        )
    }

    /** Vgate VT macro presets. Undocumented; probe, never require. */
    val vtPresets: List<Protocol> = listOf(
        Protocol(
            "vt-291",
            "VAG KWP1281 (VTP291)",
            BusFamily.KWP2000,
            ProtocolSource.VT,
            "291",
            "VAG KWP1281 on K-line; only present on firmware that supports it",
            sourceDocumented = false,
        ),
    )

    private fun stn(preset: String, name: String, bus: BusFamily, description: String): Protocol =
        Protocol(
            id = "stn-$preset",
            displayName = name,
            bus = bus,
            source = ProtocolSource.STN,
            preset = preset,
            description = description,
            sourceDocumented = true,
        )

    /**
     * All presets in the order the full detection sweep tries them.
     *
     * The official OBDLink mapping is used for MS-CAN/SW-CAN here. The
     * disputed alternative is deliberately not part of the automatic sweep:
     * it is exercised only from the self-test screen so the owner can compare
     * both on a real vehicle before pinning the verified map.
     */
    val all: List<Protocol> = buildList {
        addAll(elmPresets)
        addAll(stnHsCanPresets)
        addAll(stnMsCanPresetsOfficial)
        addAll(stnSwCanPresetsOfficial)
        addAll(vtPresets)
    }

    /** Both STN maps, for the adapter self-test screen only. */
    val allWithSwappedStnMap: List<Protocol> = buildList {
        addAll(all)
        addAll(stnMsCanPresetsSwapped)
        addAll(stnSwCanPresetsSwapped)
    }

    /**
     * The list the Adapter & Protocol Self-Test sweeps: every known preset,
     * including both disputed STN mappings, so the owner can compare them on a
     * real Ford/Mazda or GM and pin the verified one. Read-only probes only.
     */
    val selfTestPresets: List<Protocol> = allWithSwappedStnMap

    fun byId(id: String): Protocol? =
        (all + stnMsCanPresetsSwapped + stnSwCanPresetsSwapped).firstOrNull { it.id == id }

    /**
     * The AT command that selects a preset. VT presets use a vendor macro
     * that only some firmware understands; the caller must treat "?" as
     * "unsupported" rather than an error.
     */
    fun selectCommand(protocol: Protocol): String = when (protocol.source) {
        ProtocolSource.ELM -> "ATSP${protocol.preset}"
        ProtocolSource.STN -> "STP${protocol.preset}"
        ProtocolSource.VT -> "VTP${protocol.preset}"
    }

    /** STN presets where the adapter adds the ISO-TP or J1939 framing itself. */
    private val framedStnPresets =
        setOf("11", "12", "21", "22", "23", "24", "25", "33", "34", "35", "36", "41", "42", "53", "54", "63", "64")

    /**
     * Whether an adapter command switches to raw CAN frames, or null when it
     * selects no protocol. A preset nobody documented counts as raw, because
     * then nothing is known about what its first byte means. ELM protocols B
     * and C carry raw frames unless a programmable parameter says otherwise.
     */
    fun selectsRawFrames(command: String): Boolean? {
        val text = command.trim().uppercase().replace(" ", "")
        val stn = text.removePrefix("STP")
        val elm = text.removePrefix("ATSP")
        return when {
            stn != text && stn.isNotEmpty() && stn.all { it.isDigit() } -> stn !in framedStnPresets
            elm != text && elm.isNotEmpty() -> 'B' in elm || 'C' in elm
            else -> null
        }
    }
}
