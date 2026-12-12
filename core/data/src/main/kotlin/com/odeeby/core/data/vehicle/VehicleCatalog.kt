package com.odeeby.core.data.vehicle

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.util.UUID

/** Offline reference data. Only a workshop profile belonging to one model may be edited. */
class VehicleCatalog(context: Context) : CatalogStore, Closeable {
    private val handle = lazy { CatalogAssetInstaller.openWritable(context) }
    private val database by handle
    private val journal by lazy { WorkshopJournal(database) }

    override fun backup(): WorkshopBackup = transaction { journal.snapshot() }

    /** Replay only onto a pristine matching installation, never merge or replace local edits. */
    override fun restore(backup: WorkshopBackup) = transaction {
        check(journal.count() == 0L) { "Restore requires a fresh catalog with no workshop edits." }
        backup.replay(this)
        check(journal.snapshot().sameContents(backup)) { "The restored edits did not match the backup." }
    }

    override fun stats(): CatalogStats = CatalogStats(
        brands = count("brands"),
        models = count("models"),
        profiles = count("profiles"),
        pids = count("pids"),
        dtcCodes = count("dtcs"),
        trackedEdits = journal.count(),
    )

    // instr treats '%' and '_' as ordinary characters in the workshop's filter.
    override fun brands(filter: String): List<Brand> = query(
        "SELECT id, name FROM brands WHERE instr(lower(name), lower(?)) > 0 ORDER BY name COLLATE NOCASE, id",
        arrayOf(filter.trim()),
    ) { Brand(it.long("id"), it.string("name")) }

    override fun models(brandId: Long, filter: String): List<VehicleModel> = query(
        "SELECT id, brand_id, name FROM models WHERE brand_id = ? " +
            "AND instr(lower(name), lower(?)) > 0 ORDER BY name COLLATE NOCASE, id",
        arrayOf(brandId.toString(), filter.trim()),
    ) { VehicleModel(it.long("id"), it.long("brand_id"), it.string("name")) }

    override fun profilesForModel(modelId: Long): List<ProfileSummary> = query(
        "SELECT p.shard, p.doc_key, p.pi, p.pid_count, p.aliases_json " +
            "FROM catalog c " +
            "JOIN profile_aliases pa ON pa.alias = c.alias " +
            "JOIN profiles p ON p.shard = pa.shard AND p.doc_key = pa.doc_key " +
            "WHERE c.model_id = ? GROUP BY p.shard, p.doc_key ORDER BY p.shard, p.doc_key",
        arrayOf(modelId.toString()),
    ) { cursor ->
        ProfileSummary(
            shard = cursor.int("shard"),
            docKey = cursor.string("doc_key"),
            profileId = cursor.nullableLong("pi"),
            pidCount = cursor.int("pid_count"),
            aliases = stringArray(cursor.string("aliases_json")),
        )
    }

    override fun pids(shard: Int, docKey: String, filter: String): List<PidRecord> {
        val text = filter.trim()
        val sql = "SELECT $PID_COLUMNS FROM pids WHERE shard = ? AND doc_key = ? " +
            "AND (? = '' OR instr(lower(name), lower(?)) > 0 OR instr(lower(short_name), lower(?)) > 0 " +
            "OR instr(lower(cmd), lower(?)) > 0) ORDER BY seq"
        return query(sql, arrayOf(shard.toString(), docKey, text, text, text, text)) { cursor ->
            readPid(cursor, shard, docKey)
        }
    }

    internal fun workshopPid(docKey: String, seq: Int): PidRecord = query(
        "SELECT $PID_COLUMNS FROM pids WHERE $PID_KEY",
        arrayOf(CUSTOM_SHARD.toString(), docKey, seq.toString()),
    ) { readPid(it, CUSTOM_SHARD, docKey) }.single()

    private fun readPid(cursor: Cursor, shard: Int, docKey: String): PidRecord = PidRecord(
        shard = shard,
        docKey = docKey,
        seq = cursor.int("seq"),
        command = cursor.nullableString("cmd"),
        name = cursor.nullableString("name"),
        shortName = cursor.nullableString("short_name"),
        header = cursor.nullableString("header"),
        revision = cursor.nullableString("edit_token"),
        details = PidDetails(
            pidId = cursor.nullableLong("pid_id"),
            type = cursor.nullableInt("tp"),
            unit = cursor.nullableInt("unit"),
            maximum = cursor.nullableDouble("max"),
            minimum = cursor.nullableDouble("min"),
            multiplier = cursor.nullableDouble("mul"),
            divisor = cursor.nullableDouble("div"),
            offset = cursor.nullableDouble("ofs"),
        ),
    )

