package com.odeeby.core.data.vehicle

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.io.FileNotFoundException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Installs and upgrades the catalog while preserving every user edit. */
internal object CatalogAssetInstaller {
    // The repository stores the catalog gzipped, but aapt2 unpacks .gz assets
    // while packaging and drops the suffix, so the APK contains the plain
    // database. Both names are supported for test and tooling builds.
    private const val PACKAGED_ASSET_NAME = "vehicle_catalog.db"
    private const val COMPRESSED_ASSET_NAME = "vehicle_catalog.db.gz"
    private const val DATABASE_NAME = "vehicle_catalog.db"
    private const val BASELINE_NAME = "vehicle_catalog.base.gz"
    private const val CATALOG_VERSION = 1
    private const val COPY_BUFFER_BYTES = 256 * 1024

    private data class CatalogTable(val name: String, val keys: List<String>)

    private val TABLES = listOf(
        CatalogTable("brands", listOf("id")),
        CatalogTable("models", listOf("id")),
        CatalogTable("profiles", listOf("shard", "doc_key")),
        CatalogTable("pids", listOf("shard", "doc_key", "seq")),
        CatalogTable("profile_aliases", listOf("alias")),
        CatalogTable("catalog", listOf("model_id", "alias")),
        CatalogTable("dtcs", listOf("source", "seq")),
    )

    /**
     * Drops bundled rows whose parent the user deleted. An update can add a
     * model to a deleted brand or a PID to a deleted profile; without this the
     * merged file fails its foreign-key check and the catalog no longer opens.
     *
     * A parent the user still has is left alone, so a row the user added is
     * never dropped here. Parents come first, so one pass is enough.
     */
    private val ORPHANS = listOf(
        orphans("models", "brands", "p.id = c.brand_id"),
        orphans("catalog", "models", "p.id = c.model_id"),
        orphans("pids", "profiles", "p.shard = c.shard AND p.doc_key = c.doc_key"),
        orphans("profile_aliases", "profiles", "p.shard = c.shard AND p.doc_key = c.doc_key"),
    )

    private fun orphans(child: String, parent: String, link: String): String =
        "DELETE FROM main.$child WHERE rowid IN (SELECT c.rowid FROM main.$child AS c " +
            "WHERE NOT EXISTS (SELECT 1 FROM main.$parent AS p WHERE $link) " +
            "AND NOT EXISTS (SELECT 1 FROM olduser.$parent AS p WHERE $link))"

    /**
     * Opens the writable copy, installing or upgrading it first if needed.
     *
     * A compressed copy of the last bundled database is kept beside the user
     * database. On an update, a three-way merge compares the user database
     * with that baseline and applies only the user's additions, changes and
     * deletions to the new bundled database. Unedited rows therefore receive
     * upstream corrections without discarding custom work.
     */
    @Synchronized
    fun openWritable(context: Context): SQLiteDatabase {
        val target = context.getDatabasePath(DATABASE_NAME)
        if (!target.exists()) installFresh(target, context)
        val version = readVersion(target)
        check(version <= CATALOG_VERSION) { "The catalog was created by a newer version of the app." }
        if (version < CATALOG_VERSION) upgrade(target, context)
        return SQLiteDatabase.openDatabase(target.path, null, SQLiteDatabase.OPEN_READWRITE).apply {
            // Must be set outside a transaction, which is why it lives here and
            // not inside a catalog write.
            setForeignKeyConstraintsEnabled(true)
        }
    }

    private fun installFresh(target: File, context: Context) {
        target.parentFile?.mkdirs()
        val temporary = sibling(target, ".installing")
        val baselineTemporary = sibling(target, ".baseline.installing")
        temporary.delete()
        baselineTemporary.delete()
        try {
            copyAsset(context, temporary)
            setVersion(temporary)
            verify(temporary)
            writeBaseline(context, baselineTemporary)
            val baseline = baselineFile(target)
            baseline.delete()
            check(baselineTemporary.renameTo(baseline)) { "Could not save the bundled catalog baseline." }
            check(temporary.renameTo(target)) { "Could not move the catalog into place." }
        } catch (error: Throwable) {
            temporary.delete()
            baselineTemporary.delete()
            throw error
        }
    }

