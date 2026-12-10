package com.odeeby.core.data.vehicle

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import java.util.Locale

/**
 * DTC descriptions and translations: browsing, filters and editing.
 *
 * Kept in its own class so [VehicleCatalog] stays a facade and so the DTC rules
 * (code normalisation, source/language validation, duplicate handling) are
 * stated in one place.
 */
class DtcRepository internal constructor(private val database: () -> SQLiteDatabase) {

    /** Every source, with the count the source table records. */
    fun sources(): List<DtcSourceOption> = CatalogSql.query(
        database(),
        "SELECT id, name, count FROM dtc_sources ORDER BY name COLLATE NOCASE",
    ) { DtcSourceOption(it.string("id"), it.string("name"), it.int("count")) }

    /** The languages that already have translations, for the filter chips. */
    fun languages(): List<DtcLanguage> = CatalogSql.query(
        database(),
        "SELECT lang, count(*) AS n FROM dtc_translations GROUP BY lang ORDER BY lang",
    ) { DtcLanguage(it.string("lang"), it.int("n")) }

    /**
     * Searches descriptions by code and optional source.
     *
     * [query] matches a code prefix or substring, so "P03" finds P0301 and
     * "301" finds it too. An empty query lists the source's rows from the
     * beginning, which is what the browser shows before the user types.
     */
    fun searchDescriptions(
        query: String = "",
        source: String? = null,
        limit: Int = CatalogSql.PAGE_SIZE,
        afterKey: String? = null,
    ): Page<DtcRecord> {
        val args = mutableListOf<String>()
        val where = StringBuilder("WHERE 1 = 1")
        val trimmed = query.trim().uppercase(Locale.ROOT)
        if (trimmed.isNotEmpty()) {
            where.append(" AND (code LIKE ? OR description LIKE ?)")
            args += CatalogSql.like(trimmed)
            args += CatalogSql.like(query.trim())
        }
        source?.takeIf { it.isNotBlank() }?.let {
            where.append(" AND source = ?")
            args += it
        }
        afterKey?.let {
            val key = CatalogSql.decodeKey(it)
            where.append(" AND (source > ? OR (source = ? AND seq > ?))")
            args += key[0]
            args += key[0]
            args += key[1]
        }
        args += (limit + 1).toString()
        val rows = CatalogSql.query(
            database(),
            "SELECT source, seq, type, code, description FROM dtcs $where " +
                "ORDER BY source, seq LIMIT ?",
            args.toTypedArray(),
        ) {
            DtcRecord(
                source = it.string("source"),
                seq = it.int("seq"),
                code = it.string("code"),
                description = it.string("description"),
                type = it.int("type"),
            )
        }
        return CatalogSql.page(rows, limit) { CatalogSql.encodeKey(it.source, it.seq) }
    }

    /** How many descriptions match the same filters, without loading them. */
    fun countDescriptions(query: String = "", source: String? = null): Int {
        val args = mutableListOf<String>()
        val where = StringBuilder("WHERE 1 = 1")
        val trimmed = query.trim().uppercase(Locale.ROOT)
        if (trimmed.isNotEmpty()) {
            where.append(" AND (code LIKE ? OR description LIKE ?)")
            args += CatalogSql.like(trimmed)
            args += CatalogSql.like(query.trim())
        }
        source?.takeIf { it.isNotBlank() }?.let {
            where.append(" AND source = ?")
            args += it
        }
        return CatalogSql.scalarLong(
            database(),
            "SELECT count(*) FROM dtcs $where",
            args.toTypedArray(),
        ).toInt()
    }

    /** Every bundled description of one exact code, from every source. */
    fun descriptionsForCode(code: String): List<DtcRecord> {
        val clean = normaliseCode(code)
        if (clean.isEmpty()) return emptyList()
        return CatalogSql.query(
            database(),
            "SELECT source, seq, type, code, description FROM dtcs WHERE code = ? ORDER BY source, seq",
            arrayOf(clean),
        ) {
            DtcRecord(
                source = it.string("source"),
                seq = it.int("seq"),
                code = it.string("code"),
                description = it.string("description"),
                type = it.int("type"),
            )
        }
    }

