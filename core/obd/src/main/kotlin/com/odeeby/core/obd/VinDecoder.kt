package com.odeeby.core.obd

/** Offline VIN facts that can be established without sending the VIN anywhere. */
data class VinInfo(
    val vin: String,
    val wmi: String,
    val country: String?,
    val manufacturer: String?,
    val modelYearCandidates: List<Int>,
    val checkDigitValid: Boolean,
    /**
     * True when the VIN comes from a region that makes position 9 a check
     * digit (North America and China). European makers and most others put a
     * filler or a model code there, so a mismatch on those is not an error.
     */
    val checkDigitRequired: Boolean,
) {
    val modelYearText: String get() = modelYearCandidates.joinToString(" or ")
}

/** SAE/ISO VIN decoding for the WMI, model-year cycle and check digit. */
object VinDecoder {
    private val VALUES = buildMap {
        for (digit in '0'..'9') put(digit, digit.digitToInt())
        "ABCDEFGH".forEachIndexed { index, character -> put(character, index + 1) }
        "JKLMN".forEachIndexed { index, character -> put(character, index + 1) }
        // The table is 1-9 across each row with gaps at I, O and Q, so P and R
        // keep the values of their columns: 7 and 9, not 6 and 7.
        put('P', 7)
        put('R', 9)
        "STUVWXYZ".forEachIndexed { index, character -> put(character, index + 2) }
    }
    private val WEIGHTS = listOf(8, 7, 6, 5, 4, 3, 2, 10, 0, 9, 8, 7, 6, 5, 4, 3, 2)
    private const val YEAR_LETTERS = "ABCDEFGHJKLMNPRSTVWXY"

    fun decode(rawVin: String): VinInfo? {
        val vin = rawVin.trim().uppercase()
        if (vin.length != 17 || vin.any { it !in VALUES }) return null
        return VinInfo(
            vin = vin,
            wmi = vin.take(3),
            country = countryOf(vin),
            manufacturer = MANUFACTURERS[vin.take(3)],
            modelYearCandidates = modelYears(vin[9]),
            checkDigitValid = checkDigit(vin),
            checkDigitRequired = vin[0] in CHECK_DIGIT_REGIONS || (vin[0] == '7' && countryOf(vin) == "United States"),
        )
    }

    private fun checkDigit(vin: String): Boolean {
        val remainder = vin.mapIndexed { index, character -> VALUES.getValue(character) * WEIGHTS[index] }.sum() % 11
        val expected = if (remainder == 10) "X" else remainder.toString()
        return vin[8].toString() == expected
    }

    private fun modelYears(code: Char): List<Int> {
        if (code.isDigit()) return listOf(2000 + code.digitToInt(), 2030 + code.digitToInt())
        val index = YEAR_LETTERS.indexOf(code)
        if (index < 0) return emptyList()
        val first = 1980 + index
        return listOf(first, first + 30)
    }

    /** A block of codes sharing a first character, for example VS to VW. */
    private data class Region(val first: Char, val from: Char, val to: Char, val country: String)

    /**
     * The country comes from the first two characters. The first one alone is
     * not enough: V covers Austria, France and Spain, for example. A block that
     * is not listed stays unknown instead of being guessed.
     */
    private fun countryOf(vin: String): String? {
        val second = SECOND_ORDER.indexOf(vin[1])
        return REGIONS.firstOrNull { region ->
            region.first == vin[0] && second in SECOND_ORDER.indexOf(region.from)..SECOND_ORDER.indexOf(region.to)
        }?.country
    }

    /** ISO 3780 orders the second character A to Z, then 1 to 9, then 0. */
    private const val SECOND_ORDER = "ABCDEFGHJKLMNPRSTUVWXYZ1234567890"

    private const val CHECK_DIGIT_REGIONS = "12345L"

    private fun whole(first: Char, country: String) = Region(first, 'A', '0', country)

    private val REGIONS = listOf(
        Region('A', 'A', 'H', "South Africa"),
        whole('J', "Japan"),
        Region('K', 'L', 'R', "South Korea"),
        whole('L', "China"),
        Region('M', 'A', 'E', "India"),
        Region('M', 'F', 'K', "Indonesia"),
        Region('M', 'L', 'R', "Thailand"),
        Region('M', 'Y', '0', "India"),
        Region('N', 'L', 'R', "Turkey"),
        Region('P', 'A', 'C', "Philippines"),
        Region('P', 'L', 'R', "Malaysia"),
        Region('R', 'A', 'B', "United Arab Emirates"),
        Region('R', 'F', 'K', "Taiwan"),
        Region('R', 'L', 'N', "Vietnam"),
        Region('S', 'A', 'M', "United Kingdom"),
        Region('S', 'N', 'T', "Germany"),
        Region('S', 'U', 'Z', "Poland"),
        Region('T', 'A', 'H', "Switzerland"),
        Region('T', 'J', 'P', "Czech Republic"),
        Region('T', 'R', 'V', "Hungary"),
        Region('T', 'W', '2', "Portugal"),
        Region('U', 'U', 'X', "Romania"),
        Region('U', '5', '7', "Slovakia"),
        Region('V', 'A', 'E', "Austria"),
        Region('V', 'F', 'R', "France"),
        Region('V', 'S', 'W', "Spain"),
        whole('W', "Germany"),
        Region('X', 'L', 'R', "Netherlands"),
        Region('X', 'S', 'W', "Russia"),
        Region('X', 'Z', '0', "Russia"),
        Region('Y', 'A', 'E', "Belgium"),
        Region('Y', 'F', 'K', "Finland"),
        Region('Y', 'S', 'W', "Sweden"),
        Region('Z', 'A', 'U', "Italy"),
        whole('1', "United States"),
        whole('2', "Canada"),
        Region('3', 'A', 'W', "Mexico"),
        whole('4', "United States"),
        whole('5', "United States"),
        Region('6', 'A', 'W', "Australia"),
        Region('7', 'A', 'E', "New Zealand"),
        Region('7', 'F', '0', "United States"),
        Region('8', 'A', 'E', "Argentina"),
        Region('9', 'A', 'E', "Brazil"),
        Region('9', '1', '0', "Brazil"),
    )

    private val MANUFACTURERS = mapOf(
        "WVW" to "Volkswagen",
        "WVG" to "Volkswagen",
        "WAU" to "Audi",
        "WA1" to "Audi",
        "WUA" to "Audi",
        "WP0" to "Porsche",
        "WP1" to "Porsche",
        "VSS" to "SEAT",
        "TMB" to "Skoda",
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
        "1GC" to "Chevrolet",
        "1G2" to "Pontiac",
        "1G3" to "Oldsmobile",
        "1G6" to "Cadillac",
        "1GT" to "GMC",
        "1C3" to "Chrysler",
        "1C4" to "Chrysler",
    )
}
