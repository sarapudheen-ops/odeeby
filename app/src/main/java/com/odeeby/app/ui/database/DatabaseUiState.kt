package com.odeeby.app.ui.database

import com.odeeby.core.data.vehicle.Brand
import com.odeeby.core.data.vehicle.CatalogStats
import com.odeeby.core.data.vehicle.DtcRecord
import com.odeeby.core.data.vehicle.PidDetails
import com.odeeby.core.data.vehicle.PidRecord
import com.odeeby.core.data.vehicle.ProfileSummary
import com.odeeby.core.data.vehicle.VehicleModel
import com.odeeby.core.data.vehicle.WorkshopBackup

/** One labelled value in a catalog edit form. */
data class FormField(val label: String, val initial: String = "")

data class CatalogSelection(
    val brand: Brand? = null,
    val model: VehicleModel? = null,
    val profile: ProfileSummary? = null,
)

/** Keep the active filters on Back and after a save, not in a discarded composable. */
data class CatalogFilters(val brands: String = "", val models: String = "", val pids: String = "")

data class CatalogPage(
    val selection: CatalogSelection = CatalogSelection(),
    val filters: CatalogFilters = CatalogFilters(),
    val brands: List<Brand> = emptyList(),
    val models: List<VehicleModel> = emptyList(),
    val profiles: List<ProfileSummary> = emptyList(),
    val pids: List<PidRecord> = emptyList(),
    val loading: Boolean = false,
)

data class DtcLookup(
    val draft: String = "",
    val submitted: String? = null,
    val results: List<DtcRecord> = emptyList(),
    val loading: Boolean = false,
    val problem: String? = null,
)

/** Keep the reviewed bytes, never a path that can change before confirmation. */
data class BackupState(
    val pending: WorkshopBackup? = null,
    val busy: Boolean = false,
    val notice: String? = null,
    val problem: String? = null,
)

data class DatabaseUiState(
    val page: CatalogPage = CatalogPage(),
    val stats: CatalogStats? = null,
    val lookup: DtcLookup = DtcLookup(),
    val backup: BackupState = BackupState(),
    val editor: CatalogEditor? = null,
    val formValues: List<String> = emptyList(),
    val saving: Boolean = false,
    val formError: String? = null,
    val message: String? = null,
) {
    val loading: Boolean get() = page.loading || lookup.loading || saving || backup.busy
}

/** A blank field deliberately clears its value. A typo must never behave like a blank. */
internal object PidForm {
    fun fields(record: PidRecord?) = listOf(
        FormField("Command (hex pairs)", record?.command.orEmpty()),
        FormField("Name (required)", record?.name.orEmpty()),
        FormField("Short name", record?.shortName.orEmpty()),
        FormField("Header", record?.header.orEmpty()),
        FormField("Unit code", record?.details?.unit?.toString().orEmpty()),
        FormField("Multiplier", record?.details?.multiplier?.toString().orEmpty()),
        FormField("Divisor", record?.details?.divisor?.toString().orEmpty()),
        FormField("Offset", record?.details?.offset?.toString().orEmpty()),
        FormField("Minimum", record?.details?.minimum?.toString().orEmpty()),
        FormField("Maximum", record?.details?.maximum?.toString().orEmpty()),
    )

    fun parse(profile: ProfileSummary, original: PidRecord?, values: List<String>): PidRecord {
        require(original == null || profile.contains(original)) { "This PID belongs to a different profile." }
        val unit = values[4].trim().takeIf { it.isNotEmpty() }?.let {
            requireNotNull(it.toIntOrNull()) { "Enter a whole number for Unit code, or leave it blank." }
        }
        return PidRecord(
            shard = profile.shard,
            docKey = profile.docKey,
            seq = original?.seq ?: -1,
            revision = original?.revision,
            command = values[0],
            name = values[1],
            shortName = values[2],
            header = values[3],
            details = PidDetails(
                unit = unit,
                multiplier = number(values[5], "Multiplier"),
                divisor = number(values[6], "Divisor"),
                offset = number(values[7], "Offset"),
                minimum = number(values[8], "Minimum"),
                maximum = number(values[9], "Maximum"),
            ),
        )
    }

    private fun number(input: String, field: String): Double? {
        if (input.isBlank()) return null
        return requireNotNull(input.trim().toDoubleOrNull()?.takeIf { it.isFinite() }) {
            "Enter a number for $field, or leave it blank."
        }
    }
}
