package com.odeeby.core.data.vehicle

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.io.FileNotFoundException
import java.util.zip.GZIPInputStream

/** Installs the bundled catalog once, then leaves the writable copy alone. */
internal object CatalogAssetInstaller {
    // The repository stores the catalog gzipped, but aapt2 unpacks .gz assets
    // while packaging and drops the suffix, so the APK contains the plain
    // database. Both names are supported for test and tooling builds.
    private const val PACKAGED_ASSET_NAME = "vehicle_catalog.db"
    private const val COMPRESSED_ASSET_NAME = "vehicle_catalog.db.gz"
    private const val DATABASE_NAME = "vehicle_catalog.db"
    private const val COPY_BUFFER_BYTES = 256 * 1024

    /**
     * Opens the writable copy, installing it first if needed.
     *
     * Synchronised because installation is a copy-then-rename: two callers
     * arriving at once must not both decompress the asset or race on the
     * temporary file. Foreign keys are enabled on this connection so the
     * schema's own constraints enforce what the catalog also checks in code:
     * a PID cannot exist without its parent profile.
     */
    @Synchronized
    fun openWritable(context: Context): SQLiteDatabase {
        val target = context.getDatabasePath(DATABASE_NAME)
        if (!target.exists()) install(target, context)
        return SQLiteDatabase.openDatabase(target.path, null, SQLiteDatabase.OPEN_READWRITE).apply {
            // Must be set outside a transaction, which is why it lives here and
            // not inside a catalog write.
            setForeignKeyConstraintsEnabled(true)
        }
    }

    private fun install(target: File, context: Context) {
        target.parentFile?.mkdirs()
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

    private fun copyAsset(context: Context, target: File) {
        val unpacked = try {
            context.assets.open(PACKAGED_ASSET_NAME)
        } catch (_: FileNotFoundException) {
            null
        }
        if (unpacked != null) {
            unpacked.use { input ->
                target.outputStream().use { output -> input.copyTo(output, COPY_BUFFER_BYTES) }
            }
            return
        }
        context.assets.open(COMPRESSED_ASSET_NAME).use { compressed ->
            GZIPInputStream(compressed).use { input ->
                target.outputStream().use { output -> input.copyTo(output, COPY_BUFFER_BYTES) }
            }
        }
    }

    private fun verify(file: File) {
        val database = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
        database.use {
            it.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                check(cursor.moveToFirst() && cursor.getString(0) == "ok") {
                    "The bundled vehicle catalog failed its integrity check."
                }
            }
        }
    }
}
