package com.aceinandroid.inkflow

import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.database.sqlite.SQLiteDatabase
import androidx.core.database.sqlite.transaction
import com.aceinandroid.inkflow.ai.NativeReaderPreferenceState
import com.aceinandroid.inkflow.core.ai.ReaderPreferenceRegister
import com.aceinandroid.inkflow.core.ai.ReaderProfileRules
import com.aceinandroid.inkflow.core.ai.ReaderProfileStatus
import com.aceinandroid.inkflow.core.sync.DeltaRow
import java.io.IOException

/** Evidence-free global branch. The existing library gate precedes every live database handle. */
internal class NativeReaderPreferenceSyncStore(private val store: BookStore, private val deviceId: String) {
    private data class Local(val state: NativeReaderPreferenceState.State?)

    fun capture(): NativeIncrementalSyncPackage = locked { db ->
        val local = read(db)
        val markers = NativePortableProfileResets.read(db)
        require(markers.all { it.key in ReaderProfileRules.supportedKeys }) { "Unknown profile reset scope" }
        markers.forEach { it.device.encodeToByteArray(throwOnInvalidSequence = true) }
        NativeIncrementalSyncPackage(NativeReaderPreferenceDelta.TYPE, deviceId, System.currentTimeMillis(),
            mapOf(PROFILES to local.values.mapNotNull { row ->
                row.state?.let(NativeReaderPreferenceState::portable)?.let { values(NativeReaderPreferenceState.values(it)) }
            }, RESETS to markers.map(::markerRow)))
    }

    fun merge(data: NativeIncrementalSyncPackage): Int = locked { db ->
        // Direct adapter callers have the same bounded envelope contract as network callers.
        val checked = NativeIncrementalSyncPackage.decode(data.encode())
        require(checked.type == NativeReaderPreferenceDelta.TYPE && checked.bookKey == null)
        require(checked.rows.keys.all { it in NativeReaderPreferenceDelta.TABLES })
        val incoming = linkedMapOf<String, NativeReaderPreferenceState.State>()
        for (row in checked.rows[PROFILES].orEmpty()) {
            val key = row["profile_key"] as? String ?: error("Missing profile key")
            val state = requireNotNull(NativeReaderPreferenceState.parse(key,
                row["value_json"] as? String ?: error("Missing profile state"))) { "Legacy profile delta" }
            require(state.isSupported && state.register != null && state.candidate == null) { "Nonportable profile delta" }
            val expected = NativeReaderPreferenceState.values(state)
            require(row.keys == expected.keySet()) { "Unknown profile projection columns" }
            MatrixCursor(row.keys.toTypedArray()).use { cursor ->
                cursor.addRow(row.values.toTypedArray())
                check(cursor.moveToFirst())
                NativeReaderPreferenceState.validateProjection(cursor, state)
            }
            require(incoming.put(key, state) == null) { "Duplicate profile key" }
        }
        val incomingMarkers = checked.rows[RESETS].orEmpty().map(::marker)
        require(incomingMarkers.map { it.key to it.device }.distinct().size == incomingMarkers.size) {
            "Duplicate profile reset"
        }
        val local = read(db)
        val localMarkers = NativePortableProfileResets.read(db)
        val markers = NativePortableProfileResets.merge(localMarkers, incomingMarkers)
        require(markers.all { it.key in ReaderProfileRules.supportedKeys }) { "Unknown profile reset scope" }
        markers.forEach { it.device.encodeToByteArray(throwOnInvalidSequence = true) }
        val fences = markers.groupBy { it.key }
        val writes = linkedMapOf<String, NativeReaderPreferenceState.State>()
        var conflicts = 0
        for (key in incoming.keys + fences.keys) {
            val current = local[key]
            // Legacy values have no logical revision; do not manufacture consent or overwrite them.
            require(current == null || current.state != null) { "Legacy profile requires explicit local migration" }
            val previous = current?.state
            val remote = incoming[key]
            val records = listOfNotNull(previous?.register, remote?.register) +
                fences[key].orEmpty().map(NativePortableProfileResets::register)
            if (records.isEmpty()) continue
            val winner = records.reduce(ReaderPreferenceRegister::merge)
            val ceiling = maxOf(previous?.observedCounter ?: 0L, remote?.observedCounter ?: 0L,
                records.maxOf { it.revision!!.counter })
            if (previous?.register != null && remote?.register != null &&
                ReaderPreferenceRegister.encode(previous.register) != ReaderPreferenceRegister.encode(remote.register)) conflicts++
            val unchanged = previous?.register?.let(ReaderPreferenceRegister::encode) == ReaderPreferenceRegister.encode(winner)
            val candidate = previous?.candidate?.takeIf {
                unchanged || when (winner.operation) {
                    // A remote reset carries no observation chronology. Keep local evidence;
                    // portable() still removes it from every outgoing package.
                    ReaderPreferenceRegister.Operation.RESET -> true
                    else -> winner.effective?.let { decision ->
                        decision.status == ReaderProfileStatus.REJECTED && it.createdAt!! >= decision.rejectedUntil!!
                    } == true
                }
            }
            val next = NativeReaderPreferenceState.create(key, winner, ceiling, candidate)
            if (previous == null || NativeReaderPreferenceState.encode(previous) != NativeReaderPreferenceState.encode(next))
                writes[key] = next
        }
        // All rows and merge semantics have been validated before the first write.
        for ((key, state) in writes) {
            val row = NativeReaderPreferenceState.values(state)
            if (key in local) check(db.updateWithOnConflict(PROFILES, row,
                "profile_key COLLATE BINARY = ?", arrayOf(key), SQLiteDatabase.CONFLICT_ABORT) == 1)
            else check(db.insertWithOnConflict(PROFILES, null, row, SQLiteDatabase.CONFLICT_ABORT) != -1L)
        }
        for (reset in markers) {
            if (reset in localMarkers) continue
            db.delete(RESETS, "entity_type COLLATE BINARY = ? AND entity_id COLLATE BINARY = ? AND device_id COLLATE BINARY = ?",
                arrayOf(NativePortableProfileResets.ENTITY, reset.key, reset.device))
            check(db.insertWithOnConflict(RESETS, null, contentValues(markerRow(reset)), SQLiteDatabase.CONFLICT_ABORT) != -1L)
        }
        conflicts
    }

