package com.odeeby.core.data.vehicle

import android.content.Context
import android.content.res.AssetManager
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/** Install only on first use. Never replace a workshop's writable database with the asset. */
internal object CatalogAssetInstaller {
    private const val DATABASE_NAME = "vehicle_catalog.db"
    private const val COPY_BUFFER_BYTES = 256 * 1024
    private const val UNPACKED_BYTES = 145_231_872L
    internal const val UNPACKED_SHA256 = "fbdeb4b5ed8112d739793ee523a5995743873d1ac90d4b7459f4843f5347e2c6"
    private const val SCHEMA = 2

    // Android's default corruption handler may delete the file. Do not discard
    // an existing database, including its only copy of workshop records.
    private val preserve = DatabaseErrorHandler {
        throw SQLiteDatabaseCorruptException("The catalog is damaged. Keep the existing file for recovery.")
    }

    @Synchronized
    fun openWritable(context: Context): SQLiteDatabase {
        val target = context.getDatabasePath(DATABASE_NAME)
        if (!target.exists()) install(target) { openAsset(context.assets) }
        return openDatabase(target, firstInstall = false)
    }

    private fun openDatabase(file: File, firstInstall: Boolean): SQLiteDatabase {
        val db = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE, preserve)
        try {
            // The installer renames a single file. Keep all newly committed pages in it.
            if (firstInstall) db.disableWriteAheadLogging()
            db.setForeignKeyConstraintsEnabled(true)
            check(db.version in 0..SCHEMA) { "This catalog needs a newer version of Odeeby. No records were replaced." }
            if (db.version < SCHEMA) migrate(db, firstInstall)
            return db
        } catch (error: Exception) {
            db.close()
            throw error
        }
    }

    /** Version zero contains both bundled and user data. Keep every row and its original key. */
    private fun migrate(db: SQLiteDatabase, firstInstall: Boolean) {
        db.beginTransaction()
        try {
            if (db.version == 0) migrateLegacy(db, firstInstall)
            db.execSQL("CREATE TABLE odeeby_edits (seq INTEGER PRIMARY KEY, record TEXT NOT NULL)")
            // A pre-existing v0 or v1 database can include edits made before
            // there was a journal. Do not treat those installations as empty.
            val baseline = if (firstInstall) UNPACKED_SHA256 else "untracked"
            db.execSQL("INSERT INTO odeeby_metadata VALUES ('journal_base', ?)", arrayOf(baseline))
            db.version = SCHEMA
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun migrateLegacy(db: SQLiteDatabase, firstInstall: Boolean) {
        db.execSQL("ALTER TABLE pids ADD COLUMN edit_token TEXT")
        db.execSQL("CREATE TABLE odeeby_metadata (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
        val origin = if (firstInstall) UNPACKED_SHA256 else "unversioned"
        db.execSQL("INSERT INTO odeeby_metadata VALUES ('base_sha256', ?)", arrayOf(origin))
        // Earlier builds added workshop descriptions without updating the source index.
        db.execSQL("INSERT OR IGNORE INTO dtc_sources SELECT source, source, count(*) FROM dtcs GROUP BY source")
        db.execSQL("UPDATE dtc_sources SET count = (SELECT count(*) FROM dtcs WHERE source = dtc_sources.id)")
    }

    // Android can expose a .gz source as the uncompressed asset without its
    // suffix. Prefer the APK name; some builds still expose the source name.
    private fun openAsset(assets: AssetManager): InputStream = try {
        assets.open(DATABASE_NAME, AssetManager.ACCESS_STREAMING)
    } catch (_: FileNotFoundException) {
        assets.open("$DATABASE_NAME.gz", AssetManager.ACCESS_STREAMING)
    }

    internal fun install(target: File, space: (File) -> Long = { it.usableSpace }, asset: () -> InputStream) {
        check(!target.exists()) { "A catalog already exists." }
        val folder = requireNotNull(target.parentFile)
        folder.mkdirs()
        val temporary = File(folder, "$DATABASE_NAME.installing")
        SQLiteDatabase.deleteDatabase(temporary) // Includes sidecars from a partial install, never the user's file.
        check(space(folder) >= UNPACKED_BYTES) { "Free at least 140 MB of storage, then retry opening the catalog." }
        try {
            asset().use { input -> copyAsset(input, temporary) }
            verify(temporary)
            // Publish the verified baseline and the empty journal together. A
            // crash must not turn a fresh install into an untracked legacy file.
            openDatabase(temporary, firstInstall = true).close()
            check(!target.exists() && temporary.renameTo(target)) { "Could not move the catalog into place." }
        } finally {
            SQLiteDatabase.deleteDatabase(temporary)
        }
    }

    private fun copyAsset(asset: InputStream, target: File) {
        // Inspect the actual stream, not the filename. Both forms must yield
        // exactly the same bytes before SQLite is allowed to open the file.
        val buffered = asset.buffered()
        buffered.mark(2)
        val gzipped = buffered.read() == 0x1F && buffered.read() == 0x8B
        buffered.reset()
        val decoded = if (gzipped) GZIPInputStream(buffered) else buffered
        val hash = MessageDigest.getInstance("SHA-256")
        DigestInputStream(decoded, hash).use { input ->
            target.outputStream().use { output ->
                check(input.copyTo(output, COPY_BUFFER_BYTES) == UNPACKED_BYTES) { "Incomplete vehicle catalog." }
                output.fd.sync()
            }
        }
        val actual = hash.digest().joinToString("") { "%02x".format(it) }
        check(actual == UNPACKED_SHA256) { "The bundled catalog does not match this build." }
    }

    private fun verify(file: File) {
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY, preserve).use { db ->
            db.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                check(cursor.moveToFirst() && cursor.getString(0) == "ok") { "The bundled catalog failed its integrity check." }
            }
            db.rawQuery("PRAGMA foreign_key_check", null).use { cursor ->
                check(!cursor.moveToFirst()) { "The bundled catalog contains broken references." }
            }
        }
    }
}
