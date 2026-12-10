package com.odeeby.core.data.vehicle

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.util.zip.GZIPInputStream

/** Installs the bundled catalog once, then leaves the writable copy alone. */
internal object CatalogAssetInstaller {
    private const val ASSET_NAME = "vehicle_catalog.db.gz"
    private const val DATABASE_NAME = "vehicle_catalog.db"
    private const val COPY_BUFFER_BYTES = 256 * 1024

    fun openWritable(context: Context): SQLiteDatabase {
        val target = context.getDatabasePath(DATABASE_NAME)
        if (!target.exists()) install(target, context)
        return SQLiteDatabase.openDatabase(target.path, null, SQLiteDatabase.OPEN_READWRITE)
    }

    private fun install(target: File, context: Context) {
        target.parentFile?.mkdirs()
        val temporary = File(target.parentFile, "$DATABASE_NAME.installing")
        temporary.delete()
        try {
            context.assets.open(ASSET_NAME).use { compressed ->
                GZIPInputStream(compressed).use { input ->
                    temporary.outputStream().use { output -> input.copyTo(output, COPY_BUFFER_BYTES) }
                }
            }
            verify(temporary)
            check(temporary.renameTo(target)) { "Could not move the catalog into place." }
        } catch (error: Throwable) {
            temporary.delete()
            throw error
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
