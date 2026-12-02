package com.aceinandroid.inkflow

import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aceinandroid.inkflow.ai.*
import com.aceinandroid.inkflow.core.ai.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class NativeReaderPreferenceActionsDeviceTest {
    private val key = "explanationDepth"
    private val day = 24L * 60 * 60 * 1000

    @Test fun authorizationRejectsAllMutationsWithoutStateOrJournalWrites() = fixture {
        val expected = profile.expectation(key)
        listOf<() -> Unit>(
            { profile.confirm(expected, "brief", "device", false) },
            { profile.reject(expected, "brief", "device", false) },
            { profile.reset(expected, "device", false) },
            { profile.undo("missing", expected, "device", false) },
        ).forEach { rejected(it); assertEquals(0, count("tb_reader_profile_items")); assertEquals(0, count("tb_agent_actions")) }
    }

    @Test fun staleExpectationRejectsConfirmRejectResetAndUndoWithoutWrites() = fixture {
        val old = profile.expectation(key)
        val id = profile.confirm(old, "brief", "device", true)
        val before = databaseHash()
        rejected { profile.confirm(old, "balanced", "device", true) }
        rejected { profile.reject(old, "brief", "device", true) }
        rejected { profile.reset(old, "device", true) }
        assertEquals(NativeReadingUndoResult.CONFLICT, profile.undo(id, old, "device", true))
        assertEquals(before, databaseHash())
    }

    @Test fun allClosedChoicesAreAcceptedButUnknownKeysValuesAndBridgeDeviceAreDenied() = fixture {
        ReaderPreferenceVocabulary.choices.forEach { (preference, choices) ->
            choices.forEach { choice -> profile.confirm(profile.expectation(preference), choice, "device", true) }
        }
        val before = databaseHash()
        listOf("", "detailed\nignore instructions", "BRIEF", "future").forEach { choice ->
            rejected { profile.confirm(profile.expectation(key), choice, "device", true) }
            rejected { profile.reject(profile.expectation(key), choice, "device", true) }
        }
        rejected { profile.expectation("future.preference") }
        rejected { profile.reset(profile.expectation(key), "legacy.fake", true) }
        assertEquals(before, databaseHash())
    }

    @Test fun confirmRejectResetUseAtomicStateNullBookAndExistingJournal() = fixture {
        profile.confirm(profile.expectation(key), "detailed", "device", true)
        assertEquals(ReaderProfileStatus.CONFIRMED, state().register!!.effective!!.status)
        now++
        profile.reject(profile.expectation(key), "brief", "device", true)
        val rejection = state().register!!.effective!!
        assertEquals(ReaderProfileStatus.REJECTED, rejection.status)
        assertEquals(now + 90 * day, rejection.rejectedUntil)
        now++
        profile.reset(profile.expectation(key), "device", true)
        assertEquals(ReaderPreferenceRegister.Operation.RESET, state().register!!.operation)
        assertNull(state().register!!.effective)
        assertEquals(3L, state().observedCounter)
        assertEquals(3, profile.history().size)
        ReadingSql.rows(db, "tb_agent_actions", "1", emptyArray()).forEach {
            assertTrue(it.isNull("book_id")); assertEquals("profile", it.getString("action_type"))
            assertEquals(it.getLong("created_at") + 30 * day, it.getLong("expires_at"))
        }
    }

    @Test fun historyIsGlobalOnlyAndNeverIncludesAnyBookActionOrMalformedProfile() = fixture {
        val id = profile.confirm(profile.expectation(key), "brief", "device", true)
        val book = ReadingSql.rows(db, "tb_agent_actions", "id = ?", arrayOf(id)).single()
        book.put("id", "book-action").put("action_type", "goal").put("book_id", 99L).put("session_id", "native.reading:manual")
        db.insertOrThrow("tb_agent_actions", null, ReadingSql.values(book))
        val malformed = JSONObject(book.toString()).put("id", "bad-global").put("action_type", "profile")
            .put("book_id", JSONObject.NULL).put("after_snapshot", "bad-json").put("session_id", "native.reading:profile.confirm")
        db.insertOrThrow("tb_agent_actions", null, ReadingSql.values(malformed))
        assertEquals(listOf(id), profile.history().map { it.id })
        assertEquals(listOf("book-action"), actions.history(99).map { it.id })
        assertTrue(actions.history(100).isEmpty())
        assertEquals(NativeReadingUndoResult.UNSUPPORTED, actions.undo(id))
        val before = databaseHash()
        assertEquals(NativeReadingUndoResult.UNSUPPORTED, profile.undo("book-action", profile.expectation(key), "device", true))
        assertEquals(before, databaseHash())
    }

    @Test fun undoInitialConfirmationCreatesResetInsteadOfDeletingOrRewinding() = fixture {
        val id = profile.confirm(profile.expectation(key), "brief", "device", true)
        assertEquals(NativeReadingUndoResult.UNDONE, profile.undo(id, profile.expectation(key), "device", true))
        assertEquals(2L, state().register!!.revision!!.counter)
        assertEquals(ReaderPreferenceRegister.Operation.RESET, state().register!!.operation)
        assertEquals(2L, state().observedCounter)
        assertEquals("undone", profile.history().single().status)
        assertEquals(NativeReadingUndoResult.ALREADY_UNDONE, profile.undo(id, profile.expectation(key), "device", true))
    }

    @Test fun undoResetRestoresOriginalDecisionWithNewRevisionAcknowledgingReset() = fixture {
        profile.confirm(profile.expectation(key), "detailed", "device", true)
        val original = state().register!!.effective!!
        now++
        val reset = profile.reset(profile.expectation(key), "device", true)
        val fence = state().register!!.revision
        now++
        assertEquals(NativeReadingUndoResult.UNDONE, profile.undo(reset, profile.expectation(key), "device", true))
        val restored = state().register!!
        assertEquals(3L, restored.revision!!.counter)
        assertEquals(fence, restored.acknowledgedReset)
        assertEquals(original.decidedAt, restored.effective!!.decidedAt)
        assertEquals(original.value, restored.effective!!.value)
    }

    @Test fun undoAfterRejectionExpiredRetainsOriginalNinetyDayExpiry() = fixture {
        profile.reject(profile.expectation(key), "brief", "device", true)
        val previous = state().register!!.effective!!
        now += 91 * day
        val confirmation = profile.confirm(profile.expectation(key), "detailed", "device", true)
        now++
        assertEquals(NativeReadingUndoResult.UNDONE, profile.undo(confirmation, profile.expectation(key), "device", true))
        val restored = state().register!!.effective!!
        assertEquals(ReaderProfileStatus.REJECTED, restored.status)
        assertEquals(previous.rejectedUntil, restored.rejectedUntil)
        assertEquals(previous.decidedAt, restored.decidedAt)
        assertTrue(restored.rejectedUntil!! < now)
    }

    @Test fun undoAtThirtyDayBoundaryFailsWithoutWritesAndHistoryOmitsIt() = fixture {
        val id = profile.confirm(profile.expectation(key), "brief", "device", true)
        val expected = profile.expectation(key)
        now += 30 * day
        val before = databaseHash()
        assertEquals(NativeReadingUndoResult.EXPIRED, profile.undo(id, expected, "device", true))
        assertTrue(profile.history().isEmpty())
        assertEquals(before, databaseHash())
    }

    @Test fun exactStateAndProjectionConflictsCannotBeRestored() = fixture {
        val id = profile.confirm(profile.expectation(key), "brief", "device", true)
        val expected = profile.expectation(key)
        val current = state()
        put(NativeReaderPreferenceState.create(key, current.register, 500))
        val changed = databaseHash()
        assertEquals(NativeReadingUndoResult.CONFLICT, profile.undo(id, expected, "device", true))
        assertEquals(NativeReadingUndoResult.CONFLICT, profile.undo(id, profile.expectation(key), "device", true))
        assertEquals(changed, databaseHash())
        db.execSQL("UPDATE tb_reader_profile_items SET evidence_count = 2 WHERE profile_key = ?", arrayOf(key))
        val malformed = databaseHash()
        assertEquals(NativeReadingUndoResult.UNSUPPORTED, profile.undo(id, expected, "device", true))
        assertEquals(malformed, databaseHash())
    }

    @Test fun resetMarkerOnlyChangeInvalidatesExpectationAndUndoHash() = fixture {
        val id = profile.confirm(profile.expectation(key), "brief", "device", true)
        val beforeMarker = profile.expectation(key)
        marker(80)
        val afterMarker = profile.expectation(key)
        assertNotEquals(beforeMarker, afterMarker)
        val before = databaseHash()
        rejected { profile.reset(beforeMarker, "device", true) }
        assertEquals(NativeReadingUndoResult.CONFLICT, profile.undo(id, afterMarker, "device", true))
        assertEquals(before, databaseHash())
        profile.confirm(afterMarker, "balanced", "device", true)
        val current = state().register!!
        assertEquals(81L, current.revision!!.counter)
        assertEquals(80L, current.acknowledgedReset!!.counter)
        assertTrue(current.acknowledgedReset!!.deviceId.startsWith("legacy."))
    }

    @Test fun decisionsRetainObservedCounterAndAcknowledgeKnownReset() = fixture {
        val reset = ReaderPreferenceRegister.reset(key, "remote")
        put(NativeReaderPreferenceState.create(key, reset, 999))
        profile.reject(profile.expectation(key), "brief", "device", true)
        assertEquals(1000L, state().observedCounter)
        assertEquals(reset.revision, state().register!!.acknowledgedReset)
        val id = profile.reset(profile.expectation(key), "device", true)
        assertEquals(NativeReadingUndoResult.UNDONE, profile.undo(id, profile.expectation(key), "device", true))
        assertEquals(1002L, state().observedCounter)
    }

    @Test fun overflowFailsDecisionsResetAndUndoWithoutWrites() = fixture {
        val reset = ReaderPreferenceRegister.reset(key, "remote")
        put(NativeReaderPreferenceState.create(key, reset, Long.MAX_VALUE))
        val expected = profile.expectation(key)
        val before = databaseHash()
        rejected { profile.confirm(expected, "brief", "device", true) }
        rejected { profile.reject(expected, "brief", "device", true) }
        rejected { profile.reset(expected, "device", true) }
        assertEquals(before, databaseHash())
    }

    @Test fun undoRevisionOverflowFailsWithOriginalActionStillApplied() = fixture {
        put(NativeReaderPreferenceState.create(key, ReaderPreferenceRegister.reset(key, "remote"), Long.MAX_VALUE - 1))
        val id = profile.confirm(profile.expectation(key), "brief", "device", true)
        val before = databaseHash()
        assertEquals(NativeReadingUndoResult.UNSUPPORTED, profile.undo(id, profile.expectation(key), "device", true))
        assertEquals(before, databaseHash())
        assertEquals("applied", profile.history().single().status)
    }

    @Test fun malformedUnknownAndLegacyRowsCannotBeErasedOrUpgraded() = fixture {
        val known = NativeReaderPreferenceState.create(key, ReaderPreferenceRegister.reset(key, "remote"), 1)
        val raw = NativeReaderPreferenceState.encode(known)
        listOf("legacy opaque", "{}", raw.replace("\"schemaVersion\":1", "\"schemaVersion\":9"),
            raw.replace("\"observedCounter\":1", "\"observedCounter\":0"), raw.dropLast(1)).forEach { malformed ->
            put(known)
            db.execSQL("UPDATE tb_reader_profile_items SET value_json = ? WHERE profile_key = ?", arrayOf(malformed, key))
            val before = databaseHash()
            rejected { profile.expectation(key) }
            rejected { profile.reset(NativeReaderPreferenceExpectation(key, "forged"), "device", true) }
            assertEquals(before, databaseHash())
            assertEquals(0, count("tb_agent_actions"))
        }
    }

    @Test fun supportedRegisterWithOpaqueValueFailsClosed() = fixture {
        val opaque = ReaderPreferenceRegister.decide(key, ReaderPreferenceRegister.Decision(ReaderProfileStatus.CONFIRMED,
            mapOf("instructions" to "not a typed preference"), 1, 1), "remote")
        put(NativeReaderPreferenceState.create(key, opaque, 1))
        val before = databaseHash()
        rejected { profile.expectation(key) }
        rejected { profile.reset(NativeReaderPreferenceExpectation(key, "forged"), "device", true) }
        assertEquals(before, databaseHash())
    }

    @Test fun unknownTamperedJournalNeverRestoresGenericScopes() = fixture {
        val id = profile.confirm(profile.expectation(key), "brief", "device", true)
        val row = ReadingSql.rows(db, "tb_agent_actions", "id = ?", arrayOf(id)).single()
        val expected = profile.expectation(key)
        val originalAfter = row.getString("after_snapshot")
        val originalBefore = row.getString("before_snapshot")
        val tampered = listOf(
            "not json" to originalBefore,
            originalAfter.replace("\"version\":1", "\"version\":7") to originalBefore,
            originalAfter.replace("tb_reader_profile_items", "tb_books") to originalBefore,
            originalAfter to originalBefore.replace("\"rows\":[]", "\"rows\":[{\"id\":99}]"),
            originalAfter.replace("\"profileAction\":{", "\"profileAction\":{\"kind\":\"reset\",") to originalBefore,
        )
        tampered.forEach { (after, before) ->
            db.update("tb_agent_actions", ContentValues().apply {
                put("after_snapshot", after); put("before_snapshot", before)
                put("after_hash", runCatching { ReadingSql.hash(JSONObject(after)) }.getOrDefault("bad"))
            }, "id = ?", arrayOf(id))
            val captured = databaseHash()
            assertEquals(NativeReadingUndoResult.UNSUPPORTED, profile.undo(id, expected, "device", true))
            assertEquals(NativeReadingUndoResult.UNSUPPORTED, actions.undo(id))
            assertTrue(profile.history().isEmpty())
            assertEquals(captured, databaseHash())
        }
    }

    @Test fun wrongKeyAndForgedBookScopeCannotAuthorizeUndo() = fixture {
        val id = profile.confirm(profile.expectation(key), "brief", "device", true)
        val before = databaseHash()
        assertEquals(NativeReadingUndoResult.UNSUPPORTED, profile.undo(id, profile.expectation("teachingStyle"), "device", true))
        assertEquals(before, databaseHash())
        db.execSQL("UPDATE tb_agent_actions SET book_id = 123 WHERE id = ?", arrayOf(id))
        val forged = databaseHash()
        assertEquals(NativeReadingUndoResult.UNSUPPORTED, profile.undo(id, profile.expectation(key), "device", true))
        assertTrue(profile.history().isEmpty())
        assertEquals(forged, databaseHash())
    }

    @Test fun sqliteJournalAbortRollsBackStateAndJournalAtomically() = fixture {
        db.execSQL("""CREATE TRIGGER stop_profile_action BEFORE INSERT ON tb_agent_actions
            WHEN NEW.action_type = 'profile' BEGIN SELECT RAISE(ABORT, 'test journal abort'); END""")
        val before = databaseHash()
        rejected { profile.confirm(profile.expectation(key), "brief", "device", true) }
        assertEquals(before, databaseHash())
        db.execSQL("DROP TRIGGER stop_profile_action")
        val id = profile.confirm(profile.expectation(key), "brief", "device", true)
        db.execSQL("""CREATE TRIGGER stop_profile_undo BEFORE UPDATE ON tb_agent_actions
            WHEN NEW.action_type = 'profile' BEGIN SELECT RAISE(ABORT, 'test undo abort'); END""")
        val applied = databaseHash()
        rejected { profile.undo(id, profile.expectation(key), "device", true) }
        assertEquals(applied, databaseHash())
    }

    @Test fun expectationHistoryMutationAndUndoAllContendOnRestoreGate() = fixture {
        val id = profile.confirm(profile.expectation(key), "brief", "device", true)
        val expected = profile.expectation(key)
        listOf<() -> Unit>(
            { profile.expectation(key) }, { profile.history() },
            { profile.confirm(expected, "balanced", "device", true) },
            { profile.undo(id, expected, "device", true) },
        ).forEach { operation ->
            lateinit var worker: Worker
            val started = CountDownLatch(1)
            NativeLibraryMutationGate.withLock {
                worker = Worker { started.countDown(); operation() }
                assertTrue(started.await(10, TimeUnit.SECONDS))
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                while (worker.thread.state != Thread.State.BLOCKED && worker.thread.isAlive && System.nanoTime() < deadline) Thread.yield()
                assertEquals(Thread.State.BLOCKED, worker.thread.state)
            }
            worker.finish()
        }
    }

    @Test fun twoConcurrentDecisionsSharingExpectationOnlyCommitOneJournal() = fixture {
        val expected = profile.expectation(key)
        val ready = CountDownLatch(2)
        val release = CountDownLatch(1)
        val results = java.util.Collections.synchronizedList(mutableListOf<Boolean>())
        val workers = listOf("brief", "detailed").map { choice -> Worker {
            ready.countDown(); check(release.await(10, TimeUnit.SECONDS))
            results += runCatching { profile.confirm(expected, choice, "device", true) }.isSuccess
        } }
        try { assertTrue(ready.await(10, TimeUnit.SECONDS)) } finally { release.countDown() }
        workers.forEach { it.finish() }
        assertEquals(listOf(false, true), results.sorted())
        assertEquals(1, count("tb_agent_actions"))
        assertEquals(1L, state().observedCounter)
    }

    @Test fun portableSanitizerRemovesBothSnapshotsMetadataWitnessBytesAndPreservesBookAction() = fixture {
        val candidate = ReaderProfileRules.recordEvidence(null, key, mapOf("depth" to "brief"),
            "PRIVATE_CANDIDATE_WITNESS", now, explicit = true)
        put(NativeReaderPreferenceState.create(key, null, 0, candidate))
        marker(7, "retained-reset-device")
        val id = profile.confirm(profile.expectation(key), "brief", "device", true)
        val action = ReadingSql.rows(db, "tb_agent_actions", "id = ?", arrayOf(id)).single()
        val before = JSONObject(action.getString("before_snapshot")).put("privateBeforeWitness", "PRIVATE_BEFORE_ACTION".repeat(100))
        val after = JSONObject(action.getString("after_snapshot"))
        after.getJSONObject("profileAction").put("markerWitness", "PRIVATE_METADATA_MARKER".repeat(100))
        after.put("privateAfterWitness", "PRIVATE_AFTER_ACTION".repeat(100))
        db.update("tb_agent_actions", ContentValues().apply {
            put("before_snapshot", before.toString()); put("after_snapshot", after.toString())
        }, "id = ?", arrayOf(id))
        db.insertOrThrow("tb_agent_actions", null, ContentValues().apply {
            put("id", "unrelated-book-action"); put("action_type", "goal"); put("target_id", "goal")
            put("book_id", 99L); put("before_snapshot", "{}"); put("after_snapshot", "{}")
            put("after_hash", "hash"); put("session_id", "native.reading:manual"); put("created_at", now); put("expires_at", now + 30 * day)
        })
        val path = context.getDatabasePath("app_database.db")
        store.close()
        val sourceBytes = path.readBytes()
        assertTrue(sourceBytes.toString(Charsets.ISO_8859_1).contains("PRIVATE_METADATA_MARKER"))
        NativePortableDatabaseSnapshot.withSnapshot(path, File(context.cacheDir, "portable")) { copy ->
            SQLiteDatabase.openDatabase(copy.path, null, SQLiteDatabase.OPEN_READONLY).use { portable ->
                val records = ReadingSql.rows(portable, "tb_agent_actions", "1", emptyArray())
                assertEquals(listOf("unrelated-book-action"), records.map { it.getString("id") })
                assertFalse(records.toString().contains("profileAction"))
                assertEquals(1, ReadingSql.rows(portable, "tb_reader_profile_items", "1", emptyArray()).size)
            }
            val bytes = copy.readBytes().toString(Charsets.ISO_8859_1)
            listOf(id, "PRIVATE_BEFORE_ACTION", "PRIVATE_AFTER_ACTION", "PRIVATE_METADATA_MARKER", "PRIVATE_CANDIDATE_WITNESS", "native.reading:profile.").forEach {
                assertFalse("Private profile journal bytes survived: $it", bytes.contains(it))
            }
        }
        assertArrayEquals(sourceBytes, path.readBytes())
    }

    @Test fun presentationCapturesTheDisplayedChoiceStatusAndConflictExpectation() = fixture {
        val empty = profile.presentation(key)
        assertNull(empty.choice); assertNull(empty.status)
        assertEquals(profile.expectation(key), empty.expectation)
        val id = profile.confirm(empty.expectation, "detailed", "device", true)
        val confirmed = profile.presentation(key)
        assertEquals("detailed", confirmed.choice)
        assertEquals(ReaderProfileStatus.CONFIRMED, confirmed.status)
        assertNotEquals(empty.expectation, confirmed.expectation)
        val before = databaseHash()
        rejected { profile.reset(empty.expectation, "device", true) }
        assertEquals(before, databaseHash())
        assertEquals(NativeReadingUndoResult.UNDONE, profile.undo(id, confirmed.expectation, "device", true))
        assertNull(profile.presentation(key).choice)
        assertTrue(profile.contextProjection().adoptedKeys.isEmpty())
    }

    @Test fun projectionIncludesOnlyConfirmedFixedHintsAndReadDoesNotWrite() = fixture {
        ReaderPreferenceVocabulary.choices.forEach { (preference, choices) ->
            profile.confirm(profile.expectation(preference), choices.first(), "device", true)
        }
        val before = databaseHash()
        val projection = profile.contextProjection()
        assertEquals(listOf("explanationDepth", "explanationOrder", "outputStructure", "teachingStyle"), projection.adoptedKeys)
        assertTrue(projection.instructions.contains("Keep explanations concise."))
        assertEquals(before, databaseHash())
    }

    @Test fun candidateRejectedAndResetNeverProduceAdoptedHints() = fixture {
        val candidate = ReaderProfileRules.recordEvidence(null, key, mapOf("depth" to "brief"),
            "real-local-session", now, explicit = true)
        put(NativeReaderPreferenceState.create(key, null, 0, candidate))
        assertEquals(ReaderProfileStatus.CANDIDATE, profile.presentation(key).status)
        assertTrue(profile.contextProjection().adoptedKeys.isEmpty())
        profile.reject(profile.presentation(key).expectation, "brief", "device", true)
        assertEquals(ReaderProfileStatus.REJECTED, profile.presentation(key).status)
        assertTrue(profile.contextProjection().adoptedKeys.isEmpty())
        profile.reset(profile.presentation(key).expectation, "device", true)
        assertNull(profile.presentation(key).status)
        assertTrue(profile.contextProjection().adoptedKeys.isEmpty())
    }

    @Test fun freshCandidateAfterExpiredRejectionIsDisplayedButNeverAdopted() = fixture {
        profile.reject(profile.expectation(key), "detailed", "device", true)
        val previous = state()
        now += ReaderProfileRules.REJECTION_MILLIS
        val candidate = ReaderProfileRules.recordEvidence(null, key, mapOf("depth" to "brief"),
            "later-real-session", now, explicit = true)
        put(NativeReaderPreferenceState.create(key, previous.register, previous.observedCounter!!, candidate))
        val before = databaseHash()
        assertEquals("brief", profile.presentation(key).choice)
        assertEquals(ReaderProfileStatus.CANDIDATE, profile.presentation(key).status)
        assertTrue(profile.contextProjection().adoptedKeys.isEmpty())
        assertEquals(before, databaseHash())
    }

    @Test fun retainedResetFenceHidesAnUnacknowledgedConfirmedChoiceWithoutMutatingIt() = fixture {
        profile.confirm(profile.expectation(key), "brief", "device", true)
        marker(50)
        val before = databaseHash()
        assertNull(profile.presentation(key).choice)
        assertNull(profile.presentation(key).status)
        assertTrue(profile.contextProjection().adoptedKeys.isEmpty())
        assertEquals(before, databaseHash())
        profile.confirm(profile.presentation(key).expectation, "balanced", "device", true)
        assertEquals("balanced", profile.presentation(key).choice)
        assertEquals(listOf(key), profile.contextProjection().adoptedKeys)
    }

    @Test fun legacyOpaqueAndMalformedProjectionStayInertAndPreserveBytes() = fixture {
        profile.confirm(profile.expectation(key), "brief", "device", true)
        val raw = db.rawQuery("SELECT value_json FROM tb_reader_profile_items WHERE profile_key = ?", arrayOf(key))
            .use { check(it.moveToFirst()); it.getString(0) }
        val unknown = JSONObject(raw).put("schemaVersion", 999).toString()
        for (value in listOf("{\"depth\":\"brief\"}", unknown)) {
            db.update("tb_reader_profile_items", ContentValues().apply { put("value_json", value) },
                "profile_key = ?", arrayOf(key))
            val before = databaseHash()
            rejected { profile.presentation(key) }
            assertTrue(profile.contextProjection().adoptedKeys.isEmpty())
            assertEquals(before, databaseHash())
        }
        db.update("tb_reader_profile_items", ContentValues().apply { put("value_json", raw); put("status", "rejected") },
            "profile_key = ?", arrayOf(key))
        val before = databaseHash()
        rejected { profile.presentation(key) }
        assertTrue(profile.contextProjection().adoptedKeys.isEmpty())
        assertEquals(before, databaseHash())
    }

    @Test fun importedReplaceConstraintCannotDeleteAnotherProfileDuringAuthorizedDecision() = fixture {
        val sql = db.rawQuery("SELECT sql FROM sqlite_master WHERE type = 'table' AND name = ?",
            arrayOf("tb_reader_profile_items")).use { check(it.moveToFirst()); it.getString(0) }
        db.execSQL("DROP TABLE tb_reader_profile_items")
        db.execSQL(sql.substringBeforeLast(")") + ", UNIQUE(status) ON CONFLICT REPLACE)")
        profile.confirm(profile.expectation(key), "brief", "device", true)
        val other = "teachingStyle"
        profile.reject(profile.expectation(other), "direct", "device", true)
        val before = databaseHash()
        rejected { profile.confirm(profile.expectation(other), "examples", "device", true) }
        assertEquals(before, databaseHash())
        assertEquals(2, count("tb_reader_profile_items"))
        assertEquals("brief", profile.presentation(key).choice)
        assertEquals(ReaderProfileStatus.REJECTED, profile.presentation(other).status)
    }

    private class Worker(action: () -> Unit) {
        private val task = FutureTask<Unit> { action() }
        val thread = Thread(task, "preference-actions-gate-test").apply { isDaemon = true; start() }
        fun finish() { task.get(10, TimeUnit.SECONDS) }
    }

    private fun rejected(block: () -> Unit) {
        try { block(); fail("Expected fail-closed rejection") } catch (e: Exception) {
            assertTrue("Unexpected failure: ${e.javaClass.name}", e is IllegalArgumentException ||
                e is IllegalStateException || e is java.io.IOException || e is android.database.SQLException || e is org.json.JSONException)
        }
    }

    private inner class Fixture(val context: Context) {
        val store = BookStore(context)
        val db get() = store.writableDatabase
        var now = 1_000_000L
        val actions = NativeReadingActions(store) { now }
        val profile get() = actions.readerPreferences
        fun count(table: String) = ReadingSql.rows(db, table, "1", emptyArray()).size
        fun put(state: NativeReaderPreferenceState.State) {
            db.insertWithOnConflict("tb_reader_profile_items", null, NativeReaderPreferenceState.values(state), SQLiteDatabase.CONFLICT_REPLACE)
        }
        fun marker(at: Long, device: String = "old-device") {
            db.insertOrThrow("tb_reading_sync_tombstones", null, ContentValues().apply {
                put("entity_type", NativePortableProfileResets.ENTITY); put("entity_id", key)
                put("book_id", 0L); put("device_id", device); put("deleted_at", at)
            })
        }
        fun state(): NativeReaderPreferenceState.State = db.rawQuery("SELECT * FROM tb_reader_profile_items WHERE profile_key = ?", arrayOf(key)).use {
            assertTrue(it.moveToFirst())
            requireNotNull(NativeReaderPreferenceState.parse(key, it.getString(it.getColumnIndexOrThrow("value_json")))).also { state ->
                NativeReaderPreferenceState.validateProjection(it, state)
            }
        }
        fun databaseHash() = ReadingSql.hash(JSONObject().apply {
            listOf("tb_reader_profile_items", "tb_agent_actions", "tb_reading_sync_tombstones", "tb_books").forEach {
                put(it, ReadingSql.array(ReadingSql.rows(db, it, "1", emptyArray())))
            }
        })
    }

    private fun fixture(block: Fixture.() -> Unit) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(target.cacheDir, "profile-actions-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = File(root, "files").apply { mkdirs() }
            override fun getCacheDir(): File = File(root, "cache").apply { mkdirs() }
            override fun getDatabasePath(name: String): File = File(root, "databases/$name").apply { parentFile!!.mkdirs() }
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?): SQLiteDatabase =
                SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, handler: DatabaseErrorHandler?): SQLiteDatabase =
                SQLiteDatabase.openDatabase(getDatabasePath(name).path, factory, SQLiteDatabase.CREATE_IF_NECESSARY, handler)
        }
        val fixture = Fixture(context)
        try { fixture.block() } finally { fixture.store.close(); root.deleteRecursively() }
    }
}
