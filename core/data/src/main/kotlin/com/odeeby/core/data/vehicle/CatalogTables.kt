package com.odeeby.core.data.vehicle

/**
 * Which tables the app treats as editable and which are read-only reference
 * data.
 *
 * The distinction is a product rule, not a database rule: a bundled profile's
 * PIDs belong to a vendor catalogue and editing them would quietly invent
 * manufacturer data, while the user's own additions are theirs to change.
 */
object CatalogTables {
    /** Editable anywhere, including bundled rows. */
    val editable = listOf("brands", "models", "dtcs", "dtc_translations")

    /** Editable only for records the user added (see [customProfilePredicate]). */
    val editableWhenCustom = listOf("profiles", "profile_aliases", "catalog", "pids")

    /** Reference data, shown read-only. */
    val readOnly = listOf(
        "dtc_sources",
        "vag_micro_containers",
        "vag_micro_items",
        "vag_micro_f",
        "vag_micro_g",
        "vag_strings",
        "vag_model_codes",
        "renault_ecus",
        "embedded_dbs",
        "embedded_db_entries",
    )

    /** Every table the asset is required to contain. */
    val required = editable + editableWhenCustom + readOnly

    /**
     * A SQL predicate that is true for a profile the user created.
     *
     * Custom profiles always live in [VehicleCatalog.CUSTOM_SHARD]; the bundled
     * rows never do, so the shard alone is the test and no bookkeeping column
     * is needed.
     */
    fun customProfilePredicate(shardColumn: String = "shard"): String = "$shardColumn = ${VehicleCatalog.CUSTOM_SHARD}"
}