    fun translations(
        query: String = "",
        source: String? = null,
        language: String? = null,
        limit: Int = CatalogSql.PAGE_SIZE,
        afterKey: String? = null,
    ): Page<DtcTranslation> {
        val args = mutableListOf<String>()
        val where = StringBuilder("WHERE 1 = 1")
        val trimmed = query.trim().uppercase(Locale.ROOT)
        if (trimmed.isNotEmpty()) {
            where.append(" AND (code LIKE ? OR description LIKE ?)")
            args += CatalogSql.like(trimmed)
            args += CatalogSql.like(query.trim())
        }
        source?.takeIf { it.isNotBlank() }?.let {
            where.append(" AND source = ?")
            args += it
        }
        language?.takeIf { it.isNotBlank() }?.let {
            where.append(" AND lang = ?")
            args += it
        }
        afterKey?.let {
            val key = CatalogSql.decodeKey(it)
            where.append(" AND (source > ? OR (source = ? AND (lang > ? OR (lang = ? AND seq > ?))))")
            args += key[0]
            args += key[0]
            args += key[1]
            args += key[1]
            args += key[2]
        }
        args += (limit + 1).toString()
        val rows = CatalogSql.query(
            database(),
            "SELECT source, lang, seq, type, code, description FROM dtc_translations $where " +
                "ORDER BY source, lang, seq LIMIT ?",
            args.toTypedArray(),
        ) {
            DtcTranslation(
                source = it.string("source"),
                lang = it.string("lang"),
                seq = it.int("seq"),
                type = it.int("type"),
                code = it.string("code"),
                description = it.string("description"),
            )
        }
        return CatalogSql.page(rows, limit) { CatalogSql.encodeKey(it.source, it.lang, it.seq) }
    }

    fun countTranslations(query: String = "", source: String? = null, language: String? = null): Int {
        val args = mutableListOf<String>()
        val where = StringBuilder("WHERE 1 = 1")
        val trimmed = query.trim().uppercase(Locale.ROOT)
        if (trimmed.isNotEmpty()) {
            where.append(" AND (code LIKE ? OR description LIKE ?)")
            args += CatalogSql.like(trimmed)
            args += CatalogSql.like(query.trim())
        }
        source?.takeIf { it.isNotBlank() }?.let {
            where.append(" AND source = ?")
            args += it
        }
        language?.takeIf { it.isNotBlank() }?.let {
            where.append(" AND lang = ?")
            args += it
        }
        return CatalogSql.scalarLong(
            database(),
            "SELECT count(*) FROM dtc_translations $where",
            args.toTypedArray(),
        ).toInt()
    }

    /**
     * Adds one description. Returns the stored row so the caller can show it.
     *
     * [createSource] is false for the catalog's own "add a description" path,
     * which must not invent a DTC database; the DTC browser's editor passes
     * true and gets a new source row for a source the user typed.
     */
    fun addDescription(
        source: String,
        code: String,
        description: String,
        createSource: Boolean = false,
    ): DtcRecord {
        val cleanSource = normaliseSource(source)
        if (createSource) ensureSourceExists(cleanSource) else requireSourceExists(cleanSource)
        val cleanCode = requireCode(code)
        val cleanDescription = requireText(description, "Description")
        val seq = CatalogSql.scalarLong(
            database(),
            "SELECT COALESCE(MAX(seq), -1) + 1 FROM dtcs WHERE source = ?",
            arrayOf(cleanSource),
        ).toInt()
        database().beginTransaction()
        try {
            database().insertOrThrow(
                "dtcs",
                null,
                ContentValues().apply {
                    put("source", cleanSource)
                    put("seq", seq)
                    put("type", DTC_TYPE)
                    put("code", cleanCode)
                    put("description", cleanDescription)
                },
            )
            refreshSourceCount(cleanSource)
            database().setTransactionSuccessful()
        } finally {
            database().endTransaction()
        }
        return DtcRecord(cleanSource, seq, cleanCode, cleanDescription, DTC_TYPE)
    }

    fun updateDescription(record: DtcRecord, description: String) {
        val clean = requireText(description, "Description")
        val changed = database().update(
            "dtcs",
            ContentValues().apply { put("description", clean) },
            "source = ? AND seq = ?",
            arrayOf(record.source, record.seq.toString()),
        )
        if (changed != 1) throw CatalogException("That DTC description no longer exists.")
    }

    fun deleteDescription(record: DtcRecord) {
        database().beginTransaction()
        try {
            val removed = database().delete(
                "dtcs",
                "source = ? AND seq = ?",
                arrayOf(record.source, record.seq.toString()),
            )
            if (removed != 1) throw CatalogException("That DTC description no longer exists.")
            refreshSourceCount(record.source)
            database().setTransactionSuccessful()
        } finally {
            database().endTransaction()
        }
    }

