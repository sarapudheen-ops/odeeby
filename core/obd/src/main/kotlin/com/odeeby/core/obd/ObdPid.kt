package com.odeeby.core.obd

import java.util.Locale

/**
 * Generic OBD-II (SAE J1979 / ISO 15031-5) PID model and decoders.
 *
 * Every formula is from the public standard. Unknown PIDs and unknown units
 * are surfaced raw rather than guessed. No manufacturer-specific definitions
 * live here — those belong to the data packs.
 */

/** A decoded value. [raw] is always preserved for display and export. */
data class PidValue(
    val pid: Int,
    val name: String,
    val value: Double?,
    val unit: String,
    val raw: ByteArray,
    val formatted: String,
) {
    override fun equals(other: Any?): Boolean =
        other is PidValue && pid == other.pid && name == other.name &&
            value == other.value && unit == other.unit &&
            raw.contentEquals(other.raw) && formatted == other.formatted

    override fun hashCode(): Int {
        var r = pid
        r = 31 * r + name.hashCode()
        r = 31 * r + (value?.hashCode() ?: 0)
        r = 31 * r + unit.hashCode()
        r = 31 * r + raw.contentHashCode()
        r = 31 * r + formatted.hashCode()
        return r
    }
}

object ObdPids {

    data class PidDef(
        val pid: Int,
        val name: String,
        val unit: String,
        val bytes: Int,
        val decode: (ByteArray) -> Double?,
        val format: (Double) -> String = { "%.2f".format(it) },
        val formatRaw: ((ByteArray) -> String)? = null,
    )

    private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF

    private fun u16(b: ByteArray, i: Int) = (u8(b, i) shl 8) or u8(b, i + 1)

    private fun s16(b: ByteArray, i: Int) = ((u8(b, i) shl 8) or u8(b, i + 1)).toShort().toInt()

    private fun percent(v: Int) = v * 100.0 / 255.0

    private fun temp(v: Int) = v - 40.0

    private fun fuelTrim(v: Int) = (v - 128) * 100.0 / 128.0

    private fun timing(v: Int) = v / 2.0 - 64.0

    private fun lambda(v: Int) = v / 32768.0

    /** 0x14-0x1B: A/200 is the sensor voltage, B is an independent trim. */
    private fun o2VoltageTrim(data: ByteArray): String =
        "%.2f V · trim %.1f %%".format(Locale.ROOT, u8(data, 0) / 200.0, fuelTrim(u8(data, 1)))

    /** 0x24-0x2B: the lambda half and the voltage half are both decoded. */
    private fun o2LambdaVoltage(data: ByteArray): String =
        "λ %.3f · %.3f V".format(Locale.ROOT, u16(data, 0) / 32768.0, u16(data, 2) / 8192.0)

    /**
     * 0x34-0x3B: lambda in AB, wide-band sensor current in CD.
     *
     * The current half is the only new information this family adds over
     * 0x24-0x2B, and it is the half that was being dropped: (256C+D)/256 - 128
     * gives milliamps in 0.01 mA steps, offset so that 0x8000 is 0 mA.
     */
    private fun o2LambdaCurrent(data: ByteArray): String =
        "λ %.3f · %.2f mA".format(Locale.ROOT, lambda(u16(data, 0)), u16(data, 2) / 256.0 - 128.0)

    /** 0x03: one byte per fuel system; the second is zero when there is only one. */
    private fun fuelSystems(data: ByteArray): String {
        val first = fuelSystem(u8(data, 0))
        val second = u8(data, 1)
        return if (second == 0) first else "$first · system 2: ${fuelSystem(second)}"
    }

    private fun fuelSystem(code: Int): String = when (code) {
        0x00 -> "Not running"
        0x01 -> "Open loop, engine cold"
        0x02 -> "Closed loop"
        0x04 -> "Open loop, load or deceleration"
        0x08 -> "Open loop, system fault"
        0x10 -> "Closed loop, one O2 sensor fault"
        else -> unknownCode(code)
    }