    override fun findDtc(code: String): List<DtcRecord> = query(
        "SELECT source, seq, code, description FROM dtcs WHERE code = ? COLLATE NOCASE ORDER BY source, seq",
        arrayOf(code.trim()),
    ) { DtcRecord(it.string("source"), it.int("seq"), it.string("code"), it.string("description")) }

    override fun addBrand(name: String): Long = transaction {
        val clean = required(name, "Brand name")
        val id = database.insertOrThrow("brands", null, ContentValues().apply { put("name", clean) })
        journal.append(WorkshopEdit.BrandName(id, null, clean))
        id
    }

    override fun renameBrand(brand: Brand, name: String) = transaction {
        val clean = required(name, "Brand name")
        val changed = database.update(
            "brands",
            ContentValues().apply { put("name", clean) },
            "id = ? AND name = ?",
            arrayOf(brand.id.toString(), brand.name),
        )
        check(changed == 1) { "That brand changed. Refresh and try again." }
        journal.append(WorkshopEdit.BrandName(brand.id, brand.name, clean))
    }

    override fun addModel(brandId: Long, name: String): Long = transaction {
        require(exists("brands", brandId)) { "Choose a brand first." }
        val clean = required(name, "Model name")
        val values = ContentValues().apply {
            put("brand_id", brandId)
            put("name", clean)
        }
        val id = database.insertOrThrow("models", null, values)
        journal.append(WorkshopEdit.ModelName(id, brandId, null, clean))
        id
    }

    override fun renameModel(model: VehicleModel, name: String) = transaction {
        val clean = required(name, "Model name")
        val changed = database.update(
            "models",
            ContentValues().apply { put("name", clean) },
            "id = ? AND brand_id = ? AND name = ?",
            arrayOf(model.id.toString(), model.brandId.toString(), model.name),
        )
        check(changed == 1) { "That model changed. Refresh and try again." }
        journal.append(WorkshopEdit.ModelName(model.id, model.brandId, model.name, clean))
    }

    override fun createProfile(modelId: Long, requestedAlias: String): ProfileSummary = transaction {
        val profile = insertProfile(modelId, requestedAlias)
        journal.append(WorkshopEdit.Profile(modelId, profile.aliases.single(), null))
        profile
    }

    /** Leave every existing alias intact. The copy gets a separate alias on this model only. */
    override fun copyProfile(modelId: Long, source: ProfileSummary, requestedAlias: String): ProfileSummary = transaction {
        require(source in profilesForModel(modelId)) { "That profile no longer belongs to this model." }
        val copy = insertProfile(modelId, requestedAlias)
        // Preserve the full definition, including columns not exposed in the form.
        val columns = "seq, pid_id, cmd, name, short_name, header, tp, unit, max, min, mul, div, ofs, " +
            "bcm, acm, dl, bit, sbi, fr, rl, sig, rbs, abrprole, tvv, skip_cycles, raw_json"
        database.execSQL(
            "INSERT INTO pids(shard, doc_key, $columns) SELECT ?, ?, $columns FROM pids WHERE shard = ? AND doc_key = ?",
            arrayOf(copy.shard, copy.docKey, source.shard, source.docKey),
        )
        val count = updatePidCount(copy.shard, copy.docKey)
        val original = WorkshopEdit.Source(source.shard, source.docKey, count)
        journal.append(WorkshopEdit.Profile(modelId, copy.aliases.single(), original))
        copy.copy(pidCount = count)
    }

