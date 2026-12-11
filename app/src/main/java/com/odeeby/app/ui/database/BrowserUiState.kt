package com.odeeby.app.ui.database

import com.odeeby.core.data.vehicle.CatalogIdentity
import com.odeeby.core.data.vehicle.DtcLanguage
import com.odeeby.core.data.vehicle.DtcRecord
import com.odeeby.core.data.vehicle.DtcSourceOption
import com.odeeby.core.data.vehicle.DtcTranslation
import com.odeeby.core.data.vehicle.EmbeddedDatabase
import com.odeeby.core.data.vehicle.EmbeddedEntry
import com.odeeby.core.data.vehicle.RenaultEcu
import com.odeeby.core.data.vehicle.RenaultIdent
import com.odeeby.core.data.vehicle.VagContainer
import com.odeeby.core.data.vehicle.VagItem
import com.odeeby.core.data.vehicle.VagModelCode

/** The tab the database screen is showing. */
enum class DatabaseTab { CATALOG, DTC, VAG, RENAULT, EMBEDDED, BACKUP }

/**
 * Shared shape for a keyset-paged list.
 *
 * [nextKey] is the key of the last row on screen, so "load more" never re-reads
 * or skips a row. [total] is the count the repository reports for the same
 * filter, which is what the header shows.
 */
data class PagedList<T>(
    val items: List<T> = emptyList(),
    val nextKey: String? = null,
    val total: Int = 0,
) {
    val hasMore: Boolean get() = nextKey != null
}

/** Everything the DTC browser needs. */
data class DtcUiState(
    val query: String = "",
    val source: String? = null,
    val language: String? = null,
    val sources: List<DtcSourceOption> = emptyList(),
    val languages: List<DtcLanguage> = emptyList(),
    val results: PagedList<DtcRecord> = PagedList(),
    val translations: PagedList<DtcTranslation> = PagedList(),
    val loading: Boolean = false,
    val problem: String? = null,
)

/** Everything the VAG browser needs. */
data class VagUiState(
    val query: String = "",
    val containers: PagedList<VagContainer> = PagedList(),
    val openContainer: VagContainer? = null,
    val itemQuery: String = "",
    val items: PagedList<VagItem> = PagedList(),
    val modelCodeQuery: String = "",
    val modelCodes: PagedList<VagModelCode> = PagedList(),
    val loading: Boolean = false,
    val problem: String? = null,
)

/** Everything the Renault browser needs. */
data class RenaultUiState(
    val query: String = "",
    val ecus: PagedList<RenaultEcu> = PagedList(),
    val openEcu: RenaultEcu? = null,
    val idents: List<RenaultIdent> = emptyList(),
    val loading: Boolean = false,
    val problem: String? = null,
)

/** Everything the embedded-database browser needs. */
data class EmbeddedUiState(
    val query: String = "",
    val databases: List<EmbeddedDatabase> = emptyList(),
    val openDatabase: EmbeddedDatabase? = null,
    val entryQuery: String = "",
    val uid: String = "",
    val entries: PagedList<EmbeddedEntry> = PagedList(),
    val openEntry: EmbeddedEntry? = null,
    val formattedJson: String = "",
    val loading: Boolean = false,
    val problem: String? = null,
)

/** Identity and maintenance actions for the backup tab. */
data class BackupUiState(
    val identity: CatalogIdentity? = null,
    val installStatus: String = "",
    val busy: Boolean = false,
    val lastResult: String? = null,
    val problem: String? = null,
)

/** A confirmation the screen is waiting on before it deletes anything. */
data class PendingDeletion(
    val title: String,
    val detail: String,
    val confirm: () -> Unit,
)
