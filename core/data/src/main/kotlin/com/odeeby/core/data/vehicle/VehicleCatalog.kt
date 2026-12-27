package com.odeeby.core.data.vehicle

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.util.Locale
import java.util.UUID

/**
 * The complete offline vehicle catalog.
 *
 * The bundled data is copied to writable app storage on first use. Edits are
 * made to that copy, so adding or changing records never modifies the asset
 * and an app reinstall is required only if the user deliberately resets it.
 */
class VehicleCatalog(context: Context) : Closeable {
    private val database by lazy { CatalogAssetInstaller.openWritable(context) }

    fun stats(): CatalogStats = CatalogStats(
        brands = count("brands"),
        models = count("models"),
        profiles = count("profiles"),
        pids = count("pids"),
        dtcCodes = count("dtcs"),
    )

    fun brands(filter: String = ""): List<Brand> = query(
        "SELECT id, name FROM brands WHERE name LIKE ? ORDER BY name COLLATE NOCASE",
        arrayOf(like(filter)),
    ) { Brand(it.long("id"), it.string("name")) }

    fun models(brandId: Long, filter: String = ""): List<VehicleModel> = query(
        "SELECT id, brand_id, name FROM models " +
            "WHERE brand_id = ? AND name LIKE ? ORDER BY name COLLATE NOCASE",
        arrayOf(brandId.toString(), like(filter)),
    ) { VehicleModel(it.long("id"), it.long("brand_id"), it.string("name")) }

