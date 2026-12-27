package com.odeeby.app.datapack

import android.content.Context
import com.odeeby.core.obd.DataPack
import com.odeeby.core.obd.DataPackValidator
import com.odeeby.core.obd.ImportResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import java.io.File

/** Atomic on-device storage for validated, offline manufacturer data packs. */
class DataPackRepository(context: Context) {
    private val directory = File(context.filesDir, "data_packs")
    private val json = Json { ignoreUnknownKeys = false }
    private val _active = MutableStateFlow<DataPack?>(null)
    val active: StateFlow<DataPack?> = _active.asStateFlow()

    init {
        _active.value = listPacks().firstOrNull()
    }

    fun listPacks(): List<DataPack> = directory.listFiles { file -> file.extension == "json" }
        .orEmpty()
        .sortedBy { it.nameWithoutExtension }
        .mapNotNull { file ->
            runCatching { json.decodeFromString(DataPack.serializer(), file.readText()) }.getOrNull()
        }

    fun import(raw: String): ImportResult {
        val result = DataPackValidator.validate(raw)
        val pack = (result as? ImportResult.Success)?.pack ?: return result
        return runCatching {
            directory.mkdirs()
            val target = File(directory, "${pack.id}.json")
            val temporary = File(directory, "${pack.id}.importing")
            try {
                temporary.writeText(raw)
                check(temporary.renameTo(target)) { "Could not save the data pack." }
                _active.value = pack
                result
            } finally {
                temporary.delete()
            }
        }.getOrElse { error ->
            ImportResult.Rejected(listOf(com.odeeby.core.obd.ImportError("$", error.message ?: "Could not save the data pack.")))
        }
    }

    fun select(id: String): Boolean {
        val pack = listPacks().firstOrNull { it.id == id } ?: return false
        _active.value = pack
        return true
    }

    fun delete(id: String): Boolean {
        val deleted = File(directory, "$id.json").delete()
        if (deleted && _active.value?.id == id) _active.value = listPacks().firstOrNull()
        return deleted
    }

    fun activeJson(): String? = _active.value?.let { active ->
        File(directory, "${active.id}.json").takeIf { it.exists() }?.readText()
    }
}