    private fun insertProfile(modelId: Long, requestedAlias: String): ProfileSummary {
        require(exists("models", modelId)) { "Choose a model first." }
        val alias = requestedAlias.trim().ifEmpty { "custom:${UUID.randomUUID()}" }
        val inUse = scalarLong(
            "SELECT EXISTS(SELECT 1 FROM profile_aliases WHERE alias = ?) OR EXISTS(SELECT 1 FROM catalog WHERE alias = ?)",
            arrayOf(alias, alias),
        ) > 0
        require(!inUse) { "That alias is already in use." }
        val docKey = scalarLong(
            "SELECT COALESCE(MAX(CAST(doc_key AS INTEGER)), -1) + 1 FROM profiles WHERE shard = ?",
            arrayOf(CUSTOM_SHARD.toString()),
        ).toString()
        val profile = ContentValues().apply {
            put("shard", CUSTOM_SHARD)
            put("doc_key", docKey)
            putNull("pi")
            put("pid_count", 0)
            put("aliases_json", JSONArray().put(alias).toString())
            put("metadata_json", JSONObject().put("custom", true).toString())
        }
        database.insertOrThrow("profiles", null, profile)
        database.execSQL("INSERT INTO profile_aliases(alias, shard, doc_key) VALUES (?, ?, ?)", arrayOf(alias, CUSTOM_SHARD, docKey))
        database.execSQL("INSERT INTO catalog(model_id, alias) VALUES (?, ?)", arrayOf(modelId, alias))
        return ProfileSummary(CUSTOM_SHARD, docKey, null, 0, listOf(alias))
    }

    /** Insert for a negative sequence. Never transform a failed update into an insert. */
    override fun savePid(record: PidRecord) = transaction {
        requireEditable(record)
        val original = if (record.seq >= 0) existing(record) else null
        val effective = record.copy(
            seq = if (original == null) nextPidSeq(record.shard, record.docKey) else record.seq,
            details = record.details.copy(
                pidId = record.details.pidId ?: original?.pidId,
                type = record.details.type ?: original?.type,
            ),
        ).normalized()
        val values = pidValues(effective, original?.rawJson)
        if (original == null) {
            database.insertOrThrow("pids", null, values)
        } else {
            check(database.update("pids", values, PID_KEY, record.key()) == 1) { "That PID no longer exists." }
        }
        updatePidCount(record.shard, record.docKey)
        journal.append(WorkshopEdit.Save(effective.copy(seq = if (original == null) -1 else record.seq, revision = null)))
    }

    override fun deletePid(record: PidRecord) = transaction {
        requireEditable(record)
        existing(record)
        check(database.delete("pids", PID_KEY, record.key()) == 1) { "That PID no longer exists." }
        updatePidCount(record.shard, record.docKey)
        journal.append(WorkshopEdit.Delete(record.docKey, record.seq))
    }

    private fun requireEditable(record: PidRecord) {
        require(record.shard == CUSTOM_SHARD) { "Bundled profiles are read-only. Make a workshop copy for this model." }
        val owners = scalarLong(
            "SELECT count(DISTINCT c.model_id) FROM catalog c JOIN profile_aliases pa ON c.alias = pa.alias " +
                "WHERE pa.shard = ? AND pa.doc_key = ?",
            arrayOf(record.shard.toString(), record.docKey),
        )
        require(owners == 1L) { "Choose a workshop profile belonging to one model." }
    }

    private fun existing(record: PidRecord): ExistingPid = database.rawQuery(
        "SELECT pid_id, tp, raw_json, edit_token FROM pids WHERE $PID_KEY",
        record.key(),
    ).use { cursor ->
        check(cursor.moveToFirst()) { "That PID no longer exists." }
        check(cursor.nullableString("edit_token") == record.revision) { "That PID changed. Reload it before editing." }
        ExistingPid(cursor.nullableLong("pid_id"), cursor.nullableInt("tp"), cursor.string("raw_json"))
    }

    private fun PidRecord.key() = arrayOf(shard.toString(), docKey, seq.toString())

    private data class ExistingPid(val pidId: Long?, val type: Int?, val rawJson: String)

    private fun updatePidCount(shard: Int, docKey: String): Int {
        val args = arrayOf(shard.toString(), docKey)
        val count = scalarLong("SELECT count(*) FROM pids WHERE shard = ? AND doc_key = ?", args).toInt()
        val values = ContentValues().apply { put("pid_count", count) }
        check(database.update("profiles", values, "shard = ? AND doc_key = ?", args) == 1) { "Profile update failed." }
        return count
    }

    private fun nextPidSeq(shard: Int, docKey: String): Int = scalarLong(
        "SELECT COALESCE(MAX(seq), -1) + 1 FROM pids WHERE shard = ? AND doc_key = ?",
        arrayOf(shard.toString(), docKey),
    ).toInt()

