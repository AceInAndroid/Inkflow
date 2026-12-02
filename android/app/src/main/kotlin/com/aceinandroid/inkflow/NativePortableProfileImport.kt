package com.aceinandroid.inkflow

import android.content.ContentValues
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import androidx.core.database.sqlite.transaction
import com.aceinandroid.inkflow.ai.NativeReaderPreferenceState
import com.aceinandroid.inkflow.core.ai.ReaderPreferenceRegister
import java.io.File
import java.io.IOException

/** Evidence-free transport decisions, deliberately separate from the witness-bearing ReaderProfileCodec. */
internal object NativePortableProfileImport {
    fun prepare(staged: File, local: File) {
        if (staged.canonicalFile == local.canonicalFile) throw IOException("Import must use a staged database")
        try {
            // The caller holds the shared library mutation gate through live replacement.
            // Validate all rows, including candidate overlays and losing states, before writing.
            val localState = if (local.exists()) read(local) else State(emptyMap(), emptyList())
            val incomingState = read(staged)
            val resets = NativePortableProfileResets.merge(localState.resets, incomingState.resets)
            if (incomingState.rows == null && localState.rows.orEmpty().values.any {
                    it.decision != null || it.state?.register != null
                }) throw IOException("Backup lacks the profile table needed to preserve local decisions")
            val localRows = localState.rows.orEmpty()
            val incomingRows = incomingState.rows.orEmpty()
            val projection = (localRows.keys + incomingRows.keys).mapNotNull { key ->
                merge(localRows[key], incomingRows[key])
            }
            if (projection.isNotEmpty() || resets.isNotEmpty()) {
                SQLiteDatabase.openDatabase(staged.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                    db.transaction {
                        projection.forEach { values ->
                            db.delete("tb_reader_profile_items", "profile_key COLLATE BINARY = ?",
                                arrayOf(values.getAsString("profile_key")))
                            // Imported REPLACE/IGNORE constraints must not silently erase another key.
                            if (db.insertWithOnConflict("tb_reader_profile_items", null, values,
                                    SQLiteDatabase.CONFLICT_ABORT) == -1L)
                                throw IOException("Cannot preserve portable profile state")
                        }
                        NativePortableProfileResets.install(db, resets)
                    }
                }
            }
            // Sanitize the final staged projection, including both sides of action snapshots,
            // and erase private/deleted bytes with the existing secure-delete/VACUUM boundary.
            NativePortableDatabaseSnapshot.sanitize(staged)
        } catch (error: Exception) {
            if (error is IOException) throw error
            throw IOException("Cannot prepare portable profile import", error)
        }
    }

    private data class Decision(val key: String, val value: String, val status: String,
                                val created: Long, val updated: Long, val rejectedUntil: Long?) {
        fun values() = ContentValues().apply {
            put("profile_key", key); put("value_json", value); put("status", status)
            put("created_at", created); put("updated_at", updated)
            if (rejectedUntil == null) putNull("rejected_until") else put("rejected_until", rejectedUntil)
            put("confidence", if (status == "confirmed") 1.0 else 0.0)
            put("evidence_count", 0); put("evidence_sessions_json", "[]")
        }
    }

    private data class Row(val decision: Decision?, val state: NativeReaderPreferenceState.State?)
    private data class State(val rows: Map<String, Row>?, val resets: List<NativePortableProfileResets.Marker>)

    private fun merge(local: Row?, incoming: Row?): ContentValues? {
        val states = listOfNotNull(local?.state, incoming?.state)
        val registers = states.mapNotNull { NativeReaderPreferenceState.portable(it)?.register }
        if (registers.isNotEmpty()) {
            // Registered decisions/resets precede every legacy wall clock. Merge complete records,
            // retaining even a losing operation's durable ceiling; never invent an acknowledgement.
            val winner = registers.reduce(ReaderPreferenceRegister::merge)
            return NativeReaderPreferenceState.values(NativeReaderPreferenceState.create(winner.key,
                winner, states.maxOf { it.observedCounter!! }))
        }
        // Candidate-only wrappers have no portable row and cannot displace a legacy decision.
        val left = local?.decision
        val right = incoming?.decision
        // Legacy rejection wins an equal-time conflict; equal-time/status retains local.
        val winner = when {
            left == null -> right
            right == null -> left
            left.updated > right.updated || left.updated == right.updated &&
                (left.status == right.status || left.status == "rejected") -> left
            else -> right
        }
        return winner?.values()
    }

    /** Null rows mean no table. Source databases are read-only, including local candidates. */
    private fun read(file: File): State {
        val handler = DatabaseErrorHandler {
            throw SQLiteDatabaseCorruptException("Cannot read corrupt profile source")
        }
        return SQLiteDatabase.openDatabase(file.path, null,
            SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS, handler).use { db ->
            if (db.version != 22) throw IOException("Unsupported profile database version: ${db.version}")
            val resets = NativePortableProfileResets.read(db)
            if (!NativePortableDatabaseSnapshot.validateProfileTable(db)) return@use State(null, resets)
            val profiles = mutableMapOf<String, Row>()
            db.rawQuery("SELECT * FROM tb_reader_profile_items", null).use { rows ->
                val keyIndex = rows.getColumnIndexOrThrow("profile_key")
                val valueIndex = rows.getColumnIndexOrThrow("value_json")
                val statusIndex = rows.getColumnIndexOrThrow("status")
                while (rows.moveToNext()) {
                    if (listOf(keyIndex, valueIndex, statusIndex).any { rows.getType(it) != Cursor.FIELD_TYPE_STRING })
                        throw IOException("Invalid portable profile identity/value/status")
                    val key = rows.getString(keyIndex)
                    if (profiles.containsKey(key)) throw IOException("Duplicate portable profile key")
                    val status = rows.getString(statusIndex)
                    if (status !in setOf("candidate", "confirmed", "rejected"))
                        throw IOException("Invalid portable profile status")
                    val raw = rows.getString(valueIndex)
                    val state = NativeReaderPreferenceState.parse(key, raw)
                    if (state != null) {
                        require(state.isSupported) { "Unknown preference state privacy layout" }
                        NativeReaderPreferenceState.validateProjection(rows, state)
                        profiles[key] = Row(null, state)
                    } else {
                        val created = clock(rows, rows.getColumnIndexOrThrow("created_at"))
                        val updated = clock(rows, rows.getColumnIndexOrThrow("updated_at"))
                        if (updated < created) throw IOException("Profile update precedes creation")
                        val untilIndex = rows.getColumnIndexOrThrow("rejected_until")
                        val until = if (rows.isNull(untilIndex)) null else clock(rows, untilIndex)
                        // Expiry belongs to the original rejection, including an expired one.
                        // Other legacy statuses may carry an opaque nonnegative/integral expiry.
                        if (status == "rejected" && (until == null || until <= updated))
                            throw IOException("Invalid profile rejection expiry")
                        profiles[key] = Row(if (status == "candidate") null
                            else Decision(key, raw, status, created, updated, until), null)
                    }
                }
            }
            State(profiles, resets)
        }
    }

    private fun clock(rows: Cursor, index: Int): Long {
        if (rows.getType(index) != Cursor.FIELD_TYPE_INTEGER || rows.getLong(index) < 0)
            throw IOException("Invalid portable profile clock: ${rows.getColumnName(index)}")
        return rows.getLong(index)
    }
}
