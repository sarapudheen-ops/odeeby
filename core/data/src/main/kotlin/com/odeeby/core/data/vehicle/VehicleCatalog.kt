package com.odeeby.core.data.vehicle

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * The complete offline vehicle catalog.
 *
 * The bundled data is copied to writable app storage on first use. Edits are
 * made to that copy, so adding or changing records never modifies the asset.
 *
 * This class is a facade: browsing and editing for each family of tables lives
 * in [DtcRepository], [VagRepository] and [ReferenceRepository], while brands,
 * models, profiles, aliases and PIDs — the records the app owns — are here.
 *
 * Threading: every method is blocking and must be called from a background
 * thread. The ViewModels do that; nothing in this class touches the main thread.
 */
class VehicleCatalog(context: Context) : Closeable {

    private val appContext = context.applicationContext

    /** Opened on first use, so constructing the object never touches disk. */
    private val database by lazy { CatalogAssetInstaller.openWritable(appContext) }

    private val connection: () -> SQLiteDatabase get() = { database }

    val dtcs: DtcRepository by lazy { DtcRepository(connection) }
    val vag: VagRepository by lazy { VagRepository(connection) }
    val reference: ReferenceRepository by lazy { ReferenceRepository(connection) }

    /** What happened the last time the writable copy was opened or upgraded. */
    val installStatus: String by lazy { CatalogAssetInstaller.ensureInstalled(appContext) }

    // ------------------------------------------------------------- stats ---

    fun stats(): CatalogStats = CatalogStats(
        brands = count("brands"),
        models = count("models"),
        profiles = count("profiles"),
        pids = count("pids"),
        dtcCodes = count("dtcs"),
        dtcSources = count("dtc_sources"),
        dtcTranslations = count("dtc_translations"),
        vagContainers = count("vag_micro_containers"),
        vagItems = count("vag_micro_items"),
        vagStrings = count("vag_strings"),
        vagModelCodes = count("vag_model_codes"),
        renaultEcus = count("renault_ecus"),
        embeddedDatabases = count("embedded_dbs"),
        embeddedEntries = count("embedded_db_entries"),
        catalogRows = count("catalog"),
        profileAliases = count("profile_aliases"),
    )

    fun identity(): CatalogIdentity = CatalogIdentity(
        schemaVersion = CatalogAssetInstaller.readInstalledVersion(database),
        bundledAssetVersion = CatalogAssetInstaller.readAssetVersion(appContext),
        installedAssetVersion = CatalogAssetInstaller.readInstalledVersion(database),
        fileSizeBytes = CatalogAssetInstaller.databaseFile(appContext).length(),
        userEdited = CatalogAssetInstaller.hasUserChanges(database),
    )

    // ------------------------------------------------------------ brands ---

    fun brands(filter: String = ""): List<Brand> = CatalogSql.query(
        database,
        "SELECT id, name FROM brands WHERE name LIKE ? ORDER BY name COLLATE NOCASE",
        arrayOf(CatalogSql.like(filter)),
    ) { Brand(it.long("id"), it.string("name")) }

    fun brand(id: Long): Brand? = CatalogSql.first(
        database,
        "SELECT id, name FROM brands WHERE id = ?",
        arrayOf(id.toString()),
    ) { Brand(it.long("id"), it.string("name")) }

    fun addBrand(name: String): Long {
        val clean = requireName(name, "Brand name")
        require(!nameExists("brands", clean)) { "A brand called \"$clean\" already exists." }
        val id = nextId("brands", "id")
        database.insertOrThrow(
            "brands",
            null,
            ContentValues().apply {
                put("id", id)
                put("name", clean)
            },
        )
        return id
    }

    fun renameBrand(id: Long, name: String) {
        val clean = requireName(name, "Brand name")
        require(!nameExists("brands", clean, exceptId = id)) { "A brand called \"$clean\" already exists." }
        val changed = database.update(
            "brands",
            ContentValues().apply { put("name", clean) },
            "id = ?",
            arrayOf(id.toString()),
        )
        if (changed != 1) throw CatalogException("That brand no longer exists.")
    }

