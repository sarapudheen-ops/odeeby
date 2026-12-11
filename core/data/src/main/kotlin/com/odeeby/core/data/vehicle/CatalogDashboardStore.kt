package com.odeeby.core.data.vehicle

import android.content.Context

/** The profile and explicitly selected PIDs used by the vehicle's custom dashboard. */
data class CatalogDashboardPlan(
    val profileTitle: String,
    val records: List<PidRecord>,
)

/**
 * Persists the diagnostic vehicle/PID selection without copying catalog rows into preferences.
 * Selecting another profile clears the old dashboard so it cannot poll the wrong ECU profile.
 */
class CatalogDashboardStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun activeProfileKey(): String? = preferences.getString(KEY_PROFILE, null)

    fun selectedSequences(): Set<Int> = preferences.getStringSet(KEY_PIDS, emptySet())
        .orEmpty()
        .mapNotNull { it.toIntOrNull() }
        .toSet()

    fun activate(profile: ProfileSummary) {
        if (activeProfileKey() == profile.key) return
        preferences.edit()
            .putString(KEY_PROFILE, profile.key)
            .putStringSet(KEY_PIDS, emptySet())
            .apply()
    }

    /** Toggles one PID and returns the new selection. At most [MAX_DASHBOARD_PIDS] are allowed. */
    fun toggle(profile: ProfileSummary, sequence: Int): Set<Int> {
        activate(profile)
        val selected = selectedSequences().toMutableSet()
        if (!selected.add(sequence)) selected.remove(sequence)
        require(selected.size <= MAX_DASHBOARD_PIDS) {
            "Choose at most $MAX_DASHBOARD_PIDS live PIDs at a time."
        }
        preferences.edit().putStringSet(KEY_PIDS, selected.map(Int::toString).toSet()).apply()
        return selected
    }

    /** Resolves the persisted selection against the current writable catalog. */
    fun readPlan(catalog: VehicleCatalog): CatalogDashboardPlan? {
        val key = activeProfileKey() ?: return null
        val shard = key.substringBefore('/').toIntOrNull() ?: return null
        val docKey = key.substringAfter('/', "")
        val profile = catalog.profile(shard, docKey) ?: return null
        val records = catalog.dashboardPids(shard, docKey, selectedSequences())
        return CatalogDashboardPlan(profile.title, records)
    }

    companion object {
        const val MAX_DASHBOARD_PIDS = 12
        private const val PREFS = "vehicle_dashboard"
        private const val KEY_PROFILE = "profile"
        private const val KEY_PIDS = "pids"
    }
}
