package com.odeeby.core.data.vehicle

import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase

/** Each record commits or rolls back with its corresponding workshop edit. */
internal class WorkshopJournal(private val db: SQLiteDatabase) {
    // An older, possibly edited installation has no trustworthy starting point.
    // Never export a misleading partial backup or replay over those records.
    private fun tracked() = DatabaseUtils.longForQuery(
        db,
        "SELECT count(*) FROM odeeby_metadata WHERE key IN ('base_sha256', 'journal_base') AND value = ?",
        arrayOf(CatalogAssetInstaller.UNPACKED_SHA256),
    ) == 2L

    fun count(): Long? = if (tracked()) DatabaseUtils.longForQuery(db, "SELECT count(*) FROM odeeby_edits", null) else null

    fun append(edit: WorkshopEdit) {
        check(db.inTransaction())
        if (!tracked()) return
        val record = edit.encode()
        require(record.encodeToByteArray(throwOnInvalidSequence = true).size <= WorkshopBackup.MAX_RECORD_BYTES) {
            "Edit is too large to save. Shorten the text and try again."
        }
        db.execSQL("INSERT INTO odeeby_edits(record) VALUES(?)", arrayOf(record))
    }

    fun snapshot(): WorkshopBackup {
        check(db.inTransaction())
        val count = checkNotNull(count()) { "This catalog predates edit tracking." }
        check(count > 0) { "No edits to back up." }
        check(count <= WorkshopBackup.MAX_EDITS) { "Too many workshop edits for one backup." }
        val bytes = DatabaseUtils.longForQuery(db, "SELECT SUM(length(CAST(record AS BLOB))) FROM odeeby_edits", null)
        check(bytes <= WorkshopBackup.MAX_BYTES) { "Workshop backup exceeds 4 MiB." }
        val records = db.rawQuery("SELECT record FROM odeeby_edits ORDER BY seq", null).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
        return WorkshopBackup.fromJournal(records)
    }
}
