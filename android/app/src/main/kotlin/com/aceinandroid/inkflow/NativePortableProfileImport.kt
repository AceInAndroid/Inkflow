package com.aceinandroid.inkflow

import android.content.ContentValues
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import androidx.core.database.sqlite.transaction
import java.io.File
import java.io.IOException

/** Evidence-free transport decisions, deliberately separate from the witness-bearing ReaderProfileCodec. */
internal object NativePortableProfileImport {
    fun prepare(staged: File, local: File) {
        if (staged.canonicalFile == local.canonicalFile) throw IOException("Import must use a staged database")
        try {
            // PRECONDITION: there are currently no native profile writers. Before enabling any,
            // capture through live replacement must share their mutation gate. The backup mutex
            // alone does not protect against arbitrary concurrent profile/database writes.
            val localState = if (local.exists()) read(local, decisionsOnly = true) else State(emptyMap(), emptyList())
            val localDecisions = localState.decisions
            // Validate even candidates and losing rows before sanitation can discard them.
            val incomingState = read(staged, decisionsOnly = false)
            val incoming = incomingState.decisions
            val resets = NativePortableProfileResets.merge(localState.resets, incomingState.resets)
            if (incoming == null && !localDecisions.isNullOrEmpty())
                throw IOException("Backup lacks the profile table needed to preserve local decisions")
            // Rejection wins an equal-time conflict. Equal-time/status keeps local; this
            // conservative tie rule deliberately offers no convergence guarantee.
            val retained = localDecisions.orEmpty().values.filter { decision ->
                val remote = incoming?.get(decision.key)
                remote == null || decision.updated > remote.updated ||
                    (decision.updated == remote.updated &&
                        (decision.status == remote.status || decision.status == "rejected"))
            }
            if (retained.isNotEmpty() || resets.isNotEmpty()) {
                SQLiteDatabase.openDatabase(staged.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                    db.transaction {
                        retained.forEach { decision ->
                            // Replace only a matching key; absence and incoming candidates cannot erase decisions.
                            db.delete("tb_reader_profile_items", "profile_key COLLATE BINARY = ?", arrayOf(decision.key))
                            // Override schema-level REPLACE/IGNORE policies in an imported table.
                            // A conflicting extra constraint must fail before any live replacement.
                            if (db.insertWithOnConflict("tb_reader_profile_items", null, decision.values(),
                                    SQLiteDatabase.CONFLICT_ABORT) == -1L)
                                throw IOException("Cannot preserve local profile decision")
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

    private data class State(val decisions: Map<String, Decision>?, val resets: List<NativePortableProfileResets.Marker>)

    /** Null decisions mean no table. Reset barriers are independent; source databases are never written. */
    private fun read(file: File, decisionsOnly: Boolean): State {
        val handler = DatabaseErrorHandler {
            throw SQLiteDatabaseCorruptException("Cannot read corrupt profile source")
        }
        return SQLiteDatabase.openDatabase(file.path, null,
            SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS, handler).use { db ->
            if (db.version != 22) throw IOException("Unsupported profile database version: ${db.version}")
            val resets = NativePortableProfileResets.read(db)
            if (!NativePortableDatabaseSnapshot.validateProfileTable(db)) return@use State(null, resets)
            val decisions = mutableMapOf<String, Decision>()
            val where = if (decisionsOnly) " WHERE status IN ('confirmed', 'rejected')" else ""
            db.rawQuery("""SELECT profile_key, value_json, status, created_at, updated_at, rejected_until
                FROM tb_reader_profile_items$where""", null).use { rows ->
                while (rows.moveToNext()) {
                    if ((0..2).any { rows.getType(it) != Cursor.FIELD_TYPE_STRING })
                        throw IOException("Invalid portable profile identity/value/status")
                    val status = rows.getString(2)
                    if (status !in setOf("candidate", "confirmed", "rejected"))
                        throw IOException("Invalid portable profile status")
                    val created = clock(rows, 3)
                    val updated = clock(rows, 4)
                    if (updated < created) throw IOException("Profile update precedes creation")
                    val until = if (rows.isNull(5)) null else clock(rows, 5)
                    // Expired rejections are valid; never compare to now or renew the 90-day window.
                    // Other statuses may carry a legacy expiry, retained opaquely if nonnegative/integral.
                    if (status == "rejected" && (until == null || until <= updated))
                        throw IOException("Invalid profile rejection expiry")
                    if (status != "candidate") {
                        val decision = Decision(rows.getString(0), rows.getString(1), status, created, updated, until)
                        if (decisions.put(decision.key, decision) != null)
                            throw IOException("Duplicate portable profile key")
                    }
                }
            }
            State(decisions, resets)
        }
    }

    private fun clock(rows: Cursor, index: Int): Long {
        if (rows.getType(index) != Cursor.FIELD_TYPE_INTEGER || rows.getLong(index) < 0)
            throw IOException("Invalid portable profile clock: ${rows.getColumnName(index)}")
        return rows.getLong(index)
    }
}
