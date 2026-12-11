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

    /** The key Compose lists and the repository use to identify this profile. */
    val key: String get() = "$shard/$docKey"
}

/**
 * Identity and display fields for one diagnostic PID.
 *
 * The advanced fields are kept so the editor can show and round-trip them. They
 * are not part of the conversion applied to live values: their semantics are
 * not established from the bundled data, so the dashboard shows them as
 * metadata only rather than guessing.
 */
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

    val key: String get() = "$shard/$docKey/$seq"
}

/**
 * Optional conversion and range values for a PID.
 *
 * [multiplier], [divisor] and [offset] are applied in that order by
 * [PidConversion]. [type], [bits] and the remaining fields are metadata copied
 * from the source profile and preserved on save.
 */
data class PidDetails(
    val pidId: Long? = null,
    val type: Int? = null,
    val unit: Int? = null,
    val minimum: Double? = null,
    val maximum: Double? = null,
    val multiplier: Double? = null,
    val divisor: Double? = null,
    val offset: Double? = null,
    val dataLength: Int? = null,
    val bits: Int? = null,
    val bitIndex: Int? = null,
    val function: String? = null,
    val round: Int? = null,
    val signed: Boolean? = null,
    val responseBytes: Boolean? = null,
    val abrpRole: Int? = null,
    val textValues: String? = null,
    val skipCycles: Int? = null,
    val beforeCommand: String? = null,
    val afterCommand: String? = null,
)

/** One DTC description from one source. */
data class DtcRecord(
    val source: String,
    val seq: Int,
    val code: String,
    val description: String,
    val type: Int = 0,
) {
    val key: String get() = CatalogSql.encodeKey(source, seq)
}

/** One translated DTC description, keyed by source, language and sequence. */
data class DtcTranslation(
    val source: String,
    val lang: String,
    val seq: Int,
    val type: Int,
    val code: String,
    val description: String,
) {
    val key: String get() = CatalogSql.encodeKey(source, lang, seq)
}

/** A DTC database (one manufacturer or supplier) with its record count. */
data class DtcSource(val id: String, val name: String, val count: Int)

/** One VAG micro container: a fault-catalogue page with F, G and item rows. */
data class VagContainer(
    val id: Int,
    val flag: Int,
    val fRows: Int,
    val gRows: Int,
    val items: Int,
) {
    val title: String get() = "Container $id"
}

/**
 * One VAG micro item with its string offsets resolved for display.
 *
 * [codeReferenceRaw] is the encoded 24-bit field exactly as stored; the decoded
 * text, when the reference is a composite code list, is kept beside it rather
 * than instead of it.
 */
data class VagItem(
    val container: Int,
    val seq: Int,
    val codeReferenceRaw: Int,
    val enLong: String?,
    val ru: String?,
    val de: String?,
    val enShort: String?,
    val code: String?,
    val enLongOffset: Int,
    val ruOffset: Int,
    val deOffset: Int,
    val enShortOffset: Int,
    val codeOffset: Int,
) {
    val key: String get() = "$container/$seq"

    /** The description the app shows: English long form, then short, then code. */
    val displayText: String get() = enLong ?: enShort ?: code ?: "Item $seq"
}

/** One F row of a VAG micro container (a plain string table entry). */
data class VagFRow(val container: Int, val seq: Int, val offset: Int, val text: String)

/** One G row of a VAG micro container (a plain string table entry). */
data class VagGRow(val container: Int, val seq: Int, val offset: Int, val text: String)

/** One entry of the VAG string table. */
data class VagString(val offset: Int, val seq: Int, val text: String)

/** One VAG model code row, with its decoded model-code list and raw JSON. */
data class VagModelCode(
    val id: Long,
    val name: String?,
    val startYear: Int?,
    val endYear: Int?,
    val modelCodes: List<String>,
    val rawJson: String,
)

/** One Renault ECU identification record. */
data class RenaultEcu(
    val filename: String,
    val requestHeader: String?,
    val responseHeader: String?,
    val atst: String?,
    val startCommand: String?,
    val rebootCommand: String?,
    val identCount: Int,
    val identsJson: String,
    val rawJson: String,
) {
    val title: String get() = filename.removeSuffix(".db")
}

/** One parsed Renault identification entry. */
data class RenaultIdent(
    val requestHeader: String?,
    val diagVersion: Int?,
    val supplier: String?,
    val version: String?,
    val software: String?,
    val isEmpty: Boolean,
)

/** One embedded database (BSON, DTC or JSON pack) bundled with the catalog. */
data class EmbeddedDatabase(
    val name: String,
    val kind: String,
    val sourceSize: Long,
    val entryCount: Int,
) {
    val key: String get() = name
}

/** One entry of an embedded database, with the raw JSON kept verbatim. */
data class EmbeddedEntry(
    val database: String,
    val seq: Int,
    val uid: Long?,
    val name: String?,
    val description: String?,
    val groupId: Long?,
    val address: String?,
    val requestHeader: String?,
    val responseHeader: String?,
    val rawJson: String,
) {
    val key: String get() = CatalogSql.encodeKey(database, seq)

    val displayName: String get() = name ?: "Entry $seq"
}

/** A page of rows from a large table. */
data class Page<T>(
    val items: List<T>,
    val nextKey: String?,
) {
    val hasMore: Boolean get() = nextKey != null

    companion object {
        fun <T> empty(): Page<T> = Page(emptyList(), null)
    }
}

/** Counts shown at the top of the database screen. */
data class CatalogStats(
    val brands: Int,
    val models: Int,
    val profiles: Int,
    val pids: Int,
    val dtcCodes: Int,
    val dtcSources: Int = 0,
    val dtcTranslations: Int = 0,
    val vagContainers: Int = 0,
    val vagItems: Int = 0,
    val vagStrings: Int = 0,
    val vagModelCodes: Int = 0,
    val renaultEcus: Int = 0,
    val embeddedDatabases: Int = 0,
    val embeddedEntries: Int = 0,
    val catalogRows: Int = 0,
    val profileAliases: Int = 0,
)

/** Identifies one profile without loading it. */
data class ProfileRef(val shard: Int, val docKey: String)

/** A source that can be picked for a new DTC description, with its stored row count. */
data class DtcSourceOption(val id: String, val name: String, val count: Int)

/** A language that already has translations, plus the count of them. */
data class DtcLanguage(val lang: String, val count: Int)

/** Result of a merge or reset, for the status line. */
data class CatalogMaintenanceResult(val message: String, val userEdited: Boolean)

/** Identity of the writable database, for the backup/upgrade screens. */
data class CatalogIdentity(
    val schemaVersion: Int,
    val bundledAssetVersion: Int,
    val installedAssetVersion: Int,
    val fileSizeBytes: Long,
    val userEdited: Boolean,
)