    fun profilesForModel(modelId: Long): List<ProfileSummary> = query(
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

    fun pids(shard: Int, docKey: String, filter: String = ""): List<PidRecord> {
        val hasFilter = filter.isNotBlank()
        val sql = "SELECT seq, pid_id, cmd, name, short_name, header, tp, unit, " +
            "max, min, mul, div, ofs FROM pids WHERE shard = ? AND doc_key = ?" +
            (if (hasFilter) " AND (name LIKE ? OR short_name LIKE ? OR cmd LIKE ?)" else "") +
            " ORDER BY seq LIMIT 1000"
        val args = if (hasFilter) {
            arrayOf(shard.toString(), docKey, like(filter), like(filter), like(filter))
        } else {
            arrayOf(shard.toString(), docKey)
        }
        return query(sql, args) { cursor ->
            PidRecord(
                shard = shard,
                docKey = docKey,
                seq = cursor.int("seq"),
                command = cursor.nullableString("cmd"),
                name = cursor.nullableString("name"),
                shortName = cursor.nullableString("short_name"),
                header = cursor.nullableString("header"),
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
        }
    }

    fun findDtc(code: String): List<DtcRecord> = query(
        "SELECT source, seq, code, description FROM dtcs WHERE code = ? ORDER BY source, seq",
        arrayOf(code.trim().uppercase(Locale.ROOT)),
    ) { DtcRecord(it.string("source"), it.int("seq"), it.string("code"), it.string("description")) }

    @Synchronized
    fun addBrand(name: String): Long {
        val id = nextId("brands", "id")
        val values = ContentValues().apply {
            put("id", id)
            put("name", required(name, "Brand name"))
        }
        database.insertOrThrow("brands", null, values)
        return id
    }

    @Synchronized
    fun renameBrand(id: Long, name: String) {
        val changed = database.update(
            "brands",
            ContentValues().apply { put("name", required(name, "Brand name")) },
            "id = ?",
            arrayOf(id.toString()),
        )
        check(changed == 1) { "That brand no longer exists." }
    }

    @Synchronized
    fun addModel(brandId: Long, name: String): Long {
        require(exists("brands", "id", brandId)) { "Choose a brand first." }
        val id = nextId("models", "id")
        val values = ContentValues().apply {
            put("id", id)
            put("brand_id", brandId)
            put("name", required(name, "Model name"))
        }
        database.insertOrThrow("models", null, values)
        return id
    }

    @Synchronized
    fun renameModel(id: Long, name: String) {
        val changed = database.update(
            "models",
            ContentValues().apply { put("name", required(name, "Model name")) },
            "id = ?",
            arrayOf(id.toString()),
        )
        check(changed == 1) { "That model no longer exists." }
    }

    /** Creates a custom profile and links it to [modelId] through one alias. */
    @Synchronized
    fun createProfile(modelId: Long, requestedAlias: String): ProfileSummary {
        require(exists("models", "id", modelId)) { "Choose a model first." }
        val alias = requestedAlias.trim().ifEmpty { "custom:${UUID.randomUUID()}" }
        require(!aliasExists(alias)) { "That alias is already in use." }
        val docKey = nextCustomDocKey().toString()
        val summary = ProfileSummary(CUSTOM_SHARD, docKey, null, 0, listOf(alias))
        database.beginTransaction()
        try {
            database.insertOrThrow(
                "profiles",
                null,
                ContentValues().apply {
                    put("shard", CUSTOM_SHARD)
                    put("doc_key", docKey)
                    putNull("pi")
                    put("pid_count", 0)
                    put("aliases_json", JSONArray().put(alias).toString())
                    put("metadata_json", JSONObject().put("custom", true).toString())
                },
            )
            database.insertOrThrow(
                "profile_aliases",
                null,
                ContentValues().apply {
                    put("alias", alias)
                    put("shard", CUSTOM_SHARD)
                    put("doc_key", docKey)
                },
            )
            database.insertOrThrow(
                "catalog",
                null,
                ContentValues().apply {
                    put("model_id", modelId)
                    put("alias", alias)
                },
            )
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
        return summary
    }

    /**
     * Inserts a PID when seq is negative, otherwise updates that PID.
     *
     * The write and the `profiles.pid_count` refresh are one transaction, and
     * the parent profile must exist: a PID whose profile is gone would be
     * unreachable through every read path, so it is rejected instead of being
     * written as an invisible global row. If the count refresh fails the PID
     * change rolls back with it.
     */
    @Synchronized
    fun savePid(record: PidRecord) {
        require(record.name?.isNotBlank() == true) { "A PID name is required." }
        inTransaction {
            requireProfile(record)
            val seq = if (record.seq < 0) nextPidSeq(record.shard, record.docKey) else record.seq
            val existing = if (record.seq >= 0) readExistingPid(record) else null
            // Some bundled rows have no command. They can still be renamed, but
            // a new PID needs one and an existing one cannot be blanked.
            require(record.command?.isNotBlank() == true || existing?.command?.isBlank() == true) { "A command is required." }
            val effective = record.copy(
                seq = seq,
                details = record.details.copy(
                    pidId = record.details.pidId ?: existing?.pidId,
                    type = record.details.type ?: existing?.type,
                ),
            )
            val values = pidValues(effective, existing?.rawJson)
            if (record.seq < 0) {
                database.insertOrThrow("pids", null, values)
            } else {
                val changed = database.update(
                    "pids",
                    values,
                    "shard = ? AND doc_key = ? AND seq = ?",
                    arrayOf(record.shard.toString(), record.docKey, seq.toString()),
                )
                check(changed == 1) { "That PID no longer exists." }
            }
            updatePidCount(record.shard, record.docKey)
        }
    }

    /** Deletes one PID and refreshes its profile count as a single transaction. */
    @Synchronized
    fun deletePid(record: PidRecord) {
        inTransaction {
            requireProfile(record)
            val deleted = database.delete(
                "pids",
                "shard = ? AND doc_key = ? AND seq = ?",
                arrayOf(record.shard.toString(), record.docKey, record.seq.toString()),
            )
            check(deleted == 1) { "That PID no longer exists." }
            updatePidCount(record.shard, record.docKey)
        }
    }

    /** Deletes a brand with its models and the profiles only those models used. */
    @Synchronized
    fun deleteBrand(id: Long) {
        inTransaction {
            val models = query("SELECT id FROM models WHERE brand_id = ?", arrayOf(id.toString())) { it.long("id") }
            models.forEach(::deleteModelRows)
            check(database.delete("brands", "id = ?", arrayOf(id.toString())) == 1) { "That brand no longer exists." }
        }
    }

    /** Deletes a model and the profiles only it used. */
    @Synchronized
    fun deleteModel(id: Long) {
        inTransaction {
            check(deleteModelRows(id) == 1) { "That model no longer exists." }
        }
    }

    /**
     * Removes a profile from one model.
     *
     * Most bundled profiles serve several models, so the profile and its PIDs
     * are deleted only when no other model uses them any more.
     */
    @Synchronized
    fun removeProfile(modelId: Long, shard: Int, docKey: String) {
        inTransaction {
            val unlinked = database.delete(
                "catalog",
                "model_id = ? AND alias IN (SELECT alias FROM profile_aliases WHERE shard = ? AND doc_key = ?)",
                arrayOf(modelId.toString(), shard.toString(), docKey),
            )
            check(unlinked > 0) { "That profile no longer belongs to this model." }
            deleteProfileIfUnused(shard, docKey)
        }
    }

    @Synchronized
    fun deleteDtc(source: String, seq: Int) {
        val deleted = database.delete("dtcs", "source = ? AND seq = ?", arrayOf(source, seq.toString()))
        check(deleted == 1) { "That description no longer exists." }
    }

    private fun deleteModelRows(modelId: Long): Int {
        val id = arrayOf(modelId.toString())
        val profiles = profilesForModel(modelId)
        database.delete("catalog", "model_id = ?", id)
        profiles.forEach { deleteProfileIfUnused(it.shard, it.docKey) }
        return database.delete("models", "id = ?", id)
    }

    /** Children first: pids and profile_aliases both reference the profile. */
    private fun deleteProfileIfUnused(shard: Int, docKey: String) {
        val key = arrayOf(shard.toString(), docKey)
        val users = scalarLong(
            "SELECT count(*) FROM profile_aliases pa JOIN catalog c ON c.alias = pa.alias WHERE pa.shard = ? AND pa.doc_key = ?",
            key,
        )
        if (users > 0) return
        listOf("pids", "profile_aliases", "profiles").forEach { database.delete(it, "shard = ? AND doc_key = ?", key) }
    }

    @Synchronized
    fun addDtc(source: String, code: String, description: String): DtcRecord {
        val cleanSource = required(source, "Source").uppercase(Locale.ROOT)
        val cleanCode = required(code, "DTC code").uppercase(Locale.ROOT)
        val cleanDescription = required(description, "Description")
        val seq = nextDtcSeq(cleanSource)
        database.insertOrThrow(
            "dtcs",
            null,
            ContentValues().apply {
                put("source", cleanSource)
                put("seq", seq)
                put("type", 0)
                put("code", cleanCode)
                put("description", cleanDescription)
            },
        )
        return DtcRecord(cleanSource, seq, cleanCode, cleanDescription)
    }

    override fun close() = database.close()

    private fun pidValues(record: PidRecord, originalJson: String?): ContentValues {
        val details = record.details
        return ContentValues().apply {
            put("shard", record.shard)
            put("doc_key", record.docKey)
            put("seq", record.seq)
            putNullable("pid_id", details.pidId)
            put("cmd", record.command.orEmpty().trim().uppercase(Locale.ROOT))
            put("name", record.name.orEmpty().trim())
            putNullable("short_name", record.shortName?.trim()?.ifEmpty { null })
            putNullable("header", record.header?.trim()?.uppercase(Locale.ROOT)?.ifEmpty { null })
            putNullable("tp", details.type)
            putNullable("unit", details.unit)
            putNullable("max", details.maximum)
            putNullable("min", details.minimum)
            putNullable("mul", details.multiplier)
            putNullable("div", details.divisor)
            putNullable("ofs", details.offset)
            put("raw_json", pidJson(record, originalJson))
        }
    }

    private fun pidJson(record: PidRecord, originalJson: String?): String {
        val details = record.details
        val json = if (originalJson.isNullOrBlank()) JSONObject() else JSONObject(originalJson)
        return json.apply {
            putOpt("Id", details.pidId)
            putOpt("CMD", record.command.orEmpty().trim().uppercase(Locale.ROOT))
            putOpt("NM", record.name.orEmpty().trim())
            putOpt("SNM", record.shortName?.trim()?.ifEmpty { null })
            putOpt("HDR", record.header?.trim()?.uppercase(Locale.ROOT)?.ifEmpty { null })
            putOpt("TP", details.type)
            putOpt("UN", details.unit)
            putOpt("MAX", details.maximum)
            putOpt("MIN", details.minimum)
            putOpt("MUL", details.multiplier)
            putOpt("DIV", details.divisor)
            putOpt("OFS", details.offset)
        }.toString()
    }

    private fun readExistingPid(record: PidRecord): ExistingPid? = database.rawQuery(
        "SELECT pid_id, tp, cmd, raw_json FROM pids WHERE shard = ? AND doc_key = ? AND seq = ?",
        arrayOf(record.shard.toString(), record.docKey, record.seq.toString()),
    ).use { cursor ->
        if (!cursor.moveToFirst()) return@use null
        ExistingPid(
            pidId = cursor.nullableLong("pid_id"),
            type = cursor.nullableInt("tp"),
            command = cursor.nullableString("cmd").orEmpty(),
            rawJson = cursor.string("raw_json"),
        )
    }

    private data class ExistingPid(val pidId: Long?, val type: Int?, val command: String, val rawJson: String)

    /** Runs [block] as one transaction; any failure rolls the whole write back. */
    private inline fun inTransaction(block: () -> Unit) {
        database.beginTransaction()
        try {
            block()
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    /**
     * Rejects a PID write whose profile does not exist.
     *
     * The pids table carries a foreign key to profiles, but that alone is not
     * enough to rely on: it is only enforced while foreign keys are switched on
     * for the connection, and the message it produces names a constraint rather
     * than the problem. Checking here makes the rule true on every connection
     * and gives the form something a person can act on.
     */
    private fun requireProfile(record: PidRecord) {
        require(profileExists(record.shard, record.docKey)) { "That profile no longer exists." }
    }

    private fun profileExists(shard: Int, docKey: String): Boolean = scalarLong(
        "SELECT count(*) FROM profiles WHERE shard = ? AND doc_key = ?",
        arrayOf(shard.toString(), docKey),
    ) > 0

    /**
     * Recomputes the denormalised count for one profile.
     *
     * Fails loudly when no profile row matched: the caller runs this inside the
     * PID transaction, so a failed count update must abort the PID change rather
     * than leave the two disagreeing.
     */
    private fun updatePidCount(shard: Int, docKey: String) {
        database.execSQL(
            "UPDATE profiles SET pid_count = " +
                "(SELECT count(*) FROM pids WHERE shard = ? AND doc_key = ?) " +
                "WHERE shard = ? AND doc_key = ?",
            arrayOf(shard, docKey, shard, docKey),
        )
        check(profileExists(shard, docKey)) { "The profile count could not be updated." }
    }

    private fun nextCustomDocKey(): Long = scalarLong(
        "SELECT COALESCE(MAX(CAST(doc_key AS INTEGER)), -1) + 1 FROM profiles WHERE shard = ?",
        arrayOf(CUSTOM_SHARD.toString()),
    )

    private fun nextPidSeq(shard: Int, docKey: String): Int = scalarLong(
        "SELECT COALESCE(MAX(seq), -1) + 1 FROM pids WHERE shard = ? AND doc_key = ?",
        arrayOf(shard.toString(), docKey),
    ).toInt()

    private fun nextDtcSeq(source: String): Int = scalarLong(
        "SELECT COALESCE(MAX(seq), -1) + 1 FROM dtcs WHERE source = ?",
        arrayOf(source),
    ).toInt()

    private fun nextId(table: String, column: String): Long = scalarLong(
        "SELECT COALESCE(MAX($column), 0) + 1 FROM $table",
        emptyArray(),
    )

    private fun count(table: String): Int = scalarLong("SELECT count(*) FROM $table", emptyArray()).toInt()

    private fun exists(table: String, column: String, id: Long): Boolean = scalarLong(
        "SELECT count(*) FROM $table WHERE $column = ?",
        arrayOf(id.toString()),
    ) > 0

    private fun aliasExists(alias: String): Boolean = scalarLong(
        "SELECT count(*) FROM profile_aliases WHERE alias = ?",
        arrayOf(alias),
    ) > 0

    private fun scalarLong(sql: String, args: Array<String>): Long = database.rawQuery(sql, args).use {
        it.moveToFirst()
        it.getLong(0)
    }

    private fun <T> query(sql: String, args: Array<String>, mapper: (Cursor) -> T): List<T> =
        database.rawQuery(sql, args).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(mapper(cursor))
            }
        }

    private fun stringArray(json: String): List<String> = runCatching {
        val array = JSONArray(json)
        List(array.length()) { array.getString(it) }
    }.getOrDefault(emptyList())

    private fun required(value: String, label: String): String =
        value.trim().also { require(it.isNotEmpty()) { "$label is required." } }

    private fun like(filter: String): String = "%${filter.trim()}%"

    private fun Cursor.index(column: String): Int = getColumnIndexOrThrow(column)
    private fun Cursor.string(column: String): String = getString(index(column))
    private fun Cursor.int(column: String): Int = getInt(index(column))
    private fun Cursor.long(column: String): Long = getLong(index(column))
    private fun Cursor.nullableString(column: String): String? = if (isNull(index(column))) null else string(column)
    private fun Cursor.nullableInt(column: String): Int? = if (isNull(index(column))) null else int(column)
    private fun Cursor.nullableLong(column: String): Long? = if (isNull(index(column))) null else long(column)
    private fun Cursor.nullableDouble(column: String): Double? = if (isNull(index(column))) null else getDouble(index(column))

    private fun ContentValues.putNullable(key: String, value: String?) {
        if (value == null) putNull(key) else put(key, value)
    }

    private fun ContentValues.putNullable(key: String, value: Int?) {
        if (value == null) putNull(key) else put(key, value)
    }

    private fun ContentValues.putNullable(key: String, value: Long?) {
        if (value == null) putNull(key) else put(key, value)
    }

    private fun ContentValues.putNullable(key: String, value: Double?) {
        if (value == null) putNull(key) else put(key, value)
    }

    companion object {
        /** Custom profiles live in their own shard and never collide with the bundled records. */
        const val CUSTOM_SHARD = 90
    }
}
