package com.odeeby.core.obd

/**
 * What kind of frames a bus family carries.
 *
 * This is the one place that decides whether a protocol speaks ISO-TP on CAN
 * or a legacy K-line/J1850 format, because the two produce completely
 * different adapter output and different message shapes.
 */
enum class BusFraming {
    /** ISO 15765-2 on CAN: PCI bytes, first/consecutive frames, padding. */
    CAN,

    /** ISO 9141-2, KWP2000 or J1850: 3-byte header, data, check byte. */
    LEGACY,

    /** Nothing selected yet: the adapter's own output decides. */
    UNSPECIFIED,
}

val BusFamily.framing: BusFraming
    get() = when (this) {
        BusFamily.CAN_11BIT,
        BusFamily.CAN_29BIT,
        BusFamily.J1939,
        BusFamily.USER_CAN,
        BusFamily.MS_CAN,
        BusFamily.SW_CAN,
        -> BusFraming.CAN
        BusFamily.ISO_9141_2, BusFamily.KWP2000, BusFamily.J1850_PWM, BusFamily.J1850_VPW ->
            BusFraming.LEGACY
        BusFamily.UNKNOWN -> BusFraming.UNSPECIFIED
    }

/**
 * Maps an `ATDPN` answer to a bus family.
 *
 * With automatic search the adapter prefixes the number with "A", so "A6" and
 * "6" are both CAN 11/500. Anything unrecognised stays [BusFamily.UNKNOWN]
 * rather than being guessed at.
 */
fun busFamilyOfDpn(answer: String): BusFamily = when (answer.trim().uppercase().let { if (it.length == 2) it.removePrefix("A") else it }) {
    "1" -> BusFamily.J1850_PWM
    "2" -> BusFamily.J1850_VPW
    "3" -> BusFamily.ISO_9141_2
    "4", "5" -> BusFamily.KWP2000
    "6", "8" -> BusFamily.CAN_11BIT
    "7", "9" -> BusFamily.CAN_29BIT
    "A" -> BusFamily.J1939
    "B", "C" -> BusFamily.USER_CAN
    else -> BusFamily.UNKNOWN
}

/** True when [answer] is the adapter saying it has found no protocol. */
fun isNoProtocol(answer: String): Boolean {
    val text = answer.trim().uppercase()
    return text.isEmpty() || text == "0" || text == "A0" || "AUTO" in text || "NO DATA" in text
}

/** Automatic J1939 (AA) and user-defined CAN (AB/AC) are not OBD selections. */
internal fun isAutomaticObd(answer: String?): Boolean = answer?.length == 2 && answer[0] == 'A' && answer[1] in '1'..'9'
