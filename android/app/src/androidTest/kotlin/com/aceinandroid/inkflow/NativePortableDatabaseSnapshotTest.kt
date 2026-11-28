package com.aceinandroid.inkflow

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class NativePortableDatabaseSnapshotTest {
    @Test fun exportsOnlyDecisionsPreservingOpaqueValuesUnknownKeysExpiryAndTimestamps() = withSandbox { root ->
        val source = fixture(root)
        val opaque = """ { "future.value" : [1, {"unknown":true}], "text":"keep spacing" } """
        val secrets = listOf("PRIVATE_CANDIDATE_827", "PRIVATE_CONFIRMED_SESSION_827",
            "PRIVATE_REJECTED_SESSION_827", "PRIVATE_FREE_PAGE_827")
        edit(source) { db ->
            profile(db, "explanationDepth", "candidate", secrets[0].repeat(2000), "candidate-session")
            profile(db, "future.candidate", "candidate", secrets[0], "future-candidate-session")
            profile(db, "future.confirmed", "confirmed", opaque, secrets[1], 777)
            profile(db, "future.rejected", "rejected", opaque, secrets[2], 888)
            profile(db, "deleted", "candidate", secrets[3].repeat(2000), "deleted-session")
            assertEquals("0", scalar(db, "PRAGMA secure_delete=OFF"))
            db.delete("tb_reader_profile_items", "profile_key = 'deleted'", null)
            artifact(db)
        }
        val original = source.readBytes()
        val localRows = read(source) { rows(it, "tb_reader_profile_items") }
        val artifacts = read(source) { rows(it, "tb_reading_artifacts") }
        assertTrue(secrets.all { original.toString(Charsets.ISO_8859_1).contains(it) })
        var exported: File? = null
        val result = NativePortableDatabaseSnapshot.withSnapshot(source, cache(root)) { copy ->
            exported = copy
            assertFalse(copy.canonicalPath == source.canonicalPath)
            assertArrayEquals(original, source.readBytes())
            assertEquals(listOf(copy.name), copy.parentFile!!.list()!!.toList())
            read(copy) { db ->
                assertEquals(22, db.version)
                assertEquals("delete", scalar(db, "PRAGMA journal_mode"))
                assertEquals("0", scalar(db, "PRAGMA freelist_count"))
                val decisions = rows(db, "tb_reader_profile_items")
                assertEquals(2, decisions.size)
                for (decision in decisions) {
                    assertEquals(opaque, decision.getString("value_json"))
                    assertEquals("[]", decision.getString("evidence_sessions_json"))
                    assertEquals(0, decision.getInt("evidence_count"))
                    assertEquals(123L, decision.getLong("created_at"))
                    assertEquals(456L, decision.getLong("updated_at"))
                    val confirmed = decision.getString("status") == "confirmed"
                    assertEquals(if (confirmed) "future.confirmed" else "future.rejected",
                        decision.getString("profile_key"))
                    assertEquals(if (confirmed) 1.0 else 0.0, decision.getDouble("confidence"), 0.0)
                    assertEquals(if (confirmed) 777L else 888L, decision.getLong("rejected_until"))
                }
                assertEquals(artifacts.map { it.toString() }, rows(db, "tb_reading_artifacts").map { it.toString() })
            }
            val bytes = copy.readBytes().toString(Charsets.ISO_8859_1)
            secrets.forEach { assertFalse("Private bytes remain: $it", bytes.contains(it)) }
            "transport-result"
        }
        assertEquals("transport-result", result)
        assertFalse(exported!!.exists())
        assertCacheEmpty(root)
        assertArrayEquals(original, source.readBytes())
        assertEquals(localRows.map { it.toString() }, read(source) { rows(it, "tb_reader_profile_items") }.map { it.toString() })
    }

    @Test fun removesWholeProfileActionsOnBothSnapshotSidesAndAllStatusesWithoutRewritingOtherActions() = withSandbox { root ->
        val source = fixture(root)
        val privateIds = mutableListOf<String>()
        edit(source) { db ->
            for (status in listOf("applied", "undone", "conflict")) {
                val id = "PRIVATE_LEGACY_$status"
                privateIds += id
                action(db, id, type = "profile", status = status, before = "broken legacy snapshot",
                    after = "{future format}", session = "${id}_SESSION")
            }
            val direct = JSONObject().put("profile_key", "future.preference")
                .put("evidence_sessions_json", "[\"PRIVATE_DIRECT_SESSION\"]").toString()
            val scoped = scopes("tb_reader_profile_items", "profile_key", "future.preference", direct)
            val mixed = JSONObject(scoped).apply {
                getJSONArray("scopes").put(JSONObject(scopes("tb_reading_goals", "id", "goal"))
                    .getJSONArray("scopes").getJSONObject(0))
            }.toString()
            for ((id, before, after) in listOf(
                Triple("PRIVATE_DIRECT_BEFORE", direct, null),
                Triple("PRIVATE_DIRECT_AFTER", null, direct),
                Triple("PRIVATE_NATIVE_BEFORE", scoped, scopes("tb_reading_goals", "id", "goal")),
                Triple("PRIVATE_NATIVE_AFTER", "{}", mixed),
                Triple("PRIVATE_NATIVE_EMPTY_ROWS", null,
                    scopes("tb_reader_profile_items", "profile_key", "future.empty")),
                Triple("PRIVATE_NATIVE_UPPERCASE", null,
                    scopes("TB_READER_PROFILE_ITEMS", "profile_key", "future.uppercase")),
                Triple("PRIVATE_NESTED_ROW", null, JSONObject().put("previous", JSONObject(direct)).toString()),
            )) {
                privateIds += id
                action(db, id, before = before, after = after, session = "${id}_SESSION")
            }
            action(db, "keep-legacy", before = null, after = """ { "future_field": 17, "id":"goal" } """,
                session = "public-goal-session")
            action(db, "keep-native", type = "artifact", status = "conflict",
                before = JSONObject(scopes("tb_reading_artifacts", "id", "future-artifact")).apply {
                    getJSONArray("scopes").getJSONObject(0).put("restore", false)
                }.toString(),
                after = JSONObject(scopes("tb_reading_artifacts", "id", "future-artifact"))
                    .put("future_metadata", JSONObject().put("text", "profile_key tb_reader_profile_items"))
                    .toString(), session = "public-artifact-session")
            action(db, "keep-null", status = "undone", before = "null", after = null)
            artifact(db)
        }
        val original = source.readBytes()
        val kept = read(source) { rows(it, "tb_agent_actions").filter { row -> row.getString("id").startsWith("keep-") } }
        val artifacts = read(source) { rows(it, "tb_reading_artifacts") }
        NativePortableDatabaseSnapshot.withSnapshot(source, cache(root)) { copy ->
            read(copy) { db ->
                // Includes before/after text, hash, timestamps and session_id unchanged for retained actions.
                assertEquals(kept.map { it.toString() }, rows(db, "tb_agent_actions").map { it.toString() })
                assertEquals(artifacts.map { it.toString() }, rows(db, "tb_reading_artifacts").map { it.toString() })
            }
            val bytes = copy.readBytes().toString(Charsets.ISO_8859_1)
            (privateIds + "PRIVATE_DIRECT_SESSION").forEach {
                assertFalse("Private journal bytes remain: $it", bytes.contains(it))
            }
        }
        assertArrayEquals(original, source.readBytes())
        assertCacheEmpty(root)
    }

    @Test fun sourceReservationBlocksIndependentWriterAndCopiesOneAtomicState() = withSandbox { root ->
        for (wal in listOf(false, true)) {
            val modeRoot = File(root, if (wal) "wal" else "rollback").apply { mkdirs() }
            val source = fixture(modeRoot)
            edit(source) { db ->
                if (wal) assertTrue(db.enableWriteAheadLogging())
                db.execSQL("CREATE TABLE consistency_left (value TEXT)")
                db.execSQL("CREATE TABLE consistency_right (value TEXT)")
                db.execSQL("INSERT INTO consistency_left VALUES ('before')")
                db.execSQL("INSERT INTO consistency_right VALUES ('before')")
            }
            val original = source.readBytes()
            val writer = SQLiteDatabase.openDatabase(source.path, null, SQLiteDatabase.OPEN_READWRITE or
                if (wal) SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING else 0)
            val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
            val attempting = java.util.concurrent.CountDownLatch(1)
            val committed = java.util.concurrent.CountDownLatch(1)
            var task: java.util.concurrent.Future<*>? = null
            val copy = File(modeRoot, "consistent-copy.db")
            try {
                NativePortableDatabaseSnapshot.withLockedSource(source) { locked ->
                    task = executor.submit {
                        attempting.countDown()
                        writer.beginTransaction()
                        try {
                            writer.execSQL("UPDATE consistency_left SET value = 'after'")
                            writer.execSQL("UPDATE consistency_right SET value = 'after'")
                            writer.setTransactionSuccessful()
                        } finally { writer.endTransaction() }
                        committed.countDown()
                    }
                    assertTrue("Independent writer started", attempting.await(5, java.util.concurrent.TimeUnit.SECONDS))
                    assertFalse("Independent writer must not commit during raw copy",
                        committed.await(250, java.util.concurrent.TimeUnit.MILLISECONDS))
                    locked.copyTo(copy)
                    assertArrayEquals("Reservation must not change source pages", original, source.readBytes())
                }
                task!!.get(10, java.util.concurrent.TimeUnit.SECONDS)
                assertEquals(0L, committed.count)
                for (table in listOf("consistency_left", "consistency_right")) {
                    read(copy) { db -> db.rawQuery("SELECT value FROM $table", null).use { rows ->
                        assertTrue(rows.moveToFirst()); assertEquals("before", rows.getString(0))
                    } }
                    writer.rawQuery("SELECT value FROM $table", null).use { rows ->
                        assertTrue(rows.moveToFirst()); assertEquals("after", rows.getString(0))
                    }
                }
            } finally {
                // withLockedSource releases its transaction even if a copy/assertion fails.
                try { task?.get(10, java.util.concurrent.TimeUnit.SECONDS) }
                finally { executor.shutdownNow(); writer.close() }
            }
        }
    }

    @Test fun sourceReservationReleasesAfterCopyFailureWithoutChangingSourceBytes() = withSandbox { root ->
        val source = fixture(root)
        val original = source.readBytes()
        val expected = IOException("copy interrupted")
        assertSame(expected, assertThrows(IOException::class.java) {
            NativePortableDatabaseSnapshot.withLockedSource(source) { throw expected }
        })
        assertArrayEquals(original, source.readBytes())
        edit(source) { db -> db.execSQL("CREATE TABLE lock_released (value INTEGER)") }
    }

    @Test fun persistedWalModeWithoutFramesCopiesWithoutChangingSourceBytes() = withSandbox { root ->
        val source = fixture(root)
        edit(source) { db ->
            assertTrue(db.enableWriteAheadLogging())
            db.execSQL("CREATE TABLE wal_mode_marker (value INTEGER)")
        }
        assertFalse(File(source.path + "-wal").exists())
        val original = source.readBytes()
        NativePortableDatabaseSnapshot.withSnapshot(source, cache(root)) { copy ->
            read(copy) { db -> db.rawQuery("SELECT COUNT(*) FROM wal_mode_marker", null).use { rows ->
                assertTrue(rows.moveToFirst()); assertEquals(0, rows.getInt(0))
            } }
        }
        assertArrayEquals(original, source.readBytes())
        assertCacheEmpty(root)
    }

    @Test fun exportDoesNotInitializeMissingSourceLocaleMetadata() = withSandbox { root ->
        val source = fixture(root)
        edit(source) { it.execSQL("DROP TABLE android_metadata") }
        val original = source.readBytes()
        NativePortableDatabaseSnapshot.withSnapshot(source, cache(root)) { copy ->
            assertTrue(copy.isFile)
        }
        assertArrayEquals(original, source.readBytes())
        assertCacheEmpty(root)
    }

    @Test fun callbackGetsAClosedDatabaseAndItsOwnExceptionSurvivesCleanup() = withSandbox { root ->
        val source = fixture(root)
        val original = source.readBytes()
        val expected = IllegalStateException("transport failed")
        var exported: File? = null
        val actual = assertThrows(IllegalStateException::class.java) {
            NativePortableDatabaseSnapshot.withSnapshot(source, cache(root)) { copy ->
                exported = copy
                // The callback can independently take an exclusive write transaction on its copy.
                edit(copy) { db -> db.execSQL("BEGIN EXCLUSIVE"); db.execSQL("ROLLBACK") }
                File(copy.parentFile, "callback-partial-output").writeText("partial")
                throw expected
            }
        }
        assertSame(expected, actual)
        assertFalse(exported!!.parentFile!!.exists())
        assertArrayEquals(original, source.readBytes())
        assertCacheEmpty(root)
    }

    @Test fun rejectsUnsupportedVersionsBeforeCallingTransportAndCleansFailedCopy() = withSandbox { root ->
        for (version in listOf(0, 21, 23)) {
            val source = fixture(File(root, "v$version"))
            edit(source) { it.version = version }
            refuses(source, root)
        }
    }

    @Test fun rejectsChangedPrivacyColumnsViewsAndTriggers() = withSandbox { root ->
        val changes: List<(SQLiteDatabase) -> Unit> = listOf(
            { it.execSQL("ALTER TABLE tb_reader_profile_items ADD COLUMN future_evidence TEXT") },
            { replaceTable(it, "tb_reader_profile_items", schema("tb_reader_profile_items").replace("profile_key", "key")) },
            { replaceTable(it, "tb_reader_profile_items", schema("tb_reader_profile_items").replace("confidence REAL", "confidence TEXT")) },
            { replaceTable(it, "tb_reader_profile_items", schema("tb_reader_profile_items").replace("evidence_sessions_json TEXT NOT NULL DEFAULT '[]',", "")) },
            { it.execSQL("ALTER TABLE tb_agent_actions ADD COLUMN private_snapshot TEXT") },
            { replaceTable(it, "tb_agent_actions", schema("tb_agent_actions").replace("before_snapshot TEXT,", "")) },
            { it.execSQL("DROP TABLE tb_reader_profile_items"); it.execSQL("CREATE VIEW tb_reader_profile_items AS SELECT 1 AS profile_key") },
            { it.execSQL("CREATE TRIGGER unexpected_profile_delete AFTER DELETE ON tb_reader_profile_items BEGIN UPDATE tb_books SET title = 'unexpected'; END") },
            { it.execSQL("CREATE TRIGGER unexpected_action_delete AFTER DELETE ON tb_agent_actions BEGIN UPDATE tb_books SET title = 'unexpected'; END") },
        )
        changes.forEachIndexed { index, change ->
            val source = fixture(File(root, "layout$index"))
            edit(source, change)
            refuses(source, root)
        }
    }

    @Test fun rejectsUnknownProfileStatusesRatherThanGuessingPortableDecisions() = withSandbox { root ->
        val source = fixture(root)
        edit(source) {
            it.execSQL("PRAGMA ignore_check_constraints=ON")
            profile(it, "future.status", "futureDecision", "{}", "PRIVATE_UNKNOWN_STATUS")
        }
        refuses(source, root)
    }

    @Test fun rejectsProfileActionWithoutAnIdentityRatherThanLeavingItsSessionBehind() = withSandbox { root ->
        val source = fixture(root)
        edit(source) {
            action(it, "temporary-id", type = "profile", session = "PRIVATE_NULL_ACTION_SESSION")
            // SQLite's existing TEXT PRIMARY KEY permits NULL; deletion by id would miss this row.
            it.execSQL("UPDATE tb_agent_actions SET id = NULL")
        }
        refuses(source, root)
    }

    @Test fun rejectsAmbiguousOrFutureActionSnapshotsOnEitherSide() = withSandbox { root ->
        val invalid = listOf(
            "{", "", "[]", "{\"id\":1} trailing", "{\"id\":1,\"id\":2}",
            "{\"profile_key\":\"private\",\"profile_\\u006bey\":\"hidden\"}",
            "{\"nativeReadingVersion\":2,\"scopes\":[]}",
            "{\"nativeReadingVersion\":1,\"scopes\":{}}", "{\"scopes\":[]}",
            "{\"nativeReadingVersion\":1,\"scopes\":[{\"table\":\"main.tb_reader_profile_items\",\"key\":\"profile_key\",\"value\":\"x\",\"rows\":[]}]}",
            "{\"nativeReadingVersion\":1,\"scopes\":[{\"table\":7}]}",
            "{\"nativeReadingVersion\":1,\"scopes\":[{\"table\":\"tb_reading_goals\",\"key\":\"id\",\"value\":\"x\",\"rows\":[5]}]}",
            "{\"nativeReadingVersion\":1,\"scopes\":[{\"table\":\"tb_reading_goals\",\"key\":\"id\",\"value\":\"x\",\"rows\":[],\"future_scope\":true}]}",
        )
        invalid.forEachIndexed { index, snapshot ->
            for (before in listOf(true, false)) {
                val source = fixture(File(root, "snapshot$index-$before"))
                edit(source) { action(it, "ambiguous", before = if (before) snapshot else "{}",
                    after = if (before) "{}" else snapshot) }
                refuses(source, root)
            }
        }
    }

    @Test fun permitsMissingPrivacyTablesInMinimalV22FixturesWithoutCreatingThem() = withSandbox { root ->
        for ((index, privacy) in listOf(emptySet(), setOf("tb_reader_profile_items"), setOf("tb_agent_actions")).withIndex()) {
            val source = fixture(File(root, "minimal$index"), minimal = true)
            edit(source) { db ->
                privacy.forEach { db.execSQL(schema(it)) }
                if ("tb_reader_profile_items" in privacy) {
                    profile(db, "future.minimal", "confirmed", "{\"opaque\":true}", "PRIVATE_MINIMAL_SESSION")
                    profile(db, "future.candidate", "candidate", "{}", "PRIVATE_MINIMAL_CANDIDATE")
                }
                if ("tb_agent_actions" in privacy)
                    action(db, "private-profile", type = "profile", session = "PRIVATE_MINIMAL_ACTION_SESSION")
            }
            val original = source.readBytes()
            NativePortableDatabaseSnapshot.withSnapshot(source, cache(root)) { copy ->
                read(copy) { db ->
                    val names = db.rawQuery("SELECT name FROM sqlite_master WHERE name LIKE 'tb_%'", null).use { cursor ->
                        buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
                    }
                    assertEquals(setOf("tb_books", "tb_notes", "tb_reading_time") + privacy, names)
                    if ("tb_reader_profile_items" in privacy) {
                        assertEquals("1", scalar(db, "SELECT COUNT(*) FROM tb_reader_profile_items"))
                        assertEquals("0", scalar(db, "SELECT evidence_count FROM tb_reader_profile_items"))
                    }
                    if ("tb_agent_actions" in privacy)
                        assertEquals("0", scalar(db, "SELECT COUNT(*) FROM tb_agent_actions"))
                }
                assertFalse(copy.readBytes().toString(Charsets.ISO_8859_1).contains("PRIVATE_MINIMAL_"))
            }
            assertArrayEquals(original, source.readBytes())
            assertCacheEmpty(root)
        }
    }

    @Test fun rejectsVersion22WithoutTheExistingBackupCoreTables() = withSandbox { root ->
        val source = fixture(root)
        edit(source) { it.execSQL("DROP TABLE tb_books") }
        refuses(source, root)
    }

    @Test fun refusesClosedSourceWithCommittedResidualWalWithoutTouchingAnySourceFile() = withSandbox { root ->
        val source = fixture(root)
        lateinit var main: ByteArray
        lateinit var wal: ByteArray
        lateinit var shm: ByteArray
        edit(source) { db ->
            assertTrue(db.enableWriteAheadLogging())
            assertEquals("0", scalar(db, "PRAGMA wal_autocheckpoint=0"))
            profile(db, "wal-only", "candidate", "PRIVATE_WAL_COMMIT", "PRIVATE_WAL_SESSION")
            main = source.readBytes()
            wal = File(source.path + "-wal").readBytes()
            shm = File(source.path + "-shm").readBytes()
            assertTrue(wal.isNotEmpty())
        }
        // Simulate process exit leaving committed WAL frames, with no open connection at helper entry.
        source.writeBytes(main)
        File(source.path + "-wal").writeBytes(wal)
        File(source.path + "-shm").writeBytes(shm)
        refuses(source, root)
    }

    @Test fun rejectsNonemptyRollbackJournalButAllowsEmptySourceCompanions() = withSandbox { root ->
        val source = fixture(root)
        val journal = File(source.path + "-journal").apply { writeText("PRIVATE_ROLLBACK_JOURNAL") }
        refuses(source, root)
        journal.writeBytes(byteArrayOf())
        val wal = File(source.path + "-wal").apply { writeBytes(byteArrayOf()) }
        val original = source.readBytes()
        NativePortableDatabaseSnapshot.withSnapshot(source, cache(root)) { assertTrue(it.isFile) }
        assertTrue(journal.exists())
        assertTrue(wal.exists())
        assertEquals(0L, journal.length())
        assertEquals(0L, wal.length())
        assertArrayEquals(original, source.readBytes())
        assertCacheEmpty(root)
    }

    @Test fun corruptDatabaseNeverReachesCallbackAndLeavesNoFailedCopy() = withSandbox { root ->
        val source = File(File(root, "source").apply { mkdirs() }, "app_database.db")
            .apply { writeText("not a database") }
        val original = source.readBytes()
        var called = false
        assertThrows(Exception::class.java) {
            NativePortableDatabaseSnapshot.withSnapshot(source, cache(root)) { called = true }
        }
        assertFalse(called)
        assertArrayEquals(original, source.readBytes())
        assertCacheEmpty(root)
    }

    private fun fixture(root: File, minimal: Boolean = false): File {
        val file = File(File(root, "source").apply { mkdirs() }, "app_database.db")
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            val schema = InstrumentationRegistry.getInstrumentation().targetContext.assets
                .open("schema_v22.json").bufferedReader().use { JSONArray(it.readText()) }
            for (i in 0 until schema.length()) {
                val statement = schema.getString(i)
                if (!minimal || listOf("tb_books", "tb_notes", "tb_reading_time")
                    .any { statement.startsWith("CREATE TABLE $it (") }) db.execSQL(statement)
            }
            db.version = 22
        }
        return file
    }

    private fun profile(db: SQLiteDatabase, key: String, status: String, value: String,
                        session: String, rejectedUntil: Long? = null) {
        db.insertOrThrow("tb_reader_profile_items", null, ContentValues().apply {
            put("profile_key", key); put("value_json", value); put("status", status)
            put("confidence", 0.6); put("evidence_count", 3)
            put("evidence_sessions_json", JSONArray().put(session).put("second").put("third").toString())
            if (rejectedUntil != null) put("rejected_until", rejectedUntil)
            put("created_at", 123L); put("updated_at", 456L)
        })
    }

    private fun action(db: SQLiteDatabase, id: String, type: String = "goal", status: String = "applied",
                       before: String? = null, after: String? = null, session: String = "public-session") {
        db.insertOrThrow("tb_agent_actions", null, ContentValues().apply {
            put("id", id); put("action_type", type); put("target_id", "future.target"); put("book_id", 1L)
            put("before_snapshot", before); put("after_snapshot", after); put("after_hash", "untouched-hash-$id")
            put("status", status); put("session_id", session); put("created_at", 12L)
            put("expires_at", 34L); put("undone_at", 56L)
        })
    }

    private fun artifact(db: SQLiteDatabase) {
        db.insertOrThrow("tb_reading_artifacts", null, ContentValues().apply {
            put("id", "future-artifact"); put("book_id", 1L); put("module_id", "future.module")
            put("artifact_kind", "future.kind"); put("schema_version", 999)
            put("payload_json", """{"unknown":"preserve opaque artifact"}""")
            put("epistemic_status", "userReflection"); put("ingested_at", 1L)
            put("created_at", 2L); put("updated_at", 3L)
        })
    }

    private fun scopes(table: String, key: String, value: String, row: String? = null): String =
        JSONObject().put("nativeReadingVersion", 1).put("scopes", JSONArray().put(JSONObject()
            .put("table", table).put("key", key).put("value", value)
            .put("rows", JSONArray().apply { if (row != null) put(JSONObject(row)) }))).toString()

    private fun schema(table: String): String {
        val statements = InstrumentationRegistry.getInstrumentation().targetContext.assets
            .open("schema_v22.json").bufferedReader().use { JSONArray(it.readText()) }
        return (0 until statements.length()).map { statements.getString(it) }
            .single { it.startsWith("CREATE TABLE $table (") }
    }

    private fun replaceTable(db: SQLiteDatabase, table: String, sql: String) {
        db.execSQL("DROP TABLE $table")
        db.execSQL(sql)
    }

    private fun rows(db: SQLiteDatabase, table: String): List<JSONObject> =
        db.rawQuery("SELECT * FROM $table ORDER BY 1", null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(JSONObject().apply {
                    for (i in 0 until cursor.columnCount) put(cursor.getColumnName(i), when (cursor.getType(i)) {
                        android.database.Cursor.FIELD_TYPE_NULL -> JSONObject.NULL
                        android.database.Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(i)
                        android.database.Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(i)
                        else -> cursor.getString(i)
                    })
                })
            }
        }

    private fun scalar(db: SQLiteDatabase, sql: String): String = db.rawQuery(sql, null).use {
        assertTrue(it.moveToFirst())
        it.getString(0)
    }

    private fun edit(file: File, block: (SQLiteDatabase) -> Unit) {
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use(block)
    }

    private fun <T> read(file: File, block: (SQLiteDatabase) -> T): T =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use(block)

    private fun refuses(source: File, root: File) {
        val before = source.parentFile!!.listFiles()!!.associate { it.name to it.readBytes() }
        var called = false
        assertThrows(IOException::class.java) {
            NativePortableDatabaseSnapshot.withSnapshot(source, cache(root)) { called = true }
        }
        assertFalse(called)
        val after = source.parentFile!!.listFiles()!!.associate { it.name to it.readBytes() }
        assertEquals(before.keys, after.keys)
        before.forEach { (name, bytes) -> assertArrayEquals("Source changed: $name", bytes, after.getValue(name)) }
        assertCacheEmpty(root)
    }

    private fun cache(root: File) = File(root, "snapshot-cache").apply { mkdirs() }

    private fun assertCacheEmpty(root: File) { assertEquals(emptyList<String>(), cache(root).list()!!.toList()) }

    private fun withSandbox(test: (File) -> Unit) {
        val root = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
            "portable-snapshot-test-${UUID.randomUUID()}").apply { mkdirs() }
        try { test(root) } finally { root.deleteRecursively() }
    }
}
