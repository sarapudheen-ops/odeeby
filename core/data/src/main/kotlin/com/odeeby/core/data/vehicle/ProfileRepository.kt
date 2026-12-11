package com.odeeby.core.data.vehicle

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Profiles, their aliases and their model links.
 *
 * A profile can only be reached through an alias, and a model only sees a
 * profile through a catalog link, so every operation here keeps those three
 * tables consistent inside one transaction. Bundled profiles are shown but not
 * edited; the user's own live in shard 90.
 */
class ProfileRepository internal constructor(private val database: () -> SQLiteDatabase) {

    fun profilesForModel(modelId: Long): List<ProfileSummary> = CatalogSql.query(
        database(),
        "SELECT p.shard, p.doc_key, p.pi, p.pid_count, p.aliases_json " +
            "FROM catalog c " +
            "JOIN profile_aliases pa ON pa.alias = c.alias " +
            "JOIN profiles p ON p.shard = pa.shard AND p.doc_key = pa.doc_key " +
            "WHERE c.model_id = ? GROUP BY p.shard, p.doc_key ORDER BY p.shard, p.doc_key",
        arrayOf(modelId.toString()),
    ) {
        ProfileRepository.readProfile(it)
    }

    fun profile(shard: Int, docKey: String): ProfileSummary? = CatalogSql.first(
        database(),
        "SELECT shard, doc_key, pi, pid_count, aliases_json FROM profiles WHERE shard = ? AND doc_key = ?",
        arrayOf(shard.toString(), docKey),
    ) {
        ProfileRepository.readProfile(it)
    }

    /** The aliases that reach a profile, in a stable order. */
    fun aliases(shard: Int, docKey: String): List<String> = CatalogSql.query(
        database(),
        "SELECT alias FROM profile_aliases WHERE shard = ? AND doc_key = ? ORDER BY alias",
        arrayOf(shard.toString(), docKey),
    ) { it.getString(0) }

    /** Creates a custom profile and links it to [modelId] through one alias. */
    fun create(modelId: Long, requestedAlias: String): ProfileSummary {
        if (!exists("models", "id", modelId)) throw CatalogValidationException("Choose a model first.")
        val alias = requestedAlias.trim().ifEmpty { "custom:${UUID.randomUUID()}" }
        require(!aliasExists(alias)) { "That alias is already in use." }
        val docKey = nextCustomDocKey().toString()
        val summary = ProfileSummary(VehicleCatalog.CUSTOM_SHARD, docKey, null, 0, listOf(alias))
        database().beginTransaction()
        try {
            database().insertOrThrow(
                "profiles",
                null,
                ContentValues().apply {
                    put("shard", VehicleCatalog.CUSTOM_SHARD)
                    put("doc_key", docKey)
                    putNull("pi")
                    put("pid_count", 0)
                    put("aliases_json", JSONArray().put(alias).toString())
                    put("metadata_json", JSONObject().put("custom", true).toString())
                },
            )
            database().insertOrThrow(
                "profile_aliases",
                null,
                ContentValues().apply {
                    put("alias", alias)
                    put("shard", VehicleCatalog.CUSTOM_SHARD)
                    put("doc_key", docKey)
                },
            )
            database().insertOrThrow(
                "catalog",
                null,
                ContentValues().apply {
                    put("model_id", modelId)
                    put("alias", alias)
                },
            )
            database().setTransactionSuccessful()
        } finally {
            database().endTransaction()
        }
        return summary
    }

    /** Adds an alias to an existing profile and refreshes its alias JSON. */
    fun addAlias(shard: Int, docKey: String, alias: String) {
        requireCustomProfile(shard)
        val clean = requireName(alias, "Alias")
        if (profile(shard, docKey) == null) throw CatalogException("That profile no longer exists.")
        require(!aliasExists(clean)) { "That alias is already in use." }
        database().beginTransaction()
        try {
            database().insertOrThrow(
                "profile_aliases",
                null,
                ContentValues().apply {
                    put("alias", clean)
                    put("shard", shard)
                    put("doc_key", docKey)
                },
            )
            refreshAliasJson(shard, docKey)
            database().setTransactionSuccessful()
        } finally {
            database().endTransaction()
        }
    }

