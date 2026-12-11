package com.odeeby.core.data.vehicle

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/**
 * Installs the bundled catalog and never overwrites user edits.
 *
 * # Versioning strategy
 *
 * The asset carries its own version, in the `catalog_meta` table that the
 * build writes next to the data (`catalog_asset_version`). A per-install
 * preference records the version and SHA-256 of the database that was last
 * unpacked. Fresh installs and unchanged assets unpack once; an application
 * update with a newer asset merges it into the existing writable file:
 *
 * - tables the user may not edit are replaced from the new asset,
 * - user-created rows (custom profiles in shard 90, and everything that hangs
 *   off them) are never touched,
 * - user edits to rows that also exist in the new asset are re-applied on top
 *   of it, so a rename is not silently reverted,
 * - brands and models are reconciled by ID, because rows the user added have
 *   IDs above the bundled range,
 * - DTC descriptions and translations are merged by their natural keys.
 *
 * The merged copy replaces the previous file atomically (copy, verify, rename)
 * and the previous file is kept as `vehicle_catalog.db.bak` until the next
 * successful install. Nothing here deletes a user record.
 */
internal object CatalogAssetInstaller {
    const val ASSET_NAME = "vehicle_catalog.db.gz"
    const val DATABASE_NAME = "vehicle_catalog.db"
    const val BACKUP_SUFFIX = ".bak"

    /** Version assumed for an asset whose metadata table is missing. */
    const val UNVERSIONED = 1

    private const val COPY_BUFFER_BYTES = 256 * 1024

    /** Set by the unit-test JVM only; see [openAsset]. */
    private const val ASSET_PATH_PROPERTY = "odeeby.catalog.asset"
    private const val PREFS = "vehicle_catalog"
    private const val KEY_VERSION = "installed_asset_version"
    private const val KEY_SHA = "installed_asset_sha256"

    fun openWritable(context: Context): SQLiteDatabase {
        val target = context.getDatabasePath(DATABASE_NAME)
        ensureInstalled(context, target)
        return SQLiteDatabase.openDatabase(target.path, null, SQLiteDatabase.OPEN_READWRITE)
    }

    /** Opens the writable copy without installing or upgrading anything. */
    fun openExisting(context: Context): SQLiteDatabase? {
        val target = context.getDatabasePath(DATABASE_NAME)
        if (!target.exists()) return null
        return SQLiteDatabase.openDatabase(target.path, null, SQLiteDatabase.OPEN_READWRITE)
    }

    fun databaseFile(context: Context): File = context.getDatabasePath(DATABASE_NAME)

    fun backupFile(context: Context): File = File(databaseFile(context).parentFile, DATABASE_NAME + BACKUP_SUFFIX)

    /**
     * Unpacks, or upgrades, the writable copy so it matches the bundled asset.
     *
     * Returns a short description of what happened, for the status line in the
     * database screen and for the tests.
     */
    fun ensureInstalled(context: Context, target: File = databaseFile(context)): String {
        target.parentFile?.mkdirs()
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val installedVersion = prefs.getInt(KEY_VERSION, 0)
        val installedSha = prefs.getString(KEY_SHA, null)
        val assetSha = assetDigest(context)
        if (target.exists() && installedVersion > 0 && installedSha == assetSha) {
            return "asset version $installedVersion already installed"
        }
        val assetVersion = readAssetVersion(context)
        if (!target.exists()) {
            installFresh(context, target)
            prefs.edit().putInt(KEY_VERSION, assetVersion).putString(KEY_SHA, assetSha).apply()
            return "installed asset version $assetVersion"
        }
        if (installedVersion <= 0) {
            // A database written by an older build of the app: adopt it rather
            // than replacing it, because it may already carry edits.
            prefs.edit().putInt(KEY_VERSION, assetVersion).putString(KEY_SHA, assetSha).apply()
            return "adopted existing database for asset version $assetVersion"
        }
        upgrade(context, target)
        prefs.edit().putInt(KEY_VERSION, assetVersion).putString(KEY_SHA, assetSha).apply()
        return "upgraded asset version $installedVersion to $assetVersion"
    }

    /**
     * The version recorded for the installed asset, or [UNVERSIONED].
     *
     * Reading the asset's own metadata means decompressing 139 MB. By the time
     * [identity] or the database screen asks, [ensureInstalled] has already
     * compared the asset SHA and recorded the version, so the preference is the
     * same value without touching the asset again.
     */
    fun installedVersion(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_VERSION, 0)
            .takeIf { it > 0 }
            ?: UNVERSIONED

    /** The version the bundled asset declares, or [UNVERSIONED]. */
    fun readAssetVersion(context: Context): Int = runCatching {
        val staged = stageAsset(context)
        try {
            SQLiteDatabase.openDatabase(staged.path, null, SQLiteDatabase.OPEN_READONLY).use { readVersion(it) }
        } finally {
            staged.delete()
        }
    }.getOrDefault(UNVERSIONED)

    /** The version recorded in an installed database, or [UNVERSIONED]. */
    fun readInstalledVersion(database: SQLiteDatabase): Int = runCatching { readVersion(database) }.getOrDefault(UNVERSIONED)

