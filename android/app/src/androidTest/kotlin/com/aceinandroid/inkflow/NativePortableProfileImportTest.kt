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
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class NativePortableProfileImportTest {
    @Test fun mergesEveryDecisionPairByClockThenRejectionThenLocalAndIsIdempotent() = withSandbox { root ->
        val local = fixture(root, "local")
        val incoming = fixture(root, "incoming")
        // Winners for incoming older, same time, newer. Same-status ties keep the local payload.
        val cases = listOf(
            Triple("confirmed", "confirmed", listOf("local", "local", "incoming")),
            Triple("confirmed", "rejected", listOf("local", "incoming", "incoming")),
            Triple("rejected", "confirmed", listOf("local", "local", "incoming")),
            Triple("rejected", "rejected", listOf("local", "local", "incoming")),
        )
        val expected = mutableMapOf<String, String>()
        cases.forEachIndexed { pair, (localStatus, remoteStatus, winners) ->
            listOf(100L, 200L, 300L).forEachIndexed { clock, remoteTime ->
                val key = "future.$pair.$clock"
                edit(local) { profile(it, key, localStatus, " local opaque $key ", 11, 200, 500) }
                edit(incoming) { profile(it, key, remoteStatus, " incoming opaque $key ", 12, remoteTime, 600) }
                expected[key] = decision(if (winners[clock] == "local") local else incoming, key)
            }
        }
        val original = sourceFiles(local)
        NativePortableProfileImport.prepare(incoming, local)
        expected.forEach { (key, row) -> assertEquals(key, row, decision(incoming, key)) }
        assertEvidenceFree(incoming)
        assertSourceUnchanged(local, original)
        val once = decisions(incoming)
        NativePortableProfileImport.prepare(incoming, local)
        assertEquals(once, decisions(incoming))
        assertSourceUnchanged(local, original)
    }

    @Test fun absenceAndCandidatesNeverEraseDecisionsAndLocalCandidatesNeverOverrideIncoming() = withSandbox { root ->
        val local = fixture(root, "local")
        val incoming = fixture(root, "incoming")
        val expected = mutableMapOf<String, String>()
        for (status in listOf("confirmed", "rejected")) {
            for (remote in listOf("absent", "candidate")) {
                val key = "$status.$remote"
                edit(local) { profile(it, key, status, "keep local", 0, 10, 11) }
                if (remote == "candidate") edit(incoming) { profile(it, key, remote, "PRIVATE_CANDIDATE", 0, 999) }
                expected[key] = decision(local, key)
            }
            for (old in listOf("absent", "candidate")) {
                val key = "$old.$status"
                if (old == "candidate") edit(local) { profile(it, key, old, "local candidate", 0, 999) }
                edit(incoming) { profile(it, key, status, "keep incoming", 0, 10, 11) }
                expected[key] = decision(incoming, key)
            }
        }
        edit(local) {
            profile(it, "only.local.candidate", "candidate", "local only", 0, 999)
            profile(it, "both.candidate", "candidate", "local candidate", 0, 999)
        }
        edit(incoming) {
            profile(it, "only.incoming.candidate", "candidate", "PRIVATE_CANDIDATE", 0, 999)
            profile(it, "both.candidate", "candidate", "PRIVATE_CANDIDATE", 0, 1000)
        }
        val original = sourceFiles(local)
        NativePortableProfileImport.prepare(incoming, local)
        assertEquals(expected, decisions(incoming))
        assertEvidenceFree(incoming)
        assertFalse(incoming.readBytes().toString(Charsets.ISO_8859_1).contains("PRIVATE_CANDIDATE"))
        assertSourceUnchanged(local, original)
    }

    @Test fun preservesUnknownOpaqueValuesWinningClocksAndExpiredRejectionsWithoutRenewal() = withSandbox { root ->
        val local = fixture(root, "local")
        val incoming = fixture(root, "incoming")
        edit(local) {
            profile(it, "future.local", "rejected", " not interpreted as JSON ", 1, 20, 21)
            profile(it, "future.remote", "confirmed", "old", 1, 10)
        }
        val opaque = """ { "unknown": [1, {"instruction":"opaque data"}], "unknown":2 } """
        edit(incoming) {
            profile(it, "future.local", "confirmed", "old remote", 2, 10)
            profile(it, "future.remote", "rejected", opaque, 2, 30, 31)
            profile(it, "future.max", "rejected", "future", 0, Long.MAX_VALUE - 1, Long.MAX_VALUE)
            profile(it, "future.legacy.expiry", "confirmed", "opaque", 0, 0, 0)
        }
        val expected = decisions(incoming).toMutableMap().apply { put("future.local", decision(local, "future.local")) }
        val original = sourceFiles(local)
        NativePortableProfileImport.prepare(incoming, local)
        assertEquals(expected, decisions(incoming))
        assertEvidenceFree(incoming)
        assertSourceUnchanged(local, original)
    }

    @Test fun equalStatusTieIsConservativeAndDoesNotPromiseConvergence() = withSandbox { root ->
        for (status in listOf("confirmed", "rejected")) {
            val left = fixture(root, "left-$status")
            val right = fixture(root, "right-$status")
            edit(left) { profile(it, "tie", status, "left", 1, 10, 20) }
            edit(right) { profile(it, "tie", status, "right", 2, 10, 30) }
            val leftCopy = File(root, "left-copy-$status.db").also { left.copyTo(it) }
            val rightCopy = File(root, "right-copy-$status.db").also { right.copyTo(it) }
            NativePortableProfileImport.prepare(leftCopy, right)
            NativePortableProfileImport.prepare(rightCopy, left)
            assertEquals(decision(right, "tie"), decision(leftCopy, "tie"))
            assertEquals(decision(left, "tie"), decision(rightCopy, "tie"))
        }
    }

    @Test fun sanitizesInboundWitnessesFreePagesAndWholeProfileActionsOnBothSides() = withSandbox { root ->
        val local = fixture(root, "local")
        val incoming = fixture(root, "incoming")
        edit(incoming) { db ->
            profile(db, "candidate", "candidate", "PRIVATE_CANDIDATE".repeat(2000), 1, 10)
            profile(db, "confirmed", "confirmed", "opaque", 1, 10)
            profile(db, "rejected", "rejected", "opaque", 1, 10, 11)
            db.rawQuery("PRAGMA secure_delete=OFF", null).use { assertTrue(it.moveToFirst()) }
            profile(db, "deleted", "candidate", "PRIVATE_FREE_PAGE".repeat(2000), 1, 10)
            db.delete("tb_reader_profile_items", "profile_key = 'deleted'", null)
            for (status in listOf("applied", "undone", "conflict")) {
                action(db, "PRIVATE_TYPED_$status", type = "profile", status = status,
                    before = "broken typed snapshot", after = "also broken")
                action(db, "PRIVATE_BEFORE_$status", status = status,
                    before = """{"profile_key":"future","sessions":"PRIVATE_BEFORE"}""")
                action(db, "PRIVATE_AFTER_$status", status = status,
                    after = """{"nativeReadingVersion":1,"scopes":[{"table":"tb_reader_profile_items","key":"profile_key","value":"future","rows":[]}]}""")
            }
            action(db, "public", before = """{"futureMetadata":true}""", after = "{}")
        }
        val source = sourceFiles(local)
        assertTrue(incoming.readBytes().toString(Charsets.ISO_8859_1).contains("PRIVATE_FREE_PAGE"))
        NativePortableProfileImport.prepare(incoming, local)
        assertEquals(setOf("confirmed", "rejected"), decisions(incoming).keys)
        assertEvidenceFree(incoming)
        read(incoming) { db ->
            db.rawQuery("SELECT id, before_snapshot, after_snapshot, after_hash, session_id FROM tb_agent_actions", null).use {
                assertEquals(1, it.count); assertTrue(it.moveToFirst())
                assertEquals("public", it.getString(0))
                assertEquals("""{"futureMetadata":true}""", it.getString(1))
                assertEquals("{}", it.getString(2)); assertEquals("hash-public", it.getString(3))
                assertEquals("session-public", it.getString(4))
            }
            db.rawQuery("PRAGMA freelist_count", null).use { assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0)) }
        }
        assertFalse(incoming.readBytes().toString(Charsets.ISO_8859_1).contains("PRIVATE_"))
        assertSourceUnchanged(local, source)
    }

    @Test fun missingInboundTableFailsOnlyWhenLocalDecisionsNeedPreservationAndNeverInventsSchema() = withSandbox { root ->
        for (status in listOf("absent", "candidate", "confirmed", "rejected")) {
            val local = fixture(root, "local-$status")
            val incoming = fixture(root, "incoming-$status", profiles = false)
            if (status != "absent") edit(local) { profile(it, "local", status, "opaque", 0, 10, 11) }
            val original = sourceFiles(local)
            if (status in listOf("confirmed", "rejected")) {
                val inboundBytes = incoming.readBytes()
                assertThrows(IOException::class.java) { NativePortableProfileImport.prepare(incoming, local) }
                assertArrayEquals(inboundBytes, incoming.readBytes())
            } else {
                NativePortableProfileImport.prepare(incoming, local)
                read(incoming) { db -> db.rawQuery("SELECT 1 FROM sqlite_master WHERE name = 'tb_reader_profile_items'", null).use {
                    assertFalse(it.moveToFirst())
                } }
            }
            assertSourceUnchanged(local, original)
        }
    }

    @Test fun permitsMissingLocalDatabaseOrTableWithoutCreatingEither() = withSandbox { root ->
        for (hasDatabase in listOf(false, true)) {
            val local = if (hasDatabase) fixture(root, "local", profiles = false) else File(root, "absent.db")
            val incoming = fixture(root, "incoming-$hasDatabase")
            edit(incoming) { profile(it, "future", "confirmed", "opaque", 0, 10) }
            val original = if (hasDatabase) sourceFiles(local) else emptyMap()
            NativePortableProfileImport.prepare(incoming, local)
            assertEquals(setOf("future"), decisions(incoming).keys)
            if (hasDatabase) assertSourceUnchanged(local, original) else assertFalse(local.exists())
        }
    }

    @Test fun rejectsMalformedClocksForAllInboundStatusesEvenWhenLocalWouldWin() = withSandbox { root ->
        val invalid = listOf(
            "created_at = -1", "updated_at = -1", "created_at = 1.5", "updated_at = 1.5",
            "created_at = 'unknown'", "updated_at = 'unknown'", "updated_at = X'31'",
            "updated_at = 9223372036854775808", "created_at = 11, updated_at = 10",
            "rejected_until = -1", "rejected_until = 1.5", "rejected_until = 'unknown'",
            "rejected_until = 9223372036854775808",
        )
        for (status in listOf("candidate", "confirmed", "rejected")) {
            invalid.forEachIndexed { index, update ->
                val local = fixture(root, "local-$status-$index")
                val incoming = fixture(root, "incoming-$status-$index")
                edit(local) { profile(it, "key", "confirmed", "local", 0, 100) }
                edit(incoming) {
                    profile(it, "key", status, "incoming", 0, 10, 20)
                    it.execSQL("UPDATE tb_reader_profile_items SET $update")
                }
                val original = sourceFiles(local)
                assertThrows("$status: $update", IOException::class.java) { NativePortableProfileImport.prepare(incoming, local) }
                assertSourceUnchanged(local, original)
            }
        }
        for (expiry in listOf("NULL", "9", "10")) {
            val incoming = fixture(root, "invalid-expiry-$expiry")
            edit(incoming) {
                profile(it, "rejected", "rejected", "opaque", 0, 10, 20)
                it.execSQL("UPDATE tb_reader_profile_items SET rejected_until = $expiry")
            }
            assertThrows(IOException::class.java) { NativePortableProfileImport.prepare(incoming, File(root, "absent.db")) }
        }
    }

    @Test fun rejectsMalformedLocalDecisionWithoutMutatingItsEvidence() = withSandbox { root ->
        val local = fixture(root, "local")
        val incoming = fixture(root, "incoming")
        edit(local) {
            profile(it, "local", "confirmed", "opaque", 0, 10)
            it.execSQL("UPDATE tb_reader_profile_items SET updated_at = 'bad'")
        }
        val original = sourceFiles(local)
        assertThrows(IOException::class.java) { NativePortableProfileImport.prepare(incoming, local) }
        assertSourceUnchanged(local, original)
    }

    @Test fun importedConflictPoliciesCannotReplaceOrIgnoreAnotherLocalWinner() = withSandbox { root ->
        for (policy in listOf("REPLACE", "IGNORE")) {
            val local = fixture(root, "local-constraint-$policy")
            val incoming = fixture(root, "incoming-constraint-$policy")
            edit(local) {
                profile(it, "first", "confirmed", "first local value", 1, 10)
                profile(it, "second", "confirmed", "second local value", 1, 10)
            }
            edit(incoming) { db ->
                val sql = db.rawQuery("SELECT sql FROM sqlite_master WHERE name = 'tb_reader_profile_items'", null)
                    .use { it.moveToFirst(); it.getString(0).trimEnd() }
                db.execSQL("DROP TABLE tb_reader_profile_items")
                db.execSQL(sql.dropLast(1) + ", UNIQUE(status) ON CONFLICT $policy)")
            }
            val original = sourceFiles(local)
            assertThrows(policy, IOException::class.java) { NativePortableProfileImport.prepare(incoming, local) }
            assertSourceUnchanged(local, original)
        }
    }

    @Test fun caseInsensitiveImportedUniquenessCannotEraseDistinctRetainedLocalDecisions() = withSandbox { root ->
        val local = fixture(root, "local")
        val incoming = fixture(root, "incoming")
        edit(local) {
            profile(it, "Key", "confirmed", "first local", 1, 10)
            profile(it, "key", "confirmed", "second local", 1, 20)
        }
        edit(incoming) {
            it.execSQL("DROP TABLE tb_reader_profile_items")
            it.execSQL("CREATE TABLE tb_reader_profile_items (profile_key TEXT COLLATE NOCASE PRIMARY KEY, value_json TEXT NOT NULL DEFAULT '{}', status TEXT NOT NULL DEFAULT 'candidate', confidence REAL NOT NULL DEFAULT 0, evidence_count INTEGER NOT NULL DEFAULT 0, evidence_sessions_json TEXT NOT NULL DEFAULT '[]', rejected_until INTEGER, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)")
        }
        val original = sourceFiles(local)
        assertThrows(IOException::class.java) { NativePortableProfileImport.prepare(incoming, local) }
        assertSourceUnchanged(local, original)
        assertTrue(decisions(incoming).isEmpty())
    }

    @Test fun refusesToSanitizeTheLocalDatabaseInPlace() = withSandbox { root ->
        val local = fixture(root, "local")
        val original = sourceFiles(local)
        assertThrows(IOException::class.java) { NativePortableProfileImport.prepare(File(local.parentFile, "./${local.name}"), local) }
        assertSourceUnchanged(local, original)
    }

    private fun fixture(root: File, name: String, profiles: Boolean = true): File {
        val file = File(File(root, name).apply { mkdirs() }, "app_database.db")
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            val tables = setOf("tb_books", "tb_notes", "tb_reading_time", "tb_agent_actions") +
                if (profiles) setOf("tb_reader_profile_items") else emptySet()
            val schema = InstrumentationRegistry.getInstrumentation().targetContext.assets
                .open("schema_v22.json").bufferedReader().use { JSONArray(it.readText()) }
            for (i in 0 until schema.length()) {
                val sql = schema.getString(i)
                if (tables.any { sql.startsWith("CREATE TABLE $it (") }) db.execSQL(sql)
            }
            db.version = 22
        }
        return file
    }

    private fun profile(db: SQLiteDatabase, key: String, status: String, value: String,
                        created: Long, updated: Long, until: Long? = null) {
        db.insertOrThrow("tb_reader_profile_items", null, ContentValues().apply {
            put("profile_key", key); put("status", status); put("value_json", value)
            put("created_at", created); put("updated_at", updated)
            if (until != null) put("rejected_until", until)
            put("confidence", 0.6); put("evidence_count", 3)
            put("evidence_sessions_json", """["PRIVATE_WITNESS", "second", "third"]""")
        })
    }

    private fun action(db: SQLiteDatabase, id: String, type: String = "goal", status: String = "applied",
                       before: String? = null, after: String? = null) {
        db.insertOrThrow("tb_agent_actions", null, ContentValues().apply {
            put("id", id); put("action_type", type); put("target_id", "future.target")
            put("before_snapshot", before); put("after_snapshot", after); put("after_hash", "hash-$id")
            put("status", status); put("session_id", "session-$id"); put("created_at", 1L); put("expires_at", 2L)
        })
    }

    private fun decisions(file: File): Map<String, String> = read(file) { db ->
        db.rawQuery("""SELECT profile_key, value_json, status, created_at, updated_at, rejected_until
            FROM tb_reader_profile_items ORDER BY profile_key""", null).use { rows ->
            buildMap {
                while (rows.moveToNext()) put(rows.getString(0), JSONObject().apply {
                    put("value", rows.getString(1)); put("status", rows.getString(2))
                    put("created", rows.getLong(3)); put("updated", rows.getLong(4))
                    put("until", if (rows.isNull(5)) JSONObject.NULL else rows.getLong(5))
                }.toString())
            }
        }
    }

    private fun decision(file: File, key: String) = decisions(file).getValue(key)

    private fun assertEvidenceFree(file: File) = read(file) { db ->
        db.rawQuery("SELECT status, confidence, evidence_count, evidence_sessions_json FROM tb_reader_profile_items", null).use {
            while (it.moveToNext()) {
                assertTrue(it.getString(0) in listOf("confirmed", "rejected"))
                assertEquals(if (it.getString(0) == "confirmed") 1.0 else 0.0, it.getDouble(1), 0.0)
                assertEquals(0, it.getInt(2)); assertEquals("[]", it.getString(3))
            }
        }
    }

    private fun sourceFiles(file: File): Map<String, ByteArray> = file.parentFile!!.listFiles()!!.associate { it.name to it.readBytes() }

    private fun assertSourceUnchanged(file: File, before: Map<String, ByteArray>) {
        val after = sourceFiles(file)
        assertEquals(before.keys, after.keys)
        before.forEach { (name, bytes) -> assertArrayEquals("Local source changed: $name", bytes, after.getValue(name)) }
    }

    private fun edit(file: File, use: (SQLiteDatabase) -> Unit) =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use(use)

    private fun <T> read(file: File, use: (SQLiteDatabase) -> T): T =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use(use)

    private fun withSandbox(test: (File) -> Unit) {
        val root = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
            "portable-profile-import-${UUID.randomUUID()}").apply { mkdirs() }
        try { test(root) } finally { root.deleteRecursively() }
    }
}
