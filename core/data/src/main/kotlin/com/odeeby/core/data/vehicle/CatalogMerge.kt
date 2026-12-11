package com.odeeby.core.data.vehicle

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import java.io.File

/**
 * Merges a newer bundled asset into a writable catalog that may hold user edits.
 *
 * The writable copy and the asset always derive from the same schema and the
 * same bundled rows, so a row that exists in both carries the same primary key.
 * The merge is therefore a row reconciliation:
 *
 * - Reference tables are replaced from the new asset; the app never edits them.
 * - `brands` and `models` are merged by primary key. A row present in both keeps
 *   the user's name, so a rename survives the upgrade. A row present only in
 *   the writable copy was created by the user and is kept. A row present only
 *   in the asset is new and is inserted.
 * - `dtcs` and `dtc_translations` are merged by primary key; the user's rows
 *   win, and rows the user added but the asset does not have stay.
 * - `dtc_sources` is the asset's list plus any source the user created.
 * - Profiles in shard 90, and everything hanging off them, are the user's own
 *   and are never read, replaced or deleted. Bundled profiles are replaced.
 *
 * The whole merge runs in one transaction on top of a copy of the writable
 * file; a failure leaves the previous file untouched.
 */
internal object CatalogMerge {

    /** Replaced wholesale from the asset. */
    private val referenceTables = listOf(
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

    fun merge(writable: SQLiteDatabase, assetFile: File) {
        val asset = SQLiteDatabase.openDatabase(assetFile.path, null, SQLiteDatabase.OPEN_READONLY)
        try {
            writable.beginTransaction()
            try {
                mergeBrands(writable, asset)
                mergeModels(writable, asset)
                mergeDtos(writable, asset)
                mergeTranslations(writable, asset)
                mergeDtcSources(writable, asset)
                for (table in referenceTables) replaceTable(writable, asset, table)
                replaceBundledProfiles(writable, asset)
                stamp(writable)
                writable.setTransactionSuccessful()
            } finally {
                writable.endTransaction()
            }
        } finally {
            asset.close()
        }
    }

    // ------------------------------------------------- brands and models ---

    /**
     * Reconciles `brands` by primary key.
     *
     * The asset's rows are written first and the user's rows over them, so a
     * brand that exists in both keeps the user's name and a brand the user
     * added survives. The table is never emptied first: `models` has a foreign
     * key into it.
     */
    private fun mergeBrands(writable: SQLiteDatabase, asset: SQLiteDatabase) {
        val select = "SELECT id, name FROM brands"
        val upsert = writable.compileStatement("INSERT OR REPLACE INTO brands (id, name) VALUES (?, ?)")
        upsert.use { statement ->
            val assetRows = CatalogSql.query(asset, select) { it.long("id") to it.string("name") }
            val userRows = CatalogSql.query(writable, select) { it.long("id") to it.string("name") }
            for ((id, name) in assetRows + userRows) {
                statement.clearBindings()
                statement.bindLong(1, id)
                statement.bindString(2, name)
                statement.executeInsert()
            }
        }
    }

    private data class ModelRow(val id: Long, val brandId: Long, val name: String)

    /** Reconciles `models` the same way as [mergeBrands], keeping the user's names. */
    private fun mergeModels(writable: SQLiteDatabase, asset: SQLiteDatabase) {
        val select = "SELECT id, brand_id, name FROM models"
        val brandIds = CatalogSql.query(writable, "SELECT id FROM brands") { it.getLong(0) }.toSet()
        val assetRows = CatalogSql.query(asset, select) { readModel(it) }
        val userRows = CatalogSql.query(writable, select) { readModel(it) }
        val upsert = writable.compileStatement("INSERT OR REPLACE INTO models (id, brand_id, name) VALUES (?, ?, ?)")
        upsert.use { statement ->
            for (row in (assetRows + userRows).filter { it.brandId in brandIds }) {
                statement.clearBindings()
                statement.bindLong(1, row.id)
                statement.bindLong(2, row.brandId)
                statement.bindString(3, row.name)
                statement.executeInsert()
            }
        }
    }

    private fun readModel(cursor: Cursor): ModelRow =
        ModelRow(cursor.getLong(0), cursor.getLong(1), cursor.getString(2))

    // -------------------------------------------------------------- DTCs ---

    private data class DtcRow(
        val source: String,
        val seq: Int,
        val type: Int,
        val code: String,
        val description: String,
    )

    private fun mergeDtos(writable: SQLiteDatabase, asset: SQLiteDatabase) {
        val select = "SELECT source, seq, type, code, description FROM dtcs"
        val merged = linkedMapOf<Pair<String, Int>, DtcRow>()
        for (row in CatalogSql.query(asset, select) { readDtc(it) }) merged[row.source to row.seq] = row
        for (row in CatalogSql.query(writable, select) { readDtc(it) }) merged[row.source to row.seq] = row
        val upsert = writable.compileStatement(
            "INSERT OR REPLACE INTO dtcs (source, seq, type, code, description) VALUES (?, ?, ?, ?, ?)",
        )
        upsert.use { statement ->
            for (row in merged.values) {
                statement.clearBindings()
                statement.bindString(1, row.source)
                statement.bindLong(2, row.seq.toLong())
                statement.bindLong(3, row.type.toLong())
                statement.bindString(4, row.code)
                statement.bindString(5, row.description)
                statement.executeInsert()
            }
        }
    }

    private fun readDtc(cursor: Cursor): DtcRow =
        DtcRow(cursor.getString(0), cursor.getInt(1), cursor.getInt(2), cursor.getString(3), cursor.getString(4))

    private data class TranslationRow(
        val source: String,
        val lang: String,
        val seq: Int,
        val type: Int,
        val code: String,
        val description: String,
    )

    private fun mergeTranslations(writable: SQLiteDatabase, asset: SQLiteDatabase) {
        val select = "SELECT source, lang, seq, type, code, description FROM dtc_translations"
        val merged = linkedMapOf<Triple<String, String, Int>, TranslationRow>()
        for (row in CatalogSql.query(asset, select) { readTranslation(it) }) {
            merged[Triple(row.source, row.lang, row.seq)] = row
        }
        for (row in CatalogSql.query(writable, select) { readTranslation(it) }) {
            merged[Triple(row.source, row.lang, row.seq)] = row
        }
        val upsert = writable.compileStatement(
            "INSERT OR REPLACE INTO dtc_translations (source, lang, seq, type, code, description) " +
                "VALUES (?, ?, ?, ?, ?, ?)",
        )
        upsert.use { statement ->
            for (row in merged.values) {
                statement.clearBindings()
                statement.bindString(1, row.source)
                statement.bindString(2, row.lang)
                statement.bindLong(3, row.seq.toLong())
                statement.bindLong(4, row.type.toLong())
                statement.bindString(5, row.code)
                statement.bindString(6, row.description)
                statement.executeInsert()
            }
        }
    }

    private fun readTranslation(cursor: Cursor): TranslationRow = TranslationRow(
        cursor.getString(0),
        cursor.getString(1),
        cursor.getInt(2),
        cursor.getInt(3),
        cursor.getString(4),
        cursor.getString(5),
    )

    /** The asset's sources, plus any source the user created, with fresh counts. */
    private fun mergeDtcSources(writable: SQLiteDatabase, asset: SQLiteDatabase) {
        if ("dtc_sources" !in CatalogAssetInstaller.tableNames(writable)) return
        val names = linkedMapOf<String, String>()
        for (row in CatalogSql.query(asset, "SELECT id, name FROM dtc_sources") {
            it.getString(0) to it.getString(1)
        }) {
            names[row.first] = row.second
        }
        for (row in CatalogSql.query(writable, "SELECT id, name FROM dtc_sources") {
            it.getString(0) to it.getString(1)
        }) {
            names[row.first] = row.second
        }
        writable.execSQL("DELETE FROM dtc_sources")
        for ((id, name) in names) {
            val count = CatalogSql.scalarLong(writable, "SELECT count(*) FROM dtcs WHERE source = ?", arrayOf(id))
            writable.execSQL(
                "INSERT INTO dtc_sources (id, name, count) VALUES (?, ?, ?)",
                arrayOf(id, name, count),
            )
        }
    }

    // ---------------------------------------------------- bundled tables ---

    /**
     * Replaces a reference table from the asset.
     *
     * None of the reference tables declares a foreign key, so the rows can be
     * dropped and rewritten wholesale; this is the one place where the old
     * rows really are discarded rather than reconciled.
     */
    private fun replaceTable(writable: SQLiteDatabase, asset: SQLiteDatabase, table: String) {
        if (table !in CatalogAssetInstaller.tableNames(writable)) return
        writable.execSQL("DELETE FROM \"$table\"")
        copyTable(asset, writable, table)
    }

    /**
     * Replaces the bundled profiles and their children, leaving shard 90 alone.
     *
     * The deletes are ordered so no foreign key ever points at a deleted row:
     * PIDs first, then aliases, then catalog links, then the profiles.
     */
    private fun replaceBundledProfiles(writable: SQLiteDatabase, asset: SQLiteDatabase) {
        val shard = arrayOf(VehicleCatalog.CUSTOM_SHARD.toString())
        writable.execSQL("DELETE FROM pids WHERE shard <> ?", shard)
        writable.execSQL("DELETE FROM profile_aliases WHERE shard <> ?", shard)
        writable.execSQL(
            "DELETE FROM catalog WHERE alias NOT IN (SELECT alias FROM profile_aliases) " +
                "OR model_id NOT IN (SELECT id FROM models)",
        )
        // `catalog` is keyed by (model_id, alias), so a bundled link has to be removed
        // before the asset's copy is inserted. Only links that go through a bundled
        // alias are dropped; a link to the user's own profile (shard 90) is kept.
        writable.execSQL(
            "DELETE FROM catalog WHERE alias IN " +
                "(SELECT alias FROM profile_aliases WHERE shard <> ?)",
            shard,
        )
        writable.execSQL("DELETE FROM profiles WHERE shard <> ?", shard)
        copyTable(asset, writable, "profiles", "shard <> ?", shard)
        copyTable(asset, writable, "profile_aliases", "shard <> ?", shard)
        copyTable(asset, writable, "catalog")
        copyTable(asset, writable, "pids", "shard <> ?", shard)
    }

    private fun stamp(writable: SQLiteDatabase) {
        if ("catalog_meta" !in CatalogAssetInstaller.tableNames(writable)) return
        writable.execSQL(
            "INSERT OR REPLACE INTO catalog_meta (key, value) VALUES (?, ?)",
            arrayOf(VehicleCatalog.SCHEMA_VERSION_KEY, VehicleCatalog.SCHEMA_VERSION.toString()),
        )
    }

    /** Copies a table, matching columns by name and preserving every value. */
    private fun copyTable(
        from: SQLiteDatabase,
        to: SQLiteDatabase,
        table: String,
        where: String? = null,
        args: Array<String> = emptyArray(),
    ) {
        val targetColumns = columns(to, table)
        val sourceColumns = columns(from, table)
        val shared = targetColumns.filter(sourceColumns::contains)
        if (shared.isEmpty()) return
        val columnList = shared.joinToString(", ") { "\"$it\"" }
        val selection = where?.let { " WHERE $it" }.orEmpty()
        val placeholders = shared.joinToString(", ") { "?" }
        // `OR REPLACE` because a copied row can already be present: the asset a
        // user picks may itself contain a row this copy already holds.
        val insert = to.compileStatement("INSERT OR REPLACE INTO \"$table\" ($columnList) VALUES ($placeholders)")
        insert.use { statement -> copyRows(from, table, columnList, selection, args, shared, statement) }
    }

    private fun copyRows(
        from: SQLiteDatabase,
        table: String,
        columnList: String,
        selection: String,
        args: Array<String>,
        shared: List<String>,
        insert: android.database.sqlite.SQLiteStatement,
    ) {
        from.rawQuery("SELECT $columnList FROM \"$table\"$selection", args).use { cursor ->
            while (cursor.moveToNext()) {
                insert.clearBindings()
                for (index in shared.indices) bind(insert, index + 1, cursor, index)
                insert.executeInsert()
            }
        }
    }

    private fun bind(statement: android.database.sqlite.SQLiteStatement, position: Int, cursor: Cursor, index: Int) {
        when (cursor.getType(index)) {
            Cursor.FIELD_TYPE_NULL -> statement.bindNull(position)
            Cursor.FIELD_TYPE_INTEGER -> statement.bindLong(position, cursor.getLong(index))
            Cursor.FIELD_TYPE_FLOAT -> statement.bindDouble(position, cursor.getDouble(index))
            else -> statement.bindString(position, cursor.getString(index))
        }
    }

    private fun columns(database: SQLiteDatabase, table: String): List<String> = runCatching {
        CatalogSql.query(database, "PRAGMA table_info(\"$table\")") { it.getString(1) }
    }.getOrDefault(emptyList())
}