    fun addTranslation(
        source: String,
        language: String,
        code: String,
        description: String,
    ): DtcTranslation {
        val cleanSource = normaliseSource(source)
        ensureSourceExists(cleanSource)
        val cleanLang = requireLanguage(language)
        // A translation for a code needs the description it translates to be
        // present, otherwise the two tables disagree about the code.
        val known = CatalogSql.scalarLong(
            database(),
            "SELECT count(*) FROM dtcs WHERE code = ?",
            arrayOf(requireCode(code)),
        ) > 0
        if (!known) throw CatalogValidationException("Add a description for that code before translating it.")
        val cleanCode = requireCode(code)
        val cleanDescription = requireText(description, "Description")
        val seq = CatalogSql.scalarLong(
            database(),
            "SELECT COALESCE(MAX(seq), -1) + 1 FROM dtc_translations WHERE source = ? AND lang = ?",
            arrayOf(cleanSource, cleanLang),
        ).toInt()
        database().insertOrThrow(
            "dtc_translations",
            null,
            ContentValues().apply {
                put("source", cleanSource)
                put("lang", cleanLang)
                put("seq", seq)
                put("type", DTC_TYPE)
                put("code", cleanCode)
                put("description", cleanDescription)
            },
        )
        return DtcTranslation(cleanSource, cleanLang, seq, DTC_TYPE, cleanCode, cleanDescription)
    }

    fun updateTranslation(record: DtcTranslation, code: String, description: String) {
        val cleanCode = requireCode(code)
        val cleanDescription = requireText(description, "Description")
        val changed = database().update(
            "dtc_translations",
            ContentValues().apply {
                put("code", cleanCode)
                put("description", cleanDescription)
            },
            "source = ? AND lang = ? AND seq = ?",
            arrayOf(record.source, record.lang, record.seq.toString()),
        )
        if (changed != 1) throw CatalogException("That translation no longer exists.")
    }

    fun deleteTranslation(record: DtcTranslation) {
        val removed = database().delete(
            "dtc_translations",
            "source = ? AND lang = ? AND seq = ?",
            arrayOf(record.source, record.lang, record.seq.toString()),
        )
        if (removed != 1) throw CatalogException("That translation no longer exists.")
    }

    // ------------------------------------------------------------ helpers ---

    private fun refreshSourceCount(source: String) {
        val count = CatalogSql.scalarLong(
            database(),
            "SELECT count(*) FROM dtcs WHERE source = ?",
            arrayOf(source),
        )
        database().execSQL(
            "UPDATE dtc_sources SET count = ? WHERE id = ?",
            arrayOf(count, source),
        )
    }

    private fun requireSourceExists(source: String) {
        val exists = CatalogSql.scalarLong(
            database(),
            "SELECT count(*) FROM dtc_sources WHERE id = ?",
            arrayOf(source),
        ) > 0
        if (!exists) {
            val known = sources().take(MAX_SOURCE_SUGGESTIONS).joinToString(", ") { it.id }
            throw CatalogValidationException("Unknown DTC source \"$source\". Known sources include: $known.")
        }
    }

    private fun ensureSourceExists(source: String) {
        val exists = CatalogSql.scalarLong(
            database(),
            "SELECT count(*) FROM dtc_sources WHERE id = ?",
            arrayOf(source),
        ) > 0
        if (exists) return
        database().insertOrThrow(
            "dtc_sources",
            null,
            ContentValues().apply {
                put("id", source)
                put("name", source)
                put("count", 0)
            },
        )
    }

    private fun requireLanguage(language: String): String {
        val clean = language.trim().lowercase(Locale.ROOT)
        if (clean.length != 2 || !clean.all { it in 'a'..'z' }) {
            throw CatalogValidationException("A language is a two-letter code such as en or ru.")
        }
        return clean
    }

    private fun requireCode(code: String): String {
        val clean = normaliseCode(code)
        if (clean.isEmpty()) throw CatalogValidationException("A code is required.")
        return clean
    }

    private fun requireText(value: String, label: String): String =
        value.trim().also {
            if (it.isEmpty()) throw CatalogValidationException("$label is required.")
        }

    private fun normaliseSource(source: String): String {
        val clean = source.trim()
        if (clean.isEmpty()) throw CatalogValidationException("A source is required.")
        return clean
    }

    companion object {
        private const val MAX_SOURCE_SUGGESTIONS = 8

        /** The only DTC type the bundled data uses; new rows follow it. */
        const val DTC_TYPE = 2

        /** Codes are compared in upper case; this is the one place that says so. */
        fun normaliseCode(code: String): String = code.trim().uppercase(Locale.ROOT)
    }
}
