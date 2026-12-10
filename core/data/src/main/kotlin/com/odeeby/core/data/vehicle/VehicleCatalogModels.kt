package com.odeeby.core.data.vehicle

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
    val title: String get() = "Profile $shard/$docKey"
}

/** Identity and display fields for one diagnostic PID. */
data class PidRecord(
    val shard: Int,
    val docKey: String,
    val seq: Int,
    val command: String?,
    val name: String?,
    val shortName: String?,
    val header: String?,
    val details: PidDetails,
) {
    val displayName: String get() = name ?: shortName ?: command ?: "PID $seq"
}

/** Optional conversion and range values for a PID. */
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
)
