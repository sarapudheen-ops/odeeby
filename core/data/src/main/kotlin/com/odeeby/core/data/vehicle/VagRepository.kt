package com.odeeby.core.data.vehicle

import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject

/**
 * The VAG micro database: containers, their items, the F/G string rows, the
 * shared string table and the model codes.
 *
 * Offsets are resolved against `vag_strings` in the query itself, so a page of
 * 100 items is five joins and one LIMIT rather than 500 round trips. A missing
 * offset yields null and the screen shows the offset instead of inventing text.
 */
class VagRepository internal constructor(private val database: () -> SQLiteDatabase) {

    fun containers(search: String = "", limit: Int = CatalogSql.PAGE_SIZE, afterKey: String? = null): Page<VagContainer> {
        val args = mutableListOf<String>()
        val where = StringBuilder("WHERE 1 = 1")
        val trimmed = search.trim()
        if (trimmed.isNotEmpty()) {
            where.append(" AND (CAST(id AS TEXT) LIKE ? OR EXISTS " +
                "(SELECT 1 FROM vag_micro_items i JOIN vag_strings s ON s.offset = i.en_long_off " +
                "WHERE i.container = vag_micro_containers.id AND s.text LIKE ?))")
            args += CatalogSql.prefix(trimmed)
            args += CatalogSql.like(trimmed)
        }
        afterKey?.let {
            where.append(" AND id > ?")
            args += it
        }
        args += (limit + 1).toString()
        val rows = CatalogSql.query(
            database(),
            "SELECT id, flag, f_count, g_count, item_count FROM vag_micro_containers $where " +
                "ORDER BY id LIMIT ?",
            args.toTypedArray(),
        ) {
            VagContainer(
                id = it.int("id"),
                flag = it.int("flag"),
                fRows = it.int("f_count"),
                gRows = it.int("g_count"),
                items = it.int("item_count"),
            )
        }
        return CatalogSql.page(rows, limit) { it.id.toString() }
    }

    fun countContainers(search: String = ""): Int = if (search.isBlank()) {
        CatalogSql.count(database(), "vag_micro_containers")
    } else {
        CatalogSql.scalarLong(
            database(),
            "SELECT count(*) FROM vag_micro_containers WHERE (CAST(id AS TEXT) LIKE ? OR EXISTS " +
                "(SELECT 1 FROM vag_micro_items i JOIN vag_strings s ON s.offset = i.en_long_off " +
                "WHERE i.container = vag_micro_containers.id AND s.text LIKE ?))",
            arrayOf(CatalogSql.prefix(search), CatalogSql.like(search)),
        ).toInt()
    }

    fun container(id: Int): VagContainer? = CatalogSql.first(
        database(),
        "SELECT id, flag, f_count, g_count, item_count FROM vag_micro_containers WHERE id = ?",
        arrayOf(id.toString()),
    ) {
        VagContainer(it.int("id"), it.int("flag"), it.int("f_count"), it.int("g_count"), it.int("item_count"))
    }

    /**
     * Items of one container with every string resolved.
     *
     * `code_ref_raw` is returned unchanged; the decoded code is the joined text
     * of the string table entry that the encoded reference points at. Some
     * references are composite (a 0x07-separated list) and are resolved as the
     * single string row that offset holds, which is how the source stores them.
     */
    fun items(
        container: Int,
        search: String = "",
        limit: Int = CatalogSql.PAGE_SIZE,
        afterSeq: Int? = null,
    ): Page<VagItem> {
        val args = mutableListOf<String>(container.toString())
        val where = StringBuilder("WHERE i.container = ?")
        val trimmed = search.trim()
        if (trimmed.isNotEmpty()) {
            where.append(
                " AND (s_en.text LIKE ? OR s_ru.text LIKE ? OR s_de.text LIKE ? OR " +
                    "s_short.text LIKE ? OR s_code.text LIKE ? OR CAST(i.code_ref_raw AS TEXT) LIKE ?)",
            )
            repeat(5) { args += CatalogSql.like(trimmed) }
            args += CatalogSql.prefix(trimmed)
        }
        afterSeq?.let {
            where.append(" AND i.seq > ?")
            args += it.toString()
        }
        args += (limit + 1).toString()
        val rows = CatalogSql.query(
            database(),
            ITEM_SELECT + " $where ORDER BY i.seq LIMIT ?",
            args.toTypedArray(),
        ) { readItem(it) }
        return CatalogSql.page(rows, limit) { it.seq.toString() }
    }

