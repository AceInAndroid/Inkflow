package com.aceinandroid.inkflow

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.DatabaseErrorHandler
import android.os.Build
import android.util.JsonReader
import android.util.JsonToken
import androidx.core.database.sqlite.transaction
import com.aceinandroid.inkflow.ai.NativeReaderPreferenceState
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.StringReader
import java.io.RandomAccessFile
import java.util.UUID

/**
 * A transport-only v22 projection. The caller closes BookStore; a SQLite write reservation excludes independent
 * writers during the copy. No SQL data/schema mutation or checkpoint is issued to the source.
 * Residual nonempty WAL/rollback journals are deliberately unsupported; copying only their main
 * database could lose commits.
 *
 * Portable decisions have no local witnesses and must not be decoded by ReaderProfileCodec.
 * Missing privacy tables are allowed for minimal v22 backups (the backup validator requires only
 * tb_books/tb_notes/tb_reading_time); present privacy tables must match the existing v22 layout.
 */
internal object NativePortableDatabaseSnapshot {
    fun <T> withSnapshot(source: File, cacheDir: File, use: (File) -> T): T {
        val database = source.canonicalFile
        requireClosedSource(database)
        if (!cacheDir.isDirectory && !cacheDir.mkdirs()) throw IOException("Cannot create snapshot cache")
        val stage = File(cacheDir, "portable-db-${UUID.randomUUID()}")
        if (!stage.mkdir()) throw IOException("Cannot create snapshot directory")
        var failure: Throwable? = null
        try {
            val copy = File(stage, "app_database.db")
            withLockedSource(database) { locked ->
                locked.inputStream().use { input -> copy.outputStream().use { input.copyTo(it) } }
            }
            sanitize(copy)
            // SQLite has closed before a transport can see this file. No companion is exported.
            for (suffix in listOf("-wal", "-shm", "-journal")) {
                val companion = File(copy.path + suffix)
                if (companion.exists() && (companion.length() != 0L || !companion.delete()))
                    throw IOException("Snapshot journal was not closed")
            }
            return use(copy)
        } catch (error: Throwable) {
            failure = error
            throw error
        } finally {
            if (!stage.deleteRecursively()) {
                val error = IOException("Cannot remove portable database snapshot")
                if (failure != null) failure.addSuppressed(error) else throw error
            }
        }
    }

    /** Reserve SQLite's single writer in rollback and WAL mode before copying any source page.
     * Android rejects BEGIN IMMEDIATE/EXCLUSIVE on a read-only handle, so the handle is writable
     * but the transaction contains no data/schema writes. Preserve the file's journal family and
     * disable locale metadata initialization; never let corruption handling delete the source.
     */
    internal fun <T> withLockedSource(source: File, use: (File) -> T): T {
        requireClosedSource(source)
        val wal = RandomAccessFile(source, "r").use { input ->
            input.length() >= 20 && run { input.seek(18); input.readUnsignedByte() == 2 }
        }
        val handler = DatabaseErrorHandler {
            throw SQLiteDatabaseCorruptException("Cannot snapshot corrupt source database")
        }
        val flags = SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS or
            if (wal) SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING else 0
        val database = if (Build.VERSION.SDK_INT >= 28) {
            SQLiteDatabase.openDatabase(source, SQLiteDatabase.OpenParams.Builder()
                .setOpenFlags(flags).setJournalMode(if (wal) "WAL" else "DELETE")
                .setErrorHandler(handler).build())
        } else SQLiteDatabase.openDatabase(source.path, null, flags, handler)
        return database.use { db ->
            // IMMEDIATE reserves the single writer even in WAL, unlike an exclusive read lock.
            db.transaction(exclusive = false) {
                requireClosedSource(source)
                use(source)
            }
        }
    }

    private fun requireClosedSource(source: File) {
        if (!source.isFile) throw IOException("Missing source database")
        for (suffix in listOf("-wal", "-journal")) {
            if (File(source.path + suffix).length() > 0L)
                throw IOException("Source database has a residual journal; close it before export")
        }
    }

