package com.odeeby.core.obd

import java.util.Locale

/**
 * One SAE J1979 unit-and-scaling identifier used by mode 06 monitor results.
 *
 * The three 16-bit fields in a result share the same identifier. Applying it
 * is essential: an unsigned raw value and a signed two's-complement value can
 * have the same bytes but completely different meanings.
 */
data class UnitAndScaling private constructor(
    val id: Int,
    private val signed: Boolean,
    private val factor: Double,
    private val offset: Double,
    private val unit: String,
    private val anyBit: Boolean = false,
) {

    /** Converts an unsigned 16-bit wire value to its physical value. */
    fun apply(raw: Int): Double {
        require(raw in 0..0xFFFF) { "Mode 06 values must be unsigned 16-bit values." }
        if (anyBit) return if (raw == 0) 0.0 else 1.0
        val integer = if (signed && raw >= 0x8000) raw - 0x10000 else raw
        return integer * factor + offset
    }

    /** Formats only the number, for a range whose unit is already shown nearby. */
    fun formatNumber(raw: Int): String {
        if (anyBit) return if (raw == 0) "false" else "true"
        return String.format(Locale.ROOT, "%.${decimals(factor)}f", apply(raw))
    }

    /** Formats a raw value without losing its unit or misreading signed values. */
    fun format(raw: Int): String {
        val number = formatNumber(raw)
        return if (unit.isEmpty()) number else "$number $unit"
    }

    companion object {
        /** Returns the standard definition, or null when the id must stay raw. */
        fun of(id: Int): UnitAndScaling? = DEFINITIONS[id]

        private fun unsigned(id: Int, factor: Double, unit: String, offset: Double = 0.0) =
            UnitAndScaling(id, signed = false, factor = factor, offset = offset, unit = unit)

        private fun signed(id: Int, factor: Double, unit: String, offset: Double = 0.0) =
            UnitAndScaling(id, signed = true, factor = factor, offset = offset, unit = unit)

        private fun anyBit(id: Int) =
            UnitAndScaling(id, signed = false, factor = 1.0, offset = 0.0, unit = "", anyBit = true)

        private fun decimals(factor: Double): Int {
            var remaining = factor
            var count = 0
            while (remaining < 1.0 && count < 7) {
                remaining *= 10.0
                count++
            }
            return count
        }

        // SAE J1979 unit-and-scaling definitions. Reserved and unknown ids are
        // deliberately absent so callers can display their raw values instead.
        private val DEFINITIONS = listOf(
            unsigned(0x01, 1.0, "count"),
            unsigned(0x02, 0.1, "count"),
            unsigned(0x03, 0.01, "count"),
            unsigned(0x04, 0.001, "count"),
            unsigned(0x05, 0.0000305, "count"),
            unsigned(0x06, 0.000305, "count"),
            unsigned(0x07, 0.25, "rpm"),
            unsigned(0x08, 0.01, "km/h"),
            unsigned(0x09, 1.0, "km/h"),
            unsigned(0x0A, 0.122, "mV"),
            unsigned(0x0B, 0.001, "V"),
            unsigned(0x0C, 0.01, "V"),
            unsigned(0x0D, 0.00390625, "mA"),
            unsigned(0x0E, 0.001, "A"),
            unsigned(0x0F, 0.01, "A"),
            unsigned(0x10, 1.0, "ms"),
            unsigned(0x11, 100.0, "ms"),
            unsigned(0x12, 1.0, "s"),
            unsigned(0x13, 1.0, "mΩ"),
            unsigned(0x14, 1.0, "Ω"),
            unsigned(0x15, 1.0, "kΩ"),
            unsigned(0x16, 0.1, "°C", offset = -40.0),
            unsigned(0x17, 0.01, "kPa"),
            unsigned(0x18, 0.0117, "kPa"),
            unsigned(0x19, 0.079, "kPa"),
            unsigned(0x1A, 1.0, "kPa"),
            unsigned(0x1B, 10.0, "kPa"),
            unsigned(0x1C, 0.01, "°"),
            unsigned(0x1D, 0.5, "°"),
            unsigned(0x1E, 0.0000305, "ratio"),
            unsigned(0x1F, 0.05, "ratio"),
            unsigned(0x20, 0.00390625, "ratio"),
            unsigned(0x21, 1.0, "mHz"),
            unsigned(0x22, 1.0, "Hz"),
            unsigned(0x23, 1.0, "kHz"),
            unsigned(0x24, 1.0, "count"),
            unsigned(0x25, 1.0, "km"),
            unsigned(0x26, 0.1, "mV/ms"),
            unsigned(0x27, 0.01, "g/s"),
            unsigned(0x28, 1.0, "g/s"),
            unsigned(0x29, 0.25, "Pa/s"),
            unsigned(0x2A, 0.001, "kg/h"),
            unsigned(0x2B, 1.0, "count"),
            unsigned(0x2C, 0.01, "g"),
            unsigned(0x2D, 0.01, "mg"),
            anyBit(0x2E),
            unsigned(0x2F, 0.01, "%"),
            unsigned(0x30, 0.001526, "%"),
            unsigned(0x31, 0.001, "L"),
            unsigned(0x32, 0.0000305, "in"),
            unsigned(0x33, 0.00024414, "ratio"),
            unsigned(0x34, 1.0, "min"),
            unsigned(0x35, 10.0, "ms"),
            unsigned(0x36, 0.01, "g"),
            unsigned(0x37, 0.1, "g"),
            unsigned(0x38, 1.0, "g"),
            unsigned(0x39, 0.01, "%", offset = -327.68),
            unsigned(0x3A, 0.001, "g"),
            unsigned(0x3B, 0.0001, "g"),
            unsigned(0x3C, 0.1, "µs"),
            unsigned(0x3D, 0.01, "mA"),
            unsigned(0x3E, 0.00006103516, "mm²"),
            unsigned(0x3F, 0.01, "L"),
            unsigned(0x40, 1.0, "ppm"),
            unsigned(0x41, 0.01, "µA"),
            signed(0x81, 1.0, "count"),
            signed(0x82, 0.1, "count"),
            signed(0x83, 0.01, "count"),
            signed(0x84, 0.001, "count"),
            signed(0x85, 0.0000305, "count"),
            signed(0x86, 0.000305, "count"),
            signed(0x87, 1.0, "ppm"),
            signed(0x8A, 0.122, "mV"),
            signed(0x8B, 0.001, "V"),
            signed(0x8C, 0.01, "V"),
            signed(0x8D, 0.00390625, "mA"),
            signed(0x8E, 0.001, "A"),
            signed(0x90, 1.0, "ms"),
            signed(0x96, 0.1, "°C"),
            signed(0x99, 0.1, "kPa"),
            signed(0x9C, 0.01, "°"),
            signed(0x9D, 0.5, "°"),
            signed(0xA8, 1.0, "g/s"),
            signed(0xA9, 0.25, "Pa/s"),
            signed(0xAD, 0.01, "mg"),
            signed(0xAE, 0.1, "mg"),
            signed(0xAF, 0.01, "%"),
            signed(0xB0, 0.003052, "%"),
            signed(0xB1, 2.0, "mV/s"),
            signed(0xFC, 0.01, "kPa"),
            signed(0xFD, 0.001, "kPa"),
            signed(0xFE, 0.25, "Pa"),
        ).associateBy { it.id }
    }
}
