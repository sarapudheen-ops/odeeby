package com.odeeby.app.datapack

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.odeeby.app.OdeebyApp
import com.odeeby.core.obd.AdapterSession
import com.odeeby.core.obd.DataPack
import com.odeeby.core.obd.ImportResult
import com.odeeby.core.obd.ObdService
import com.odeeby.core.obd.PidDefinition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.InputStream

/** UI state for one active pack and its on-demand read results. */
data class DataPackUiState(
    val busy: Boolean = false,
    val running: Boolean = false,
    val progress: Pair<Int, Int> = 0 to 0,
    val message: String? = null,
    val results: Map<String, String> = emptyMap(),
)

class DataPackViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as OdeebyApp
    private val repository = app.dataPacks
    private var guidedJob: Job? = null
    val active = repository.active
    private val _ui = MutableStateFlow(DataPackUiState())
    val ui: StateFlow<DataPackUiState> = _ui.asStateFlow()

    fun import(uri: Uri) {
        viewModelScope.launch {
            _ui.value = _ui.value.copy(busy = true, message = null)
            val raw = runCatching {
                app.contentResolver.openInputStream(uri)?.use { input ->
                    String(readPackBytes(input), Charsets.UTF_8)
                } ?: error("The selected file could not be opened.")
            }.getOrElse { error ->
                _ui.value = _ui.value.copy(busy = false, message = error.message)
                return@launch
            }
            when (val result = repository.import(raw)) {
                is ImportResult.Success -> _ui.value = _ui.value.copy(busy = false, results = emptyMap())
                is ImportResult.Rejected -> _ui.value = _ui.value.copy(
                    busy = false,
                    message = result.errors.joinToString("\n", transform = com.odeeby.core.obd.ImportError::toString),
                )
            }
        }
    }

    fun select(id: String) {
        repository.select(id)
        _ui.value = _ui.value.copy(message = null, results = emptyMap())
    }

    fun deleteActive() {
        active.value?.let { repository.delete(it.id) }
        _ui.value = _ui.value.copy(results = emptyMap())
    }

    fun exportActive(): String? = repository.activeJson()

    fun read(definition: PidDefinition) {
        val pack = active.value ?: return
        val session = app.connections.adapter.currentSession ?: run {
            _ui.value = _ui.value.copy(message = "Connect an adapter before reading a data-pack PID.")
            return
        }
        viewModelScope.launch {
            _ui.value = _ui.value.copy(busy = true, message = null)
            val text = readText(session, pack, definition)
            _ui.value = _ui.value.copy(
                busy = false,
                results = _ui.value.results + (definition.id to text),
            )
        }
    }

    fun runGuidedTest() {
        val pack = active.value ?: return
        if (guidedJob != null) return
        val session = app.connections.adapter.currentSession ?: run {
            _ui.value = _ui.value.copy(message = "Connect an adapter before running a guided test.")
            return
        }
        // Lazy, so guidedJob is set before the first line of the test runs.
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val total = pack.pids.size
            _ui.value = _ui.value.copy(busy = true, running = true, progress = 0 to total, message = null, results = emptyMap())
            try {
                pack.pids.forEachIndexed { index, definition ->
                    ensureActive()
                    val text = readText(session, pack, definition)
                    _ui.value = _ui.value.copy(
                        progress = index + 1 to total,
                        results = _ui.value.results + (definition.id to text),
                    )
                }
            } finally {
                // A stopped test finishes late and must not switch off the one
                // that was started after it.
                if (guidedJob === currentCoroutineContext()[Job]) {
                    _ui.value = _ui.value.copy(busy = false, running = false)
                    guidedJob = null
                }
            }
        }
        guidedJob = job
        job.start()
    }

    /** One read as text. A stopped read is not a car that did not answer. */
    private suspend fun readText(session: AdapterSession, pack: DataPack, definition: PidDefinition): String {
        val service = ObdService(session)
        val result = try {
            service.withExclusiveAccess { service.readDataPid(pack, definition) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        return result?.let { "${it.formatted} ${it.unit}".trim() } ?: "No answer or invalid response"
    }

    fun stopGuidedTest() {
        guidedJob?.cancel()
        guidedJob = null
        _ui.value = _ui.value.copy(busy = false, running = false)
    }

    companion object {
        private const val MAX_PACK_BYTES = 2 * 1024 * 1024

        private fun readPackBytes(input: InputStream): ByteArray {
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (output.size() + count > MAX_PACK_BYTES) {
                    output.close()
                    throw IllegalArgumentException("Data packs must be at most 2 MB.")
                }
                output.write(buffer, 0, count)
            }
            return output.toByteArray()
        }
    }
}
