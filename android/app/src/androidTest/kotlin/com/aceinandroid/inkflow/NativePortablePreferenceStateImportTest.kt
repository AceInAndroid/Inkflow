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
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class NativePortablePreferenceStateImportTest {
    private val key = "explanationDepth"

    @Test fun completeRegisterMergeRetainsLosingOperationAndDurableCounterInBothDirections() = withSandbox { root ->
        for (resetIsLocal in listOf(true, false)) {
            val local = fixture(root, "local-$resetIsLocal")
            val incoming = fixture(root, "incoming-$resetIsLocal")
            val reset = ReaderPreferenceRegister.reset(key, "reset-device", observedCounter = 4)
            // This higher revision loses: it never acknowledged the reset, and its previously
            // observed ceiling must survive independently of its own revision and the winner.
            val stale = decision(900)
            put(if (resetIsLocal) local else incoming, NativeReaderPreferenceState.create(key, reset, 5))
            put(if (resetIsLocal) incoming else local, NativeReaderPreferenceState.create(key, stale, 8_000))
            val source = sourceFiles(local)
            NativePortableProfileImport.prepare(incoming, local)
            val merged = requireNotNull(state(incoming))
            assertEquals(ReaderPreferenceRegister.encode(reset), ReaderPreferenceRegister.encode(merged.register!!))
            assertEquals(8_000L, merged.observedCounter)
            assertNull(merged.candidate)
            assertEquals(8_001L, ReaderPreferenceRegister.reset(key, "next-device",
                observed = listOf(merged.register!!), observedCounter = merged.observedCounter!!).revision!!.counter)
            val once = NativeReaderPreferenceState.encode(merged)
            NativePortableProfileImport.prepare(incoming, local)
            assertEquals(once, NativeReaderPreferenceState.encode(requireNotNull(state(incoming))))
            assertSourceUnchanged(local, source)
        }
    }

    @Test fun registeredResetAndDecisionPrecedeFutureLegacyClocksInBothDirections() = withSandbox { root ->
        val records = listOf(ReaderPreferenceRegister.reset(key, "device"), decision())
        records.forEachIndexed { index, registered ->
            for (registeredIsLocal in listOf(true, false)) {
                val local = fixture(root, "local-$index-$registeredIsLocal")
                val incoming = fixture(root, "incoming-$index-$registeredIsLocal")
                put(if (registeredIsLocal) local else incoming,
                    NativeReaderPreferenceState.create(key, registered, 100))
                legacy(if (registeredIsLocal) incoming else local, updated = Long.MAX_VALUE)
                val source = sourceFiles(local)
                NativePortableProfileImport.prepare(incoming, local)
                val actual = requireNotNull(state(incoming))
                assertEquals(ReaderPreferenceRegister.encode(registered), ReaderPreferenceRegister.encode(actual.register!!))
                assertEquals(100L, actual.observedCounter)
                assertNull(actual.candidate)
                assertSourceUnchanged(local, source)
            }
        }
    }

    @Test fun candidateOverlayPreservesOriginalExpiredRejectionAndStripsPrivateEvidence() = withSandbox { root ->
        for (overlayIsLocal in listOf(true, false)) {
            val local = fixture(root, "local-$overlayIsLocal")
            val incoming = fixture(root, "incoming-$overlayIsLocal")
            val rejected = decision(3, ReaderProfileStatus.REJECTED, until = 10)
            put(if (overlayIsLocal) local else incoming,
                NativeReaderPreferenceState.create(key, rejected, 300, candidate()))
            val source = sourceFiles(local)
            NativePortableProfileImport.prepare(incoming, local)
            val actual = requireNotNull(state(incoming))
            assertEquals(ReaderPreferenceRegister.encode(rejected), ReaderPreferenceRegister.encode(actual.register!!))
            assertEquals(300L, actual.observedCounter)
            assertNull(actual.candidate)
            read(incoming) { db ->
                db.rawQuery("SELECT * FROM tb_reader_profile_items", null).use { row ->
                    assertTrue(row.moveToFirst())
                    assertEquals("rejected", row.getString(row.getColumnIndexOrThrow("status")))
                    assertEquals(1L, row.getLong(row.getColumnIndexOrThrow("created_at")))
                    assertEquals(2L, row.getLong(row.getColumnIndexOrThrow("updated_at")))
                    assertEquals(10L, row.getLong(row.getColumnIndexOrThrow("rejected_until")))
                    assertEquals(0, row.getInt(row.getColumnIndexOrThrow("evidence_count")))
                    assertEquals("[]", row.getString(row.getColumnIndexOrThrow("evidence_sessions_json")))
                }
            }
            assertFalse(incoming.readBytes().toString(Charsets.ISO_8859_1).contains("PRIVATE_"))
            assertSourceUnchanged(local, source)
        }
    }

    @Test fun localResetWithCandidateOverlaySurvivesAnAbsentIncomingRow() = withSandbox { root ->
        val local = fixture(root, "local")
        val incoming = fixture(root, "incoming")
        val reset = ReaderPreferenceRegister.reset(key, "device", observedCounter = 8)
        put(local, NativeReaderPreferenceState.create(key, reset, 90, candidate()))
        val source = sourceFiles(local)
        NativePortableProfileImport.prepare(incoming, local)
        val actual = requireNotNull(state(incoming))
        assertEquals(ReaderPreferenceRegister.encode(reset), ReaderPreferenceRegister.encode(actual.register!!))
        assertEquals(90L, actual.observedCounter)
        assertNull(actual.candidate)
        assertSourceUnchanged(local, source)
    }

    @Test fun candidateOnlyStatesHaveNoPortableRowAndDoNotUpgradeLegacy() = withSandbox { root ->
        for (other in listOf("absent", "candidate", "legacy", "registered")) {
            val local = fixture(root, "local-$other")
            val incoming = fixture(root, "incoming-$other")
            put(local, NativeReaderPreferenceState.create(key, null, 9_000, candidate()))
            when (other) {
                "candidate" -> put(incoming, NativeReaderPreferenceState.create(key, null, 10, candidate()))
                "legacy" -> legacy(incoming, value = " legacy opaque ")
                "registered" -> put(incoming, NativeReaderPreferenceState.create(key, decision(), 1))
            }
            val source = sourceFiles(local)
            NativePortableProfileImport.prepare(incoming, local)
            when (other) {
                "legacy" -> read(incoming) { db ->
                    db.rawQuery("SELECT value_json, evidence_count FROM tb_reader_profile_items", null).use {
                        assertTrue(it.moveToFirst())
                        assertEquals(" legacy opaque ", it.getString(0))
                        assertEquals(0, it.getInt(1))
                        assertNull(NativeReaderPreferenceState.parse(key, it.getString(0)))
                    }
                }
                "registered" -> assertEquals(9_000L, requireNotNull(state(incoming)).observedCounter)
                else -> assertNull(state(incoming))
            }
            assertSourceUnchanged(local, source)
        }
    }

    @Test fun missingProfileTableAllowsOnlyCandidateOnlyLocalStates() = withSandbox { root ->
        val states = listOf(
            NativeReaderPreferenceState.create(key, null, 9, candidate()),
            NativeReaderPreferenceState.create(key, ReaderPreferenceRegister.reset(key, "device"), 9, candidate()),
            NativeReaderPreferenceState.create(key, decision(1, ReaderProfileStatus.REJECTED, until = 10), 9, candidate()),
            NativeReaderPreferenceState.create(key, decision(), 9),
        )
        states.forEachIndexed { index, value ->
            val local = fixture(root, "local-$index")
            val incoming = fixture(root, "incoming-$index", profiles = false)
            put(local, value)
            val source = sourceFiles(local)
            val staged = sourceFiles(incoming)
            if (index == 0) {
                NativePortableProfileImport.prepare(incoming, local)
                read(incoming) { assertFalse(NativePortableDatabaseSnapshot.validateProfileTable(it)) }
            } else {
                assertThrows(IOException::class.java) { NativePortableProfileImport.prepare(incoming, local) }
                assertSourceUnchanged(incoming, staged)
            }
            assertSourceUnchanged(local, source)
        }
    }

    @Test fun everyProjectionFieldIsValidatedBeforeDiscardingCandidatesOrLosingStates() = withSandbox { root ->
        val mutations = mapOf<String, Any>(
            "profile_key" to "teachingStyle", "status" to "rejected", "confidence" to 0.25,
            "evidence_count" to 2, "evidence_sessions_json" to "[\"fabricated\"]",
            "created_at" to 11L, "updated_at" to 11L, "rejected_until" to 100L,
        )
        for (isLocal in listOf(true, false)) {
            for (candidateOnly in listOf(true, false)) {
                for ((column, bad) in mutations) {
                    val id = "$isLocal-$candidateOnly-$column"
                    val local = fixture(root, "local-$id")
                    val incoming = fixture(root, "incoming-$id")
                    // Even a candidate-only row or a lower revision that will lose must validate.
                    val value = if (candidateOnly) NativeReaderPreferenceState.create(key, null, 1, candidate())
                        else NativeReaderPreferenceState.create(key, decision(), 1)
                    put(if (isLocal) local else incoming, value, column to bad)
                    put(if (isLocal) incoming else local, NativeReaderPreferenceState.create(key, decision(50), 50))
                    assertRejectedWithoutChanges(incoming, local)
                }
            }
        }
    }

    @Test fun opaqueAndMalformedKnownWrappersFailBeforeEitherDatabaseChanges() = withSandbox { root ->
        val known = NativeReaderPreferenceState.create(key, decision(), 10)
        val fields = NativeReaderPreferenceRegisterCodec.parseObject(NativeReaderPreferenceState.encode(known))
        val register = ReaderPreferenceRegister.encode(known.register!!)
        val invalid = listOf(
            NativeReaderPreferenceRegisterCodec.encodeObject(fields + ("schemaVersion" to 2L)),
            NativeReaderPreferenceRegisterCodec.encodeObject(fields + ("future" to true)),
            NativeReaderPreferenceRegisterCodec.encodeObject(fields + ("register" to (register + ("operation" to "future")))),
            NativeReaderPreferenceRegisterCodec.encodeObject(fields + ("register" to (register + ("kind" to "future-register")))),
            NativeReaderPreferenceRegisterCodec.encodeObject(fields + ("observedCounter" to 0L)),
            NativeReaderPreferenceState.encode(known).dropLast(1) + ",\"observedCounter\":10}",
        )
        for (isLocal in listOf(true, false)) {
            invalid.forEachIndexed { index, raw ->
                val local = fixture(root, "local-$isLocal-$index")
                val incoming = fixture(root, "incoming-$isLocal-$index")
                put(if (isLocal) local else incoming, known, "value_json" to raw)
                put(if (isLocal) incoming else local, NativeReaderPreferenceState.create(key, decision(50), 50))
                assertRejectedWithoutChanges(incoming, local)
            }
        }
    }

    @Test fun equalRevisionConflictFailsBeforeWritingTheStagedProjection() = withSandbox { root ->
        val local = fixture(root, "local")
        val incoming = fixture(root, "incoming")
        put(local, NativeReaderPreferenceState.create(key, decision(7, value = "brief"), 10))
        put(incoming, NativeReaderPreferenceState.create(key, decision(7, value = "detailed"), 20))
        assertRejectedWithoutChanges(incoming, local)
    }

    @Test fun duplicateCandidateKeysInAnInvalidLayoutFailBeforeSanitation() = withSandbox { root ->
        for (isLocal in listOf(true, false)) {
            val local = fixture(root, "local-$isLocal")
            val incoming = fixture(root, "incoming-$isLocal")
            val duplicate = if (isLocal) local else incoming
            edit(duplicate) { db ->
                // A table without the required primary key must fail before either duplicate is discarded.
                db.execSQL("CREATE TABLE duplicate_profiles AS SELECT * FROM tb_reader_profile_items")
                db.execSQL("DROP TABLE tb_reader_profile_items")
                db.execSQL("ALTER TABLE duplicate_profiles RENAME TO tb_reader_profile_items")
                val values = NativeReaderPreferenceState.values(NativeReaderPreferenceState.create(key, null, 1, candidate()))
                repeat(2) { db.insertOrThrow("tb_reader_profile_items", null, values) }
            }
            assertRejectedWithoutChanges(incoming, local)
        }
    }

    @Test fun legacyResetRequiresExplicitAcknowledgementAndRetainsLosingCounters() = withSandbox { root ->
        for (acknowledge in listOf(false, true)) {
            val local = fixture(root, "local-$acknowledge")
            val incoming = fixture(root, "incoming-$acknowledge")
            val marker = NativePortableProfileResets.Marker(key, "Legacy.DEVICE", 100)
            edit(local) { NativePortableProfileResets.install(it, listOf(marker)) }
            val fence = NativePortableProfileResets.register(marker)
            val registered = decision(101, acknowledgement = if (acknowledge) fence.revision else null)
            put(incoming, NativeReaderPreferenceState.create(key, registered, 5_000))
            val source = sourceFiles(local)
            NativePortableProfileImport.prepare(incoming, local)
            val actual = requireNotNull(state(incoming))
            assertEquals(ReaderPreferenceRegister.encode(if (acknowledge) registered else fence),
                ReaderPreferenceRegister.encode(actual.register!!))
            assertEquals(5_000L, actual.observedCounter)
            assertNull(actual.candidate)
            read(incoming) { assertEquals(listOf(marker), NativePortableProfileResets.read(it)) }
            assertSourceUnchanged(local, source)
        }
    }

    private fun decision(counter: Long = 1, status: ReaderProfileStatus = ReaderProfileStatus.CONFIRMED,
        value: String = "brief", until: Long? = null,
        acknowledgement: ReaderPreferenceRegister.Revision? = null) = ReaderPreferenceRegister.decide(key,
        ReaderPreferenceRegister.Decision(status, mapOf("value" to value), 1, 2, until), "device",
        acknowledgedReset = acknowledgement, observedCounter = counter - 1)

    private fun candidate() = ReaderProfileRules.recordEvidence(null, key,
        mapOf("value" to "PRIVATE_CANDIDATE"), "PRIVATE_SESSION", 10)

    private fun put(file: File, state: NativeReaderPreferenceState.State, mutation: Pair<String, Any>? = null) = edit(file) { db ->
        val values = NativeReaderPreferenceState.values(state)
        mutation?.let { (column, value) ->
            when (value) {
                is String -> values.put(column, value)
                is Int -> values.put(column, value)
                is Long -> values.put(column, value)
                is Double -> values.put(column, value)
                else -> error("Unsupported test mutation")
            }
        }
        db.insertOrThrow("tb_reader_profile_items", null, values)
    }

    private fun legacy(file: File, value: String = "opaque", updated: Long = 2) = edit(file) { db ->
        db.insertOrThrow("tb_reader_profile_items", null, ContentValues().apply {
            put("profile_key", key); put("value_json", value); put("status", "confirmed")
            put("confidence", 0.5); put("evidence_count", 1); put("evidence_sessions_json", "[\"PRIVATE_SESSION\"]")
            put("created_at", 1L); put("updated_at", updated)
        })
    }

    private fun state(file: File): NativeReaderPreferenceState.State? = read(file) { db ->
        db.rawQuery("SELECT * FROM tb_reader_profile_items", null).use { row ->
            if (!row.moveToFirst()) null
            else {
                val state = requireNotNull(NativeReaderPreferenceState.parse(key, row.getString(row.getColumnIndexOrThrow("value_json"))))
                NativeReaderPreferenceState.validateProjection(row, state)
                assertFalse(row.moveToNext())
                state
            }
        }
    }

    private fun fixture(root: File, name: String, profiles: Boolean = true): File {
        val file = File(File(root, name).apply { mkdirs() }, "app_database.db")
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            val tables = setOf("tb_books", "tb_notes", "tb_reading_time", "tb_agent_actions", "tb_reading_sync_tombstones") +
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

    private fun assertRejectedWithoutChanges(incoming: File, local: File) {
        val source = sourceFiles(local)
        val staged = sourceFiles(incoming)
        assertThrows(IOException::class.java) { NativePortableProfileImport.prepare(incoming, local) }
        assertSourceUnchanged(local, source)
        assertSourceUnchanged(incoming, staged)
    }

    private fun sourceFiles(file: File) = file.parentFile!!.listFiles()!!.associate { it.name to it.readBytes() }

    private fun assertSourceUnchanged(file: File, before: Map<String, ByteArray>) {
        val after = sourceFiles(file)
        assertEquals(before.keys, after.keys)
        before.forEach { (name, bytes) -> assertArrayEquals("Source changed: $name", bytes, after.getValue(name)) }
    }

    private fun edit(file: File, use: (SQLiteDatabase) -> Unit) =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use(use)

    private fun <T> read(file: File, use: (SQLiteDatabase) -> T): T =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use(use)

    private fun withSandbox(test: (File) -> Unit) {
        val root = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
            "portable-preference-state-import-${UUID.randomUUID()}").apply { mkdirs() }
        try { test(root) } finally { root.deleteRecursively() }
    }
}
