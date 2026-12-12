package com.odeeby.app.ui.database

import com.odeeby.core.data.vehicle.Brand
import com.odeeby.core.data.vehicle.CatalogStore
import com.odeeby.core.data.vehicle.PidRecord
import com.odeeby.core.data.vehicle.ProfileSummary
import com.odeeby.core.data.vehicle.VehicleModel

/** The editor captures the original target. A worker never reads the current UI selection. */
sealed class CatalogEditor(val title: String, val fields: List<FormField>, val confirm: String = "Save") {
    internal data class Saved(val profile: ProfileSummary? = null, val code: String? = null)

    internal abstract fun matches(page: CatalogPage): Boolean
    internal abstract fun save(store: CatalogStore, values: List<String>): Saved

    class BrandName(private val original: Brand? = null) : CatalogEditor(
        if (original == null) "Add brand" else "Rename brand",
        listOf(FormField("Brand name", original?.name.orEmpty())),
    ) {
        override fun matches(page: CatalogPage) = page.selection.brand == null && (original == null || original in page.brands)

        override fun save(store: CatalogStore, values: List<String>): Saved {
            if (original == null) store.addBrand(values[0]) else store.renameBrand(original, values[0])
            return Saved()
        }
    }

    class ModelName(private val brand: Brand, private val original: VehicleModel? = null) : CatalogEditor(
        if (original == null) "Add model" else "Rename model",
        listOf(FormField("Model name", original?.name.orEmpty())),
    ) {
        override fun matches(page: CatalogPage): Boolean {
            val correctList = page.selection.brand == brand && page.selection.model == null
            return correctList && (original == null || original in page.models)
        }

        override fun save(store: CatalogStore, values: List<String>): Saved {
            if (original == null) store.addModel(brand.id, values[0]) else store.renameModel(original, values[0])
            return Saved()
        }
    }

    class Profile(private val model: VehicleModel, private val source: ProfileSummary? = null) : CatalogEditor(
        if (source == null) "Add profile" else "Copy ${source.title} for ${model.name} only",
        listOf(FormField("Alias (optional; blank generates one)")),
        if (source == null) "Save" else "Make copy",
    ) {
        override fun matches(page: CatalogPage) = page.selection.model == model && page.selection.profile == source

        override fun save(store: CatalogStore, values: List<String>): Saved {
            val created = if (source == null) {
                store.createProfile(model.id, values[0])
            } else {
                store.copyProfile(model.id, source, values[0])
            }
            return Saved(profile = created)
        }
    }

    class Pid(private val profile: ProfileSummary, private val original: PidRecord? = null) : CatalogEditor(
        if (original == null) "Add PID" else "Edit PID",
        PidForm.fields(original),
    ) {
        override fun matches(page: CatalogPage): Boolean {
            val correctProfile = profile.editable && page.selection.profile == profile
            return correctProfile && (original == null || original in page.pids)
        }

        override fun save(store: CatalogStore, values: List<String>): Saved {
            store.savePid(PidForm.parse(profile, original, values))
            return Saved()
        }
    }

    class Delete(private val profile: ProfileSummary, private val original: PidRecord) : CatalogEditor(
        "Type DELETE to remove ${original.displayName} from ${profile.title}",
        listOf(FormField("Confirmation")),
        "Delete",
    ) {
        override fun matches(page: CatalogPage) = profile.editable && page.selection.profile == profile && original in page.pids

        override fun save(store: CatalogStore, values: List<String>): Saved {
            require(values[0] == "DELETE") { "Type DELETE to confirm, or cancel to keep this PID." }
            require(profile.contains(original)) { "This PID belongs to a different profile." }
            store.deletePid(original)
            return Saved()
        }
    }

    class Description(code: String) : CatalogEditor(
        "Add DTC description",
        listOf(FormField("Source", "CUSTOM"), FormField("Code", code), FormField("Description")),
    ) {
        override fun matches(page: CatalogPage) = true

        override fun save(store: CatalogStore, values: List<String>): Saved {
            val record = store.addDtc(values[0], values[1], values[2])
            return Saved(code = record.code)
        }
    }
}
