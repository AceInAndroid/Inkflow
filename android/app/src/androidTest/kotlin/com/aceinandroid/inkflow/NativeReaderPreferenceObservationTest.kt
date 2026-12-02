package com.aceinandroid.inkflow

import android.content.Context
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aceinandroid.inkflow.ai.*
import com.aceinandroid.inkflow.core.*
import com.aceinandroid.inkflow.core.ai.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Real isolated v22 SQLite/actions; acceptance uses an in-memory transport, never a provider. */
@RunWith(AndroidJUnit4::class)
class NativeReaderPreferenceObservationTest {
    private val key = "outputStructure"

    @Test fun offAndInactiveOrMismatchedReaderNeverWriteOrResolveDeviceIdentity() = fixture {
        val session = open()
        assertNull(observe(enabled = false))
        assertEquals(0, identityReads)
        assertEmpty()
        assertNull(observe(sessionId = UUID.randomUUID().toString()))
        assertNull(observe(bookId = 43))
        session.pause()
        assertNull(observe())
        assertEquals(0, identityReads)
        assertEmpty()
    }

    @Test fun noTypedChoiceQuickQuestionsTranslationAndMissingReadingIdAreInert() = fixture {
        open()
        assertNull(observe(choice = null))
        assertNull(observe(sessionId = null))
        for (workload in listOf("reading.translate", "reading.wiki", "reading.atlas", "reading.notes", "provider.test"))
            assertNull(observe(workload = workload))
        assertEquals(0, identityReads)
        assertEmpty()
    }

    @Test fun threeReaderSessionsWithOneChatProduceOneCandidateWithoutPromptAdoption() = fixture {
        for (index in 1..3) {
            open()
            val id = observe(workload = if (index == 2) "reading.explain" else "reading.chat")
            assertNotNull(id)
            repeat(3) { assertNull(observe()) }
            assertEquals(index, state()!!.candidate!!.evidenceSessionIds.size)
            assertEquals(index == 3, state()!!.candidate!!.canSuggest)
            assertEquals(if (index == 3) "bullets" else null, profile.presentation(key).choice)
            assertTrue(profile.contextProjection().adoptedKeys.isEmpty())
            assertNull(NativeReaderPreferenceState.portable(state()!!))
            now++
        }
        assertEquals(3, profile.history().size)
        assertTrue(profile.history().all { it.kind == "profile.observe" })
        assertEquals(0L, state()!!.observedCounter)
        assertNull(state()!!.register)
    }

    @Test fun changingChatOrRequestIdInOneReaderCannotIncreaseWitnessCount() = fixture {
        open()
        observe()
        repeat(5) { now++; assertNull(observe()) }
        assertEquals(1, state()!!.candidate!!.evidenceSessionIds.size)
        assertEquals(1, count("tb_agent_actions"))
        assertNull(profile.presentation(key).choice)
    }

    @Test fun confirmedChoiceCannotBeDemotedByConflictingObservation() = fixture {
        profile.confirm(profile.expectation(key), "prose", "device", true)
        open()
        val before = hash()
        assertNull(observe())
        assertEquals(before, hash())
        assertEquals(listOf(key), profile.contextProjection().adoptedKeys)
        assertEquals("prose", profile.presentation(key).choice)
    }

    @Test fun rejectionIsKeyWideForNinetyDaysThenRequiresThreeFreshSessions() = fixture {
        profile.reject(profile.expectation(key), "bullets", "device", true)
        val until = state()!!.register!!.effective!!.rejectedUntil!!
        for (choice in ReadingOutputStructure.entries) {
            open()
            now = until - 1
            val before = hash()
            assertNull(observe(choice = choice))
            assertEquals(before, hash())
        }
        now = until
        for (index in 1..3) {
            open()
            assertNotNull(observe(choice = ReadingOutputStructure.PROSE))
            assertEquals(until, state()!!.candidate!!.createdAt!!)
            assertEquals(index == 3, state()!!.candidate!!.canSuggest)
            now++
        }
        assertTrue(profile.contextProjection().adoptedKeys.isEmpty())
        assertEquals("prose", profile.presentation(key).choice)
    }

