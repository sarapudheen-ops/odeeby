package com.odeeby.core.data.vehicle

import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject

/**
 * The two remaining bundled reference sets: Renault ECU identification records
 * and the embedded BSON/JSON/DTC databases.
 *
 * Both are read-only. Their raw JSON is kept and returned verbatim; the parsed
 * shapes ([RenaultIdent], the embedded entry fields) are conveniences for the
 * list and detail screens, not a replacement for the stored document.
 */
class ReferenceRepository internal constructor(private val database: () -> SQLiteDatabase) {

    // --------------------------------------------------------- Renault ---

    fun renaultEcus(
        search: String = "",
        limit: Int = CatalogSql.PAGE_SIZE,
        afterKey: String? = null,
    ): Page<RenaultEcu> {
        val args = mutableListOf<String>()
        val where = StringBuilder("WHERE 1 = 1")
        if (search.isNotBlank()) {
            where.append(" AND (filename LIKE ? OR request_header LIKE ? OR response_header LIKE ? OR idents_json LIKE ?)")
            repeat(4) { args += CatalogSql.like(search) }
        }
        afterKey?.let {
            where.append(" AND filename > ?")
            args += it
        }
        args += (limit + 1).toString()
        val rows = CatalogSql.query(
            database(),
            "SELECT filename, request_header, response_header, atst, start_command, reboot_command, " +
                "ident_count, idents_json, raw_json FROM renault_ecus $where ORDER BY filename LIMIT ?",
            args.toTypedArray(),
        ) { readRenault(it) }
        return CatalogSql.page(rows, limit) { it.filename }
    }

    fun countRenaultEcus(search: String = ""): Int = if (search.isBlank()) {
        CatalogSql.count(database(), "renault_ecus")
    } else {
        CatalogSql.scalarLong(
            database(),
            "SELECT count(*) FROM renault_ecus WHERE filename LIKE ? OR request_header LIKE ? OR " +
                "response_header LIKE ? OR idents_json LIKE ?",
            Array(4) { CatalogSql.like(search) },
        ).toInt()
    }

    fun renaultEcu(filename: String): RenaultEcu? = CatalogSql.first(
        database(),
        "SELECT filename, request_header, response_header, atst, start_command, reboot_command, " +
            "ident_count, idents_json, raw_json FROM renault_ecus WHERE filename = ?",
        arrayOf(filename),
    ) { readRenault(it) }

    /** Parses an ECU's identification list, skipping anything unreadable. */
    fun renaultIdents(ecu: RenaultEcu): List<RenaultIdent> = runCatching {
        val array = JSONArray(ecu.identsJson)
        List(array.length()) { index ->
            val item = array.optJSONObject(index) ?: return@List null
            RenaultIdent(
                requestHeader = item.textOrNull("RequestHeader"),
                diagVersion = if (item.has("diagversion")) item.optInt("diagversion") else null,
                supplier = item.textOrNull("supplier"),
                version = item.textOrNull("version"),
                software = item.textOrNull("soft"),
                isEmpty = item.optBoolean("IsEmpty", false),
            )
        }.filterNotNull()
    }.getOrDefault(emptyList())

    // -------------------------------------------------------- Embedded ---

    fun embeddedDatabases(search: String = ""): List<EmbeddedDatabase> {
        val where = if (search.isBlank()) "" else "WHERE db LIKE ? OR kind LIKE ?"
        val args = if (search.isBlank()) emptyArray() else Array(2) { CatalogSql.like(search) }
        return CatalogSql.query(
            database(),
            "SELECT db, kind, source_size, entry_count FROM embedded_dbs $where ORDER BY db",
            args,
        ) {
            EmbeddedDatabase(
                name = it.string("db"),
                kind = it.string("kind"),
                sourceSize = it.long("source_size"),
                entryCount = it.int("entry_count"),
            )
        }
    }

    fun embeddedDatabase(name: String): EmbeddedDatabase? = CatalogSql.first(
        database(),
        "SELECT db, kind, source_size, entry_count FROM embedded_dbs WHERE db = ?",
        arrayOf(name),
    ) {
        EmbeddedDatabase(it.string("db"), it.string("kind"), it.long("source_size"), it.int("entry_count"))
    }