    fun countItems(container: Int, search: String = ""): Int {
        if (search.isBlank()) {
            return CatalogSql.scalarLong(
                database(),
                "SELECT count(*) FROM vag_micro_items WHERE container = ?",
                arrayOf(container.toString()),
            ).toInt()
        }
        val args = mutableListOf(container.toString())
        repeat(5) { args += CatalogSql.like(search) }
        args += CatalogSql.prefix(search)
        return CatalogSql.scalarLong(
            database(),
            "SELECT count(*) FROM vag_micro_items i " +
                "LEFT JOIN vag_strings s_en ON s_en.offset = i.en_long_off " +
                "LEFT JOIN vag_strings s_ru ON s_ru.offset = i.ru_off " +
                "LEFT JOIN vag_strings s_de ON s_de.offset = i.de_off " +
                "LEFT JOIN vag_strings s_short ON s_short.offset = i.en_short_off " +
                "LEFT JOIN vag_strings s_code ON s_code.offset = i.code_off " +
                "WHERE i.container = ? AND (s_en.text LIKE ? OR s_ru.text LIKE ? OR s_de.text LIKE ? OR " +
                "s_short.text LIKE ? OR s_code.text LIKE ? OR CAST(i.code_ref_raw AS TEXT) LIKE ?)",
            args.toTypedArray(),
        ).toInt()
    }

    fun item(container: Int, seq: Int): VagItem? = CatalogSql.first(
        database(),
        ITEM_SELECT + " WHERE i.container = ? AND i.seq = ?",
        arrayOf(container.toString(), seq.toString()),
    ) { readItem(it) }

    fun fRows(container: Int, limit: Int = CatalogSql.PAGE_SIZE, afterSeq: Int? = null): Page<VagFRow> {
        val args = mutableListOf(container.toString())
        val where = StringBuilder("WHERE container = ?")
        afterSeq?.let {
            where.append(" AND seq > ?")
            args += it.toString()
        }
        args += (limit + 1).toString()
        val rows = CatalogSql.query(
            database(),
            "SELECT container, seq, offset, text FROM vag_micro_f $where ORDER BY seq LIMIT ?",
            args.toTypedArray(),
        ) { VagFRow(it.int("container"), it.int("seq"), it.int("offset"), it.string("text")) }
        return CatalogSql.page(rows, limit) { it.seq.toString() }
    }

    fun gRows(container: Int, limit: Int = CatalogSql.PAGE_SIZE, afterSeq: Int? = null): Page<VagGRow> {
        val args = mutableListOf(container.toString())
        val where = StringBuilder("WHERE container = ?")
        afterSeq?.let {
            where.append(" AND seq > ?")
            args += it.toString()
        }
        args += (limit + 1).toString()
        val rows = CatalogSql.query(
            database(),
            "SELECT container, seq, offset, text FROM vag_micro_g $where ORDER BY seq LIMIT ?",
            args.toTypedArray(),
        ) { VagGRow(it.int("container"), it.int("seq"), it.int("offset"), it.string("text")) }
        return CatalogSql.page(rows, limit) { it.seq.toString() }
    }

    /** The string table, searchable by text, paged by offset. */
    fun strings(search: String = "", limit: Int = CatalogSql.PAGE_SIZE, afterKey: String? = null): Page<VagString> {
        val args = mutableListOf<String>()
        val where = StringBuilder("WHERE 1 = 1")
        if (search.isNotBlank()) {
            where.append(" AND text LIKE ?")
            args += CatalogSql.like(search)
        }
        afterKey?.let {
            where.append(" AND offset > ?")
            args += it
        }
        args += (limit + 1).toString()
        val rows = CatalogSql.query(
            database(),
            "SELECT offset, seq, text FROM vag_strings $where ORDER BY offset LIMIT ?",
            args.toTypedArray(),
        ) { VagString(it.int("offset"), it.int("seq"), it.string("text")) }
        return CatalogSql.page(rows, limit) { it.offset.toString() }
    }

    fun countStrings(search: String = ""): Int = if (search.isBlank()) {
        CatalogSql.count(database(), "vag_strings")
    } else {
        CatalogSql.scalarLong(
            database(),
            "SELECT count(*) FROM vag_strings WHERE text LIKE ?",
            arrayOf(CatalogSql.like(search)),
        ).toInt()
    }

