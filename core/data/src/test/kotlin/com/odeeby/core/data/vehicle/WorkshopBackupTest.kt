package com.odeeby.core.data.vehicle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.security.MessageDigest

class WorkshopBackupTest {
    private val brand = WorkshopEdit.BrandName(190L, null, "Workshop")

    private fun WorkshopBackup.bytes() = ByteArrayOutputStream().also(::writeTo).toByteArray()

    @Test
    fun canonical_format_round_trips_all_edit_types_including_unicode_and_newlines() {
        assertEquals("""{"type":"brand","id":190,"before":null,"name":"Workshop"}""", brand.encode())
        val records = listOf(
            brand,
            WorkshopEdit.ModelName(9, 190, "Old", "سيارة"),
            WorkshopEdit.Profile(9, "Copy", WorkshopEdit.Source(1, "51", 179)),
            WorkshopEdit.Save(PidRecord(90, "0", -1, "010C", "RPM", null, null, PidDetails(type = 3, multiplier = 0.25))),
            WorkshopEdit.Delete("0", 0),
            WorkshopEdit.Description("Workshop", "P0301", "Line 1\nLine 2 \"quoted\""),
        )
        val backup = WorkshopBackup.fromJournal(records.map { it.encode() })
        val loaded = WorkshopBackup.readFrom(backup.bytes().inputStream())
        assertEquals(records.size, loaded.editCount)
        assertTrue(loaded.sameContents(backup))
        backup.verify(loaded.bytes().inputStream())
        val other = WorkshopBackup.fromJournal(listOf(brand.encode()))
        assertThrows(IllegalStateException::class.java) { backup.verify(other.bytes().inputStream()) }
    }

    @Test
    fun wrong_version_truncation_bad_checksum_and_trailing_input_are_rejected() {
        val saved = WorkshopBackup.fromJournal(listOf(brand.encode())).bytes()
        val wrongHeader = saved.clone().apply { this[0] = 0 }
        val changed = saved.clone().apply { this[lastIndex] = 0 }
        for (invalid in listOf(wrongHeader, changed, saved + 0.toByte())) {
            assertThrows(IllegalArgumentException::class.java) { WorkshopBackup.readFrom(invalid.inputStream()) }
        }
        for (length in listOf(0, 24, saved.size - 1)) {
            assertThrows(EOFException::class.java) { WorkshopBackup.readFrom(saved.copyOf(length).inputStream()) }
        }
    }

    @Test
    fun even_correctly_checksummed_edits_must_match_the_base_and_canonical_schema() {
        val record = brand.encode()
        val base = CatalogAssetInstaller.UNPACKED_SHA256
        for (payload in listOf(
            "unrelated\n$record",
            "$base\n{\"type\":\"sql\"}",
            "$base\n${record.replace("\"id\":", "\"id\":1,\"id\":")}",
            "$base\n${record.replace("\"id\":", "\"unknown\":1,\"id\":")}",
            "$base\n",
        )) {
            assertThrows(IllegalArgumentException::class.java) { WorkshopBackup.readFrom(envelope(payload).inputStream()) }
        }
    }

    @Test
    fun payload_length_operation_count_and_expansion_are_bounded_on_export_and_import() {
        for (length in listOf(-1, 0, WorkshopBackup.MAX_BYTES + 1, Int.MAX_VALUE)) {
            assertThrows(IllegalArgumentException::class.java) { WorkshopBackup.readFrom(envelope("x", length).inputStream()) }
        }
        val copy = WorkshopEdit.Profile(12L, "large", WorkshopEdit.Source(1, "51", 25_001)).encode()
        for (records in listOf(
            List(WorkshopBackup.MAX_EDITS + 1) { brand.encode() },
            listOf(brand.copy(name = "a".repeat(WorkshopBackup.MAX_RECORD_BYTES)).encode()),
            listOf(copy, copy),
        )) {
            assertThrows(IllegalArgumentException::class.java) { WorkshopBackup.fromJournal(records) }
            val payload = records.joinToString("\n", prefix = "${CatalogAssetInstaller.UNPACKED_SHA256}\n")
            assertThrows(IllegalArgumentException::class.java) { WorkshopBackup.readFrom(envelope(payload).inputStream()) }
        }
    }

    private fun envelope(text: String, size: Int = text.encodeToByteArray().size): ByteArray {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use {
            val payload = text.encodeToByteArray()
            it.writeBytes("ODEEBY-WORKSHOP/1\n")
            it.writeInt(size)
            it.write(MessageDigest.getInstance("SHA-256").digest(payload))
            it.write(payload)
        }
        return buffer.toByteArray()
    }
}