    /** 0x1C. Numbers outside this list are shown as they are. */
    private fun obdStandard(data: ByteArray): String = when (val code = u8(data, 0)) {
        1 -> "OBD-II (California ARB)"
        2 -> "OBD (US EPA)"
        3 -> "OBD and OBD-II"
        4 -> "OBD-I"
        5 -> "Not OBD compliant"
        6 -> "EOBD (Europe)"
        7 -> "EOBD and OBD-II"
        8 -> "EOBD and OBD"
        9 -> "EOBD, OBD and OBD-II"
        10 -> "JOBD (Japan)"
        11 -> "JOBD and OBD-II"
        12 -> "JOBD and EOBD"
        13 -> "JOBD, EOBD and OBD-II"
        else -> unknownCode(code)
    }

    /** 0x51. Numbers outside this list are shown as they are. */
    private fun fuelType(data: ByteArray): String = when (val code = u8(data, 0)) {
        1 -> "Gasoline"
        2 -> "Methanol"
        3 -> "Ethanol"
        4 -> "Diesel"
        5 -> "LPG"
        6 -> "CNG"
        7 -> "Propane"
        8 -> "Electric"
        else -> unknownCode(code)
    }

    private fun unknownCode(code: Int): String = "Code %02X".format(code)

    /** 0x55-0x58: two independent secondary O2 trims in one message. */
    private fun secondaryTrim(data: ByteArray): String =
        "%.1f %% · %.1f %%".format(Locale.ROOT, fuelTrim(u8(data, 0)), fuelTrim(u8(data, 1)))

