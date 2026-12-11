package com.odeeby.core.data.vehicle

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File

/**
 * Backup, import, reset and the asset merge.
 *
 * These are the only operations that touch whole files, so they live together
 * and away from the browsing code. The rules they share:
 *
 * - nothing is replaced before it has been verified: integrity_check, then
 *   every required table,
 * - the previous file is kept until the new one is in place, so a failure at
 *   any step leaves a usable catalog,
 * - no storage permission is needed: exports and imports use files the caller
 *   opened through the Storage Access Framework.
 */
internal class CatalogMaintenance(
    private val context: Context,
    private val database: () -> SQLiteDatabase,
) {

    /**
     * Copies the writable database to [destination] for a backup.
     *
     * SQLite's own backup-safe path is used: a VACUUM INTO snapshot, which
     * writes a consistent file even while the app is running and never copies
     * a hot journal.
     */
    fun exportTo(destination: File) {
        destination.parentFile?.mkdirs()
        val temporary = File(destination.parentFile, destination.name + ".exporting")
        temporary.delete()
        try {
            // VACUUM INTO takes a literal filename, so the path is quoted here
            // rather than bound; it is app-private and never contains a quote.
            val path = temporary.absolutePath.replace("'", "''")
            database().execSQL("VACUUM INTO '$path'")
            runCatching { database().execSQL("PRAGMA wal_checkpoint(FULL)") }
            CatalogAssetInstaller.verify(temporary).firstOrNull()?.let {
                throw CatalogException("The exported copy is not usable: $it")
            }
            if (!temporary.renameTo(destination)) {
                temporary.copyTo(destination, overwrite = true)
                temporary.delete()
            }
        } finally {
            temporary.delete()
        }
    }

    /**
     * Replaces the writable database with [sourceFile] after validating it.
     *
     * The current file is copied to a recovery backup first, so a failure at
     * any point leaves a usable database behind. Only a file that passes the
     * integrity check and carries every required table is accepted.
     */
    fun importFrom(sourceFile: File): CatalogMaintenanceResult {
        requireUsable(sourceFile, "That file is not a usable vehicle catalog")
        val target = CatalogAssetInstaller.databaseFile(context)
        val recovery = CatalogAssetInstaller.backupFile(context)
        database().close()
        recovery.delete()
        try {
            keepRecovery(target, recovery)
            sourceFile.copyTo(target, overwrite = true)
            if (!isUsable(target)) {
                target.delete()
                recovery.renameTo(target)
                throw CatalogValidationException(
                    "The imported catalog failed verification; the previous one was restored.",
                )
            }
        } catch (error: Throwable) {
            if (!target.exists() && recovery.exists()) recovery.renameTo(target)
            throw error
        }
        return CatalogMaintenanceResult(
            "Imported the catalog; the previous copy is kept as a backup.",
            hasUserChanges(),
        )
    }

    /**
     * Restores the bundled data, discarding every user edit.
     *
     * The edited copy is first saved as `vehicle_catalog.db.before-reset` so a
     * mistaken reset is recoverable on the device.
     */
    fun resetToBundled(): CatalogMaintenanceResult {
        val target = CatalogAssetInstaller.databaseFile(context)
        val safety = File(target.parentFile, CatalogAssetInstaller.DATABASE_NAME + ".before-reset")
        database().close()
        safety.delete()
        if (target.exists() && !target.renameTo(safety)) {
            throw CatalogException("Could not set the current catalog aside before resetting.")
        }
        return try {
            val status = CatalogAssetInstaller.ensureInstalled(context)
            CatalogMaintenanceResult("Reset to the bundled data ($status).", false)
        } catch (error: Throwable) {
            safety.renameTo(target)
            throw CatalogException("The reset failed; the previous catalog was restored.", error)
        }
    }

    /** True when the writable catalog holds records the user created. */
    private fun hasUserChanges(): Boolean {
        val database = CatalogAssetInstaller.openWritable(context)
        return try {
            CatalogAssetInstaller.hasUserChanges(database)
        } finally {
            database.close()
        }
    }

    /** Merges the bundled asset into the writable copy without losing user rows. */
    fun mergeBundledAsset(): CatalogMaintenanceResult {
        val staged = CatalogAssetInstaller.stageAsset(context)
        val target = CatalogAssetInstaller.databaseFile(context)
        val merged = File(target.parentFile, "${CatalogAssetInstaller.DATABASE_NAME}.merging")
        try {
            requireUsable(staged, "The bundled catalog is unusable")
            database().close()
            CatalogAssetInstaller.mergeIntoCopy(target, merged, staged)
            CatalogAssetInstaller.swapIn(target, merged)
            return CatalogMaintenanceResult("Merged the bundled data; your records were kept.", hasUserChanges())
        } catch (error: Throwable) {
            throw CatalogException("The merge failed; your catalog is unchanged.", error)
        } finally {
            staged.delete()
            merged.delete()
        }
    }

    /** Moves the current catalog aside so it can be restored if anything fails. */
    private fun keepRecovery(target: File, recovery: File) {
        if (!target.exists()) return
        if (!target.renameTo(recovery)) {
            throw CatalogException("Could not keep a recovery copy of the current catalog.")
        }
    }

    /** Verifies a file and names the first problem when it is not usable. */
    private fun requireUsable(file: File, message: String) {
        val problems = CatalogAssetInstaller.verify(file)
        if (problems.isNotEmpty()) throw CatalogValidationException("$message: ${problems.first()}")
    }

    private fun isUsable(file: File): Boolean = CatalogAssetInstaller.verify(file).isEmpty()
}
