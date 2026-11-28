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
import com.aceinandroid.inkflow.core.sync.ReadingAgentDelta
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Real v22 transactions/portable payloads, isolated from application configuration and providers. */
class NativeBookCompletionDeviceTest {
    private val device = "completion-test-device"
    private class Fixture(val context: Context, val store: BookStore, val book: StoredBook, val snapshot: ReadingContextSnapshot) {
        var now = System.currentTimeMillis() + 100_000
        val actions = NativeReadingActions(store) { ++now }
        val repository = NativeBookCompletionRepository(store) { now }
        val db get() = store.writableDatabase
        fun prepare(summary: String = "A personal reflection") = repository.prepare(book.id, snapshot, "knowledge.argument", summary)
        fun complete() = actions.completeBook(prepare(), true, "completion-test-device")
        fun rows(table: String) = ReadingSql.rows(db, table, "book_id = ?", arrayOf(book.id.toString()))
        fun archive() = requireNotNull(repository.load(book.id, snapshot))
        fun mystery() {
            val source = prepare().preview.draft.binding.anchor
            db.insertOrThrow("tb_reading_artifacts", null, ContentValues().apply {
                put("id", "fixture-mystery"); put("book_id", book.id); put("module_id", "fiction")
                put("artifact_kind", "fiction.mystery"); put("epistemic_status", "textFact")
                put("payload_json", JSONObject().put("title", "Still unresolved").put("stage", "open")
                    .put("participants", org.json.JSONArray().put("Reader"))
                    .put("mysteryIds", org.json.JSONArray().put("mystery-1"))
                    .put("nativeSource", JSONObject().put("chapterIndex", source.chapterIndex).put("endOffset", source.endOffset)).toString())
                put("source_start_cfi", source.cfi); put("source_end_cfi", source.cfi)
                put("source_text_snapshot", source.text); put("chapter_href", source.chapterHref); put("chapter_title", source.chapterTitle)
                put("source_progress", source.progress); put("visible_from_progress", source.progress)
                put("ingested_at", now); put("ingestion_mode", "live")
                put("created_at", now); put("updated_at", now)
            })
        }
    }
    private fun fixture(format: String = "txt", seedBook: Boolean = false, test: (Fixture) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(base.cacheDir, "completion-${UUID.randomUUID()}").apply { mkdirs() }
        val preferences = mutableSetOf<String>()
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = File(root, "files").apply { mkdirs() }
            override fun getDatabasePath(name: String): File = File(root, "databases/$name").apply { parentFile!!.mkdirs() }
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?): SQLiteDatabase =
                SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?): SQLiteDatabase =
                SQLiteDatabase.openDatabase(getDatabasePath(name).path, factory, SQLiteDatabase.CREATE_IF_NECESSARY, errorHandler)
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val key = "${root.name}-$name"; preferences += key
                return base.getSharedPreferences(key, mode)
            }
        }
        val store = BookStore(context)
        try {
            if (seedBook) store.import(Uri.fromFile(File(root, "Other book.txt").apply {
                writeText("An unrelated local book, giving this installation a different numeric ID.")
            }))
            val file = File(root, "Completion fixture.$format").apply {
                val body = "An exact source with an unresolved question. ".repeat(40)
                if (format == "txt") writeText("Chapter One\n" + body)
                else ZipOutputStream(outputStream()).use { zip ->
                    fun entry(path: String, text: String) {
                        zip.putNextEntry(ZipEntry(path)); zip.write(text.toByteArray(Charsets.UTF_8)); zip.closeEntry()
                    }
                    entry("META-INF/container.xml", "<container><rootfiles><rootfile full-path=\"OPS/book.opf\"/></rootfiles></container>")
                    entry("OPS/book.opf", "<package><metadata><title>Completion EPUB</title><creator>Fixture</creator></metadata>" +
                        "<manifest><item id=\"c0\" href=\"c0.xhtml\" media-type=\"application/xhtml+xml\"/></manifest><spine><itemref idref=\"c0\"/></spine></package>")
                    entry("OPS/c0.xhtml", "<html><body><h1>Chapter One</h1><p>$body</p></body></html>")
                }
            }
            val book = store.import(Uri.fromFile(file))
            val chapter = BookParser.inspect(book.file, book.title).chapters.first()
            val text = BookParser.readChapter(book.file, chapter)
            val offset = text.length / 2
            if (format == "epub") store.savePosition(book.id, 0,
                requireNotNull(BookParser.readEpubText(book.file, chapter).cfiAt(requireNotNull(chapter.baseCfi), offset)), offset.toDouble() / text.length)
            else store.saveTextPosition(book.id, 0, offset, offset.toDouble() / text.length)
            val snapshot = ReadingContextSnapshot(book.title, book.author, chapter.title, progressPercent = 50,
                readingProgress = offset.toDouble() / text.length, chapterIndex = 0, readOffset = offset)
            test(Fixture(context, store, book, snapshot))
        } finally { store.close(); preferences.forEach(base::deleteSharedPreferences); root.deleteRecursively() }
    }
    private fun rejects(block: () -> Unit) { assertTrue(runCatching(block).isFailure) }

    @Test fun previewAuthorizationAndCompleteKeepProgressAndPendingOutcomes() = fixture { f ->
        f.actions.saveGoal(f.book.id, CoachGoalDraft("Keep investigating"), userAuthorized = true, deviceId = device)
        val beforeGoals = ReadingSql.canonical(f.rows("tb_reading_goals").let(ReadingSql::array))
        val bookBefore = f.store.all().single { it.id == f.book.id }
        val journalCount = ReadingSql.rows(f.db, "tb_agent_actions", "book_id = ?", arrayOf(f.book.id.toString())).size
        val preview = f.prepare()
        assertEquals(journalCount, ReadingSql.rows(f.db, "tb_agent_actions", "book_id = ?", arrayOf(f.book.id.toString())).size)
        assertEquals(0, f.rows("tb_reading_artifacts").size)
        rejects { f.actions.completeBook(preview, false, device) }
        f.actions.completeBook(preview, true, device)
        assertEquals("completed", f.archive().state)
        assertEquals("active", f.archive().draft.outcomes.single().status)
        assertEquals(beforeGoals, ReadingSql.canonical(ReadingSql.array(f.rows("tb_reading_goals"))))
        assertEquals(bookBefore, f.store.all().single { it.id == f.book.id })
        assertEquals(0, f.rows("tb_reading_tasks").size)
    }

    @Test fun reopenAndUndoUseFreshRevisionAndCreationUndoLeavesSyncTombstone() = fixture { f ->
        val firstAction = f.complete()
        val completed = f.archive()
        val reopenAction = f.actions.reopenBook(f.book.id, completed, f.snapshot, true, device)
        assertEquals("reopened", f.archive().state)
        assertEquals(NativeReadingUndoResult.UNDONE, f.actions.undo(reopenAction))
        val restored = f.archive()
        assertEquals("completed", restored.state)
        assertTrue(restored.revision > completed.revision && restored.updatedAt > completed.updatedAt)
        // The earlier create journal must conflict after a reopen/undo ABA sequence.
        assertEquals(NativeReadingUndoResult.CONFLICT, f.actions.undo(firstAction))
    }

    @Test fun repeatedCreationUndoCannotResurrectFromAnOlderSyncRow() = fixture { f ->
        repeat(2) {
            val action = f.complete()
            val row = f.rows("tb_reading_artifacts").single()
            val sync = NativeIncrementalSyncStore(f.db, device)
            val oldBranch = NativeIncrementalSyncPackage.decode(sync.capture(f.archive().draft.binding.bookKey, f.book.id).encode())
            assertEquals(NativeReadingUndoResult.UNDONE, f.actions.undo(action))
            assertEquals(NativeReadingUndoResult.ALREADY_UNDONE, f.actions.undo(action))
            assertNull(f.repository.load(f.book.id, f.snapshot))
            val deletedAt = f.rows("tb_reading_sync_tombstones").single().getLong("deleted_at")
            assertTrue(deletedAt > row.getLong("updated_at"))
            val map = row.keys().asSequence().associateWith { key -> row.get(key) }
            assertTrue(ReadingAgentDelta.deleted(map, deletedAt))
            sync.merge(oldBranch, f.book.id)
            assertEquals(0, f.rows("tb_reading_artifacts").size)
        }
    }

    @Test fun changedOutcomeOrSourceRejectsDisplayedPreviewWithoutPartialWrites() = fixture { f ->
        val preview = f.prepare()
        f.actions.saveGoal(f.book.id, CoachGoalDraft("Added after preview"), userAuthorized = true, deviceId = device)
        rejects { f.actions.completeBook(preview, true, device) }
        assertEquals(0, f.rows("tb_reading_artifacts").size)
        val fresh = f.prepare()
        f.book.file.appendText("Altered after preview")
        rejects { f.actions.completeBook(fresh, true, device) }
        assertEquals(0, f.rows("tb_reading_artifacts").size)
    }

    @Test fun futureSchemaAndRetractedArchiveRemainOpaqueAndCannotBeOverwritten() = fixture { f ->
        f.complete()
        val row = f.rows("tb_reading_artifacts").single()
        for (field in listOf("schema_version", "status", "payload_json")) {
            val changed = when (field) { "schema_version" -> 99; "status" -> "retracted"; else -> JSONObject(row.getString(field)).put("state", "future").toString() }
            f.db.update("tb_reading_artifacts", ContentValues().apply {
                when (changed) { is Int -> put(field, changed); is String -> put(field, changed) }
            }, "id = ?", arrayOf(row.getString("id")))
            val raw = ReadingSql.canonical(f.rows("tb_reading_artifacts").single())
            assertNull(f.repository.load(f.book.id, f.snapshot))
            rejects { f.prepare() }
            assertEquals(raw, ReadingSql.canonical(f.rows("tb_reading_artifacts").single()))
            f.db.update("tb_reading_artifacts", ReadingSql.values(row), "id = ?", arrayOf(row.getString("id")))
        }
    }

    @Test fun futureNestedPayloadFieldsRemainOpaqueRatherThanBeingDiscarded() = fixture { f ->
        f.complete()
        val row = f.rows("tb_reading_artifacts").single()
        val payload = JSONObject(row.getString("payload_json"))
        payload.getJSONObject("draft").getJSONObject("binding").put("futureExtension", "preserve")
        f.db.update("tb_reading_artifacts", ContentValues().apply { put("payload_json", payload.toString()) }, "id = ?", arrayOf(row.getString("id")))
        val raw = ReadingSql.canonical(f.rows("tb_reading_artifacts").single())
        assertNull(f.repository.load(f.book.id, f.snapshot))
        rejects { f.prepare() }
        assertEquals(raw, ReadingSql.canonical(f.rows("tb_reading_artifacts").single()))
    }

    @Test fun rewindHidesEntireArchiveAndActualPersistedPositionCannotBeWidened() = fixture { f ->
        f.complete()
        val earlier = f.snapshot.copy(readOffset = f.snapshot.readOffset - 1)
        assertNull(f.repository.load(f.book.id, earlier))
        rejects { f.repository.prepare(f.book.id, f.snapshot.copy(readOffset = f.snapshot.readOffset + 1), "knowledge.argument") }
        assertEquals("completed", f.archive().state)
    }

    @Test fun portableCodecRemapsEveryNestedBookIdentityAndRoundTripsMetadata() = fixture { f ->
        f.actions.saveGoal(f.book.id, CoachGoalDraft("Portable outcome"), userAuthorized = true, deviceId = device)
        f.mystery()
        f.complete()
        val archive = f.archive()
        val raw = BookCompletionCodec.encode(archive)
        assertFalse(raw.contains("\"bookId\""))
        val remapped = BookCompletionCodec.decode(raw, 987654)
        assertEquals(archive.id, remapped.id)
        assertEquals(987654L, remapped.draft.binding.bookId)
        assertTrue(remapped.draft.outcomes.all { it.bookId == 987654L })
        assertTrue(remapped.draft.materials.all { it.bookId == 987654L })
        assertEquals("open", remapped.draft.materials.single().story?.stage)
        assertEquals(listOf("mystery-1"), remapped.draft.materials.single().story?.mysteryIds)
        assertEquals(archive, BookCompletionCodec.decode(raw, f.book.id))
    }

    @Test fun actualIncrementalTransferRemapsArchiveAndUndoTombstoneToAnotherLocalBookId() = fixture { source ->
        source.actions.saveGoal(source.book.id, CoachGoalDraft("Keep this question"), userAuthorized = true, deviceId = device)
        source.mystery()
        val action = source.complete()
        val archive = source.archive()
        val sender = NativeIncrementalSyncStore(source.db, device)
        val branch = NativeIncrementalSyncPackage.decode(sender.capture(archive.draft.binding.bookKey, source.book.id).encode())
        fixture(seedBook = true) { destination ->
            assertNotEquals(source.book.id, destination.book.id)
            val receiver = NativeIncrementalSyncStore(destination.db, "completion-receiver")
            assertEquals(0, receiver.merge(branch, destination.book.id))
            val restored = destination.archive()
            assertEquals(archive.id, restored.id)
            assertEquals(archive.draft.userSummary, restored.draft.userSummary)
            assertEquals(destination.book.id, restored.draft.binding.bookId)
            assertTrue(restored.draft.outcomes.isNotEmpty() && restored.draft.materials.isNotEmpty())
            assertTrue(restored.draft.outcomes.all { it.bookId == destination.book.id })
            assertTrue(restored.draft.materials.all { it.bookId == destination.book.id })
            assertEquals(archive.draft.binding.anchor, restored.draft.binding.anchor)
            assertEquals(NativeReadingUndoResult.UNDONE, source.actions.undo(action))
            val deleted = NativeIncrementalSyncPackage.decode(sender.capture(archive.draft.binding.bookKey, source.book.id).encode())
            receiver.merge(deleted, destination.book.id)
            assertNull(destination.repository.load(destination.book.id, destination.snapshot))
            receiver.merge(branch, destination.book.id)
            assertNull(destination.repository.load(destination.book.id, destination.snapshot))
            assertTrue(destination.rows("tb_reading_artifacts").none { it.getString("id") == archive.id })
        }
    }

    @Test fun nativeZipRoundTripPreservesCompletionAndItsConflictSafeUndo() = fixture { source ->
        source.actions.saveGoal(source.book.id, CoachGoalDraft("Unfinished after restore"), userAuthorized = true, deviceId = device)
        source.mystery()
        val action = source.complete()
        val archive = source.archive()
        val zip = File(source.context.filesDir, "completion-backup.zip")
        NativeBackupManager(source.context).export(Uri.fromFile(zip), source.store)
        fixture(seedBook = true) { destination ->
            NativeBackupManager(destination.context).restore(Uri.fromFile(zip), destination.store)
            assertEquals(archive, destination.repository.load(source.book.id, source.snapshot))
            val actions = NativeReadingActions(destination.store) { source.now + 1_000 }
            assertEquals(NativeReadingUndoResult.UNDONE, actions.undo(action))
            assertNull(destination.repository.load(source.book.id, source.snapshot))
            assertTrue(ReadingSql.rows(destination.db, "tb_reading_goals", "book_id = ?", arrayOf(source.book.id.toString()))
                .any { it.getString("title") == "Unfinished after restore" && it.getString("status") == "active" })
        }
    }

    @Test fun epubArchiveUsesExactRangeCfiAndRejectsAChangedPersistedCursor() = fixture("epub") { f ->
        val displayed = f.prepare()
        val anchor = displayed.preview.draft.binding.anchor
        val document = BookParser.inspect(f.book.file, f.book.title)
        val text = BookParser.readEpubText(f.book.file, document.chapters.first())
        val range = requireNotNull(text.offsetsForRange(anchor.cfi))
        assertEquals(anchor.endOffset - anchor.text.length, range.first)
        assertEquals(anchor.endOffset, range.last + 1)
        val action = f.actions.completeBook(displayed, true, device)
        val cfiBefore = f.store.all().single { it.id == f.book.id }.cfi
        assertEquals(f.snapshot, f.archive().draft.binding.snapshot)
        f.actions.reopenBook(f.book.id, f.archive(), f.snapshot, true, device)
        assertEquals(cfiBefore, f.store.all().single { it.id == f.book.id }.cfi)
        val source = f.prepare()
        f.store.savePosition(f.book.id, 0, requireNotNull(text.cfiAt(requireNotNull(document.chapters.first().baseCfi), f.snapshot.readOffset - 1)), f.snapshot.readingProgress)
        rejects { f.actions.completeBook(source, true, device) }
        assertNull(f.repository.load(f.book.id, f.snapshot))
        assertEquals(NativeReadingUndoResult.CONFLICT, f.actions.undo(action))
    }

    @Test fun stricterSyncedVisibilitySurvivesUndoWithoutLosingTheArchive() = fixture { f ->
        f.complete()
        val old = f.archive()
        f.actions.reopenBook(f.book.id, old, f.snapshot, true, device)
        val chapter = BookParser.inspect(f.book.file, f.book.title).chapters.first()
        val text = BookParser.readChapter(f.book.file, chapter)
        val offset = text.length * 4 / 5
        val later = f.snapshot.copy(progressPercent = 80, readingProgress = offset.toDouble() / text.length, readOffset = offset)
        f.store.saveTextPosition(f.book.id, 0, offset, later.readingProgress)
        val change = f.actions.completeBook(f.repository.prepare(f.book.id, later, "knowledge.argument"), true, device)
        val sync = NativeIncrementalSyncStore(f.db, device)
        val newerBranch = NativeIncrementalSyncPackage.decode(sync.capture(old.draft.binding.bookKey, f.book.id).encode())
        assertEquals(NativeReadingUndoResult.UNDONE, f.actions.undo(change))
        assertEquals(old.draft, requireNotNull(f.repository.load(f.book.id, later)).draft)
        val restoredBranch = NativeIncrementalSyncPackage.decode(sync.capture(old.draft.binding.bookKey, f.book.id).encode())
        // The actual existing merge keeps the higher disclosure envelope even for an earlier draft.
        sync.merge(newerBranch, f.book.id)
        sync.merge(restoredBranch, f.book.id)
        assertEquals(old.draft, requireNotNull(f.repository.load(f.book.id, later)).draft)
        assertNull(f.repository.load(f.book.id, f.snapshot))
        rejects { f.repository.prepare(f.book.id, f.snapshot, "knowledge.argument") }
        assertEquals(later.readingProgress, f.rows("tb_reading_artifacts").single().getDouble("visible_from_progress"), 0.0)
        val restored = requireNotNull(f.repository.load(f.book.id, later))
        val completed = f.actions.completeBook(f.repository.prepare(f.book.id, later, "knowledge.argument"), true, device)
        assertEquals(NativeReadingUndoResult.UNDONE, f.actions.undo(completed))
        assertEquals(restored.draft, requireNotNull(f.repository.load(f.book.id, later)).draft)
    }

    @Test fun futureSyncClockDoesNotExtendJournalExpiryOrDeleteUnexpiredActions() = fixture { f ->
        val goalAction = f.actions.saveGoal(f.book.id, CoachGoalDraft("Unexpired local goal"), userAuthorized = true, deviceId = device)
        val id = f.prepare().preview.draft.binding.let { BookCompletionPolicy.archiveId(it.bookKey) }
        val future = f.now + 90L * 24 * 60 * 60 * 1000
        f.db.insertOrThrow("tb_reading_sync_tombstones", null, ContentValues().apply {
            put("entity_type", "artifact"); put("entity_id", id); put("book_id", f.book.id)
            put("device_id", "remote-device"); put("deleted_at", future)
        })
        val actualBefore = f.now
        val action = f.complete()
        val record = ReadingSql.rows(f.db, "tb_agent_actions", "id = ?", arrayOf(action)).single()
        assertTrue(record.getLong("created_at") in actualBefore..f.now)
        assertEquals(record.getLong("created_at") + 30L * 24 * 60 * 60 * 1000, record.getLong("expires_at"))
        assertTrue(f.archive().updatedAt > future)
        assertTrue(f.archive().completedAt < future)
        assertTrue(ReadingSql.rows(f.db, "tb_agent_actions", "id = ?", arrayOf(goalAction)).isNotEmpty())
        f.now += 31L * 24 * 60 * 60 * 1000
        assertEquals(NativeReadingUndoResult.EXPIRED, f.actions.undo(action))
    }

    @Test fun concurrentRawEditAndThirtyDayExpiryProtectUndo() = fixture { f ->
        val action = f.complete()
        f.now += 31L * 24 * 60 * 60 * 1000
        assertEquals(NativeReadingUndoResult.EXPIRED, f.actions.undo(action))
        f.actions.reopenBook(f.book.id, f.archive(), f.snapshot, true, device)
        val next = f.actions.completeBook(f.prepare(), true, device)
        f.db.update("tb_reading_artifacts", ContentValues().apply { put("session_id", "imported-concurrent-change") }, "book_id = ?", arrayOf(f.book.id.toString()))
        assertEquals(NativeReadingUndoResult.CONFLICT, f.actions.undo(next))
        assertEquals("completed", f.archive().state)
    }
}
