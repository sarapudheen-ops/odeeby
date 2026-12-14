package com.odeeby.core.obd

/** Offline VIN facts that can be established without sending the VIN anywhere. */
data class VinInfo(
    val vin: String,
    val wmi: String,
    val country: String?,
    val manufacturer: String?,
    val modelYearCandidates: List<Int>,
    val checkDigitValid: Boolean,
) {
    val modelYearText: String get() = modelYearCandidates.joinToString(" or ")
}

/** SAE/ISO VIN decoding for the WMI, model-year cycle and check digit. */
object VinDecoder {
    private val VALUES = buildMap {
        ('0'..'9').forEach { digit -> put(digit, digit.digitToInt()) }
        "ABCDEFGH".forEachIndexed { index, character -> put(character, index + 1) }
        "JKLMN".forEachIndexed { index, character -> put(character, index + 1) }
        put('P', 6)
        put('R', 7)
        "STUVWXYZ".forEachIndexed { index, character -> put(character, index + 2) }
    }
    private val WEIGHTS = listOf(8, 7, 6, 5, 4, 3, 2, 10, 0, 9, 8, 7, 6, 5, 4, 3, 2)
    private const val YEAR_LETTERS = "ABCDEFGHJKLMNPRSTVWXY"

    fun decode(rawVin: String): VinInfo? {
        val vin = rawVin.trim().uppercase()
        if (vin.length != 17 || vin.any { !it.isLetterOrDigit() || it in "IOQ" }) return null
        return VinInfo(
            vin = vin,
            wmi = vin.take(3),
            country = countryOf(vin.take(2)),
            manufacturer = MANUFACTURERS[vin.take(3)],
            modelYearCandidates = modelYears(vin[6]),
            checkDigitValid = checkDigit(vin),
        )
    }

    private fun checkDigit(vin: String): Boolean {
        val remainder = vin.mapIndexed { index, character -> VALUES.getValue(character) * WEIGHTS[index] }.sum() % 11
        val expected = if (remainder == 10) "X" else remainder.toString()
        return vin[8].toString() == expected
    }

    private fun modelYears(code: Char): List<Int> {
        if (code.isDigit()) return listOf(2001 + code.digitToInt(), 2031 + code.digitToInt())
        val index = YEAR_LETTERS.indexOf(code)
        if (index < 0) return emptyList()
        val first = 1980 + index
        return listOf(first, first + 30)
    }

    private fun countryOf(prefix: String): String? = when (prefix) {
        "1", "4", "5" -> "United States"
        "2" -> "Canada"
        "3" -> "Mexico"
        "6" -> "Australia"
        "7" -> "New Zealand"
        "8" -> "Argentina"
        "9" -> "Brazil"
        "J" -> "Japan"
        "K" -> "South Korea"
        "L" -> "China"
        "M" -> "India"
        "R" -> "Taiwan"
        "S" -> "United Kingdom"
        "T" -> "Czech Republic"
        "U" -> "Romania"
        "V" -> "France"
        "W" -> "Germany"
        "X" -> "Russia"
        "Y" -> "Sweden"
        "Z" -> "Italy"
        else -> null
    }

    private val MANUFACTURERS = mapOf(
        "WVW" to "Volkswagen",
        "WVG" to "Volkswagen",
        "WUA" to "Audi",
        "WUP" to "Porsche",
        "WBA" to "BMW",
        "WBS" to "BMW M",
        "WMW" to "MINI",
        "WDB" to "Mercedes-Benz",
        "WDD" to "Mercedes-Benz",
        "WDC" to "Mercedes-Benz",
        "JTD" to "Toyota",
        "JTG" to "Toyota",
        "JHM" to "Honda",
        "1HG" to "Honda",
        "JN1" to "Nissan",
        "JN8" to "Nissan",
        "KMH" to "Hyundai",
        "KNA" to "Kia",
        "VF1" to "Renault",
        "VF2" to "Renault",
        "ZFA" to "Fiat",
        "ZAR" to "Alfa Romeo",
        "SAL" to "Land Rover",
        "SAJ" to "Jaguar",
        "JM1" to "Mazda",
        "JA3" to "Mitsubishi",
        "JF1" to "Subaru",
        "JS1" to "Suzuki",
        "YV1" to "Volvo",
        "1FA" to "Ford",
        "1FB" to "Ford",
        "1G1" to "Chevrolet",
        "1G2" to "GMC",
        "1G3" to "Cadillac",
        "1C3" to "Chrysler",
        "1C4" to "Chrysler",
    )
}