    /** How many models, profiles and PIDs a brand deletion would affect. */
    fun brandDependencies(id: Long): BrandDependencies {
        val models = CatalogSql.scalarLong(
            database,
            "SELECT count(*) FROM models WHERE brand_id = ?",
            arrayOf(id.toString()),
        ).toInt()
        val profiles = CatalogSql.scalarLong(
            database,
            "SELECT count(DISTINCT p.shard || '/' || p.doc_key) FROM catalog c " +
                "JOIN profile_aliases pa ON pa.alias = c.alias " +
                "JOIN profiles p ON p.shard = pa.shard AND p.doc_key = pa.doc_key " +
                "JOIN models m ON m.id = c.model_id WHERE m.brand_id = ?",
            arrayOf(id.toString()),
        ).toInt()
        val customProfiles = CatalogSql.scalarLong(
            database,
            "SELECT count(DISTINCT p.shard || '/' || p.doc_key) FROM catalog c " +
                "JOIN profile_aliases pa ON pa.alias = c.alias " +
                "JOIN profiles p ON p.shard = pa.shard AND p.doc_key = pa.doc_key " +
                "JOIN models m ON m.id = c.model_id WHERE m.brand_id = ? AND p.shard = ?",
            arrayOf(id.toString(), CUSTOM_SHARD.toString()),
        ).toInt()
        return BrandDependencies(brandId = id, models = models, profiles = profiles, customProfiles = customProfiles)
    }

