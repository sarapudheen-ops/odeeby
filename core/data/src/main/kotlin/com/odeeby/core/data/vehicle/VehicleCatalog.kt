package com.odeeby.core.data.vehicle

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.util.Locale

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

    private var openDatabase: SQLiteDatabase? = null

    /**
     * The writable database, opened on first use and reopened after an import,
     * reset or merge replaces the file underneath it.
     */
    private val database: SQLiteDatabase
        get() = openDatabase?.takeIf { it.isOpen }
            ?: CatalogAssetInstaller.openWritable(appContext).also { openDatabase = it }

    private val connection: () -> SQLiteDatabase get() = { database }

    val dtcs: DtcRepository by lazy { DtcRepository(connection) }
    val profiles: ProfileRepository by lazy { ProfileRepository(connection) }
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

    fun identity(): CatalogIdentity {
        // Opening the database runs the install/upgrade check, which records the
        // asset version. Reading it back avoids decompressing the asset again.
        val db = database
        return CatalogIdentity(
            schemaVersion = CatalogAssetInstaller.readInstalledVersion(db),
            bundledAssetVersion = CatalogAssetInstaller.installedVersion(appContext),
            installedAssetVersion = CatalogAssetInstaller.readInstalledVersion(db),
            fileSizeBytes = CatalogAssetInstaller.databaseFile(appContext).length(),
            userEdited = CatalogAssetInstaller.hasUserChanges(db),
        )
    }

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
                "SELECT count(*) FROM models WHERE brand_id = ? AND name = ? COLLATE NOCASE",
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
                "SELECT count(*) FROM models WHERE brand_id = ? AND name = ? COLLATE NOCASE AND id <> ?",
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

    /**
     * Removes a model's catalog links and any profile that nothing links to
     * any more, so no alias, profile or PID is left orphaned.
     */
    private fun deleteModelLinks(modelId: Long) {
        val aliases = CatalogSql.query(
            database,
            "SELECT alias FROM catalog WHERE model_id = ?",
            arrayOf(modelId.toString()),
        ) { it.getString(0) }
        database.delete("catalog", "model_id = ?", arrayOf(modelId.toString()))
        for (alias in aliases) {
            val owner = profiles.ownerOf(alias) ?: continue
            val linked = CatalogSql.scalarLong(
                database,
                "SELECT count(*) FROM catalog WHERE alias IN " +
                    "(SELECT alias FROM profile_aliases WHERE shard = ? AND doc_key = ?)",
                arrayOf(owner.shard.toString(), owner.docKey),
            ) > 0
            if (!linked) profiles.deleteOrphaned(owner.shard, owner.docKey)
        }
    }

    // ---------------------------------------------------------- profiles ---

    fun profilesForModel(modelId: Long): List<ProfileSummary> = profiles.profilesForModel(modelId)

    fun profile(shard: Int, docKey: String): ProfileSummary? = profiles.profile(shard, docKey)

    fun profileAliases(shard: Int, docKey: String): List<String> = profiles.aliases(shard, docKey)

    fun createProfile(modelId: Long, requestedAlias: String): ProfileSummary = profiles.create(modelId, requestedAlias)

    fun addAlias(shard: Int, docKey: String, alias: String) = profiles.addAlias(shard, docKey, alias)

    fun removeAlias(shard: Int, docKey: String, alias: String) = profiles.removeAlias(shard, docKey, alias)

    fun linkProfileToModel(modelId: Long, shard: Int, docKey: String, alias: String) =
        profiles.linkToModel(modelId, shard, docKey, alias)

    fun unlinkProfileFromModel(modelId: Long, shard: Int, docKey: String) =
        profiles.unlinkFromModel(modelId, shard, docKey)

    fun profileDependencies(shard: Int, docKey: String): ProfileDependencies = profiles.dependencies(shard, docKey)

    fun deleteProfile(shard: Int, docKey: String) = profiles.delete(shard, docKey)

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

    /** Explicitly selected dashboard PIDs, bounded so a poll can never sweep the whole profile. */
    fun dashboardPids(shard: Int, docKey: String, sequences: Set<Int>): List<PidRecord> {
        if (sequences.isEmpty()) return emptyList()
        require(sequences.size <= CatalogDashboardStore.MAX_DASHBOARD_PIDS) {
            "Choose at most ${CatalogDashboardStore.MAX_DASHBOARD_PIDS} live PIDs at a time."
        }
        val placeholders = sequences.joinToString(",") { "?" }
        val args = listOf(shard.toString(), docKey) + sequences.sorted().map(Int::toString)
        return CatalogSql.query(
            database,
            "SELECT $PID_COLUMNS FROM pids WHERE shard = ? AND doc_key = ? AND seq IN ($placeholders) " +
                "ORDER BY seq LIMIT ${CatalogDashboardStore.MAX_DASHBOARD_PIDS}",
            args.toTypedArray(),
        ) { readPid(it, shard, docKey) }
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
        requireCustomProfile(record.shard)
        val command = validatePid(record)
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

    /** Checks a PID before it is written and returns its normalised command. */
    private fun validatePid(record: PidRecord): String {
        val command = record.command?.trim()?.uppercase(Locale.ROOT).orEmpty()
        val problem = when {
            command.isEmpty() -> "A command is required."
            commandProblem(command) -> "A command is a hex request such as 010C or 220105."
            record.name?.isBlank() != false -> "A PID name is required."
            profile(record.shard, record.docKey) == null -> "That profile no longer exists."
            else -> null
        }
        if (problem == "That profile no longer exists.") throw CatalogException(problem)
        if (problem != null) throw CatalogValidationException(problem)
        return command
    }

    fun deletePid(record: PidRecord) {
        requireCustomProfile(record.shard)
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
    private fun commandProblem(command: String): Boolean {
        val compact = command.replace(" ", "")
        return !(compact.length >= 2 && compact.length % 2 == 0 && compact.all { it in '0'..'9' || it in 'A'..'F' })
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

    private val maintenance by lazy { CatalogMaintenance(appContext) { database } }

    /** Copies the writable database to [destination] as a verified backup. */
    fun exportTo(destination: File) = maintenance.exportTo(destination)

    /** Replaces the writable database with a validated backup. */
    fun importFrom(sourceFile: File): CatalogMaintenanceResult = maintenance.importFrom(sourceFile)

    /** Restores the bundled rows, setting the edited copy aside. */
    fun resetToBundled(): CatalogMaintenanceResult = maintenance.resetToBundled()

    /** Merges the bundled asset into the writable copy, keeping user rows. */
    fun mergeBundledAsset(): CatalogMaintenanceResult = maintenance.mergeBundledAsset()

    override fun close() {
        openDatabase?.takeIf { it.isOpen }?.close()
        openDatabase = null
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

    /** Bundled profiles are reference data; only shard-90 records may change. */
    private fun requireCustomProfile(shard: Int) {
        require(shard == CUSTOM_SHARD) {
            "Bundled profiles are read-only. Create a custom profile to add records."
        }
    }

    private fun nextPidSeq(shard: Int, docKey: String): Int = CatalogSql.scalarLong(
        database,
        "SELECT COALESCE(MAX(seq), -1) + 1 FROM pids WHERE shard = ? AND doc_key = ?",
        arrayOf(shard.toString(), docKey),
    ).toInt()

    private fun nextId(table: String, column: String): Long = maxOf(
        FIRST_USER_ID,
        CatalogSql.scalarLong(
            database,
            "SELECT COALESCE(MAX($column), 0) + 1 FROM $table",
        ),
    )

    private fun count(table: String): Int = CatalogSql.count(database, table)

    private fun exists(table: String, column: String, id: Long): Boolean = CatalogSql.scalarLong(
        database,
        "SELECT count(*) FROM $table WHERE $column = ?",
        arrayOf(id.toString()),
    ) > 0

    private fun nameExists(table: String, name: String, exceptId: Long? = null): Boolean {
        val args = mutableListOf(name)
        val where = StringBuilder("WHERE name = ? COLLATE NOCASE")
        exceptId?.let {
            where.append(" AND id <> ?")
            args += it.toString()
        }
        return CatalogSql.scalarLong(database, "SELECT count(*) FROM $table $where", args.toTypedArray()) > 0
    }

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