    private fun read(db: SQLiteDatabase): Map<String, Local> {
        require(db.version == 22 && NativePortableDatabaseSnapshot.validateProfileTable(db)) { "Unsupported profile database" }
        val result = linkedMapOf<String, Local>()
        db.rawQuery("SELECT * FROM $PROFILES", null).use { rows ->
            require(rows.count <= 10_000) { "Too many local profiles" }
            while (rows.moveToNext()) {
                val keyIndex = rows.getColumnIndexOrThrow("profile_key")
                val valueIndex = rows.getColumnIndexOrThrow("value_json")
                require(rows.getType(keyIndex) == Cursor.FIELD_TYPE_STRING && rows.getType(valueIndex) == Cursor.FIELD_TYPE_STRING)
                val key = rows.getString(keyIndex)
                val state = NativeReaderPreferenceState.parse(key, rows.getString(valueIndex))
                if (state != null) {
                    require(state.isSupported) { "Unknown preference privacy layout" }
                    NativeReaderPreferenceState.validateProjection(rows, state)
                }
                require(result.put(key, Local(state)) == null) { "Duplicate local profile key" }
            }
        }
        return result
    }

    private fun marker(row: DeltaRow): NativePortableProfileResets.Marker {
        require(row.keys == setOf("entity_type", "entity_id", "book_id", "device_id", "deleted_at"))
        val key = row["entity_id"] as? String ?: error("Missing profile reset key")
        val device = row["device_id"] as? String ?: error("Missing profile reset device")
        require(row["entity_type"] == NativePortableProfileResets.ENTITY && key in ReaderProfileRules.supportedKeys)
        device.encodeToByteArray(throwOnInvalidSequence = true)
        require(integer(row["book_id"]) == 0L && device.length in 1..128 &&
            device.none { it.isWhitespace() || it.code < 32 || it.code == 127 })
        return NativePortableProfileResets.Marker(key, device, integer(row["deleted_at"]).also { require(it > 0) })
    }

    private fun markerRow(marker: NativePortableProfileResets.Marker): DeltaRow = mapOf(
        "entity_type" to NativePortableProfileResets.ENTITY, "entity_id" to marker.key,
        "book_id" to 0L, "device_id" to marker.device, "deleted_at" to marker.at)

    private fun integer(value: Any?): Long {
        require(value is Byte || value is Short || value is Int || value is Long) { "Invalid profile integer" }
        return (value as Number).toLong().also { require(it >= 0) }
    }

    private fun values(values: ContentValues): DeltaRow = values.valueSet().associate { it.key to it.value }
    private fun contentValues(row: DeltaRow) = ContentValues().apply {
        row.forEach { (key, value) -> when (value) {
            is String -> put(key, value)
            is Long -> put(key, value)
            else -> error("Unsupported reset column")
        } }
    }

    private fun <T> locked(block: (SQLiteDatabase) -> T): T = try {
        require(NativeIncrementalSyncPackage.validDevice(deviceId)) { "Invalid profile sync device" }
        NativeLibraryMutationGate.withLock {
            val db = store.writableDatabase
            db.transaction { block(db) }
        }
    } catch (failure: Exception) {
        if (failure is IOException) throw failure
        throw IOException("Rejected global preference sync state", failure)
    }

    private companion object {
        const val PROFILES = "tb_reader_profile_items"
        const val RESETS = "tb_reading_sync_tombstones"
    }
}
