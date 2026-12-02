package com.aceinandroid.inkflow

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aceinandroid.inkflow.ai.NativeReaderPreferenceRegisterCodec
import com.aceinandroid.inkflow.ai.NativeReaderPreferenceState
import com.aceinandroid.inkflow.core.ai.ReaderPreferenceRegister
import com.aceinandroid.inkflow.core.ai.ReaderProfileRules
import com.aceinandroid.inkflow.core.ai.ReaderProfileStatus
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class NativePortablePreferenceStateSnapshotTest {
    private val key = "explanationDepth"
    private val table = "tb_reader_profile_items"
    private val privateSession = "PRIVATE_WRAPPER_SESSION_473"

    @Test fun committedRegisterAndMaximumObservedCounterSurviveWithoutChangingSource() = withSandbox { root ->
        val state = NativeReaderPreferenceState.create(key, decision(), Long.MAX_VALUE)
        val source = fixture(root) { insert(it, state) }
        val before = source.readBytes()
        NativePortableDatabaseSnapshot.withSnapshot(source, cache(root)) { copy ->
            read(copy) { db ->
                val exported = state(db)
                assertEquals(ReaderPreferenceRegister.encode(state.register!!),
                    ReaderPreferenceRegister.encode(exported.register!!))
                assertEquals(Long.MAX_VALUE, exported.observedCounter)
                assertNull(exported.candidate)
                assertEquals(NativeReaderPreferenceState.encode(state), NativeReaderPreferenceState.encode(exported))
            }
            assertArrayEquals(before, source.readBytes())
        }
        assertArrayEquals(before, source.readBytes())
        assertCacheEmpty(root)
    }

    @Test fun expiredRejectionReplacesCandidateProjectionAndErasesCandidateBytes() = withSandbox { root ->
        val original = NativeReaderPreferenceState.create(key, decision(ReaderProfileStatus.REJECTED), 900, candidate())
        val source = fixture(root) { db ->
            insert(db, original)
            // Also leave a deleted private payload on free pages; portable output must compact it away.
            db.rawQuery("PRAGMA secure_delete=OFF", null).use { assertTrue(it.moveToFirst()) }
            legacy(db, "deleted", "candidate", privateSession.repeat(2000))
            db.delete(table, "profile_key = 'deleted'", null)
        }
        val before = source.readBytes()
        assertTrue(before.toString(Charsets.ISO_8859_1).contains(privateSession))
        NativePortableDatabaseSnapshot.withSnapshot(source, cache(root)) { copy ->
            read(copy) { db ->
                val exported = state(db)
                assertEquals(ReaderPreferenceRegister.encode(original.register!!),
                    ReaderPreferenceRegister.encode(exported.register!!))
                assertEquals(900L, exported.observedCounter)
                assertNull(exported.candidate)
                db.rawQuery("SELECT * FROM $table", null).use { row ->
                    assertTrue(row.moveToFirst())
                    assertEquals("rejected", row.getString(row.getColumnIndexOrThrow("status")))
                    assertEquals(1L, row.getLong(row.getColumnIndexOrThrow("created_at")))
                    assertEquals(2L, row.getLong(row.getColumnIndexOrThrow("updated_at")))
                    assertEquals(10L, row.getLong(row.getColumnIndexOrThrow("rejected_until")))
                    assertEquals(0.0, row.getDouble(row.getColumnIndexOrThrow("confidence")), 0.0)
                    assertEquals(0, row.getInt(row.getColumnIndexOrThrow("evidence_count")))
                    assertEquals("[]", row.getString(row.getColumnIndexOrThrow("evidence_sessions_json")))
                }
                db.rawQuery("PRAGMA freelist_count", null).use { row ->
                    assertTrue(row.moveToFirst()); assertEquals(0L, row.getLong(0))
                }
            }
            val bytes = copy.readBytes().toString(Charsets.ISO_8859_1)
            assertFalse(bytes.contains(privateSession))
            assertFalse(bytes.contains("detailed"))
            // The portable projection must remain valid when sanitized again (as on staged import).
            NativePortableDatabaseSnapshot.sanitize(copy)
            read(copy) { assertNull(state(it).candidate) }
        }
        assertArrayEquals(before, source.readBytes())
        assertCacheEmpty(root)
    }

    @Test fun registeredResetSurvivesCandidateStatusWithAndWithoutLocalObservation() {
        for (withCandidate in listOf(false, true)) withSandbox { root ->
            val reset = ReaderPreferenceRegister.reset(key, "device")
            val original = NativeReaderPreferenceState.create(key, reset, 700,
                if (withCandidate) candidate() else null)
            val source = fixture(root) { insert(it, original) }
            val before = source.readBytes()
            NativePortableDatabaseSnapshot.withSnapshot(source, cache(root)) { copy ->
                read(copy) { db ->
                    val exported = state(db)
                    assertEquals(ReaderPreferenceRegister.encode(reset), ReaderPreferenceRegister.encode(exported.register!!))
                    assertEquals(700L, exported.observedCounter)
                    assertNull(exported.candidate)
                    assertNull(exported.register!!.effective)
                    db.rawQuery("SELECT status, confidence, evidence_count, evidence_sessions_json, " +
                        "created_at, updated_at, rejected_until FROM $table", null).use { row ->
                        assertTrue(row.moveToFirst())
                        assertEquals("candidate", row.getString(0))
                        assertEquals(0.0, row.getDouble(1), 0.0)
                        assertEquals(0L, row.getLong(2))
                        assertEquals("[]", row.getString(3))
                        assertEquals(0L, row.getLong(4))
                        assertEquals(0L, row.getLong(5))
                        assertTrue(row.isNull(6))
                        assertFalse(row.moveToNext())
                    }
                }
                assertFalse(copy.readBytes().toString(Charsets.ISO_8859_1).contains(privateSession))
            }
            assertArrayEquals(before, source.readBytes())
            assertCacheEmpty(root)
        }
    }

    @Test fun candidateOnlyStateDisappearsWhileLegacyValuesRemainOpaque() = withSandbox { root ->
        val opaque = """ { "kind":"future-legacy-kind", "nested":{"kind":"inkflow-reader-preference-state"} } """
        val source = fixture(root) { db ->
            insert(db, NativeReaderPreferenceState.create(key, null, 42, candidate()))
            legacy(db, "legacy-candidate", "candidate", privateSession)
            legacy(db, "future-legacy", "confirmed", opaque)
            legacy(db, "old-plain-text", "rejected", "opaque non-JSON text")
        }
        val before = source.readBytes()
        NativePortableDatabaseSnapshot.withSnapshot(source, cache(root)) { copy ->
            read(copy) { db ->
                db.rawQuery("SELECT profile_key, value_json, confidence, evidence_count, evidence_sessions_json, " +
                    "created_at, updated_at, rejected_until FROM $table ORDER BY profile_key", null).use { row ->
                    assertEquals(2, row.count)
                    assertTrue(row.moveToNext())
                    assertEquals("future-legacy", row.getString(0))
                    assertEquals(opaque, row.getString(1))
                    assertEquals(1.0, row.getDouble(2), 0.0)
                    assertEquals(0, row.getInt(3))
                    assertEquals("[]", row.getString(4))
                    assertEquals(123L, row.getLong(5))
                    assertEquals(456L, row.getLong(6))
                    assertEquals(888L, row.getLong(7))
                    assertTrue(row.moveToNext())
                    assertEquals("old-plain-text", row.getString(0))
                    assertEquals("opaque non-JSON text", row.getString(1))
                    assertEquals(0.0, row.getDouble(2), 0.0)
                }
            }
            assertFalse(copy.readBytes().toString(Charsets.ISO_8859_1).contains(privateSession))
        }
        assertArrayEquals(before, source.readBytes())
        assertCacheEmpty(root)
    }

    @Test fun everyKnownProjectionFieldIsCheckedBeforeCandidateRemovalOrResetApplication() {
        val original = NativeReaderPreferenceState.create(key, null, 500, candidate())
        val changes = listOf<Pair<String, (ContentValues) -> Unit>>(
            "profile_key" to { it.put("profile_key", "teachingStyle") },
            "value_json" to { it.put("value_json", NativeReaderPreferenceState.encode(original)
                .replace("\"key\":\"$key\"", "\"key\":\"teachingStyle\"")) },
            "status" to { it.put("status", "confirmed") },
            "confidence" to { it.put("confidence", 0.75) },
            "evidence_count" to { it.put("evidence_count", 0) },
            "evidence_sessions_json" to { it.put("evidence_sessions_json", "[]") },
            "created_at" to { it.put("created_at", 11L) },
            "updated_at" to { it.put("updated_at", 11L) },
            "rejected_until" to { it.put("rejected_until", 20L) },
            "integer scalar type" to { it.put("updated_at", 10.5) },
            "witness scalar type" to { it.put("evidence_sessions_json", byteArrayOf(91, 93)) },
        )
        for ((name, change) in changes) withSandbox { root ->
            val source = fixture(root) { db ->
                val values = NativeReaderPreferenceState.values(original).apply(change)
                assertTrue("Could not install corruption for $name", db.insertOrThrow(table, null, values) != -1L)
                // A matching legacy fence must not hide an invalid known row by deleting it first.
                marker(db, values.getAsString("profile_key"), "marker.Device", 200)
            }
            refuses(source, root)
        }
    }

    @Test fun opaqueOrMalformedWrappersFailEvenWhenTheirDeclaredStatusIsCandidate() {
        val original = NativeReaderPreferenceState.create(key, ReaderPreferenceRegister.reset(key, "device"), 500, candidate())
        val fields = original.copyFields()
        val register = ReaderPreferenceRegister.encode(original.register!!)
        val unknownPayloads = listOf(
            fields + ("schemaVersion" to 2L),
            fields + ("futurePrivateData" to privateSession),
            fields + ("register" to (register + ("kind" to "future-register"))),
            fields + ("register" to (register + ("operation" to "future-operation"))),
            fields + ("register" to (register + ("schemaVersion" to 2L))),
            fields + ("observedCounter" to 0L),
        ).map(NativeReaderPreferenceRegisterCodec::encodeObject)
        val encoded = NativeReaderPreferenceState.encode(original)
        val malformed = listOf(
            encoded.dropLast(1) + ",\"kind\":\"legacy\"}",
            "{\"kind\":\"legacy\"," + encoded.drop(1),
            encoded + "{}",
            encoded.dropLast(1),
        )
        for (payload in unknownPayloads + malformed) withSandbox { root ->
            val source = fixture(root) { db ->
                val values = NativeReaderPreferenceState.values(original).apply { put("value_json", payload) }
                db.insertOrThrow(table, null, values)
            }
            refuses(source, root)
        }
    }

    @Test fun unknownPrivacyColumnsRefuseExportWithoutTouchingSource() = withSandbox { root ->
        val source = fixture(root) { db ->
            insert(db, NativeReaderPreferenceState.create(key, decision(), 500))
            db.execSQL("ALTER TABLE $table ADD COLUMN future_private_json TEXT")
            db.execSQL("UPDATE $table SET future_private_json = ?", arrayOf(privateSession))
        }
        refuses(source, root)
    }

    @Test fun lateActionFailureRollsBackAllProfileChangesInStagingTransaction() = withSandbox { root ->
        val original = NativeReaderPreferenceState.create(key, decision(ReaderProfileStatus.REJECTED), 500, candidate())
        val source = fixture(root) { db ->
            insert(db, original)
            db.insertOrThrow("tb_agent_actions", null, ContentValues().apply {
                put("id", "invalid-scope"); put("action_type", "goal"); put("target_id", "goal")
                put("before_snapshot", """{"nativeReadingVersion":999,"scopes":[]}""")
                put("after_hash", "hash"); put("session_id", "session")
                put("created_at", 1L); put("expires_at", 2L)
            })
        }
        val before = source.readBytes()
        val staged = File(root, "staged.db").also { source.copyTo(it) }
        assertThrows(IOException::class.java) { NativePortableDatabaseSnapshot.sanitize(staged) }
        read(staged) { assertEquals(NativeReaderPreferenceState.encode(original), NativeReaderPreferenceState.encode(state(it))) }
        assertArrayEquals(before, source.readBytes())
        refuses(source, root)
    }

    @Test fun legacyResetBridgeKeepsResetRowsAndCounterUntilExplicitlyAcknowledged() {
        val markerDevice = "Legacy.Device"
        val markerAt = 200L
        val digest = MessageDigest.getInstance("SHA-256").digest(markerDevice.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val fence = ReaderPreferenceRegister.Revision(markerAt, "legacy.$digest")
        for (acknowledged in listOf(false, true)) withSandbox { root ->
            // Even a higher unacknowledged decision counter loses to the observed legacy reset.
            val register = ReaderPreferenceRegister.decide(key, effective(), "device",
                acknowledgedReset = if (acknowledged) fence else null, observedCounter = 900)
            val source = fixture(root) { db ->
                insert(db, NativeReaderPreferenceState.create(key, register, 5000))
                marker(db, key, markerDevice, markerAt)
            }
            val before = source.readBytes()
            NativePortableDatabaseSnapshot.withSnapshot(source, cache(root)) { copy ->
                read(copy) { db ->
                    val exported = state(db)
                    assertEquals(5000L, exported.observedCounter)
                    assertNull(exported.candidate)
                    if (acknowledged) {
                        assertEquals(ReaderPreferenceRegister.encode(register), ReaderPreferenceRegister.encode(exported.register!!))
                    } else {
                        assertEquals(ReaderPreferenceRegister.Operation.RESET, exported.register!!.operation)
                        assertEquals(fence, exported.register!!.revision)
                        assertNull(exported.register!!.effective)
                    }
                    db.rawQuery("SELECT device_id, deleted_at FROM tb_reading_sync_tombstones", null).use { row ->
                        assertTrue(row.moveToFirst())
                        assertEquals(markerDevice, row.getString(0))
                        assertEquals(markerAt, row.getLong(1))
                        assertFalse(row.moveToNext())
                    }
                }
                NativePortableDatabaseSnapshot.sanitize(copy)
                read(copy) { assertEquals(5000L, state(it).observedCounter) }
            }
            assertArrayEquals(before, source.readBytes())
            assertCacheEmpty(root)
        }
    }

    private fun effective(status: ReaderProfileStatus = ReaderProfileStatus.CONFIRMED) =
        ReaderPreferenceRegister.Decision(status, mapOf("depth" to "brief"), 1, 2,
            if (status == ReaderProfileStatus.REJECTED) 10 else null)

    private fun decision(status: ReaderProfileStatus = ReaderProfileStatus.CONFIRMED) =
        ReaderPreferenceRegister.decide(key, effective(status), "device")

    private fun candidate() = ReaderProfileRules.recordEvidence(null, key, mapOf("depth" to "detailed"), privateSession, 10)

    private fun insert(db: SQLiteDatabase, state: NativeReaderPreferenceState.State) {
        db.insertOrThrow(table, null, NativeReaderPreferenceState.values(state))
    }

    private fun state(db: SQLiteDatabase): NativeReaderPreferenceState.State =
        db.rawQuery("SELECT * FROM $table", null).use { row ->
            assertTrue(row.moveToFirst())
            val parsed = requireNotNull(NativeReaderPreferenceState.parse(key,
                row.getString(row.getColumnIndexOrThrow("value_json"))))
            NativeReaderPreferenceState.validateProjection(row, parsed)
            assertFalse(row.moveToNext())
            parsed
        }

    private fun legacy(db: SQLiteDatabase, key: String, status: String, value: String) {
        db.insertOrThrow(table, null, ContentValues().apply {
            put("profile_key", key); put("value_json", value); put("status", status)
            put("confidence", 0.6); put("evidence_count", 1); put("evidence_sessions_json", "[\"$privateSession\"]")
            put("created_at", 123L); put("updated_at", 456L); put("rejected_until", 888L)
        })
    }

    private fun marker(db: SQLiteDatabase, key: String, device: String, at: Long) {
        db.insertOrThrow("tb_reading_sync_tombstones", null, ContentValues().apply {
            put("entity_type", NativePortableProfileResets.ENTITY); put("entity_id", key)
            put("book_id", 0L); put("device_id", device); put("deleted_at", at)
        })
    }

    private fun fixture(root: File, edit: (SQLiteDatabase) -> Unit): File {
        val source = File(File(root, "source").apply { mkdirs() }, "app_database.db")
        SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
            val statements = JSONArray(InstrumentationRegistry.getInstrumentation().targetContext.assets
                .open("schema_v22.json").bufferedReader().use { it.readText() })
            for (i in 0 until statements.length()) db.execSQL(statements.getString(i))
            db.version = 22
            edit(db)
        }
        return source
    }

    private fun <T> read(file: File, block: (SQLiteDatabase) -> T): T =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use(block)

    private fun cache(root: File) = File(root, "snapshot-cache").apply { mkdirs() }

    private fun assertCacheEmpty(root: File) = assertEquals(emptyList<String>(), cache(root).list()!!.toList())

    private fun refuses(source: File, root: File) {
        val before = source.parentFile!!.listFiles()!!.associate { it.name to it.readBytes() }
        var called = false
        assertThrows(IOException::class.java) {
            NativePortableDatabaseSnapshot.withSnapshot(source, cache(root)) { called = true }
        }
        assertFalse(called)
        val after = source.parentFile!!.listFiles()!!.associate { it.name to it.readBytes() }
        assertEquals(before.keys, after.keys)
        for ((name, bytes) in before) assertArrayEquals("Changed source $name", bytes, after.getValue(name))
        assertCacheEmpty(root)
    }

    private fun withSandbox(test: (File) -> Unit) {
        val root = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
            "portable-preference-state-${UUID.randomUUID()}").apply { mkdirs() }
        try { test(root) } finally { root.deleteRecursively() }
    }
}
