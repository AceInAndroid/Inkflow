package com.aceinandroid.inkflow

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import java.io.IOException
import java.security.MessageDigest
import com.aceinandroid.inkflow.ai.NativeReaderPreferenceState
import com.aceinandroid.inkflow.core.ai.ReaderPreferenceRegister

/** Persistent reset barriers. Absence is never a reset and markers contain no preference value or witness. */
internal object NativePortableProfileResets {
    const val ENTITY = "readerProfileReset.v1"
    private const val TABLE = "tb_reading_sync_tombstones"
    private const val MAX_MARKERS = 10_000

    data class Marker(val key: String, val device: String, val at: Long)

    fun read(db: SQLiteDatabase): List<Marker> {
        if (!NativePortableDatabaseSnapshot.validateProfileResetTable(db)) return emptyList()
        return db.rawQuery("SELECT entity_id, device_id, book_id, deleted_at FROM $TABLE WHERE entity_type COLLATE BINARY = ?",
            arrayOf(ENTITY)).use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    if (size == MAX_MARKERS || rows.getType(0) != Cursor.FIELD_TYPE_STRING ||
                        rows.getType(1) != Cursor.FIELD_TYPE_STRING || rows.getType(2) != Cursor.FIELD_TYPE_INTEGER ||
                        rows.getLong(2) != 0L || rows.getType(3) != Cursor.FIELD_TYPE_INTEGER || rows.getLong(3) <= 0)
                        throw IOException("Invalid portable profile reset")
                    val key = rows.getString(0)
                    val device = rows.getString(1)
                    if (!identity(key) || !identity(device)) throw IOException("Invalid profile reset identity")
                    add(Marker(key, device, rows.getLong(3)))
                }
            }
        }
    }

    fun merge(left: List<Marker>, right: List<Marker>): List<Marker> {
        val combined = (left + right).groupBy { it.key to it.device }.values.map { group -> group.maxBy { it.at } }
        if (combined.size > MAX_MARKERS) throw IOException("Too many portable profile resets")
        return combined.sortedWith(compareBy({ it.key }, { it.device }))
    }

    /** Called in the staged transaction, never against the live/source database. */
    fun install(db: SQLiteDatabase, markers: List<Marker>) {
        if (markers.isEmpty()) return
        if (!NativePortableDatabaseSnapshot.validateProfileResetTable(db))
            throw IOException("Backup lacks the table needed to preserve profile resets")
        for (marker in markers) {
            db.delete(TABLE, "entity_type COLLATE BINARY = ? AND entity_id COLLATE BINARY = ? AND device_id COLLATE BINARY = ?",
                arrayOf(ENTITY, marker.key, marker.device))
            val values = ContentValues().apply {
                put("entity_type", ENTITY); put("entity_id", marker.key); put("device_id", marker.device)
                put("book_id", 0L); put("deleted_at", marker.at)
            }
            // Imported UNIQUE constraints may declare REPLACE or IGNORE. Never let them
            // erase another barrier/opaque entity or silently discard this reset.
            if (db.insertWithOnConflict(TABLE, null, values, SQLiteDatabase.CONFLICT_ABORT) == -1L)
                throw IOException("Cannot preserve portable profile reset")
        }
        apply(db, markers)
    }

    /** Legacy rows cannot clear a fence. Complete registered states use the same reset merge. */
    fun apply(db: SQLiteDatabase, markers: List<Marker> = read(db)) {
        if (markers.isEmpty() || !NativePortableDatabaseSnapshot.validateProfileTable(db)) return
        markers.groupBy { it.key }.forEach { (key, barriers) ->
            val state = db.rawQuery("SELECT * FROM tb_reader_profile_items WHERE profile_key COLLATE BINARY = ?",
                arrayOf(key)).use { row ->
                if (!row.moveToFirst()) return@forEach
                val parsed = NativeReaderPreferenceState.parse(key,
                    row.getString(row.getColumnIndexOrThrow("value_json")))
                if (parsed != null) NativeReaderPreferenceState.validateProjection(row, parsed)
                parsed
            }
            if (state?.register == null) {
                db.delete("tb_reader_profile_items", "profile_key COLLATE BINARY = ?", arrayOf(key))
            } else {
                val registers = listOf(state.register) + barriers.map(::register)
                val winner = registers.reduce(ReaderPreferenceRegister::merge)
                val portable = NativeReaderPreferenceState.create(key, winner,
                    maxOf(state.observedCounter!!, barriers.maxOf { it.at }))
                require(db.update("tb_reader_profile_items", NativeReaderPreferenceState.values(portable),
                    "profile_key COLLATE BINARY = ?", arrayOf(key)) == 1) { "Cannot apply profile reset" }
            }
        }
    }

    /** Stable evidence-free bridge; the legacy. namespace is reserved, not a native device ID. */
    internal fun register(marker: Marker): ReaderPreferenceRegister.Record {
        val digest = MessageDigest.getInstance("SHA-256").digest(marker.device.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        return ReaderPreferenceRegister.decode(mapOf(
            "kind" to ReaderPreferenceRegister.KIND, "schemaVersion" to ReaderPreferenceRegister.SCHEMA_VERSION,
            "key" to marker.key, "revision" to mapOf("counter" to marker.at, "deviceId" to "legacy.$digest"),
            "operation" to "reset", "effective" to null, "acknowledgedReset" to null,
        ))
    }

    private fun identity(value: String) = value.length in 1..128 && value.none {
        it.isWhitespace() || it.code < 32 || it.code == 127
    }
}