    private fun upgrade(target: File, context: Context) {
        val baseline = baselineFile(target)
        if (!baseline.exists()) {
            // Pre-versioned installations have no trustworthy old baseline.
            // Keep their data and establish one from this APK. The next update
            // can then perform a precise three-way merge instead of guessing.
            val temporary = sibling(target, ".baseline.installing")
            temporary.delete()
            try {
                writeBaseline(context, temporary)
                check(temporary.renameTo(baseline)) { "Could not save the bundled catalog baseline." }
                setVersion(target)
            } finally {
                temporary.delete()
            }
            return
        }

        val bundled = sibling(target, ".bundle.updating")
        val merged = sibling(target, ".catalog.updating")
        val oldBaseline = sibling(target, ".baseline.updating")
        val newBaseline = sibling(target, ".baseline.new")
        listOf(bundled, merged, oldBaseline, newBaseline).forEach(File::delete)
        try {
            copyAsset(context, bundled)
            bundled.copyTo(merged, overwrite = true)
            writeBaseline(context, newBaseline)
            decompress(baseline, oldBaseline)
            mergeUserEdits(user = target, baseline = oldBaseline, bundled = merged)
            setVersion(merged)
            verify(merged)
            replaceInstallation(target, merged, newBaseline)
        } finally {
            listOf(bundled, merged, oldBaseline, newBaseline).forEach(File::delete)
        }
    }

    private fun replaceInstallation(target: File, merged: File, newBaseline: File) {
        val oldTarget = sibling(target, ".user.replacing")
        val oldBaseline = sibling(target, ".baseline.replacing")
        oldTarget.delete()
        oldBaseline.delete()
        val baseline = baselineFile(target)
        var targetBackedUp = false
        var baselineBackedUp = false
        try {
            check(target.renameTo(oldTarget)) { "Could not back up the existing catalog." }
            targetBackedUp = true
            check(baseline.renameTo(oldBaseline)) { "Could not back up the catalog baseline." }
            baselineBackedUp = true
            check(merged.renameTo(target)) { "Could not install the updated catalog." }
            check(newBaseline.renameTo(baseline)) { "Could not update the catalog baseline." }
            oldTarget.delete()
            oldBaseline.delete()
        } catch (error: Throwable) {
            if (targetBackedUp) {
                target.delete()
                oldTarget.renameTo(target)
            }
            if (baselineBackedUp) {
                baseline.delete()
                oldBaseline.renameTo(baseline)
            }
            throw error
        }
    }

    /**
     * Applies additions, changes and deletions from [user] to [bundled].
     * [baseline] is the exact bundled database that the user started with.
     */
    internal fun mergeUserEdits(user: File, baseline: File, bundled: File) {
        val database = SQLiteDatabase.openDatabase(bundled.path, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            database.execSQL("PRAGMA foreign_keys = OFF")
            database.execSQL("ATTACH DATABASE ? AS olduser", arrayOf(user.path))
            database.execSQL("ATTACH DATABASE ? AS oldbase", arrayOf(baseline.path))
            database.beginTransaction()
            try {
                // Deletions run child-first; insertions parent-first so the
                // resulting database also passes PRAGMA foreign_key_check.
                TABLES.asReversed().forEach { table -> deleteUserRemovedRows(database, table) }
                TABLES.forEach { table -> insertUserChangedRows(database, table) }
                ORPHANS.forEach(database::execSQL)
                database.setTransactionSuccessful()
            } finally {
                database.endTransaction()
            }
            database.execSQL("DETACH DATABASE oldbase")
            database.execSQL("DETACH DATABASE olduser")
        } finally {
            database.close()
        }
    }