    override fun addDtc(source: String, code: String, description: String): DtcRecord = transaction {
        val requested = required(source, "Source")
        val cleanCode = required(code, "DTC code").uppercase()
        require(DTC.matches(cleanCode)) { "Enter a code such as P0301 or U0100." }
        val cleanDescription = required(description, "Description")
        val cleanSource = sourceId(requested)
        val seq = scalarLong("SELECT COALESCE(MAX(seq), -1) + 1 FROM dtcs WHERE source = ?", arrayOf(cleanSource)).toInt()
        val duplicate = scalarLong(
            "SELECT count(*) FROM dtcs WHERE source = ? AND code = ? COLLATE NOCASE AND description = ?",
            arrayOf(cleanSource, cleanCode, cleanDescription),
        )
        require(duplicate == 0L) { "That source already contains this description." }
        val values = ContentValues().apply {
            put("source", cleanSource)
            put("seq", seq)
            put("type", 0)
            put("code", cleanCode)
            put("description", cleanDescription)
        }
        database.insertOrThrow("dtcs", null, values)
        val count = scalarLong("SELECT count(*) FROM dtcs WHERE source = ?", arrayOf(cleanSource))
        val metadata = ContentValues().apply { put("count", count) }
        check(database.update("dtc_sources", metadata, "id = ?", arrayOf(cleanSource)) == 1) { "Source update failed." }
        journal.append(WorkshopEdit.Description(cleanSource, cleanCode, cleanDescription))
        DtcRecord(cleanSource, seq, cleanCode, cleanDescription)
    }

    private fun sourceId(source: String): String {
        val matching = query("SELECT id FROM dtc_sources WHERE id = ? COLLATE NOCASE", arrayOf(source)) { it.string("id") }
        if (source in matching) return source
        require(matching.size <= 1) { "Use the exact spelling of the source." }
        if (matching.isNotEmpty()) return matching.single()
        database.execSQL("INSERT INTO dtc_sources(id, name, count) VALUES (?, ?, 0)", arrayOf(source, source))
        return source
    }

    private inline fun <T> transaction(block: () -> T): T {
        database.beginTransaction()
        return try {
            val result = block()
            database.setTransactionSuccessful()
            result
        } finally {
            database.endTransaction()
        }
    }

    override fun close() {
        if (handle.isInitialized()) database.close()
    }

    private fun count(table: String): Int = scalarLong("SELECT count(*) FROM $table", emptyArray()).toInt()

    private fun exists(table: String, id: Long): Boolean = scalarLong(
        "SELECT count(*) FROM $table WHERE id = ?",
        arrayOf(id.toString()),
    ) > 0

    private fun scalarLong(sql: String, args: Array<String>): Long = database.rawQuery(sql, args).use {
        check(it.moveToFirst()) { "Expected a catalog result." }
        it.getLong(0)
    }

    private fun <T> query(sql: String, args: Array<String>, mapper: (Cursor) -> T): List<T> =
        database.rawQuery(sql, args).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(mapper(cursor))
            }
        }

    private fun stringArray(json: String): List<String> {
        val array = JSONArray(json)
        return List(array.length()) { array.getString(it) }
    }

    private fun required(value: String, label: String): String =
        value.trim().also { require(it.isNotEmpty()) { "$label is required." } }

    private fun Cursor.index(column: String): Int = getColumnIndexOrThrow(column)
    private fun Cursor.string(column: String): String = getString(index(column))
    private fun Cursor.int(column: String): Int = getInt(index(column))
    private fun Cursor.long(column: String): Long = getLong(index(column))
    private fun Cursor.nullableString(column: String): String? = if (isNull(index(column))) null else string(column)
    private fun Cursor.nullableInt(column: String): Int? = if (isNull(index(column))) null else int(column)
    private fun Cursor.nullableLong(column: String): Long? = if (isNull(index(column))) null else long(column)
    private fun Cursor.nullableDouble(column: String): Double? = if (isNull(index(column))) null else getDouble(index(column))

    companion object {
        const val CUSTOM_SHARD = 90
        private const val PID_COLUMNS = "seq, pid_id, cmd, name, short_name, header, tp, unit, max, min, mul, div, ofs, edit_token"
        private const val PID_KEY = "shard = ? AND doc_key = ? AND seq = ?"
        private val DTC = Regex("[PBCU][0-3][0-9A-F]{3}(-[0-9A-F]{2})?")
    }
}
