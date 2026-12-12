package com.odeeby.core.data.vehicle

import kotlinx.serialization.Serializable

/** A manufacturer or vehicle family in the catalog. */
data class Brand(val id: Long, val name: String)

/** A model belonging to [Brand.id]. */
data class VehicleModel(val id: Long, val brandId: Long, val name: String)

/** A profile containing vehicle-specific diagnostic commands. */
data class ProfileSummary(
    val shard: Int,
    val docKey: String,
    val profileId: Long?,
    val pidCount: Int,
    val aliases: List<String>,
) {
    val editable: Boolean get() = shard == VehicleCatalog.CUSTOM_SHARD
    val title: String get() = if (editable) "Workshop $docKey" else "Profile $shard/$docKey"

    fun contains(row: PidRecord): Boolean = row.shard == shard && row.docKey == docKey
}

/** Identity and display fields for one diagnostic PID. */
@Serializable
data class PidRecord(
    val shard: Int,
    val docKey: String,
    val seq: Int,
    val command: String?,
    val name: String?,
    val shortName: String?,
    val header: String?,
    val details: PidDetails,
    /** Optimistic concurrency token. Null is the original, unedited revision. */
    val revision: String? = null,
) {
    val displayName: String
        get() = listOfNotNull(name, shortName, command).firstOrNull { it.isNotBlank() && !it.contains("RES(") }
            ?: "PID $seq (label unavailable)"
}

/** Optional conversion and range values for a PID. */
@Serializable
data class PidDetails(
    val pidId: Long? = null,
    val type: Int? = null,
    val unit: Int? = null,
    val minimum: Double? = null,
    val maximum: Double? = null,
    val multiplier: Double? = null,
    val divisor: Double? = null,
    val offset: Double? = null,
)

/** One DTC description from one source. */
data class DtcRecord(
    val source: String,
    val seq: Int,
    val code: String,
    val description: String,
)

/** Counts shown at the top of the database screen. */
data class CatalogStats(
    val brands: Int,
    val models: Int,
    val profiles: Int,
    val pids: Int,
    val dtcCodes: Int,
    /** Null for installations with edits that may predate complete tracking. */
    val trackedEdits: Long? = null,
)