    val mode01: Map<Int, PidDef> = listOf(
        PidDef(0x01, "Monitor status since DTCs cleared", "bitfield", 4, { null }),
        PidDef(0x02, "Freeze DTC", "dtc", 2, { null }),
        PidDef(0x03, "Fuel system status", "bitfield", 2, { null }, formatRaw = { fuelSystems(it) }),
        PidDef(0x04, "Calculated engine load", "%", 1, { percent(u8(it, 0)) }),
        PidDef(0x05, "Engine coolant temperature", "°C", 1, { temp(u8(it, 0)) }, { "%.0f".format(it) }),
        PidDef(0x06, "Short term fuel trim — bank 1", "%", 1, { fuelTrim(u8(it, 0)) }),
        PidDef(0x07, "Long term fuel trim — bank 1", "%", 1, { fuelTrim(u8(it, 0)) }),
        PidDef(0x08, "Short term fuel trim — bank 2", "%", 1, { fuelTrim(u8(it, 0)) }),
        PidDef(0x09, "Long term fuel trim — bank 2", "%", 1, { fuelTrim(u8(it, 0)) }),
        PidDef(0x0A, "Fuel pressure", "kPa", 1, { u8(it, 0) * 3.0 }),
        PidDef(0x0B, "Intake manifold absolute pressure", "kPa", 1, { u8(it, 0).toDouble() }),
        PidDef(0x0C, "Engine RPM", "rpm", 2, { u16(it, 0) / 4.0 }, { "%.0f".format(it) }),
        PidDef(0x0D, "Vehicle speed", "km/h", 1, { u8(it, 0).toDouble() }, { "%.0f".format(it) }),
        PidDef(0x0E, "Timing advance", "°", 1, { timing(u8(it, 0)) }),
        PidDef(0x0F, "Intake air temperature", "°C", 1, { temp(u8(it, 0)) }, { "%.0f".format(it) }),
        PidDef(0x10, "MAF air flow rate", "g/s", 2, { u16(it, 0) / 100.0 }),
        PidDef(0x11, "Throttle position", "%", 1, { percent(u8(it, 0)) }),
        PidDef(0x12, "Commanded secondary air status", "bitfield", 1, { null }),
        PidDef(0x13, "Oxygen sensors present", "bitfield", 1, { null }),
        PidDef(0x14, "O2 sensor 1 voltage / trim", "V", 2, { u8(it, 0) / 200.0 }, formatRaw = { o2VoltageTrim(it) }),
        PidDef(0x15, "O2 sensor 2 voltage / trim", "V", 2, { u8(it, 0) / 200.0 }, formatRaw = { o2VoltageTrim(it) }),
        PidDef(0x16, "O2 sensor 3 voltage / trim", "V", 2, { u8(it, 0) / 200.0 }, formatRaw = { o2VoltageTrim(it) }),
        PidDef(0x17, "O2 sensor 4 voltage / trim", "V", 2, { u8(it, 0) / 200.0 }, formatRaw = { o2VoltageTrim(it) }),
        PidDef(0x18, "O2 sensor 5 voltage / trim", "V", 2, { u8(it, 0) / 200.0 }, formatRaw = { o2VoltageTrim(it) }),
        PidDef(0x19, "O2 sensor 6 voltage / trim", "V", 2, { u8(it, 0) / 200.0 }, formatRaw = { o2VoltageTrim(it) }),
        PidDef(0x1A, "O2 sensor 7 voltage / trim", "V", 2, { u8(it, 0) / 200.0 }, formatRaw = { o2VoltageTrim(it) }),
        PidDef(0x1B, "O2 sensor 8 voltage / trim", "V", 2, { u8(it, 0) / 200.0 }, formatRaw = { o2VoltageTrim(it) }),
        PidDef(0x1C, "OBD standards this vehicle conforms to", "enum", 1, { u8(it, 0).toDouble() }, formatRaw = { obdStandard(it) }),
        PidDef(0x1D, "Oxygen sensors present (4 banks)", "bitfield", 1, { null }),
        PidDef(0x1E, "Auxiliary input status", "bitfield", 1, { null }),
        PidDef(0x1F, "Run time since engine start", "s", 2, { u16(it, 0).toDouble() }),
        PidDef(0x20, "PIDs supported 21-40", "bitfield", 4, { null }),
        PidDef(0x21, "Distance travelled with MIL on", "km", 2, { u16(it, 0).toDouble() }),
        PidDef(0x22, "Fuel rail pressure (relative)", "kPa", 2, { u16(it, 0) * 0.079 }),
        PidDef(0x23, "Fuel rail gauge pressure", "kPa", 2, { u16(it, 0) * 10.0 }),
        PidDef(0x24, "O2 sensor 1 lambda / voltage", "ratio", 4, { u16(it, 0) / 32768.0 }, formatRaw = { o2LambdaVoltage(it) }),
        PidDef(0x25, "O2 sensor 2 lambda / voltage", "ratio", 4, { u16(it, 0) / 32768.0 }, formatRaw = { o2LambdaVoltage(it) }),
        PidDef(0x26, "O2 sensor 3 lambda / voltage", "ratio", 4, { u16(it, 0) / 32768.0 }, formatRaw = { o2LambdaVoltage(it) }),
        PidDef(0x27, "O2 sensor 4 lambda / voltage", "ratio", 4, { u16(it, 0) / 32768.0 }, formatRaw = { o2LambdaVoltage(it) }),
        PidDef(0x28, "O2 sensor 5 lambda / voltage", "ratio", 4, { u16(it, 0) / 32768.0 }, formatRaw = { o2LambdaVoltage(it) }),
        PidDef(0x29, "O2 sensor 6 lambda / voltage", "ratio", 4, { u16(it, 0) / 32768.0 }, formatRaw = { o2LambdaVoltage(it) }),
        PidDef(0x2A, "O2 sensor 7 lambda / voltage", "ratio", 4, { u16(it, 0) / 32768.0 }, formatRaw = { o2LambdaVoltage(it) }),
        PidDef(0x2B, "O2 sensor 8 lambda / voltage", "ratio", 4, { u16(it, 0) / 32768.0 }, formatRaw = { o2LambdaVoltage(it) }),
        PidDef(0x2C, "Commanded EGR", "%", 1, { percent(u8(it, 0)) }),
        PidDef(0x2D, "EGR error", "%", 1, { fuelTrim(u8(it, 0)) }),
        PidDef(0x2E, "Commanded evaporative purge", "%", 1, { percent(u8(it, 0)) }),
        PidDef(0x2F, "Fuel tank level input", "%", 1, { percent(u8(it, 0)) }),
        PidDef(0x30, "Warm-ups since codes cleared", "count", 1, { u8(it, 0).toDouble() }),
        PidDef(0x31, "Distance travelled since codes cleared", "km", 2, { u16(it, 0).toDouble() }),
        PidDef(0x32, "Evap system vapour pressure", "Pa", 2, { s16(it, 0) / 4.0 }),
        PidDef(0x33, "Absolute barometric pressure", "kPa", 1, { u8(it, 0).toDouble() }),
        PidDef(0x34, "O2 sensor 1 lambda / current", "ratio", 4, { lambda(u16(it, 0)) }, formatRaw = { o2LambdaCurrent(it) }),
        PidDef(0x35, "O2 sensor 2 lambda / current", "ratio", 4, { lambda(u16(it, 0)) }, formatRaw = { o2LambdaCurrent(it) }),
        PidDef(0x36, "O2 sensor 3 lambda / current", "ratio", 4, { lambda(u16(it, 0)) }, formatRaw = { o2LambdaCurrent(it) }),
        PidDef(0x37, "O2 sensor 4 lambda / current", "ratio", 4, { lambda(u16(it, 0)) }, formatRaw = { o2LambdaCurrent(it) }),
        PidDef(0x38, "O2 sensor 5 lambda / current", "ratio", 4, { lambda(u16(it, 0)) }, formatRaw = { o2LambdaCurrent(it) }),
        PidDef(0x39, "O2 sensor 6 lambda / current", "ratio", 4, { lambda(u16(it, 0)) }, formatRaw = { o2LambdaCurrent(it) }),
        PidDef(0x3A, "O2 sensor 7 lambda / current", "ratio", 4, { lambda(u16(it, 0)) }, formatRaw = { o2LambdaCurrent(it) }),
        PidDef(0x3B, "O2 sensor 8 lambda / current", "ratio", 4, { lambda(u16(it, 0)) }, formatRaw = { o2LambdaCurrent(it) }),
        PidDef(0x3C, "Catalyst temperature bank 1 sensor 1", "°C", 2, { u16(it, 0) / 10.0 - 40.0 }),
        PidDef(0x3D, "Catalyst temperature bank 2 sensor 1", "°C", 2, { u16(it, 0) / 10.0 - 40.0 }),
        PidDef(0x3E, "Catalyst temperature bank 1 sensor 2", "°C", 2, { u16(it, 0) / 10.0 - 40.0 }),
        PidDef(0x3F, "Catalyst temperature bank 2 sensor 2", "°C", 2, { u16(it, 0) / 10.0 - 40.0 }),
        PidDef(0x40, "PIDs supported 41-60", "bitfield", 4, { null }),
        PidDef(0x41, "Monitor status this drive cycle", "bitfield", 4, { null }),
        PidDef(0x42, "Control module voltage", "V", 2, { u16(it, 0) / 1000.0 }),
        PidDef(0x43, "Absolute load value", "%", 2, { u16(it, 0) * 100.0 / 255.0 }),
        PidDef(0x44, "Commanded equivalence ratio", "ratio", 2, { lambda(u16(it, 0)) }),
        PidDef(0x45, "Relative throttle position", "%", 1, { percent(u8(it, 0)) }),
        PidDef(0x46, "Ambient air temperature", "°C", 1, { temp(u8(it, 0)) }, { "%.0f".format(it) }),
        PidDef(0x47, "Absolute throttle position B", "%", 1, { percent(u8(it, 0)) }),
        PidDef(0x48, "Absolute throttle position C", "%", 1, { percent(u8(it, 0)) }),
        PidDef(0x49, "Accelerator pedal position D", "%", 1, { percent(u8(it, 0)) }),
        PidDef(0x4A, "Accelerator pedal position E", "%", 1, { percent(u8(it, 0)) }),
        PidDef(0x4B, "Accelerator pedal position F", "%", 1, { percent(u8(it, 0)) }),
        PidDef(0x4C, "Commanded throttle actuator", "%", 1, { percent(u8(it, 0)) }),
        PidDef(0x4D, "Time run with MIL on", "min", 2, { u16(it, 0).toDouble() }),
        PidDef(0x4E, "Time since trouble codes cleared", "min", 2, { u16(it, 0).toDouble() }),
        PidDef(0x4F, "Max values for lambda/O2/current/intake", "raw", 4, { null }),
        PidDef(0x50, "Maximum MAF", "g/s", 4, { u8(it, 0) * 10.0 }),
        PidDef(0x51, "Fuel type", "enum", 1, { u8(it, 0).toDouble() }, formatRaw = { fuelType(it) }),
        PidDef(0x52, "Ethanol fuel percentage", "%", 1, { percent(u8(it, 0)) }),
        PidDef(0x53, "Absolute evap system vapour pressure", "kPa", 2, { u16(it, 0) / 200.0 }),
        PidDef(0x54, "Evap system vapour pressure 2", "Pa", 2, { u16(it, 0) - 32767.0 }, { "%.0f".format(it) }),
        PidDef(0x55, "Short term secondary O2 trim bank 1/3", "%", 2, { fuelTrim(u8(it, 0)) }, formatRaw = { secondaryTrim(it) }),
        PidDef(0x56, "Long term secondary O2 trim bank 1/3", "%", 2, { fuelTrim(u8(it, 0)) }, formatRaw = { secondaryTrim(it) }),
        PidDef(0x57, "Short term secondary O2 trim bank 2/4", "%", 2, { fuelTrim(u8(it, 0)) }, formatRaw = { secondaryTrim(it) }),
        PidDef(0x58, "Long term secondary O2 trim bank 2/4", "%", 2, { fuelTrim(u8(it, 0)) }, formatRaw = { secondaryTrim(it) }),
        PidDef(0x59, "Fuel rail absolute pressure", "kPa", 2, { u16(it, 0) * 10.0 }),
        PidDef(0x5A, "Relative accelerator pedal position", "%", 1, { percent(u8(it, 0)) }),
        PidDef(0x5B, "Hybrid battery pack remaining life", "%", 1, { percent(u8(it, 0)) }),
        PidDef(0x5C, "Engine oil temperature", "°C", 1, { temp(u8(it, 0)) }, { "%.0f".format(it) }),
        PidDef(0x5D, "Fuel injection timing", "°", 2, { u16(it, 0) / 128.0 - 210.0 }),
        PidDef(0x5E, "Engine fuel rate", "L/h", 2, { u16(it, 0) / 20.0 }),
        PidDef(0x5F, "Emission requirements", "enum", 1, { u8(it, 0).toDouble() }),
    ).associateBy { it.pid }

