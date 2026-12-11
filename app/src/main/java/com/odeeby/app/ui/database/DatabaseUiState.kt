package com.odeeby.app.ui.database

import com.odeeby.core.data.vehicle.Brand
import com.odeeby.core.data.vehicle.CatalogIdentity
import com.odeeby.core.data.vehicle.CatalogStats
import com.odeeby.core.data.vehicle.DtcLanguage
import com.odeeby.core.data.vehicle.DtcRecord
import com.odeeby.core.data.vehicle.DtcSourceOption
import com.odeeby.core.data.vehicle.DtcTranslation
import com.odeeby.core.data.vehicle.EmbeddedDatabase
import com.odeeby.core.data.vehicle.EmbeddedEntry
import com.odeeby.core.data.vehicle.Page
import com.odeeby.core.data.vehicle.PidDetails
import com.odeeby.core.data.vehicle.PidRecord
import com.odeeby.core.data.vehicle.ProfileSummary
import com.odeeby.core.data.vehicle.RenaultEcu
import com.odeeby.core.data.vehicle.RenaultIdent
import com.odeeby.core.data.vehicle.VagContainer
import com.odeeby.core.data.vehicle.VagFRow
import com.odeeby.core.data.vehicle.VagGRow
import com.odeeby.core.data.vehicle.VagItem
import com.odeeby.core.data.vehicle.VagModelCode
import com.odeeby.core.data.vehicle.VagString
import com.odeeby.core.data.vehicle.VehicleModel

/** The independent areas of the offline database screen. */
enum class DatabaseTab { CATALOG, DTC, VAG, RENAULT, EMBEDDED, BACKUP }

/** One labelled value in a catalog edit form. */
data class FormField(val label: String, val initial: String = "")

/** The current brand → model → profile drill-down. */
data class CatalogSelection(
    val brand: Brand? = null,
    val model: VehicleModel? = null,
    val profile: ProfileSummary? = null,
)

/** All mutable state needed by the database screen. Large rows arrive in bounded pages. */
data class DatabaseUiState(
    val loading: Boolean = false,
    val tab: DatabaseTab = DatabaseTab.CATALOG,
    val stats: CatalogStats? = null,
    val identity: CatalogIdentity? = null,
    val brands: List<Brand> = emptyList(),
    val models: List<VehicleModel> = emptyList(),
    val profiles: List<ProfileSummary> = emptyList(),
    val pids: List<PidRecord> = emptyList(),
    val pidsNextKey: String? = null,
    val pidQuery: String = "",
    val dtcResults: List<DtcRecord> = emptyList(),
    val selection: CatalogSelection = CatalogSelection(),
    val dashboardProfileKey: String? = null,
    val dashboardPidSequences: Set<Int> = emptySet(),
    val dtcQuery: String = "",
    val dtcSource: String? = null,
    val dtcLanguage: String? = null,
    val dtcSources: List<DtcSourceOption> = emptyList(),
    val dtcLanguages: List<DtcLanguage> = emptyList(),
    val dtcDescriptions: Page<DtcRecord> = Page.empty(),
    val dtcTranslations: Page<DtcTranslation> = Page.empty(),
    val vagContainerQuery: String = "",
    val vagContainers: Page<VagContainer> = Page.empty(),
    val vagContainer: VagContainer? = null,
    val vagItemQuery: String = "",
    val vagItems: Page<VagItem> = Page.empty(),
    val vagFRows: Page<VagFRow> = Page.empty(),
    val vagGRows: Page<VagGRow> = Page.empty(),
    val vagStringQuery: String = "",
    val vagStrings: Page<VagString> = Page.empty(),
    val vagModelQuery: String = "",
    val vagModelCodes: Page<VagModelCode> = Page.empty(),
    val renaultQuery: String = "",
    val renaultEcus: Page<RenaultEcu> = Page.empty(),
    val renaultEcu: RenaultEcu? = null,
    val renaultIdents: List<RenaultIdent> = emptyList(),
    val embeddedQuery: String = "",
    val embeddedDatabases: List<EmbeddedDatabase> = emptyList(),
    val embeddedDatabase: EmbeddedDatabase? = null,
    val embeddedEntryQuery: String = "",
    val embeddedEntries: Page<EmbeddedEntry> = Page.empty(),
    val maintenanceMessage: String? = null,
    val message: String? = null,
)