    @Test fun observationUndoRestoresWitnessesAndInitialUndoRemovesOnlyLocalCandidate() = fixture {
        open()
        val first = observe()!!
        open()
        now++
        val second = observe()!!
        assertEquals(2, state()!!.candidate!!.evidenceSessionIds.size)
        assertEquals(NativeReadingUndoResult.CONFLICT, profile.undo(first, profile.expectation(key), "device", true))
        assertEquals(NativeReadingUndoResult.UNDONE, profile.undo(second, profile.expectation(key), "device", true))
        assertEquals(1, state()!!.candidate!!.evidenceSessionIds.size)
        assertEquals(NativeReadingUndoResult.UNDONE, profile.undo(first, profile.expectation(key), "device", true))
        assertNull(state())
        assertEquals(2, count("tb_agent_actions"))
        assertEquals(NativeReadingUndoResult.ALREADY_UNDONE, profile.undo(first, profile.expectation(key), "device", true))
    }

    @Test fun resetAndConfirmationUndoRestoreTheOriginalReadyCandidateWithMonotonicRevision() = fixture {
        repeat(3) { open(); observe(); now++ }
        val witnesses = state()!!.candidate!!.evidenceSessionIds
        val reset = profile.reset(profile.expectation(key), "device", true)
        assertNull(state()!!.candidate)
        assertEquals(NativeReadingUndoResult.UNDONE, profile.undo(reset, profile.expectation(key), "device", true))
        assertEquals(witnesses, state()!!.candidate!!.evidenceSessionIds)
        val revision = state()!!.observedCounter!!
        val confirm = profile.confirm(profile.expectation(key), "bullets", "device", true)
        assertEquals(listOf(key), profile.contextProjection().adoptedKeys)
        assertEquals(NativeReadingUndoResult.UNDONE, profile.undo(confirm, profile.expectation(key), "device", true))
        assertTrue(state()!!.observedCounter!! > revision)
        assertEquals(witnesses, state()!!.candidate!!.evidenceSessionIds)
        assertTrue(profile.contextProjection().adoptedKeys.isEmpty())
    }

    @Test fun staleResetFenceAndThirtyDayExpiryRefuseObservationUndo() = fixture {
        open()
        val id = observe()!!
        val expected = profile.expectation(key)
        db.execSQL("INSERT INTO tb_reading_sync_tombstones (entity_type, entity_id, device_id, book_id, deleted_at) VALUES (?, ?, ?, 0, 5)",
            arrayOf(NativePortableProfileResets.ENTITY, key, "remote-reset"))
        val before = hash()
        assertEquals(NativeReadingUndoResult.CONFLICT, profile.undo(id, expected, "device", true))
        assertEquals(before, hash())
        now += 30L * 24 * 60 * 60 * 1000
        assertEquals(NativeReadingUndoResult.EXPIRED, profile.undo(id, profile.expectation(key), "device", true))
    }

    @Test fun failedJournalInsertRollsBackCandidateAndNativeObserverDoesNotBlockSend() = fixture {
        open()
        db.execSQL("CREATE TRIGGER stop_profile_observe BEFORE INSERT ON tb_agent_actions BEGIN SELECT RAISE(ABORT, 'fixture abort'); END")
        val before = hash()
        try { observe(); fail("Expected SQLite failure") } catch (_: android.database.SQLException) { }
        assertEquals(before, hash())
        var delivered = 0
        runBlocking {
            AiRequestGateway(registry(), AiStreamTransport { _, _, _ -> delivered++; AiTokenUsage(1, 1) },
                acceptanceObserver = NativeReaderPreferenceObserver(store, { true }, { "device" }))
                .execute(request()) { }
        }
        assertEquals(1, delivered)
        assertEquals(before, hash())
    }