    internal fun sanitize(file: File) {
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            if (db.version != 22) throw IOException("Unsupported portable database version: ${db.version}")
            for (table in listOf("tb_books", "tb_notes", "tb_reading_time")) {
                if (!hasTable(db, table)) throw IOException("Missing v22 table: $table")
            }
            val profile = validateProfileTable(db)
            val actions = validatePrivacyTable(db, "tb_agent_actions", actionColumns)
            val profileResets = NativePortableProfileResets.read(db)
            db.rawQuery("PRAGMA journal_mode=DELETE", null).use {
                if (!it.moveToFirst() || !it.getString(0).equals("delete", true))
                    throw IOException("Cannot close snapshot journal")
            }
            db.rawQuery("PRAGMA secure_delete=ON", null).use {
                if (!it.moveToFirst() || it.getInt(0) != 1) throw IOException("Cannot erase private snapshot data")
            }
            db.transaction {
                if (profile) sanitizeProfile(db)
                NativePortableProfileResets.apply(db, profileResets)
                if (actions) removeProfileActions(db)
            }
            // DELETE removes temporary journals; VACUUM removes deleted payloads and free pages.
            db.execSQL("VACUUM")
            db.rawQuery("PRAGMA integrity_check", null).use {
                if (!it.moveToFirst() || it.getString(0) != "ok" || it.moveToNext())
                    throw IOException("Portable database is corrupt")
            }
        }
    }

    /** Validate complete known rows before stripping candidates or applying legacy reset fences. */
    private fun sanitizeProfile(db: SQLiteDatabase) {
        val projection = mutableListOf<Pair<String, ContentValues?>>()
        db.rawQuery("SELECT * FROM tb_reader_profile_items", null).use { rows ->
            val keyIndex = rows.getColumnIndexOrThrow("profile_key")
            val valueIndex = rows.getColumnIndexOrThrow("value_json")
            val statusIndex = rows.getColumnIndexOrThrow("status")
            while (rows.moveToNext()) {
                if (rows.getType(keyIndex) != Cursor.FIELD_TYPE_STRING ||
                    rows.getType(valueIndex) != Cursor.FIELD_TYPE_STRING ||
                    rows.getString(statusIndex) !in setOf("candidate", "confirmed", "rejected"))
                    throw IOException("Incompatible profile decision")
                val key = rows.getString(keyIndex)
                val raw = rows.getString(valueIndex)
                val values = try {
                    val state = NativeReaderPreferenceState.parse(key, raw)
                    if (state != null) {
                        require(state.isSupported) { "Unknown preference state privacy layout" }
                        NativeReaderPreferenceState.validateProjection(rows, state)
                        NativeReaderPreferenceState.portable(state)?.let(NativeReaderPreferenceState::values)
                    } else if (rows.getString(statusIndex) == "candidate") null
                    else ContentValues().apply {
                        // Legacy values remain opaque; only their existing local witness projection is erased.
                        put("evidence_count", 0)
                        put("evidence_sessions_json", "[]")
                        put("confidence", if (rows.getString(statusIndex) == "confirmed") 1.0 else 0.0)
                    }
                } catch (error: Exception) {
                    throw IOException("Incompatible preference state; portable export refused", error)
                }
                projection += key to values
            }
        }
        // Never delete by status: a registered reset deliberately projects as an inert candidate.
        for ((key, values) in projection) {
            val where = "profile_key COLLATE BINARY = ?"
            val count = if (values == null) db.delete("tb_reader_profile_items", where, arrayOf(key))
                else db.updateWithOnConflict("tb_reader_profile_items", values, where, arrayOf(key),
                    SQLiteDatabase.CONFLICT_ABORT)
            if (count != 1) throw IOException("Cannot project portable preference row")
        }
    }

    internal fun validateProfileTable(db: SQLiteDatabase): Boolean =
        validatePrivacyTable(db, "tb_reader_profile_items", profileColumns)

    internal fun validateProfileResetTable(db: SQLiteDatabase): Boolean =
        validatePrivacyTable(db, "tb_reading_sync_tombstones", mapOf(
            "entity_type" to Column("TEXT", true, 1), "entity_id" to Column("TEXT", true, 2),
            "book_id" to Column("INTEGER"), "device_id" to Column("TEXT", true, 3),
            "deleted_at" to Column("INTEGER"),
        ))

    private fun hasTable(db: SQLiteDatabase, name: String): Boolean =
        db.rawQuery("SELECT type FROM sqlite_master WHERE name = ? COLLATE NOCASE", arrayOf(name)).use {
            if (!it.moveToFirst()) false
            else if (it.getString(0) == "table") true
            else throw IOException("Incompatible v22 table: $name")
        }

    private data class Column(val type: String, val required: Boolean = true, val primaryKey: Int = 0)

    private val profileColumns = mapOf(
        "profile_key" to Column("TEXT", false, 1), "value_json" to Column("TEXT"),
        "status" to Column("TEXT"), "confidence" to Column("REAL"),
        "evidence_count" to Column("INTEGER"), "evidence_sessions_json" to Column("TEXT"),
        "rejected_until" to Column("INTEGER", false), "created_at" to Column("INTEGER"),
        "updated_at" to Column("INTEGER"),
    )
    private val actionColumns = mapOf(
        "id" to Column("TEXT", false, 1), "action_type" to Column("TEXT"),
        "target_id" to Column("TEXT"), "book_id" to Column("INTEGER", false),
        "before_snapshot" to Column("TEXT", false), "after_snapshot" to Column("TEXT", false),
        "after_hash" to Column("TEXT"), "status" to Column("TEXT"),
        "session_id" to Column("TEXT"), "created_at" to Column("INTEGER"),
        "expires_at" to Column("INTEGER"), "undone_at" to Column("INTEGER", false),
    )

    private fun validatePrivacyTable(db: SQLiteDatabase, table: String,
                                     expected: Map<String, Column>): Boolean {
        if (!hasTable(db, table)) return false
        val actual = mutableMapOf<String, Column>()
        db.rawQuery("PRAGMA table_info($table)", null).use { rows ->
            while (rows.moveToNext()) actual[rows.getString(1)] =
                Column(rows.getString(2).uppercase(), rows.getInt(3) != 0, rows.getInt(5))
        }
        db.rawQuery("SELECT * FROM $table LIMIT 0", null).use {
            if (it.columnNames.toSet() != expected.keys)
                throw IOException("Incompatible v22 privacy columns: $table")
        }
        if (actual != expected) throw IOException("Incompatible v22 privacy layout: $table")
        db.rawQuery("SELECT 1 FROM sqlite_master WHERE type = 'trigger' AND tbl_name = ? COLLATE NOCASE",
            arrayOf(table)).use {
            if (it.moveToFirst()) throw IOException("Unsupported privacy table trigger")
        }
        return true
    }

    private fun removeProfileActions(db: SQLiteDatabase) {
        val remove = mutableListOf<String>()
        db.rawQuery("SELECT id, action_type, before_snapshot, after_snapshot FROM tb_agent_actions", null).use { rows ->
            while (rows.moveToNext()) {
                if (rows.isNull(0)) throw IOException("Action journal has no identity")
                if (rows.getString(1) == "profile") {
                    remove += rows.getString(0)
                } else {
                    // Check both sides: a restore-default action can have only a before snapshot.
                    val before = containsProfile(rows.getString(2))
                    val after = containsProfile(rows.getString(3))
                    if (before || after) remove += rows.getString(0)
                }
            }
        }
        // Delete the entire record, including originating session and immutable undo hashes.
        remove.forEach { db.delete("tb_agent_actions", "id = ?", arrayOf(it)) }
    }

    private fun containsProfile(raw: String?): Boolean {
        if (raw == null || raw.trim() == "null") return false
        try {
            if (raw.length > 4 * 1024 * 1024) throw IOException("Snapshot exceeds privacy inspection limit")
            JsonReader(StringReader(raw)).use { reader ->
                validateJson(reader, 0)
                if (reader.peek() != JsonToken.END_DOCUMENT) throw IOException("Trailing snapshot data")
            }
            return containsProfile(JSONObject(raw))
        } catch (error: Exception) {
            throw IOException("Incompatible action snapshot; portable export refused", error)
        }
    }

    private fun containsProfile(value: Any?): Boolean = when (value) {
        is JSONObject -> {
            // Unknown native versions/scope layouts cannot be assumed to describe unrelated data.
            if (value.has("nativeReadingVersion") || value.has("scopes")) validateScopes(value)
            value.keys().asSequence().any { it.equals("profile_key", true) } ||
                (value.opt("table") as? String)?.equals("tb_reader_profile_items", true) == true ||
                value.keys().asSequence().any { containsProfile(value.get(it)) }
        }
        is JSONArray -> (0 until value.length()).any { containsProfile(value.get(it)) }
        else -> false
    }

    private fun validateScopes(snapshot: JSONObject) {
        if (snapshot.opt("nativeReadingVersion") != 1) throw IOException("Unsupported native snapshot version")
        val scopes = snapshot.getJSONArray("scopes")
        for (i in 0 until scopes.length()) {
            val scope = scopes.getJSONObject(i)
            if (scope.keys().asSequence().any { it !in setOf("table", "key", "value", "rows", "restore") } ||
                listOf("table", "key", "value").any { scope.opt(it) !is String } ||
                !scope.getString("table").matches(Regex("[A-Za-z_][A-Za-z0-9_]*")) ||
                !scope.getString("key").matches(Regex("[A-Za-z_][A-Za-z0-9_]*")) ||
                (scope.has("restore") && scope.get("restore") !is Boolean))
                throw IOException("Incompatible native snapshot scope")
            val rows = scope.getJSONArray("rows")
            for (j in 0 until rows.length()) rows.getJSONObject(j)
        }
    }

    // Android's JSONObject accepts duplicate names/trailing input. Reject those ambiguous snapshots
    // before structural inspection, without interpreting opaque value_json or rewriting kept actions.
    private fun validateJson(reader: JsonReader, depth: Int) {
        if (depth > 64) throw IOException("Action snapshot nesting exceeds privacy inspection limit")
        when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> {
                reader.beginObject()
                val names = mutableSetOf<String>()
                while (reader.hasNext()) {
                    if (!names.add(reader.nextName())) throw IOException("Duplicate snapshot field")
                    validateJson(reader, depth + 1)
                }
                reader.endObject()
            }
            JsonToken.BEGIN_ARRAY -> {
                reader.beginArray()
                while (reader.hasNext()) validateJson(reader, depth + 1)
                reader.endArray()
            }
            JsonToken.STRING, JsonToken.NUMBER -> reader.nextString()
            JsonToken.BOOLEAN -> reader.nextBoolean()
            JsonToken.NULL -> reader.nextNull()
            else -> throw IOException("Invalid action snapshot")
        }
    }
}