    fun modelCodes(search: String = "", limit: Int = CatalogSql.PAGE_SIZE, afterId: Long? = null): Page<VagModelCode> {
        val args = mutableListOf<String>()
        val where = StringBuilder("WHERE 1 = 1")
        if (search.isNotBlank()) {
            where.append(" AND (name LIKE ? OR model_codes_json LIKE ?)")
            args += CatalogSql.like(search)
            args += CatalogSql.like(search)
        }
        afterId?.let {
            where.append(" AND id > ?")
            args += it.toString()
        }
        args += (limit + 1).toString()
        val rows = CatalogSql.query(
            database(),
            "SELECT id, name, start_year, end_year, model_codes_json, raw_json FROM vag_model_codes $where " +
                "ORDER BY id LIMIT ?",
            args.toTypedArray(),
        ) { readModelCode(it) }
        return CatalogSql.page(rows, limit) { it.id.toString() }
    }

    fun countModelCodes(search: String = ""): Int = if (search.isBlank()) {
        CatalogSql.count(database(), "vag_model_codes")
    } else {
        CatalogSql.scalarLong(
            database(),
            "SELECT count(*) FROM vag_model_codes WHERE name LIKE ? OR model_codes_json LIKE ?",
            arrayOf(CatalogSql.like(search), CatalogSql.like(search)),
        ).toInt()
    }

    fun modelCode(id: Long): VagModelCode? = CatalogSql.first(
        database(),
        "SELECT id, name, start_year, end_year, model_codes_json, raw_json FROM vag_model_codes WHERE id = ?",
        arrayOf(id.toString()),
    ) { readModelCode(it) }

    /** Resolves one string-table offset, for the raw reference shown in a detail view. */
    fun textAt(offset: Int): String? = CatalogSql.first(
        database(),
        "SELECT text FROM vag_strings WHERE offset = ?",
        arrayOf(offset.toString()),
    ) { it.string("text") }

    private fun readItem(cursor: android.database.Cursor): VagItem = VagItem(
        container = cursor.int("container"),
        seq = cursor.int("seq"),
        codeReferenceRaw = cursor.int("code_ref_raw"),
        enLong = cursor.nullableString("en_long"),
        ru = cursor.nullableString("ru"),
        de = cursor.nullableString("de"),
        enShort = cursor.nullableString("en_short"),
        code = cursor.nullableString("code"),
        enLongOffset = cursor.int("en_long_off"),
        ruOffset = cursor.int("ru_off"),
        deOffset = cursor.int("de_off"),
        enShortOffset = cursor.int("en_short_off"),
        codeOffset = cursor.int("code_off"),
    )

    private fun readModelCode(cursor: android.database.Cursor): VagModelCode = VagModelCode(
        id = cursor.long("id"),
        name = cursor.nullableString("name"),
        startYear = cursor.nullableInt("start_year"),
        endYear = cursor.nullableInt("end_year"),
        modelCodes = listOfJson(cursor.string("model_codes_json")),
        rawJson = cursor.string("raw_json"),
    )

    private fun listOfJson(json: String): List<String> = runCatching {
        val array = JSONArray(json)
        List(array.length()) { index ->
            val value = array.opt(index)
            if (value is JSONObject || value is JSONArray) value.toString() else value?.toString().orEmpty()
        }
    }.getOrDefault(emptyList())

    private companion object {
        @Suppress("MayBeConst")
        val ITEM_SELECT: String = "SELECT i.container AS container, i.seq AS seq, i.code_ref_raw AS code_ref_raw, " +
            "i.en_long_off AS en_long_off, i.ru_off AS ru_off, i.de_off AS de_off, " +
            "i.en_short_off AS en_short_off, i.code_off AS code_off, " +
            "s_en.text AS en_long, s_ru.text AS ru, s_de.text AS de, " +
            "s_short.text AS en_short, s_code.text AS code " +
            "FROM vag_micro_items i " +
            "LEFT JOIN vag_strings s_en ON s_en.offset = i.en_long_off " +
            "LEFT JOIN vag_strings s_ru ON s_ru.offset = i.ru_off " +
            "LEFT JOIN vag_strings s_de ON s_de.offset = i.de_off " +
            "LEFT JOIN vag_strings s_short ON s_short.offset = i.en_short_off " +
            "LEFT JOIN vag_strings s_code ON s_code.offset = i.code_off"
    }
}