    @Test fun observationJournalHasTypedProvenanceAndTamperingCannotBecomeUndoAuthority() = fixture {
        open()
        val id = observe()!!
        val action = ReadingSql.rows(db, "tb_agent_actions", "id = ?", arrayOf(id)).single()
        val raw = action.getString("after_snapshot")
        assertFalse(raw.contains("PRIVATE_PROMPT"))
        assertTrue(action.isNull("book_id"))
        val changed = JSONObject(raw)
        changed.getJSONObject("profileAction").getJSONObject("observation").put("outputStructure", "prose")
        db.execSQL("UPDATE tb_agent_actions SET after_snapshot = ?, after_hash = ? WHERE id = ?",
            arrayOf(changed.toString(), ReadingSql.hash(changed), id))
        assertEquals(NativeReadingUndoResult.UNSUPPORTED, profile.undo(id, profile.expectation(key), "device", true))
        assertTrue(profile.history().isEmpty())
    }

    @Test fun aRestoredReaderUuidDoesNotBecomeANewWitnessAndOldPauseCannotRevokeIt() = fixture {
        val old = open()
        observe()
        val restored = NativeReadingSessions.open(42, old.id).also { it.resume() }
        active = restored
        old.pause()
        old.close()
        now++
        assertNull(observe())
        assertEquals(listOf(restored.id), state()!!.candidate!!.evidenceSessionIds)
        assertEquals(1, count("tb_agent_actions"))
    }

    @Test fun disablingBetweenAcceptanceAndFinalGateCheckCollectsNothing() = fixture {
        open()
        var checks = 0
        runBlocking {
            AiRequestGateway(registry(), AiStreamTransport { _, _, _ -> AiTokenUsage(1, 1) },
                acceptanceObserver = AiRequestAcceptanceObserver { accepted ->
                    assertNull(profile.observeAccepted(accepted, { ++checks == 1 }) { identityReads++; "device" })
                }).execute(request()) { }
        }
        assertEquals(2, checks)
        assertEquals(0, identityReads)
        assertEmpty()
    }

    @Test fun observationAndUndoKeepRetainedResetFencesAndRevisionCeiling() = fixture {
        profile.confirm(profile.expectation(key), "prose", "device", true)
        db.execSQL("INSERT INTO tb_reading_sync_tombstones (entity_type, entity_id, device_id, book_id, deleted_at) VALUES (?, ?, ?, 0, 50)",
            arrayOf(NativePortableProfileResets.ENTITY, key, "remote-reset"))
        open()
        val action = observe()!!
        assertEquals(ReaderPreferenceRegister.Operation.RESET, state()!!.register!!.operation)
        assertEquals(50L, state()!!.observedCounter)
        assertEquals(NativeReadingUndoResult.UNDONE, profile.undo(action, profile.expectation(key), "device", true))
        assertNull(state()!!.candidate)
        assertEquals(50L, state()!!.observedCounter)
        assertEquals(ReaderPreferenceRegister.Operation.RESET, state()!!.register!!.operation)
        assertTrue(profile.contextProjection().adoptedKeys.isEmpty())
    }

    @Test fun candidateAndObservationJournalAreRemovedFromPortableDatabaseIncludingFreePages() = fixture {
        val session = open()
        val id = observe()!!
        val path = File(db.path)
        store.close()
        NativePortableDatabaseSnapshot.withSnapshot(path, File(context.cacheDir, "portable")) { snapshot ->
            SQLiteDatabase.openDatabase(snapshot.path, null, SQLiteDatabase.OPEN_READONLY).use { portable ->
                assertTrue(ReadingSql.rows(portable, "tb_reader_profile_items", "1", emptyArray()).isEmpty())
                assertTrue(ReadingSql.rows(portable, "tb_agent_actions", "1", emptyArray()).isEmpty())
            }
            val bytes = snapshot.readBytes().toString(Charsets.ISO_8859_1)
            for (privateValue in listOf(session.id, id, "profileAction", "native.reading:profile.observe"))
                assertFalse("Private observation survived export", bytes.contains(privateValue))
        }
    }