    /** True when the user has created or changed anything in [database]. */
    fun hasUserChanges(database: SQLiteDatabase): Boolean = runCatching {
        val customRows = CatalogSql.scalarLong(
            database,
            "SELECT count(*) FROM profiles WHERE shard = ?",
            arrayOf(VehicleCatalog.CUSTOM_SHARD.toString()),
        )
        customRows > 0
    }.getOrDefault(false)

    private fun readVersion(database: SQLiteDatabase): Int = runCatching {
        CatalogSql.scalarLong(
            database,
            "SELECT CAST(value AS INTEGER) FROM catalog_meta WHERE key = 'catalog_asset_version'",
        ).toInt().takeIf { it > 0 } ?: UNVERSIONED
    }.getOrDefault(UNVERSIONED)

    private fun installFresh(context: Context, target: File) {
        val temporary = File(target.parentFile, "$DATABASE_NAME.installing")
        temporary.delete()
        try {
            copyAsset(context, temporary)
            verify(temporary)
            check(temporary.renameTo(target)) { "Could not move the catalog into place." }
        } catch (error: Throwable) {
            temporary.delete()
            throw error
        }
    }

    private fun upgrade(context: Context, target: File) {
        val staged = stageAsset(context)
        val stagingCopy = File(target.parentFile, "$DATABASE_NAME.merged")
        try {
            verify(staged)
            mergeIntoCopy(target, stagingCopy, staged)
            swapIn(target, stagingCopy)
        } catch (error: Throwable) {
            throw CatalogException("The catalog could not be upgraded; your data is unchanged.", error)
        } finally {
            staged.delete()
            stagingCopy.delete()
        }
    }

    /** Copies the writable catalog, merges the new asset into the copy and verifies it. */
    fun mergeIntoCopy(target: File, stagingCopy: File, assetFile: File) {
        stagingCopy.delete()
        target.copyTo(stagingCopy, overwrite = true)
        val merged = SQLiteDatabase.openDatabase(stagingCopy.path, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            CatalogMerge.merge(merged, assetFile)
        } finally {
            merged.close()
        }
        val problems = verify(stagingCopy)
        if (problems.isNotEmpty()) throw CatalogException("The merged catalog is unusable: ${problems.first()}")
    }

    /** Puts [replacement] in place of [target], keeping the previous file as the backup. */
    fun swapIn(target: File, replacement: File) {
        val backup = File(target.parentFile, target.name + BACKUP_SUFFIX)
        backup.delete()
        if (!target.renameTo(backup)) throw CatalogException("Could not keep a backup of the previous catalog.")
        if (replacement.renameTo(target)) return
        backup.renameTo(target)
        throw CatalogException("Could not move the merged catalog into place; the previous file was restored.")
    }

    /** Decompresses the asset to a private, temporary database file. */
    fun stageAsset(context: Context): File {
        val directory = File(context.cacheDir, "catalog-asset")
        directory.mkdirs()
        val staged = File(directory, "asset.db")
        staged.delete()
        copyAsset(context, staged)
        return staged
    }

    private fun copyAsset(context: Context, target: File) {
        openAsset(context).use { compressed ->
            GZIPInputStream(compressed).use { input ->
                target.outputStream().use { output -> input.copyTo(output, COPY_BUFFER_BYTES) }
            }
        }
    }

    /** True when the file opens, passes integrity_check and has the required tables. */
    fun verify(file: File): List<String> {
        if (!file.isFile) return listOf("not a readable SQLite database: the file does not exist")
        val database = try {
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
        } catch (error: Exception) {
            return listOf("not a readable SQLite database: ${error.message}")
        }
        return database.use { inspectDatabase(it) }
    }

    private fun inspectDatabase(database: SQLiteDatabase): List<String> = try {
        val problems = mutableListOf<String>()
        val integrity = database.rawQuery("PRAGMA integrity_check", null).use { cursor ->
            when {
                cursor.moveToFirst() -> cursor.getString(0)
                else -> "no result"
            }
        }
        if (!integrity.equals("ok", ignoreCase = true)) problems += "integrity_check said: $integrity"
        val present = tableNames(database)
        CatalogTables.required.filterNot(present::contains).forEach { problems += "missing table $it" }
        problems
    } catch (error: Exception) {
        listOf("not a readable SQLite database: ${error.message}")
    }

    fun tableNames(database: SQLiteDatabase): Set<String> = CatalogSql.query(
        database,
        "SELECT name FROM sqlite_master WHERE type = 'table'",
    ) { it.getString(0) }.toSet()

    /**
     * Opens the compressed asset.
     *
     * On a device this is always the APK asset. Library-module unit tests run
     * outside an APK, where that asset is not always merged into the test
     * resources; the test JVM there sets [ASSET_PATH_PROPERTY] to the same file
     * on disk, and nothing else ever sets it.
     */
    private fun openAsset(context: Context): InputStream {
        val configured = System.getProperty(ASSET_PATH_PROPERTY)?.let(::File)
        if (configured != null && configured.isFile) return configured.inputStream()
        return context.assets.open(ASSET_NAME)
    }

    private fun assetDigest(context: Context): String {
        val digest = MessageDigest.getInstance("SHA-256")
        openAsset(context).use { input ->
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
