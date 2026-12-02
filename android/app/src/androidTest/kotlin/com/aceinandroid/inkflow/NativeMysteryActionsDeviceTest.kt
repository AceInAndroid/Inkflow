package com.aceinandroid.inkflow

import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import com.aceinandroid.inkflow.ai.*
import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import com.aceinandroid.inkflow.core.ai.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

/** Actual v22 transactions, exact book Evidence and portable sync; no provider/configuration involved. */
class NativeMysteryActionsDeviceTest {
    private class Fixture(val context: Context, val store: BookStore, val book: StoredBook,
        val snapshot: ReadingContextSnapshot, val source: BookMaterialSource) {
        var now = System.currentTimeMillis() + 100_000
        val actions = NativeReadingActions(store) { ++now }
        val db get() = store.writableDatabase
        fun raw() = ReadingSql.rows(db, "tb_reading_artifacts", "id = ? AND book_id = ?", arrayOf("mystery", book.id.toString())).single()
        fun material() = BookWikiRepository(store).materials(book.id, 1.0, snapshot).single { it.id == "mystery" }
        fun resolve(expected: BookMaterial = material(), captured: ReadingContextSnapshot = snapshot, authorized: Boolean = true) =
            actions.setMysteryResolution(book.id, expected, captured, MysteryResolution.RESOLVED, authorized)
        fun insertMystery() {
            db.insertOrThrow("tb_reading_artifacts", null, ContentValues().apply {
                put("id", "mystery"); put("book_id", book.id); put("module_id", "fiction"); put("artifact_kind", "fiction.mystery")
                put("payload_json", JSONObject().put("title", "Who left the envelope?").put("stage", "stage.revelation")
                    .put("workId", "work").put("arcId", "arc").put("futureExtension", JSONObject().put("keep", true))
                    .put("nativeSource", JSONObject().put("chapterIndex", source.chapterIndex).put("endOffset", source.endOffset)).toString())
                put("epistemic_status", "agentInference"); put("source_text_snapshot", source.text)
                put("chapter_href", source.chapterHref); put("chapter_title", source.chapterTitle)
                put("source_start_cfi", source.cfi); put("source_end_cfi", source.cfi)
                put("source_progress", source.progress); put("visible_from_progress", source.progress)
                put("ingested_at", now); put("created_at", now); put("updated_at", now)
            })
        }
    }
    private fun fixture(seedBook: Boolean = false, insert: Boolean = true, block: (Fixture) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(base.cacheDir, "mystery-${UUID.randomUUID()}").apply { mkdirs() }
        val preferences = mutableSetOf<String>()
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = File(root, "files").apply { mkdirs() }
            override fun getDatabasePath(name: String): File = File(root, "databases/$name").apply { parentFile!!.mkdirs() }
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?): SQLiteDatabase =
                SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, handler: DatabaseErrorHandler?): SQLiteDatabase =
                SQLiteDatabase.openDatabase(getDatabasePath(name).path, factory, SQLiteDatabase.CREATE_IF_NECESSARY, handler)
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val key = "${root.name}-$name"; preferences += key
                return base.getSharedPreferences(key, mode)
            }
        }
        val store = BookStore(context)
        try {
            if (seedBook) store.import(Uri.fromFile(File(root, "Different book.txt").apply { writeText("Unrelated existing book") }))
            val book = store.import(Uri.fromFile(File(root, "Mystery fixture.txt").apply {
                writeText("Chapter One\nAn unsigned envelope arrived. A silver key was inside. " + "The reader continues. ".repeat(30))
            }))
            val chapter = BookParser.inspect(book.file, book.title).chapters.first()
            val text = BookParser.readChapter(book.file, chapter)
            val quote = "An unsigned envelope arrived."
            val start = text.indexOf(quote)
            assertTrue(start >= 0)
            val source = BookMaterialSource(chapter.path, chapter.title, "native:chapter:0:$start", quote,
                (start + quote.length).toDouble() / text.length, 0, start + quote.length)
            store.saveTextPosition(book.id, 0, text.length, 1.0)
            val snapshot = ReadingContextSnapshot(book.title, book.author, chapter.title, progressPercent = 100,
                readingProgress = 1.0, chapterIndex = 0, readOffset = text.length)
            val f = Fixture(context, store, book, snapshot, source)
            if (insert) f.insertMystery()
            block(f)
            assertTrue(context.getSharedPreferences("native_ai_workspace", Context.MODE_PRIVATE).all.isEmpty())
        } finally { store.close(); preferences.forEach(base::deleteSharedPreferences); root.deleteRecursively() }
    }
    private fun rejects(block: () -> Unit) { assertTrue("Expected fail-closed action", runCatching(block).isFailure) }

    @Test fun confirmResolveReopenAndUndoPreservePayloadAndReadingCursor() = fixture { f ->
        val before = f.raw()
        assertNull(f.material().story!!.readerDecision)
        val action = f.resolve()
        val resolved = f.material()
        assertEquals(MysteryResolution.RESOLVED, resolved.story!!.readerDecision!!.resolution)
        assertTrue(JSONObject(f.raw().getString("payload_json")).getJSONObject("futureExtension").getBoolean("keep"))
        assertEquals("active", f.raw().getString("status"))
        assertEquals("agentInference", f.raw().getString("epistemic_status"))
        assertEquals("mystery.resolve", f.actions.history(f.book.id).single().kind)
        val reopen = f.actions.setMysteryResolution(f.book.id, resolved, f.snapshot, MysteryResolution.OPEN, true)
        assertEquals(MysteryResolution.OPEN, f.material().story!!.readerDecision!!.resolution)
        assertEquals(NativeReadingUndoResult.UNDONE, f.actions.undo(reopen))
        assertEquals(MysteryResolution.RESOLVED, f.material().story!!.readerDecision!!.resolution)
        assertEquals(NativeReadingUndoResult.ALREADY_UNDONE, f.actions.undo(reopen))
        // Undoing an earlier action cannot erase a later edit, including a newer synced timestamp from undo.
        assertEquals(NativeReadingUndoResult.CONFLICT, f.actions.undo(action))
        assertEquals(f.snapshot.readOffset, f.store.textOffset(f.book.id, 0))
        assertEquals(1.0, f.store.all().single().progress, 0.0)
        assertTrue(f.raw().getLong("updated_at") > before.getLong("updated_at"))
    }

    @Test fun undoIsPortableNewerStateAndRestoresExactOpaquePayload() = fixture { f ->
        val before = f.raw()
        val action = f.resolve()
        val appliedAt = f.raw().getLong("updated_at")
        assertEquals(NativeReadingUndoResult.UNDONE, f.actions.undo(action))
        assertEquals(before.getString("payload_json"), f.raw().getString("payload_json"))
        assertTrue(f.raw().getLong("updated_at") > appliedAt)
        val row = JSONObject(f.raw().toString()).put("updated_at", before.getLong("updated_at"))
        assertEquals(ReadingSql.canonical(before), ReadingSql.canonical(row))
    }

    @Test fun authorizationStalePreviewOtherBookAndUnreadSourcesCannotMutate() = fixture { f ->
        val original = ReadingSql.canonical(f.raw())
        val expected = f.material()
        rejects { f.resolve(authorized = false) }
        rejects { f.resolve(expected.copy(bookId = f.book.id + 1)) }
        rejects { f.resolve(expected.copy(summary = "Stale preview")) }
        rejects { f.resolve(captured = f.snapshot.copy(readOffset = f.source.endOffset - 1)) }
        rejects { f.resolve(captured = f.snapshot.copy(readingProgress = f.source.progress / 2)) }
        f.store.saveTextPosition(f.book.id, 0, f.source.endOffset - 1, 1.0)
        rejects { f.resolve() } // an oversized caller snapshot cannot widen the real saved cursor
        assertEquals(original, ReadingSql.canonical(f.raw()))
        assertTrue(f.actions.history(f.book.id).isEmpty())
    }

    @Test fun editedSourceAndFutureDecisionOrArtifactSchemaArePreserved() = fixture { f ->
        val original = f.raw()
        val payload = JSONObject(original.getString("payload_json"))
        for (unknown in listOf(JSONObject().put("version", 99), JSONObject.NULL, "future")) {
            f.db.update("tb_reading_artifacts", ContentValues().apply {
                put("payload_json", JSONObject(payload.toString()).put("readerDecision", unknown).toString())
            }, "id = ?", arrayOf("mystery"))
            val raw = ReadingSql.canonical(f.raw())
            rejects { f.resolve() }
            assertEquals(raw, ReadingSql.canonical(f.raw()))
        }
        f.db.update("tb_reading_artifacts", ReadingSql.values(original), "id = ?", arrayOf("mystery"))
        f.db.update("tb_reading_artifacts", ContentValues().apply { put("schema_version", 99) }, "id = ?", arrayOf("mystery"))
        val unknown = ReadingSql.canonical(f.raw())
        rejects { f.resolve() }
        assertEquals(unknown, ReadingSql.canonical(f.raw()))
        f.db.update("tb_reading_artifacts", ReadingSql.values(original), "id = ?", arrayOf("mystery"))
        f.book.file.writeText(f.book.file.readText().replace(f.source.text, "A modified source has arrived."))
        rejects { f.resolve() }
    }

    @Test fun confirmedDecisionSurvivesDatabaseReopenWithoutChangingSavedPosition() = fixture { f ->
        f.resolve()
        val expected = f.material().story!!.readerDecision
        f.store.close()
        BookStore(f.context).use { reopened ->
            val material = BookWikiRepository(reopened).materials(f.book.id, 1.0, f.snapshot).single { it.id == "mystery" }
            assertEquals(expected, material.story!!.readerDecision)
            assertEquals(f.snapshot.readOffset, reopened.textOffset(f.book.id, 0))
            assertEquals(1.0, reopened.all().single().progress, 0.0)
        }
    }

    @Test fun zipRestoreKeepsReaderDecisionAndUnknownPayloadMetadata() = fixture { source ->
        source.resolve()
        val expected = source.material().story!!.readerDecision
        val zip = File(source.context.filesDir.parentFile, "mystery-portable.zip")
        NativeBackupManager(source.context).export(Uri.fromFile(zip), source.store)
        fixture(insert = false) { destination ->
            NativeBackupManager(destination.context).restore(Uri.fromFile(zip), destination.store)
            val book = destination.store.all().single { it.title == source.book.title }
            val material = BookWikiRepository(destination.store).materials(book.id, 1.0, source.snapshot).single { it.id == "mystery" }
            assertEquals(expected, material.story!!.readerDecision)
            val raw = ReadingSql.rows(destination.db, "tb_reading_artifacts", "id = ?", arrayOf("mystery")).single()
            assertTrue(JSONObject(raw.getString("payload_json")).getJSONObject("futureExtension").getBoolean("keep"))
        }
    }

    @Test fun resolutionAtLaterCursorDoesNotLeakWhenRevisitingEarlierText() = fixture { f ->
        f.resolve()
        val m = f.material()
        val atStart = MysteryThreadProjector().project(f.book.id, f.source.progress, listOf(m), 0, f.source.endOffset)
        assertEquals(MysteryResolution.OPEN, atStart.getValue(m.id).readerResolution)
        val atEnd = MysteryThreadProjector().project(f.book.id, 1.0, listOf(m), 0, f.snapshot.readOffset)
        assertEquals(MysteryResolution.RESOLVED, atEnd.getValue(m.id).readerResolution)
    }

    @Test fun expiryAndConcurrentRemoteEditDoNotEraseNewerData() = fixture { f ->
        val action = f.resolve()
        val raw = f.raw()
        f.now += 30L * 24 * 60 * 60 * 1000
        assertEquals(NativeReadingUndoResult.EXPIRED, f.actions.undo(action))
        assertEquals(ReadingSql.canonical(raw), ReadingSql.canonical(f.raw()))
    }

    @Test fun concurrentPayloadAndTombstoneChangesBlockUndo() = fixture { f ->
        val action = f.resolve()
        f.db.insertOrThrow("tb_reading_sync_tombstones", null, ContentValues().apply {
            put("entity_type", "artifact"); put("entity_id", "mystery"); put("book_id", f.book.id)
            put("device_id", "another-device"); put("deleted_at", ++f.now)
        })
        assertEquals(NativeReadingUndoResult.CONFLICT, f.actions.undo(action))
        assertEquals(MysteryResolution.RESOLVED, f.material().story!!.readerDecision!!.resolution)
    }

    @Test fun incrementalSyncRemapsLocalBookIdAndUndoWinsOverPreviouslySentState() = fixture { source ->
        val sender = NativeIncrementalSyncStore(source.db, "mystery-sender")
        val key = sender.books().entries.single { it.value == source.book.id }.key
        val action = source.resolve()
        val resolved = NativeIncrementalSyncPackage.decode(sender.capture(key, source.book.id).encode())
        fixture(seedBook = true, insert = false) { destination ->
            assertNotEquals(source.book.id, destination.book.id)
            val receiver = NativeIncrementalSyncStore(destination.db, "mystery-receiver")
            assertEquals(0, receiver.merge(resolved, destination.book.id))
            assertEquals(MysteryResolution.RESOLVED, destination.material().story!!.readerDecision!!.resolution)
            assertEquals(destination.book.id, destination.raw().getLong("book_id"))
            assertEquals(NativeReadingUndoResult.UNDONE, source.actions.undo(action))
            val undone = NativeIncrementalSyncPackage.decode(sender.capture(key, source.book.id).encode())
            receiver.merge(undone, destination.book.id)
            assertNull(destination.material().story!!.readerDecision)
            receiver.merge(resolved, destination.book.id)
            assertNull(destination.material().story!!.readerDecision)
            assertEquals(source.raw().getString("payload_json"), destination.raw().getString("payload_json"))
        }
    }

    @Test fun portableDecisionCodecRejectsCoercionsUnknownVersionsAndUnknownFields() {
        val value = MysteryReaderDecision(MysteryResolution.RESOLVED, .5, 2, 90, 123)
        assertEquals(value, NativeMysteryDecisionCodec.decode(NativeMysteryDecisionCodec.encode(value)))
        val invalid = listOf("version" to 2, "version" to 1.0, "version" to "1", "resolution" to "future",
            "chapterIndex" to -1, "readOffset" to 9.5, "readOffset" to (Int.MAX_VALUE.toLong() + 1),
            "updatedAt" to -1L, "progress" to "0.5", "progress" to 1.1, "future" to true)
        invalid.forEach { (key, v) -> assertNull("Unexpected accepted $key=$v", NativeMysteryDecisionCodec.decode(NativeMysteryDecisionCodec.encode(value).put(key, v))) }
        assertNull(NativeMysteryDecisionCodec.decode(JSONObject.NULL))
    }

    @Test fun completionArchiveRoundTripsDecisionAndLegacyStoryWithoutDecisionField() = fixture { f ->
        f.resolve()
        val repo = NativeBookCompletionRepository(f.store)
        val preview = repo.prepare(f.book.id, f.snapshot, "fiction.immersion", "A personal reading judgment")
        f.actions.completeBook(preview, true, "mystery-completion")
        val archive = requireNotNull(repo.load(f.book.id, f.snapshot))
        val raw = BookCompletionCodec.encode(archive)
        assertEquals(archive, BookCompletionCodec.decode(raw, f.book.id))
        val legacy = JSONObject(raw)
        val items = legacy.getJSONObject("draft").getJSONArray("materials")
        for (i in 0 until items.length()) items.getJSONObject(i).optJSONObject("story")?.remove("readerDecision")
        val decoded = BookCompletionCodec.decode(legacy.toString(), f.book.id)
        assertTrue(decoded.draft.materials.all { it.story?.readerDecision == null })
        assertEquals(archive.draft.materials.map { it.copy(story = it.story?.copy(readerDecision = null)) }, decoded.draft.materials)
    }

    @Test fun generatedResponseLocalLinksBecomeStableIdsAndStayIdempotent() = fixture { f ->
        val chapter = BookParser.inspect(f.book.file, f.book.title).chapters.first()
        val text = BookParser.readChapter(f.book.file, chapter)
        val chunk = ReadingChunker().chunk(chapter.path, text).single()
        val evidence = requireNotNull(ReadingEvidenceResolver().resolve(text, f.source.text, chunk, chapter.title, f.source.progress, 0))
        val root = GeneratedBookMaterial("fiction.mystery", "Generated question", "Question", "", evidence, localId = "question")
        val clue = GeneratedBookMaterial("fiction.clue", "Envelope", "Clue", "", evidence, localId = "clue", mysteryRefs = listOf("question"))
        val actions = f.actions.applyGenerated(f.book.id, chunk, text, listOf(clue, root), true, "atlas-test", 1.0)
        assertEquals(2, actions.size)
        val rows = BookWikiRepository(f.store).materials(f.book.id, 1.0, f.snapshot)
        val generatedRoot = rows.single { it.title == "Generated question" }
        val generatedClue = rows.single { it.title == "Envelope" }
        assertEquals(listOf(generatedRoot.id), generatedClue.story!!.mysteryIds)
        assertEquals(listOf(generatedClue.id), MysteryThreadProjector().project(f.book.id, 1.0, rows, 0, text.length)
            .getValue(generatedRoot.id).links.map { it.material.id })
        assertTrue(f.actions.applyGenerated(f.book.id, chunk, text, listOf(root, clue), true, "atlas-test", 1.0).isEmpty())
        val legacy = clue.copy(title = "Legacy repeated clue", localId = null, mysteryRefs = emptyList())
        assertEquals(1, f.actions.applyGenerated(f.book.id, chunk, text, listOf(legacy, legacy), true, "atlas-test", 1.0).size)
        assertEquals(1, f.actions.applyGenerated(f.book.id, chunk, text, listOf(root, root.copy(localId = "alias"), clue), true, "atlas-test", 1.0).size)
        val distinctRoots = BookWikiRepository(f.store).materials(f.book.id, 1.0, f.snapshot).filter { it.title == root.title }
        assertEquals(2, distinctRoots.map { it.id }.distinct().size)
        f.db.update("tb_reading_artifacts", ContentValues().apply { put("schema_version", 99) }, "id = ?", arrayOf(generatedRoot.id))
        rejects { f.actions.applyGenerated(f.book.id, chunk, text, listOf(root, clue.copy(title = "New clue to unknown schema")), true, "atlas-test", 1.0) }
        val before = ReadingSql.canonical(ReadingSql.array(ReadingSql.rows(f.db, "tb_reading_artifacts", "book_id = ?", arrayOf(f.book.id.toString()))))
        rejects { f.actions.applyGenerated(f.book.id, chunk, text, listOf(clue.copy(mysteryRefs = listOf("missing")), root), true, "atlas-test", 1.0) }
        assertEquals(before, ReadingSql.canonical(ReadingSql.array(ReadingSql.rows(f.db, "tb_reading_artifacts", "book_id = ?", arrayOf(f.book.id.toString())))))
    }
}