    @Test fun unknownStateAndImportedReplaceConstraintCannotDestroyExistingProfiles() = fixture {
        profile.confirm(profile.expectation(key), "prose", "device", true)
        val state = state()!!
        val unknown = JSONObject(NativeReaderPreferenceState.encode(state)).put("schemaVersion", 999).toString()
        db.execSQL("UPDATE tb_reader_profile_items SET value_json = ? WHERE profile_key = ?", arrayOf(unknown, key))
        open()
        val before = hash()
        val observer = NativeReaderPreferenceObserver(store, { true }, { "device" })
        runBlocking { AiRequestGateway(registry(), AiStreamTransport { _, _, _ -> AiTokenUsage(1, 1) },
            acceptanceObserver = observer).execute(request()) { } }
        assertEquals(before, hash())
        db.execSQL("DELETE FROM tb_reader_profile_items")
        val sql = db.rawQuery("SELECT sql FROM sqlite_master WHERE type = 'table' AND name = 'tb_reader_profile_items'", null)
            .use { check(it.moveToFirst()); it.getString(0) }
        db.execSQL("DROP TABLE tb_reader_profile_items")
        db.execSQL(sql.substringBeforeLast(")") + ", UNIQUE(status) ON CONFLICT REPLACE)")
        val candidate = ReaderProfileRules.recordEvidence(null, "teachingStyle", mapOf("style" to "direct"), "local", now)
        db.insertOrThrow("tb_reader_profile_items", null, NativeReaderPreferenceState.values(
            NativeReaderPreferenceState.create("teachingStyle", null, 0, candidate)))
        val unchanged = hash()
        try { observe(); fail("Expected abort on imported UNIQUE constraint") } catch (_: android.database.SQLException) { }
        assertEquals(unchanged, hash())
    }

    @Test fun observationHistoryKeepsLatestTwoHundredAndLatestRemainsUndoable() = fixture {
        open()
        val ids = List(215) { index ->
            now++
            observe(choice = ReadingOutputStructure.entries[index % 2])!!
        }
        assertEquals(ids.takeLast(200).reversed(), observationIds())
        assertEquals(ids.takeLast(200).toSet(), profile.history().map { it.id }.toSet())
        assertEquals(NativeReadingUndoResult.MISSING, profile.undo(ids.first(), profile.expectation(key), "device", true))
        assertEquals(NativeReadingUndoResult.UNDONE, profile.undo(ids.last(), profile.expectation(key), "device", true))
        assertEquals(mapOf("structure" to "prose"), ReaderProfileCodec.encode(state()!!.candidate!!)["value"])
        assertEquals(listOf(active!!.id), state()!!.candidate!!.evidenceSessionIds)
    }

    @Test fun sameTimestampPruningUsesRowidAndPreservesForeignUnknownAndOtherDomains() = fixture {
        open()
        val first = observe()!!
        val original = ReadingSql.rows(db, "tb_agent_actions", "id = ?", arrayOf(first)).single()
        val protected = listOf(
            Triple("book-action", "artifact", "native.reading:manual"),
            Triple("coach-action", "goal", "native.reading:coach.saveGoal"),
            Triple("mystery-action", "artifact", "native.reading:mystery.resolve"),
            Triple("foreign-profile", "profile", "foreign:profile.observe"),
            Triple("future-profile", "profile", "native.reading:profile.future"),
            Triple("future-action-type", "future", "native.reading:profile.observe"),
            Triple("other-type-profile-prefix", "artifact", "native.reading:profile.observe"),
            Triple("book-scoped-profile", "profile", "native.reading:profile.observe"),
        ).map { (id, type, session) ->
            JSONObject(original.toString()).put("id", id).put("action_type", type).put("session_id", session)
                .put("created_at", now - 2).put("expires_at", now - 1).apply {
                    if (id == "book-scoped-profile" || type == "goal" || type == "artifact") put("book_id", 42L)
                }
        }
        // Future imports can contain action types beyond this installed schema's CHECK vocabulary.
        db.execSQL("PRAGMA ignore_check_constraints = ON")
        try { protected.forEach { db.insertOrThrow("tb_agent_actions", null, ReadingSql.values(it)) } }
        finally { db.execSQL("PRAGMA ignore_check_constraints = OFF") }
        db.insertOrThrow("tb_agent_actions", null, ReadingSql.values(JSONObject(original.toString())
            .put("id", "expired-local-profile").put("created_at", now - 2).put("expires_at", now - 1)))
        val ids = listOf(first) + List(215) { index ->
            observe(choice = ReadingOutputStructure.entries[(index + 1) % 2])!!
        }
        assertEquals(ids.takeLast(200).reversed(), observationIds())
        protected.forEach { expected ->
            val actual = ReadingSql.rows(db, "tb_agent_actions", "id = ?", arrayOf(expected.getString("id"))).single()
            assertEquals(ReadingSql.hash(expected), ReadingSql.hash(actual))
        }
        assertTrue(ReadingSql.rows(db, "tb_agent_actions", "id = 'expired-local-profile'", emptyArray()).isEmpty())
        assertEquals(200 + protected.size, count("tb_agent_actions"))
        assertEquals(NativeReadingUndoResult.UNDONE, profile.undo(ids.last(), profile.expectation(key), "device", true))
    }