    fun decode(pid: Int, data: ByteArray): PidValue? {
        val def = mode01[pid] ?: return null
        val value = if (data.size >= def.bytes) def.decode(data) else null
        val formatted = when {
            data.size < def.bytes -> Hex.encode(data)
            def.formatRaw != null -> def.formatRaw.invoke(data)
            value == null -> Hex.encode(data)
            def.unit == "bitfield" || def.unit == "enum" || def.unit == "dtc" || def.unit == "raw" ->
                Hex.encode(data)
            else -> "${def.format(value)} ${def.unit}"
        }
        return PidValue(pid, def.name, value, def.unit, data.copyOf(), formatted)
    }

    /** Parses a mode 01/02 response payload like "41 0C 1A F8" into a PidValue. */
    fun parseResponse(payload: ByteArray): PidValue? {
        if (payload.size < 2) return null
        val mode = payload[0].toInt() and 0xFF
        if (mode != 0x41 && mode != 0x42) return null
        val pid = payload[1].toInt() and 0xFF
        return decode(pid, payload.copyOfRange(2, payload.size))
    }

    /** Converts a standard two-byte DTC encoding into "P0301" form. */
    fun decodeDtc(high: Int, low: Int): String {
        val first = when ((high ushr 6) and 0x03) {
            0 -> 'P'
            1 -> 'C'
            2 -> 'B'
            else -> 'U'
        }
        val digits = ((high and 0x3F) shl 8) or (low and 0xFF)
        return "$first${digits.toString(16).uppercase().padStart(4, '0')}"
    }

    /** Expands a 32-bit supported-PID bitmask into the PIDs it advertises. */
    fun supportedPids(base: Int, mask: Int): List<Int> {
        val pids = mutableListOf<Int>()
        for (bit in 0 until 32) {
            val set = (mask ushr (31 - bit)) and 1
            if (set == 1) pids.add(base + bit + 1)
        }
        return pids
    }
}