    /**
     * Entries of one embedded database, filtered by database, UID, name and
     * description. The database is required so a page never spans packs.
     */
    fun embeddedEntries(
        databaseName: String?,
        query: String = "",
        limit: Int = CatalogSql.PAGE_SIZE,
        afterKey: String? = null,
    ): Page<EmbeddedEntry> {
        val args = mutableListOf<String>()
        val where = StringBuilder("WHERE 1 = 1")
        databaseName?.takeIf { it.isNotBlank() }?.let {
            where.append(" AND db = ?")
            args += it
        }
        appendEntryFilter(where, args, query)
        afterKey?.let {
            val key = CatalogSql.decodeKey(it)
            where.append(" AND (db > ? OR (db = ? AND seq > ?))")
            args += key[0]
            args += key[0]
            args += key[1]
        }
        args += (limit + 1).toString()
        val rows = CatalogSql.query(
            database(),
            "SELECT db, seq, uid, name, description, group_id, address, rqh, rsh, raw_json " +
                "FROM embedded_db_entries $where ORDER BY db, seq LIMIT ?",
            args.toTypedArray(),
        ) { readEmbedded(it) }
        return CatalogSql.page(rows, limit) { CatalogSql.encodeKey(it.database, it.seq) }
    }

    fun countEmbeddedEntries(databaseName: String? = null, query: String = ""): Int {
        val args = mutableListOf<String>()
        val where = StringBuilder("WHERE 1 = 1")
        databaseName?.takeIf { it.isNotBlank() }?.let {
            where.append(" AND db = ?")
            args += it
        }
        appendEntryFilter(where, args, query)
        return CatalogSql.scalarLong(
            database(),
            "SELECT count(*) FROM embedded_db_entries $where",
            args.toTypedArray(),
        ).toInt()
    }

    fun embeddedEntry(databaseName: String, seq: Int): EmbeddedEntry? = CatalogSql.first(
        database(),
        "SELECT db, seq, uid, name, description, group_id, address, rqh, rsh, raw_json " +
            "FROM embedded_db_entries WHERE db = ? AND seq = ?",
        arrayOf(databaseName, seq.toString()),
    ) { readEmbedded(it) }

    /** UID, name and description are searched together; a number matches the UID exactly. */
    /**
     * Adds the free-text/UID filter for embedded entries.
     *
     * Everything is one OR-group: a term matches the name, the description or
     * the start of the UID, and a numeric term also matches the UID exactly.
     * Grouping matters here — appending a second `AND (…)` would *widen* the
     * first group instead of narrowing it.
     */
    private fun appendEntryFilter(where: StringBuilder, args: MutableList<String>, query: String) {
        if (query.isBlank()) return
        val trimmed = query.trim()
        where.append(
            " AND (name LIKE ? OR description LIKE ? OR CAST(uid AS TEXT) LIKE ?" +
                (if (trimmed.toLongOrNull() != null) " OR uid = ?" else "") + ")",
        )
        args += CatalogSql.like(trimmed)
        args += CatalogSql.like(trimmed)
        args += CatalogSql.prefix(trimmed)
        if (trimmed.toLongOrNull() != null) args += trimmed
    }

    private fun readRenault(cursor: android.database.Cursor): RenaultEcu = RenaultEcu(
        filename = cursor.string("filename"),
        requestHeader = cursor.nullableString("request_header"),
        responseHeader = cursor.nullableString("response_header"),
        atst = cursor.nullableString("atst"),
        startCommand = cursor.nullableString("start_command"),
        rebootCommand = cursor.nullableString("reboot_command"),
        identCount = cursor.int("ident_count"),
        identsJson = cursor.string("idents_json"),
        rawJson = cursor.string("raw_json"),
    )

    private fun readEmbedded(cursor: android.database.Cursor): EmbeddedEntry = EmbeddedEntry(
        database = cursor.string("db"),
        seq = cursor.int("seq"),
        uid = cursor.nullableLong("uid"),
        name = cursor.nullableString("name"),
        description = cursor.nullableString("description"),
        groupId = cursor.nullableLong("group_id"),
        address = cursor.nullableString("address"),
        requestHeader = cursor.nullableString("rqh"),
        responseHeader = cursor.nullableString("rsh"),
        rawJson = cursor.string("raw_json"),
    )

    /** A string member, or null when it is absent, JSON null or blank. */
    private fun JSONObject.textOrNull(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

    companion object {
        /** Pretty-prints stored JSON for a detail view; returns the input when it is not JSON. */
        fun pretty(json: String): String = runCatching {
            when {
                json.trimStart().startsWith("[") -> JSONArray(json).toString(2)
                json.trimStart().startsWith("{") -> JSONObject(json).toString(2)
                else -> json
            }
        }.getOrDefault(json)
    }
}