    @Test fun prunedDecisionAndResetJournalsAreNotNeededForRegistersCeilingsOrResetFences() = fixture {
        val depth = "explanationDepth"
        val confirm = profile.confirm(profile.expectation(depth), "brief", "device", true)
        val depthState = state(depth)!!.copyFields()
        db.execSQL("INSERT INTO tb_reading_sync_tombstones (entity_type, entity_id, device_id, book_id, deleted_at) VALUES (?, ?, ?, 0, 50)",
            arrayOf(NativePortableProfileResets.ENTITY, key, "remote-reset"))
        val reset = profile.reset(profile.expectation(key), "device", true)
        val register = ReaderPreferenceRegister.encode(state()!!.register!!)
        val ceiling = state()!!.observedCounter
        val resetRevision = state()!!.register!!.revision
        val fences = ReadingSql.hash(ReadingSql.array(ReadingSql.rows(db, "tb_reading_sync_tombstones", "1", emptyArray())))
        open()
        val ids = List(215) { index -> observe(choice = ReadingOutputStructure.entries[index % 2])!! }
        assertEquals(ids.takeLast(200).reversed(), observationIds())
        for (id in listOf(confirm, reset))
            assertTrue(ReadingSql.rows(db, "tb_agent_actions", "id = ?", arrayOf(id)).isEmpty())
        assertEquals(depthState, state(depth)!!.copyFields())
        assertEquals(listOf(depth), profile.contextProjection().adoptedKeys)
        assertEquals(register, ReaderPreferenceRegister.encode(state()!!.register!!))
        assertEquals(ceiling, state()!!.observedCounter)
        assertEquals(NativeReadingUndoResult.UNDONE, profile.undo(ids.last(), profile.expectation(key), "device", true))
        assertEquals(register, ReaderPreferenceRegister.encode(state()!!.register!!))
        assertEquals(ceiling, state()!!.observedCounter)
        profile.confirm(profile.expectation(key), "prose", "device", true)
        assertTrue(state()!!.observedCounter!! > ceiling!!)
        assertEquals(resetRevision, state()!!.register!!.acknowledgedReset)
        assertEquals(listOf(depth, key), profile.contextProjection().adoptedKeys)
        assertEquals(fences, ReadingSql.hash(ReadingSql.array(ReadingSql.rows(db, "tb_reading_sync_tombstones", "1", emptyArray()))))
    }

    @Test fun ordinaryBookJournalCannotExpireOrCapGlobalProfileHistory() = fixture {
        open()
        val first = observe()!!
        val original = ReadingSql.rows(db, "tb_agent_actions", "id = ?", arrayOf(first)).single()
        repeat(205) { index ->
            db.insertOrThrow("tb_agent_actions", null, ReadingSql.values(JSONObject(original.toString())
                .put("id", "global-profile-$index").put("expires_at", now - 1)))
        }
        val before = ReadingSql.hash(ReadingSql.array(ReadingSql.rows(db, "tb_agent_actions", "action_type = 'profile'", emptyArray())))
        db.execSQL("INSERT INTO tb_books (id, title, is_deleted) VALUES (42, 'Book', 0)")
        NativeReadingActions(store) { now }.saveAiNote(42, "Note", "Body", null,
            ReadingContextSnapshot("Book", "Author", "Chapter"), userAuthorized = true)
        assertEquals(before, ReadingSql.hash(ReadingSql.array(ReadingSql.rows(db, "tb_agent_actions", "action_type = 'profile'", emptyArray()))))
        assertEquals(206, observationIds().size)
        assertEquals(1, ReadingSql.rows(db, "tb_agent_actions", "action_type = 'note'", emptyArray()).size)
    }

