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
fun busFamilyOfDpn(answer: String): BusFamily = when (protocolNumberOfDpn(answer)) {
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

/**
 * The protocol number in an `ATDPN` answer, without the "automatic" prefix.
 *
 * "A6" is automatic, protocol 6. A lone "A" is not a prefix: it is protocol A,
 * SAE J1939, selected by hand.
 */
fun protocolNumberOfDpn(answer: String): String {
    val text = answer.trim().uppercase()
    return if (text.length > 1) text.removePrefix("A") else text
}

/**
 * The header of a functional OBD request on this bus, or null when there is no
 * standard one to send.
 *
 * `ATSH7DF` is not a neutral value. The adapter stores it as `00 07 DF`, so on
 * anything but 11-bit CAN it addresses nobody and every later read goes
 * unanswered. For 29-bit CAN these are the low three bytes; the priority byte
 * is set apart with ATCP.
 */
val BusFamily.functionalHeader: String?
    get() = when (this) {
        BusFamily.CAN_11BIT -> "7DF"
        BusFamily.CAN_29BIT -> "DB33F1"
        BusFamily.ISO_9141_2, BusFamily.J1850_VPW -> "686AF1"
        BusFamily.J1850_PWM -> "616AF1"
        // The adapter replaces the low digit with the real length.
        BusFamily.KWP2000 -> "C233F1"
        else -> null
    }

/** True when [answer] is the adapter saying it has found no protocol. */
fun isNoProtocol(answer: String): Boolean {
    val text = answer.trim().uppercase()
    return text.isEmpty() || text == "0" || text == "A0" || "AUTO" in text || "NO DATA" in text
}
