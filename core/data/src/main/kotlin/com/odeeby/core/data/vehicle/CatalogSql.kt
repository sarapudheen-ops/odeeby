package com.odeeby.core.data.vehicle

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase

/**
 * Small, shared SQLite helpers for the catalog.
 *
 * Every query in this package goes through these functions so that column
 * access, null handling and page-key decoding are written once. Nothing here
 * loads a whole table: the callers all pass a LIMIT.
 */
internal object CatalogSql {

    /** Default page size for every bounded list in the browser. */
    const val PAGE_SIZE = 100

    /** Separator used in page keys. Control characters never appear in data. */
    private const val KEY_SEPARATOR = '\u0001'

    fun encodeKey(vararg parts: Any?): String = parts.joinToString(KEY_SEPARATOR.toString()) { it?.toString().orEmpty() }

    fun decodeKey(key: String): List<String> = key.split(KEY_SEPARATOR)

    fun <T> query(
        database: SQLiteDatabase,
        sql: String,
        args: Array<String> = emptyArray(),
        mapper: (Cursor) -> T,
    ): List<T> = database.rawQuery(sql, args).use { cursor ->
        buildList {
            while (cursor.moveToNext()) add(mapper(cursor))
        }
    }

    fun <T> first(
        database: SQLiteDatabase,
        sql: String,
        args: Array<String> = emptyArray(),
        mapper: (Cursor) -> T,
    ): T? = database.rawQuery(sql, args).use { cursor ->
        if (cursor.moveToNext()) mapper(cursor) else null
    }

    fun scalarLong(database: SQLiteDatabase, sql: String, args: Array<String> = emptyArray()): Long =
        database.rawQuery(sql, args).use { cursor ->
            if (cursor.moveToFirst()) cursor.getLong(0) else 0
        }

    fun count(database: SQLiteDatabase, table: String): Int =
        scalarLong(database, "SELECT count(*) FROM \"$table\"").toInt()

    fun like(text: String): String = "%${text.trim()}%"

    fun prefix(text: String): String = "${text.trim()}%"

    /**
     * A keyset page: one extra row is read to learn whether another page
     * exists, so the returned page never claims more than it holds.
     */
    fun <T> page(rows: List<T>, limit: Int, keyOf: (T) -> String): Page<T> {
        if (rows.size <= limit) return Page(rows, null)
        val head = rows.take(limit)
        return Page(head, keyOf(head.last()))
    }
}

// Column accessors, kept top-level so every repository in the package can use
// them inside its mapping lambdas without repeating null handling.

internal fun Cursor.index(column: String): Int = getColumnIndexOrThrow(column)
internal fun Cursor.string(column: String): String = getString(index(column))
internal fun Cursor.int(column: String): Int = getInt(index(column))
internal fun Cursor.long(column: String): Long = getLong(index(column))
internal fun Cursor.double(column: String): Double = getDouble(index(column))
internal fun Cursor.nullableString(column: String): String? = if (isNull(index(column))) null else string(column)
internal fun Cursor.nullableInt(column: String): Int? = if (isNull(index(column))) null else int(column)
internal fun Cursor.nullableLong(column: String): Long? = if (isNull(index(column))) null else long(column)
internal fun Cursor.nullableDouble(column: String): Double? = if (isNull(index(column))) null else double(column)