    private fun deleteUserRemovedRows(database: SQLiteDatabase, table: CatalogTable) {
        val name = quote(table.name)
        val baselineMatch = keyMatch("b", "main.$name", table.keys)
        val userMatch = keyMatch("u", "b", table.keys)
        database.execSQL(
            "DELETE FROM main.$name WHERE EXISTS (" +
                "SELECT 1 FROM oldbase.$name AS b WHERE $baselineMatch " +
                "AND NOT EXISTS (SELECT 1 FROM olduser.$name AS u WHERE $userMatch))",
        )
    }

    private fun insertUserChangedRows(database: SQLiteDatabase, table: CatalogTable) {
        val baselineColumns = columns(database, "oldbase", table.name)
        val bundledColumns = columns(database, "main", table.name).toSet()
        val writableColumns = baselineColumns.filter { it in bundledColumns }
        check(table.keys.all { it in writableColumns }) { "Catalog keys changed for ${table.name}." }
        val name = quote(table.name)
        val columnList = writableColumns.joinToString(", ", transform = ::quote)
        val sourceColumns = writableColumns.joinToString(", ") { "u.${quote(it)}" }
        val keyMatch = keyMatch("b", "u", table.keys)
        val changed = writableColumns.filterNot { it in table.keys }
            .joinToString(" OR ") { "b.${quote(it)} IS NOT u.${quote(it)}" }
            .ifEmpty { "0" }
        database.execSQL(
            "INSERT OR REPLACE INTO main.$name ($columnList) SELECT $sourceColumns " +
                "FROM olduser.$name AS u WHERE " +
                "NOT EXISTS (SELECT 1 FROM oldbase.$name AS b WHERE $keyMatch) " +
                "OR EXISTS (SELECT 1 FROM oldbase.$name AS b WHERE $keyMatch AND ($changed))",
        )
    }

    private fun columns(database: SQLiteDatabase, schema: String, table: String): List<String> =
        database.rawQuery("PRAGMA $schema.table_info(${quote(table)})", null).use { cursor ->
            val index = cursor.getColumnIndexOrThrow("name")
            buildList {
                while (cursor.moveToNext()) add(cursor.getString(index))
            }
        }

    private fun keyMatch(left: String, right: String, keys: List<String>): String =
        keys.joinToString(" AND ") { key -> "$left.${quote(key)} = $right.${quote(key)}" }

    private fun quote(identifier: String): String = "\"${identifier.replace("\"", "\"\"")}\""

    private fun readVersion(file: File): Int =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { database ->
            database.rawQuery("PRAGMA user_version", null).use { cursor ->
                check(cursor.moveToFirst())
                cursor.getInt(0)
            }
        }

    private fun setVersion(file: File) {
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("PRAGMA user_version = $CATALOG_VERSION")
        }
    }

    private fun copyAsset(context: Context, target: File) {
        openAsset(context).use { input ->
            target.outputStream().use { output -> input.copyTo(output, COPY_BUFFER_BYTES) }
        }
    }

    private fun writeBaseline(context: Context, target: File) {
        openAsset(context).use { input ->
            GZIPOutputStream(target.outputStream()).use { output -> input.copyTo(output, COPY_BUFFER_BYTES) }
        }
    }

    private fun openAsset(context: Context) = try {
        context.assets.open(PACKAGED_ASSET_NAME)
    } catch (_: FileNotFoundException) {
        GZIPInputStream(context.assets.open(COMPRESSED_ASSET_NAME))
    }

    private fun decompress(source: File, target: File) {
        GZIPInputStream(source.inputStream()).use { input ->
            target.outputStream().use { output -> input.copyTo(output, COPY_BUFFER_BYTES) }
        }
    }

    private fun verify(file: File) {
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { database ->
            database.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                check(cursor.moveToFirst() && cursor.getString(0) == "ok") {
                    "The bundled vehicle catalog failed its integrity check."
                }
            }
            database.rawQuery("PRAGMA foreign_key_check", null).use { cursor ->
                check(!cursor.moveToFirst()) { "The catalog contains an invalid profile reference." }
            }
        }
    }

    private fun baselineFile(target: File) = File(target.parentFile, BASELINE_NAME)

    private fun sibling(target: File, suffix: String) = File(target.parentFile, "$DATABASE_NAME$suffix")
}
