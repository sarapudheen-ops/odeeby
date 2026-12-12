package com.odeeby.core.data.vehicle

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/**
 * Portable, versioned workshop edits. Never accept a database, SQL statements,
 * adapter traffic or raw PID metadata from another device. Re-create copies
 * from the verified base and replay edits through the same validating store.
 * The checksum detects accidents; only restore a file from a trusted owner.
 */
class WorkshopBackup private constructor(private val payload: ByteArray, private val edits: List<WorkshopEdit>) {
    val editCount: Int get() = edits.size

    fun writeTo(destination: OutputStream) {
        DataOutputStream(destination).apply {
            write(MAGIC)
            writeInt(payload.size)
            write(hash(payload))
            write(payload)
            flush()
        }
    }

    /** Read the actual saved file back, not just the bytes we gave the provider. */
    fun verify(source: InputStream) {
        check(sameContents(readFrom(source))) { "Saved backup does not match the requested edits." }
    }

    internal fun sameContents(other: WorkshopBackup): Boolean = payload.contentEquals(other.payload)

    /** Called only inside one transaction on an unedited, tracked installation. */
    internal fun replay(catalog: VehicleCatalog) {
        for (edit in edits) {
            when (edit) {
                is WorkshopEdit.BrandName -> {
                    if (edit.before == null) {
                        check(catalog.addBrand(edit.name) == edit.id)
                    } else {
                        catalog.renameBrand(Brand(edit.id, edit.before), edit.name)
                    }
                }
                is WorkshopEdit.ModelName -> {
                    if (edit.before == null) {
                        check(catalog.addModel(edit.brandId, edit.name) == edit.id)
                    } else {
                        catalog.renameModel(VehicleModel(edit.id, edit.brandId, edit.before), edit.name)
                    }
                }
                is WorkshopEdit.Profile -> {
                    if (edit.source == null) {
                        catalog.createProfile(edit.modelId, edit.alias)
                    } else {
                        val original = catalog.profilesForModel(edit.modelId).single {
                            it.shard == edit.source.shard && it.docKey == edit.source.docKey
                        }
                        check(original.pidCount == edit.source.pidCount) { "Profile size changed." }
                        catalog.copyProfile(edit.modelId, original, edit.alias)
                    }
                }
                is WorkshopEdit.Save -> {
                    val row = edit.record
                    require(row.shard == VehicleCatalog.CUSTOM_SHARD && row.revision == null && row.seq >= -1)
                    // Revisions are local optimistic-lock tokens. Never import or reuse them.
                    val current = if (row.seq < 0) null else catalog.workshopPid(row.docKey, row.seq)
                    catalog.savePid(row.copy(revision = current?.revision))
                }
                is WorkshopEdit.Delete -> catalog.deletePid(catalog.workshopPid(edit.docKey, edit.seq))
                is WorkshopEdit.Description -> catalog.addDtc(edit.source, edit.code, edit.description)
            }
        }
    }

    companion object {
        private val MAGIC = "ODEEBY-WORKSHOP/1\n".encodeToByteArray()
        internal const val MAX_BYTES = 4 * 1024 * 1024
        internal const val MAX_EDITS = 4096
        internal const val MAX_RECORD_BYTES = 64 * 1024
        private const val MAX_COPIED_ROWS = 50_000L

        private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

        internal fun fromJournal(records: List<String>): WorkshopBackup {
            val base = CatalogAssetInstaller.UNPACKED_SHA256
            val bytes = records.joinToString("\n", prefix = "$base\n").encodeToByteArray()
            require(bytes.size <= MAX_BYTES) { "Workshop backup exceeds 4 MiB." }
            return parse(bytes)
        }

        fun readFrom(source: InputStream): WorkshopBackup {
            val input = DataInputStream(source)
            val header = ByteArray(MAGIC.size).also(input::readFully)
            require(header.contentEquals(MAGIC)) { "Unknown workshop backup format." }
            val length = input.readInt()
            require(length in 1..MAX_BYTES) { "Invalid workshop backup size." }
            val checksum = ByteArray(32).also(input::readFully)
            val bytes = ByteArray(length).also(input::readFully)
            require(input.read() == -1 && hash(bytes).contentEquals(checksum)) { "Damaged workshop backup." }
            return parse(bytes)
        }

        private fun parse(bytes: ByteArray): WorkshopBackup {
            val lines = bytes.decodeToString(throwOnInvalidSequence = true).lineSequence().iterator()
            require(lines.next() == CatalogAssetInstaller.UNPACKED_SHA256) { "Backup needs a different base catalog." }
            var copied = 0L
            val edits = buildList {
                for (line in lines) {
                    require(size < MAX_EDITS) { "Too many workshop edits." }
                    require(line.encodeToByteArray().size <= MAX_RECORD_BYTES) { "Oversize workshop edit." }
                    val edit = Json.decodeFromString(WorkshopEdit.serializer(), line)
                    require(edit.encode() == line) { "Invalid workshop edit." }
                    // A tiny file could otherwise expand into a huge number of rows.
                    if (edit is WorkshopEdit.Profile && edit.source != null) {
                        require(edit.source.pidCount >= 0)
                        copied += edit.source.pidCount
                        require(copied <= MAX_COPIED_ROWS) { "Too many copied PIDs for one backup." }
                    }
                    add(edit)
                }
            }
            require(edits.isNotEmpty()) { "Backup has no edits." }
            return WorkshopBackup(bytes, edits)
        }
    }
}

/** Stable discriminator names, independent of package names and release obfuscation. */
@Serializable
internal sealed interface WorkshopEdit {
    fun encode(): String = Json.encodeToString(WorkshopEdit.serializer(), this)

    @Serializable
    @SerialName("brand")
    data class BrandName(val id: Long, val before: String?, val name: String) : WorkshopEdit

    @Serializable
    @SerialName("model")
    data class ModelName(val id: Long, val brandId: Long, val before: String?, val name: String) : WorkshopEdit

    @Serializable
    data class Source(val shard: Int, val docKey: String, val pidCount: Int)

    @Serializable
    @SerialName("profile")
    data class Profile(val modelId: Long, val alias: String, val source: Source?) : WorkshopEdit

    @Serializable
    @SerialName("save")
    data class Save(val record: PidRecord) : WorkshopEdit

    @Serializable
    @SerialName("delete")
    data class Delete(val docKey: String, val seq: Int) : WorkshopEdit

    @Serializable
    @SerialName("dtc")
    data class Description(val source: String, val code: String, val description: String) : WorkshopEdit
}