    /**
     * Removes an alias. The last alias of a profile cannot be removed, because
     * a profile with no alias can never be reached from a model again.
     */
    fun removeAlias(shard: Int, docKey: String, alias: String) {
        requireCustomProfile(shard)
        val count = CatalogSql.scalarLong(
            database(),
            "SELECT count(*) FROM profile_aliases WHERE shard = ? AND doc_key = ?",
            arrayOf(shard.toString(), docKey),
        )
        if (count <= 1) throw CatalogValidationException("A profile needs at least one alias.")
        database().beginTransaction()
        try {
            database().delete("catalog", "alias = ?", arrayOf(alias))
            val removed = database().delete("profile_aliases", "alias = ?", arrayOf(alias))
            if (removed != 1) throw CatalogException("That alias no longer exists.")
            refreshAliasJson(shard, docKey)
            database().setTransactionSuccessful()
        } finally {
            database().endTransaction()
        }
    }

    /** Links an existing profile to another model through a new alias. */
    fun linkToModel(modelId: Long, shard: Int, docKey: String, alias: String) {
        requireCustomProfile(shard)
        if (!exists("models", "id", modelId)) throw CatalogValidationException("Choose a model first.")
        val clean = requireName(alias, "Alias")
        if (profile(shard, docKey) == null) throw CatalogException("That profile no longer exists.")
        require(!aliasExists(clean)) { "That alias is already in use." }
        database().beginTransaction()
        try {
            database().insertOrThrow(
                "profile_aliases",
                null,
                ContentValues().apply {
                    put("alias", clean)
                    put("shard", shard)
                    put("doc_key", docKey)
                },
            )
            database().insertOrThrow(
                "catalog",
                null,
                ContentValues().apply {
                    put("model_id", modelId)
                    put("alias", clean)
                },
            )
            refreshAliasJson(shard, docKey)
            database().setTransactionSuccessful()
        } finally {
            database().endTransaction()
        }
    }

    /**
     * Removes one model → profile link.
     *
     * The profile, its aliases and its PIDs are kept: another model may use it
     * and the user may want to link it again. Only when nothing links to it any
     * more is the whole profile removed, so no alias is left orphaned.
     */
    fun unlinkFromModel(modelId: Long, shard: Int, docKey: String) {
        requireCustomProfile(shard)
        database().beginTransaction()
        try {
            if (profile(shard, docKey) == null) throw CatalogException("That profile no longer exists.")
            val aliases = aliases(shard, docKey)
            for (alias in aliases) {
                database().delete("catalog", "model_id = ? AND alias = ?", arrayOf(modelId.toString(), alias))
            }
            val remaining = CatalogSql.scalarLong(
                database(),
                "SELECT count(*) FROM catalog WHERE alias IN " +
                    "(SELECT alias FROM profile_aliases WHERE shard = ? AND doc_key = ?)",
                arrayOf(shard.toString(), docKey),
            )
            if (remaining == 0L) deleteProfileRecord(shard, docKey)
            database().setTransactionSuccessful()
        } finally {
            database().endTransaction()
        }
    }

    fun dependencies(shard: Int, docKey: String): ProfileDependencies {
        val pids = CatalogSql.scalarLong(
            database(),
            "SELECT count(*) FROM pids WHERE shard = ? AND doc_key = ?",
            arrayOf(shard.toString(), docKey),
        ).toInt()
        val links = CatalogSql.scalarLong(
            database(),
            "SELECT count(*) FROM catalog WHERE alias IN " +
                "(SELECT alias FROM profile_aliases WHERE shard = ? AND doc_key = ?)",
            arrayOf(shard.toString(), docKey),
        ).toInt()
        val aliases = CatalogSql.scalarLong(
            database(),
            "SELECT count(*) FROM profile_aliases WHERE shard = ? AND doc_key = ?",
            arrayOf(shard.toString(), docKey),
        ).toInt()
        return ProfileDependencies(shard, docKey, pids, links, aliases)
    }