/** Text entered by the PID editor before every advanced field is parsed and validated. */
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
    val dataLength: String = "",
    val bits: String = "",
    val bitIndex: String = "",
    val function: String = "",
    val round: String = "",
    val signed: String = "",
    val responseBytes: String = "",
    val abrpRole: String = "",
    val textValues: String = "",
    val skipCycles: String = "",
    val beforeCommand: String = "",
    val afterCommand: String = "",
) {
    fun toRecord(profile: ProfileSummary, seq: Int): PidRecord = PidRecord(
        shard = profile.shard,
        docKey = profile.docKey,
        seq = seq,
        command = command,
        name = name,
        shortName = shortName,
        header = header,
        details = PidDetails(
            unit = intValue(unitCode, "Unit code"),
            minimum = doubleValue(minimum, "Minimum"),
            maximum = doubleValue(maximum, "Maximum"),
            multiplier = doubleValue(multiplier, "Multiplier"),
            divisor = doubleValue(divisor, "Divisor"),
            offset = doubleValue(offset, "Offset"),
            dataLength = intValue(dataLength, "Data length"),
            bits = intValue(bits, "Bits"),
            bitIndex = intValue(bitIndex, "Bit index"),
            function = function.ifBlank { null },
            round = intValue(round, "Round"),
            signed = booleanValue(signed, "Signed"),
            responseBytes = booleanValue(responseBytes, "Response bytes"),
            abrpRole = intValue(abrpRole, "ABRP role"),
            textValues = textValues.ifBlank { null },
            skipCycles = intValue(skipCycles, "Skip cycles"),
            beforeCommand = beforeCommand.ifBlank { null },
            afterCommand = afterCommand.ifBlank { null },
        ),
    )

    companion object {
        fun from(record: PidRecord): PidForm = PidForm(
            command = record.command.orEmpty(),
            name = record.name.orEmpty(),
            shortName = record.shortName.orEmpty(),
            header = record.header.orEmpty(),
            unitCode = text(record.details.unit),
            multiplier = text(record.details.multiplier),
            divisor = text(record.details.divisor),
            offset = text(record.details.offset),
            minimum = text(record.details.minimum),
            maximum = text(record.details.maximum),
            dataLength = text(record.details.dataLength),
            bits = text(record.details.bits),
            bitIndex = text(record.details.bitIndex),
            function = record.details.function.orEmpty(),
            round = text(record.details.round),
            signed = record.details.signed?.toString().orEmpty(),
            responseBytes = record.details.responseBytes?.toString().orEmpty(),
            abrpRole = text(record.details.abrpRole),
            textValues = record.details.textValues.orEmpty(),
            skipCycles = text(record.details.skipCycles),
            beforeCommand = record.details.beforeCommand.orEmpty(),
            afterCommand = record.details.afterCommand.orEmpty(),
        )

        private fun text(value: Any?): String = value?.toString().orEmpty()

        private fun intValue(value: String, label: String): Int? {
            val clean = value.trim()
            if (clean.isEmpty()) return null
            return requireNotNull(clean.toIntOrNull()) { "$label must be a whole number." }
        }

        private fun doubleValue(value: String, label: String): Double? {
            val clean = value.trim()
            if (clean.isEmpty()) return null
            val number = requireNotNull(clean.toDoubleOrNull()) { "$label must be a number." }
            require(number.isFinite()) { "$label must be finite." }
            return number
        }

        private fun booleanValue(value: String, label: String): Boolean? {
            val clean = value.trim().lowercase()
            require(clean in BOOLEAN_INPUTS) { "$label must be true or false." }
            return when (clean) {
                "true", "1", "yes" -> true
                "false", "0", "no" -> false
                else -> null
            }
        }

        private val BOOLEAN_INPUTS = setOf("", "true", "1", "yes", "false", "0", "no")
    }
}
