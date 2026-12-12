package com.odeeby.app.ui.database

import com.odeeby.core.data.vehicle.Brand
import com.odeeby.core.data.vehicle.CatalogStats
import com.odeeby.core.data.vehicle.DtcRecord
import com.odeeby.core.data.vehicle.PidDetails
import com.odeeby.core.data.vehicle.PidRecord
import com.odeeby.core.data.vehicle.ProfileSummary
import com.odeeby.core.data.vehicle.VehicleModel

/** One labelled value in a catalog edit form. */
data class FormField(val label: String, val initial: String = "")

/** The current brand → model → profile drill-down. */
data class CatalogSelection(
    val brand: Brand? = null,
    val model: VehicleModel? = null,
    val profile: ProfileSummary? = null,
)

/** All mutable state needed by the database screen. */
data class DatabaseUiState(
    val loading: Boolean = false,
    val stats: CatalogStats? = null,
    val brands: List<Brand> = emptyList(),
    val models: List<VehicleModel> = emptyList(),
    val profiles: List<ProfileSummary> = emptyList(),
    val pids: List<PidRecord> = emptyList(),
    val dtcResults: List<DtcRecord> = emptyList(),
    val selection: CatalogSelection = CatalogSelection(),
    val message: String? = null,
)

/** Text entered by the PID editor before numeric fields are parsed. */
data class PidForm(
    val command: String = "",
    val name: String = "",
    val shortName: String = "",
    val header: String = "",
    val unitCode: String = "",
    val multiplier: String = "",
    val divisor: String = "",
    val offset: String = "",
    val minimum: String = "",
    val maximum: String = "",
) {
    fun toRecord(profile: ProfileSummary, seq: Int): PidRecord {
        val unit = unitCode.toIntOrNull()
        require(unitCode.isBlank() || unit != null) { "Unit code must be a whole number." }
        val multiplierValue = optionalNumber(multiplier, "Multiplier")
        val divisorValue = optionalNumber(divisor, "Divisor")
        val offsetValue = optionalNumber(offset, "Offset")
        val minimumValue = optionalNumber(minimum, "Minimum")
        val maximumValue = optionalNumber(maximum, "Maximum")
        require(divisorValue == null || divisorValue != 0.0) { "Divisor must not be zero." }
        require(minimumValue == null || maximumValue == null || minimumValue <= maximumValue) {
            "Minimum must not be greater than maximum."
        }
        return PidRecord(
            shard = profile.shard,
            docKey = profile.docKey,
            seq = seq,
            command = command,
            name = name,
            shortName = shortName,
            header = header,
            details = PidDetails(
                unit = unit,
                minimum = minimumValue,
                maximum = maximumValue,
                multiplier = multiplierValue,
                divisor = divisorValue,
                offset = offsetValue,
            ),
        )
    }

    private fun optionalNumber(text: String, label: String): Double? {
        if (text.isBlank()) return null
        val value = text.trim().toDoubleOrNull()
        require(value != null && value.isFinite()) { "$label must be a valid number." }
        return value
    }

    companion object {
        fun from(record: PidRecord): PidForm = PidForm(
            command = record.command.orEmpty(),
            name = record.name.orEmpty(),
            shortName = record.shortName.orEmpty(),
            header = record.header.orEmpty(),
            unitCode = record.details.unit?.toString().orEmpty(),
            multiplier = record.details.multiplier?.toString().orEmpty(),
            divisor = record.details.divisor?.toString().orEmpty(),
            offset = record.details.offset?.toString().orEmpty(),
            minimum = record.details.minimum?.toString().orEmpty(),
            maximum = record.details.maximum?.toString().orEmpty(),
        )
    }
}