    /** Deletes a custom profile, its aliases, its catalog links and its PIDs. */
    fun delete(shard: Int, docKey: String) {
        requireCustomProfile(shard)
        deleteOrphaned(shard, docKey)
    }

    /**
     * Removes a profile that has just lost its last model link.
     *
     * Bundled profiles are normally read-only, but deleting their only model is
     * an explicit brand/model deletion and must not leave an unreachable profile
     * behind, so this cleanup is allowed for any shard.
     */
    internal fun deleteOrphaned(shard: Int, docKey: String) {
        database().beginTransaction()
        try {
            deleteProfileRecord(shard, docKey)
            database().setTransactionSuccessful()
        } finally {
            database().endTransaction()
        }
    }

    private fun deleteProfileRecord(shard: Int, docKey: String) {
        database().delete(
            "catalog",
            "alias IN (SELECT alias FROM profile_aliases WHERE shard = ? AND doc_key = ?)",
            arrayOf(shard.toString(), docKey),
        )
        database().delete("pids", "shard = ? AND doc_key = ?", arrayOf(shard.toString(), docKey))
        database().delete("profile_aliases", "shard = ? AND doc_key = ?", arrayOf(shard.toString(), docKey))
        database().delete("profiles", "shard = ? AND doc_key = ?", arrayOf(shard.toString(), docKey))
    }

    private fun refreshAliasJson(shard: Int, docKey: String) {
        val aliases = aliases(shard, docKey)
        database().update(
            "profiles",
            ContentValues().apply { put("aliases_json", JSONArray(aliases).toString()) },
            "shard = ? AND doc_key = ?",
            arrayOf(shard.toString(), docKey),
        )
    }

    /** The profile one alias belongs to, or null when the alias is free. */
    fun ownerOf(alias: String): ProfileRef? = CatalogSql.first(
        database(),
        "SELECT shard, doc_key FROM profile_aliases WHERE alias = ?",
        arrayOf(alias),
    ) { ProfileRef(it.getInt(0), it.getString(1)) }

    companion object {
        /** Reads the columns every profile query selects. */
        internal fun readProfile(cursor: android.database.Cursor): ProfileSummary = ProfileSummary(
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
    }

    // ------------------------------------------------------------ helpers ---

    private fun aliasExists(alias: String): Boolean = CatalogSql.scalarLong(
        database(),
        "SELECT count(*) FROM profile_aliases WHERE alias = ?",
        arrayOf(alias),
    ) > 0

    private fun nextCustomDocKey(): Long = CatalogSql.scalarLong(
        database(),
        "SELECT COALESCE(MAX(CAST(doc_key AS INTEGER)), -1) + 1 FROM profiles WHERE shard = ?",
        arrayOf(VehicleCatalog.CUSTOM_SHARD.toString()),
    )

    private fun exists(table: String, column: String, id: Long): Boolean = CatalogSql.scalarLong(
        database(),
        "SELECT count(*) FROM $table WHERE $column = ?",
        arrayOf(id.toString()),
    ) > 0

    private fun requireName(value: String, label: String): String =
        value.trim().also {
            if (it.isEmpty()) throw CatalogValidationException("$label is required.")
        }

    /** Bundled profiles are reference data; only shard-90 records may change. */
    private fun requireCustomProfile(shard: Int) {
        require(shard == VehicleCatalog.CUSTOM_SHARD) {
            "Bundled profiles are read-only. Create a custom profile to add records."
        }
    }
}