    /**
     * Deletes a brand with every model under it.
     *
     * Catalog links go first, then the aliases and profiles that only those
     * links used, then the models, so no foreign key or alias row is orphaned.
     * Another model's link to the same alias keeps that alias alive.
     */
    fun deleteBrand(id: Long) {
        database.beginTransaction()
        try {
            val modelIds = CatalogSql.query(database, "SELECT id FROM models WHERE brand_id = ?", arrayOf(id.toString())) {
                it.getLong(0)
            }
            for (modelId in modelIds) deleteModelLinks(modelId)
            database.delete("models", "brand_id = ?", arrayOf(id.toString()))
            val removed = database.delete("brands", "id = ?", arrayOf(id.toString()))
            if (removed != 1) throw CatalogException("That brand no longer exists.")
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    // ------------------------------------------------------------ models ---

    fun models(brandId: Long, filter: String = ""): List<VehicleModel> = CatalogSql.query(
        database,
        "SELECT id, brand_id, name FROM models WHERE brand_id = ? AND name LIKE ? ORDER BY name COLLATE NOCASE",
        arrayOf(brandId.toString(), CatalogSql.like(filter)),
    ) { VehicleModel(it.long("id"), it.long("brand_id"), it.string("name")) }

    fun model(id: Long): VehicleModel? = CatalogSql.first(
        database,
        "SELECT id, brand_id, name FROM models WHERE id = ?",
        arrayOf(id.toString()),
    ) { VehicleModel(it.long("id"), it.long("brand_id"), it.string("name")) }

    fun addModel(brandId: Long, name: String): Long {
        val clean = requireName(name, "Model name")
        if (!exists("brands", "id", brandId)) throw CatalogValidationException("Choose a brand first.")
        require(
            CatalogSql.scalarLong(
                database,
                "SELECT count(*) FROM models WHERE brand_id = ? AND name = ?",
                arrayOf(brandId.toString(), clean),
            ) == 0L,
        ) { "That brand already has a model called \"$clean\"." }
        val id = nextId("models", "id")
        database.insertOrThrow(
            "models",
            null,
            ContentValues().apply {
                put("id", id)
                put("brand_id", brandId)
                put("name", clean)
            },
        )
        return id
    }

    fun renameModel(id: Long, name: String) {
        val clean = requireName(name, "Model name")
        val existing = model(id) ?: throw CatalogException("That model no longer exists.")
        require(
            CatalogSql.scalarLong(
                database,
                "SELECT count(*) FROM models WHERE brand_id = ? AND name = ? AND id <> ?",
                arrayOf(existing.brandId.toString(), clean, id.toString()),
            ) == 0L,
        ) { "That brand already has a model called \"$clean\"." }
        val changed = database.update(
            "models",
            ContentValues().apply { put("name", clean) },
            "id = ?",
            arrayOf(id.toString()),
        )
        if (changed != 1) throw CatalogException("That model no longer exists.")
    }

    fun modelDependencies(id: Long): ModelDependencies {
        val links = CatalogSql.scalarLong(
            database,
            "SELECT count(*) FROM catalog WHERE model_id = ?",
            arrayOf(id.toString()),
        ).toInt()
        val custom = CatalogSql.scalarLong(
            database,
            "SELECT count(DISTINCT p.shard || '/' || p.doc_key) FROM catalog c " +
                "JOIN profile_aliases pa ON pa.alias = c.alias " +
                "JOIN profiles p ON p.shard = pa.shard AND p.doc_key = pa.doc_key " +
                "WHERE c.model_id = ? AND p.shard = ?",
            arrayOf(id.toString(), CUSTOM_SHARD.toString()),
        ).toInt()
        return ModelDependencies(modelId = id, links = links, customProfiles = custom)
    }

    fun deleteModel(id: Long) {
        database.beginTransaction()
        try {
            deleteModelLinks(id)
            val removed = database.delete("models", "id = ?", arrayOf(id.toString()))
            if (removed != 1) throw CatalogException("That model no longer exists.")
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    /** Removes a model's catalog links and any profile left without a link. */
    private fun deleteModelLinks(modelId: Long) {
        val aliases = CatalogSql.query(database, "SELECT alias FROM catalog WHERE model_id = ?", arrayOf(modelId.toString())) {
            it.getString(0)
        }
        database.delete("catalog", "model_id = ?", arrayOf(modelId.toString()))
        for (alias in aliases) {
            val stillLinked = CatalogSql.scalarLong(
                database,
                "SELECT count(*) FROM catalog WHERE alias = ?",
                arrayOf(alias),
            ) > 0
            if (stillLinked) continue
            val owner = CatalogSql.first(
                database,
                "SELECT shard, doc_key FROM profile_aliases WHERE alias = ?",
                arrayOf(alias),
            ) { it.getInt(0) to it.getString(1) } ?: continue
            val key = owner.first.toString() to owner.second
            val otherAliases = CatalogSql.scalarLong(
                database,
                "SELECT count(*) FROM profile_aliases WHERE shard = ? AND doc_key = ?",
                arrayOf(owner.first.toString(), owner.second),
            )
            val linked = otherAliases > 0 && CatalogSql.scalarLong(
                database,
                "SELECT count(*) FROM catalog WHERE alias IN " +
                    "(SELECT alias FROM profile_aliases WHERE shard = ? AND doc_key = ?)",
                arrayOf(owner.first.toString(), owner.second),
            ) > 0
            if (!linked) deleteProfileRecord(key.first, key.second)
        }
    }

    // ---------------------------------------------------------- profiles ---

    fun profilesForModel(modelId: Long): List<ProfileSummary> = CatalogSql.query(
        database,
        "SELECT p.shard, p.doc_key, p.pi, p.pid_count, p.aliases_json " +
            "FROM catalog c " +
            "JOIN profile_aliases pa ON pa.alias = c.alias " +
            "JOIN profiles p ON p.shard = pa.shard AND p.doc_key = pa.doc_key " +
            "WHERE c.model_id = ? GROUP BY p.shard, p.doc_key ORDER BY p.shard, p.doc_key",
        arrayOf(modelId.toString()),
    ) { readProfile(it) }

    fun profile(shard: Int, docKey: String): ProfileSummary? = CatalogSql.first(
        database,
        "SELECT shard, doc_key, pi, pid_count, aliases_json FROM profiles WHERE shard = ? AND doc_key = ?",
        arrayOf(shard.toString(), docKey),
    ) { readProfile(it) }

    fun profileAliases(shard: Int, docKey: String): List<String> = CatalogSql.query(
        database,
        "SELECT alias FROM profile_aliases WHERE shard = ? AND doc_key = ? ORDER BY alias",
        arrayOf(shard.toString(), docKey),
    ) { it.getString(0) }

    /** Creates a custom profile and links it to [modelId] through one alias. */
    fun createProfile(modelId: Long, requestedAlias: String): ProfileSummary {
        if (!exists("models", "id", modelId)) throw CatalogValidationException("Choose a model first.")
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

    /** Adds an alias to an existing profile and refreshes its alias JSON. */
    fun addAlias(shard: Int, docKey: String, alias: String) {
        val clean = requireName(alias, "Alias")
        if (profile(shard, docKey) == null) throw CatalogException("That profile no longer exists.")
        require(!aliasExists(clean)) { "That alias is already in use." }
        database.beginTransaction()
        try {
            database.insertOrThrow(
                "profile_aliases",
                null,
                ContentValues().apply {
                    put("alias", clean)
                    put("shard", shard)
                    put("doc_key", docKey)
                },
            )
            refreshAliasJson(shard, docKey)
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    /**
     * Removes an alias. The last alias of a profile cannot be removed, because
     * a profile with no alias can never be reached from a model again.
     */
    fun removeAlias(shard: Int, docKey: String, alias: String) {
        val count = CatalogSql.scalarLong(
            database,
            "SELECT count(*) FROM profile_aliases WHERE shard = ? AND doc_key = ?",
            arrayOf(shard.toString(), docKey),
        )
        if (count <= 1) throw CatalogValidationException("A profile needs at least one alias.")
        database.beginTransaction()
        try {
            database.delete("catalog", "alias = ?", arrayOf(alias))
            val removed = database.delete("profile_aliases", "alias = ?", arrayOf(alias))
            if (removed != 1) throw CatalogException("That alias no longer exists.")
            refreshAliasJson(shard, docKey)
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    /** Links an existing profile to another model through a new alias. */
    fun linkProfileToModel(modelId: Long, shard: Int, docKey: String, alias: String) {
        if (!exists("models", "id", modelId)) throw CatalogValidationException("Choose a model first.")
        val clean = requireName(alias, "Alias")
        if (profile(shard, docKey) == null) throw CatalogException("That profile no longer exists.")
        require(!aliasExists(clean)) { "That alias is already in use." }
        database.beginTransaction()
        try {
            database.insertOrThrow(
                "profile_aliases",
                null,
                ContentValues().apply {
                    put("alias", clean)
                    put("shard", shard)
                    put("doc_key", docKey)
                },
            )
            database.insertOrThrow(
                "catalog",
                null,
                ContentValues().apply {
                    put("model_id", modelId)
                    put("alias", clean)
                },
            )
            refreshAliasJson(shard, docKey)
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    /**
     * Removes one model → profile link.
     *
     * The profile, its aliases and its PIDs are kept: another model may use it
     * and the user may want to link it again. Only when nothing links to it any
     * more is the whole profile removed, so no alias is left orphaned.
     */
    fun unlinkProfileFromModel(modelId: Long, shard: Int, docKey: String) {
        database.beginTransaction()
        try {
            if (profile(shard, docKey) == null) throw CatalogException("That profile no longer exists.")
            val aliases = profileAliases(shard, docKey)
            for (alias in aliases) {
                database.delete("catalog", "model_id = ? AND alias = ?", arrayOf(modelId.toString(), alias))
            }
            val remaining = CatalogSql.scalarLong(
                database,
                "SELECT count(*) FROM catalog WHERE alias IN " +
                    "(SELECT alias FROM profile_aliases WHERE shard = ? AND doc_key = ?)",
                arrayOf(shard.toString(), docKey),
            )
            if (remaining == 0L) deleteProfileRecord(shard, docKey)
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    fun profileDependencies(shard: Int, docKey: String): ProfileDependencies {
        val pids = CatalogSql.scalarLong(
            database,
            "SELECT count(*) FROM pids WHERE shard = ? AND doc_key = ?",
            arrayOf(shard.toString(), docKey),
        ).toInt()
        val links = CatalogSql.scalarLong(
            database,
            "SELECT count(*) FROM catalog WHERE alias IN " +
                "(SELECT alias FROM profile_aliases WHERE shard = ? AND doc_key = ?)",
            arrayOf(shard.toString(), docKey),
        ).toInt()
        val aliases = CatalogSql.scalarLong(
            database,
            "SELECT count(*) FROM profile_aliases WHERE shard = ? AND doc_key = ?",
            arrayOf(shard.toString(), docKey),
        ).toInt()
        return ProfileDependencies(shard, docKey, pids, links, aliases)
    }

    /** Deletes a profile, its aliases, its catalog links and its PIDs. */
    fun deleteProfile(shard: Int, docKey: String) {
        database.beginTransaction()
        try {
            deleteProfileRecord(shard, docKey)
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    private fun deleteProfileRecord(shard: Int, docKey: String) {
        database.delete(
            "catalog",
            "alias IN (SELECT alias FROM profile_aliases WHERE shard = ? AND doc_key = ?)",
            arrayOf(shard.toString(), docKey),
        )
        database.delete("pids", "shard = ? AND doc_key = ?", arrayOf(shard.toString(), docKey))
        database.delete("profile_aliases", "shard = ? AND doc_key = ?", arrayOf(shard.toString(), docKey))
        database.delete("profiles", "shard = ? AND doc_key = ?", arrayOf(shard.toString(), docKey))
    }

    private fun refreshAliasJson(shard: Int, docKey: String) {
        val aliases = profileAliases(shard, docKey)
        database.update(
            "profiles",
            ContentValues().apply { put("aliases_json", JSONArray(aliases).toString()) },
            "shard = ? AND doc_key = ?",
            arrayOf(shard.toString(), docKey),
        )
    }

    // -------------------------------------------------------------- PIDs ---

    /**
     * A keyset page of PIDs for one profile.
     *
     * [afterSeq] is the sequence number of the last row the caller already
     * holds, so paging never re-reads or skips a row even while the user edits.
     */
    fun pidPage(
        shard: Int,
        docKey: String,
        filter: String = "",
        limit: Int = CatalogSql.PAGE_SIZE,
        afterSeq: Int? = null,
    ): Page<PidRecord> {
        val args = mutableListOf(shard.toString(), docKey)
        val where = StringBuilder("WHERE shard = ? AND doc_key = ?")
        if (filter.isNotBlank()) {
            where.append(" AND (name LIKE ? OR short_name LIKE ? OR cmd LIKE ?)")
            repeat(3) { args += CatalogSql.like(filter) }
        }
        afterSeq?.let {
            where.append(" AND seq > ?")
            args += it.toString()
        }
        args += (limit + 1).toString()
        val rows = CatalogSql.query(
            database,
            "SELECT $PID_COLUMNS FROM pids $where ORDER BY seq LIMIT ?",
            args.toTypedArray(),
        ) { readPid(it, shard, docKey) }
        return CatalogSql.page(rows, limit) { it.seq.toString() }
    }

    fun countPids(shard: Int, docKey: String, filter: String = ""): Int {
        val args = mutableListOf(shard.toString(), docKey)
        val where = StringBuilder("WHERE shard = ? AND doc_key = ?")
        if (filter.isNotBlank()) {
            where.append(" AND (name LIKE ? OR short_name LIKE ? OR cmd LIKE ?)")
            repeat(3) { args += CatalogSql.like(filter) }
        }
        return CatalogSql.scalarLong(
            database,
            "SELECT count(*) FROM pids $where",
            args.toTypedArray(),
        ).toInt()
    }

    /** The first page of a profile's PIDs, kept for the callers that want one page. */
    fun pids(shard: Int, docKey: String, filter: String = ""): List<PidRecord> =
        pidPage(shard, docKey, filter, MAX_LEGACY_PIDS).items

    fun pid(shard: Int, docKey: String, seq: Int): PidRecord? = CatalogSql.first(
        database,
        "SELECT $PID_COLUMNS FROM pids WHERE shard = ? AND doc_key = ? AND seq = ?",
        arrayOf(shard.toString(), docKey, seq.toString()),
    ) { readPid(it, shard, docKey) }

    /** Inserts a PID when seq is negative, otherwise updates that PID. */
    fun savePid(record: PidRecord) {
        val command = record.command?.trim()?.uppercase(Locale.ROOT).orEmpty()
        if (command.isEmpty()) throw CatalogValidationException("A command is required.")
        validateCommand(command)
        if (record.name?.isBlank() != false) throw CatalogValidationException("A PID name is required.")
        if (profile(record.shard, record.docKey) == null) throw CatalogException("That profile no longer exists.")
        val seq = if (record.seq < 0) nextPidSeq(record.shard, record.docKey) else record.seq
        val existing = if (record.seq >= 0) readExistingPid(record) else null
        val effective = record.copy(
            seq = seq,
            command = command,
            details = record.details.copy(
                pidId = record.details.pidId ?: existing?.pidId,
                type = record.details.type ?: existing?.type,
            ),
        )
        val values = pidValues(effective, existing?.rawJson)
        database.beginTransaction()
        try {
            if (record.seq < 0) {
                database.insertOrThrow("pids", null, values)
            } else {
                val changed = database.update(
                    "pids",
                    values,
                    "shard = ? AND doc_key = ? AND seq = ?",
                    arrayOf(record.shard.toString(), record.docKey, seq.toString()),
                )
                if (changed != 1) throw CatalogException("That PID no longer exists.")
            }
            updatePidCount(record.shard, record.docKey)
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    fun deletePid(record: PidRecord) {
        database.beginTransaction()
        try {
            val removed = database.delete(
                "pids",
                "shard = ? AND doc_key = ? AND seq = ?",
                arrayOf(record.shard.toString(), record.docKey, record.seq.toString()),
            )
            if (removed != 1) throw CatalogException("That PID no longer exists.")
            updatePidCount(record.shard, record.docKey)
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    /**
     * A command is a bare hex request. Anything else is refused here rather
     * than reaching the read path, where the blocklist would refuse it anyway
     * but with a message about the terminal.
     */
    private fun validateCommand(command: String) {
        val compact = command.replace(" ", "")
        if (compact.length < 2 || compact.length % 2 != 0 || !compact.all { it in '0'..'9' || it in 'A'..'F' }) {
            throw CatalogValidationException("A command is a hex request such as 010C or 220105.")
        }
    }

    private fun readPid(cursor: android.database.Cursor, shard: Int, docKey: String): PidRecord = PidRecord(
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
            minimum = cursor.nullableDouble("min"),
            maximum = cursor.nullableDouble("max"),
            multiplier = cursor.nullableDouble("mul"),
            divisor = cursor.nullableDouble("div"),
            offset = cursor.nullableDouble("ofs"),
            dataLength = cursor.nullableInt("dl"),
            bits = cursor.nullableInt("bit"),
            bitIndex = cursor.nullableInt("sbi"),
            function = cursor.nullableString("fr"),
            round = cursor.nullableInt("rl"),
            signed = cursor.nullableInt("sig")?.let { it != 0 },
            responseBytes = cursor.nullableInt("rbs")?.let { it != 0 },
            abrpRole = cursor.nullableInt("abrprole"),
            textValues = cursor.nullableString("tvv"),
            skipCycles = cursor.nullableInt("skip_cycles"),
            beforeCommand = cursor.nullableString("bcm"),
            afterCommand = cursor.nullableString("acm"),
        ),
    )

    // ------------------------------------------------------------- DTCs ---

    /** Every bundled description of one exact code, from every source. */
    fun findDtc(code: String): List<DtcRecord> = dtcs.descriptionsForCode(code)

    fun addDtc(source: String, code: String, description: String): DtcRecord =
        dtcs.addDescription(source, code, description, createSource = false)

    // ------------------------------------------------- maintenance/backup ---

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
            database.execSQL("VACUUM INTO '$path'")
            runCatching { database.execSQL("PRAGMA wal_checkpoint(FULL)") }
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
        val problems = CatalogAssetInstaller.verify(sourceFile)
        if (problems.isNotEmpty()) {
            throw CatalogValidationException("That file is not a usable vehicle catalog: ${problems.first()}")
        }
        val target = CatalogAssetInstaller.databaseFile(appContext)
        val recovery = CatalogAssetInstaller.backupFile(appContext)
        database.close()
        recovery.delete()
        try {
            if (target.exists() && !target.renameTo(recovery)) {
                throw CatalogException("Could not keep a recovery copy of the current catalog.")
            }
            sourceFile.copyTo(target, overwrite = true)
            val problemsAfter = CatalogAssetInstaller.verify(target)
            if (problemsAfter.isNotEmpty()) {
                target.delete()
                recovery.renameTo(target)
                throw CatalogValidationException("The imported catalog failed verification; the previous one was restored.")
            }
        } catch (error: Throwable) {
            if (!target.exists() && recovery.exists()) recovery.renameTo(target)
            throw error
        }
        val reopened = CatalogAssetInstaller.openWritable(appContext)
        val edited = CatalogAssetInstaller.hasUserChanges(reopened)
        reopened.close()
        return CatalogMaintenanceResult("Imported the catalog; the previous copy is kept as a backup.", edited)
    }

    /**
     * Restores the bundled data, discarding every user edit.
     *
     * The edited copy is first saved as `vehicle_catalog.db.before-reset` so a
     * mistaken reset is recoverable on the device.
     */
    fun resetToBundled(): CatalogMaintenanceResult {
        val target = CatalogAssetInstaller.databaseFile(appContext)
        val safety = File(target.parentFile, CatalogAssetInstaller.DATABASE_NAME + ".before-reset")
        database.close()
        safety.delete()
        if (target.exists() && !target.renameTo(safety)) {
            throw CatalogException("Could not set the current catalog aside before resetting.")
        }
        return try {
            val status = CatalogAssetInstaller.ensureInstalled(appContext)
            val reopened = CatalogAssetInstaller.openWritable(appContext)
            reopened.close()
            CatalogMaintenanceResult("Reset to the bundled data ($status).", false)
        } catch (error: Throwable) {
            safety.renameTo(target)
            throw CatalogException("The reset failed; the previous catalog was restored.", error)
        }
    }

    /** Merges the bundled asset into the writable copy without losing user rows. */
    fun mergeBundledAsset(): CatalogMaintenanceResult {
        val staged = CatalogAssetInstaller.stageAsset(appContext)
        val target = CatalogAssetInstaller.databaseFile(appContext)
        val recovery = CatalogAssetInstaller.backupFile(appContext)
        try {
            val problems = CatalogAssetInstaller.verify(staged)
            if (problems.isNotEmpty()) throw CatalogException("The bundled catalog is unusable: ${problems.first()}")
            database.close()
            recovery.delete()
            if (!target.renameTo(recovery)) {
                throw CatalogException("Could not keep a recovery copy of the current catalog.")
            }
            recovery.copyTo(target, overwrite = true)
            val merged = SQLiteDatabase.openDatabase(target.path, null, SQLiteDatabase.OPEN_READWRITE)
            try {
                CatalogMerge.merge(merged, staged)
            } finally {
                merged.close()
            }
            val reopened = CatalogAssetInstaller.openWritable(appContext)
            val edited = CatalogAssetInstaller.hasUserChanges(reopened)
            reopened.close()
            return CatalogMaintenanceResult("Merged the bundled data; your records were kept.", edited)
        } finally {
            staged.delete()
        }
    }

    override fun close() {
        if (database.isOpen) database.close()
    }

    // ------------------------------------------------------------ helpers ---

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
            putNullable("dl", details.dataLength)
            putNullable("bit", details.bits)
            putNullable("sbi", details.bitIndex)
            putNullable("fr", details.function)
            putNullable("rl", details.round)
            putNullable("sig", details.signed?.let { if (it) 1 else 0 })
            putNullable("rbs", details.responseBytes?.let { if (it) 1 else 0 })
            putNullable("abrprole", details.abrpRole)
            putNullable("tvv", details.textValues)
            putNullable("skip_cycles", details.skipCycles)
            putNullable("bcm", details.beforeCommand)
            putNullable("acm", details.afterCommand)
            put("raw_json", pidJson(record, originalJson))
        }
    }

    /**
     * Rewrites the keys this app owns in `raw_json` and leaves every other key
     * exactly as it was, so metadata the editor does not display survives.
     */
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
            putOpt("DL", details.dataLength)
            putOpt("BIT", details.bits)
            putOpt("SBI", details.bitIndex)
            putOpt("FR", details.function)
            putOpt("RL", details.round)
            putOpt("SIG", details.signed?.let { if (it) 1 else 0 })
            putOpt("RBS", details.responseBytes?.let { if (it) 1 else 0 })
            putOpt("ABRPRole", details.abrpRole)
            putOpt("TVV", details.textValues)
            putOpt("SkipCycles", details.skipCycles)
            putOpt("BCM", details.beforeCommand)
            putOpt("ACM", details.afterCommand)
        }.toString()
    }

    private fun readExistingPid(record: PidRecord): ExistingPid? = CatalogSql.first(
        database,
        "SELECT pid_id, tp, raw_json FROM pids WHERE shard = ? AND doc_key = ? AND seq = ?",
        arrayOf(record.shard.toString(), record.docKey, record.seq.toString()),
    ) {
        ExistingPid(
            pidId = it.nullableLong("pid_id"),
            type = it.nullableInt("tp"),
            rawJson = it.string("raw_json"),
        )
    }

    private data class ExistingPid(val pidId: Long?, val type: Int?, val rawJson: String)

    private fun updatePidCount(shard: Int, docKey: String) {
        database.execSQL(
            "UPDATE profiles SET pid_count = " +
                "(SELECT count(*) FROM pids WHERE shard = ? AND doc_key = ?) " +
                "WHERE shard = ? AND doc_key = ?",
            arrayOf(shard, docKey, shard, docKey),
        )
    }

    private fun nextCustomDocKey(): Long = CatalogSql.scalarLong(
        database,
        "SELECT COALESCE(MAX(CAST(doc_key AS INTEGER)), -1) + 1 FROM profiles WHERE shard = ?",
        arrayOf(CUSTOM_SHARD.toString()),
    )

    private fun nextPidSeq(shard: Int, docKey: String): Int = CatalogSql.scalarLong(
        database,
        "SELECT COALESCE(MAX(seq), -1) + 1 FROM pids WHERE shard = ? AND doc_key = ?",
        arrayOf(shard.toString(), docKey),
    ).toInt()

    private fun nextId(table: String, column: String): Long = CatalogSql.scalarLong(
        database,
        "SELECT COALESCE(MAX($column), 0) + 1 FROM $table",
    )

    private fun count(table: String): Int = CatalogSql.count(database, table)

    private fun exists(table: String, column: String, id: Long): Boolean = CatalogSql.scalarLong(
        database,
        "SELECT count(*) FROM $table WHERE $column = ?",
        arrayOf(id.toString()),
    ) > 0

    private fun aliasExists(alias: String): Boolean = CatalogSql.scalarLong(
        database,
        "SELECT count(*) FROM profile_aliases WHERE alias = ?",
        arrayOf(alias),
    ) > 0

    private fun nameExists(table: String, name: String, exceptId: Long? = null): Boolean {
        val args = mutableListOf(name)
        val where = StringBuilder("WHERE name = ?")
        exceptId?.let {
            where.append(" AND id <> ?")
            args += it.toString()
        }
        return CatalogSql.scalarLong(database, "SELECT count(*) FROM $table $where", args.toTypedArray()) > 0
    }

    private fun readProfile(cursor: android.database.Cursor): ProfileSummary = ProfileSummary(
        shard = cursor.int("shard"),
        docKey = cursor.string("doc_key"),
        profileId = cursor.nullableLong("pi"),
        pidCount = cursor.int("pid_count"),
        aliases = stringArray(cursor.string("aliases_json")),
    )

    private fun stringArray(json: String): List<String> = runCatching {
        val array = JSONArray(json)
        List(array.length()) { array.getString(it) }
    }.getOrDefault(emptyList())

    private fun requireName(value: String, label: String): String =
        value.trim().also {
            if (it.isEmpty()) throw CatalogValidationException("$label is required.")
        }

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

        /** Bundled rows use small IDs; user rows start well above them. */
        const val FIRST_USER_ID = 1_000_000_000L

        /** Schema version written into `catalog_meta` on every install or merge. */
        const val SCHEMA_VERSION = 1

        const val SCHEMA_VERSION_KEY = "catalog_schema_version"

        /** Upper bound for the legacy list call, so no caller can pull every PID. */
        private const val MAX_LEGACY_PIDS = 1000

        private const val PID_COLUMNS = "seq, pid_id, cmd, name, short_name, header, tp, unit, max, min, " +
            "mul, div, ofs, dl, bit, sbi, fr, rl, sig, rbs, abrprole, tvv, skip_cycles, bcm, acm"
    }
}

/** What deleting a brand would remove. */
data class BrandDependencies(val brandId: Long, val models: Int, val profiles: Int, val customProfiles: Int)

/** What deleting a model would remove. */
data class ModelDependencies(val modelId: Long, val links: Int, val customProfiles: Int)

/** What deleting a profile would remove. */
data class ProfileDependencies(
    val shard: Int,
    val docKey: String,
    val pids: Int,
    val links: Int,
    val aliases: Int,
)