    private fun registry() = AiProviderRegistry(listOf(RegisteredAiProvider("fixture", "Fixture",
        AiProviderConfig(model = "fixture", apiKey = "dummy"))), "fixture", "fixture")

    private inner class Fixture(val context: Context) {
        val store = BookStore(context)
        val db get() = store.writableDatabase
        var now = 1_000_000L
        var identityReads = 0
        val profile = NativeReadingActions(store) { now }.readerPreferences
        var active: NativeReadingSessions.Session? = null
        fun open(): NativeReadingSessions.Session {
            active?.close()
            return NativeReadingSessions.open(42, NativeReadingSessions.newId()).also { active = it; it.resume() }
        }
        fun request(sessionId: String? = active?.id, bookId: Long = 42,
            choice: ReadingOutputStructure? = ReadingOutputStructure.BULLETS, workload: String = "reading.chat") =
            AiRequest(UUID.randomUUID().toString(), workload, ReadingContextSnapshot("Book", "Author", "Chapter"),
                "PRIVATE_PROMPT", userAuthorized = true, bookId = bookId, readingSessionId = sessionId, outputStructure = choice)
        fun observe(enabled: Boolean = true, sessionId: String? = active?.id, bookId: Long = 42,
            choice: ReadingOutputStructure? = ReadingOutputStructure.BULLETS, workload: String = "reading.chat"): String? {
            var action: String? = null
            runBlocking {
                AiRequestGateway(registry(), AiStreamTransport { _, _, _ -> AiTokenUsage(1, 1) },
                    acceptanceObserver = AiRequestAcceptanceObserver { accepted ->
                        action = profile.observeAccepted(accepted, { enabled }) { identityReads++; "device" }
                    }).execute(request(sessionId, bookId, choice, workload)) { }
            }
            return action
        }
        fun observationIds(): List<String> = db.rawQuery("""SELECT id FROM tb_agent_actions
            WHERE action_type = 'profile' AND book_id IS NULL AND session_id = 'native.reading:profile.observe'
            ORDER BY created_at DESC, rowid DESC""", null).use { rows ->
            buildList { while (rows.moveToNext()) add(rows.getString(0)) }
        }
        fun count(table: String) = ReadingSql.rows(db, table, "1", emptyArray()).size
        fun state(profileKey: String = key): NativeReaderPreferenceState.State? = db.rawQuery(
            "SELECT * FROM tb_reader_profile_items WHERE profile_key = ?", arrayOf(profileKey)).use {
            if (!it.moveToFirst()) null else NativeReaderPreferenceState.parse(profileKey, it.getString(it.getColumnIndexOrThrow("value_json")))!!.also { state ->
                NativeReaderPreferenceState.validateProjection(it, state)
            }
        }
        fun hash() = ReadingSql.hash(JSONObject().apply {
            listOf("tb_reader_profile_items", "tb_agent_actions", "tb_reading_sync_tombstones").forEach {
                put(it, ReadingSql.array(ReadingSql.rows(db, it, "1", emptyArray())))
            }
        })
        fun assertEmpty() { assertEquals(0, count("tb_reader_profile_items")); assertEquals(0, count("tb_agent_actions")) }
    }

    private fun fixture(block: Fixture.() -> Unit) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(target.cacheDir, "profile-observe-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = File(root, "files").apply { mkdirs() }
            override fun getDatabasePath(name: String) = File(root, "databases/$name").apply { parentFile!!.mkdirs() }
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?): SQLiteDatabase =
                SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, handler: DatabaseErrorHandler?): SQLiteDatabase =
                SQLiteDatabase.openDatabase(getDatabasePath(name).path, factory, SQLiteDatabase.CREATE_IF_NECESSARY, handler)
        }
        val f = Fixture(context)
        try { f.block() } finally { f.active?.close(); f.store.close(); root.deleteRecursively() }
    }
}
