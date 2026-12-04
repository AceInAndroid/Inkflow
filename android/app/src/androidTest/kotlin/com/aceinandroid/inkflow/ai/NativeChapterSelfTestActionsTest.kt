package com.aceinandroid.inkflow.ai

import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aceinandroid.inkflow.BookParser
import com.aceinandroid.inkflow.BookStore
import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import com.aceinandroid.inkflow.core.ai.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Production recapture/codec/SQLite/action integration; isolated files and no provider or device data. */
@RunWith(AndroidJUnit4::class)
class NativeChapterSelfTestActionsTest {
    private class FixtureContext(base: Context, val root: File) : ContextWrapper(base) {
        private val preferences = mutableSetOf<String>()
        override fun getApplicationContext(): Context = this
        override fun getFilesDir() = File(root, "files").apply { mkdirs() }
        override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
        override fun getDatabasePath(name: String) = File(root, "databases/$name").apply { parentFile!!.mkdirs() }
        override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?) =
            SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
        override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?) =
            SQLiteDatabase.openDatabase(getDatabasePath(name).path, factory, SQLiteDatabase.CREATE_IF_NECESSARY, errorHandler)
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val key = "${root.name}-$name"; preferences += key
            return baseContext.getSharedPreferences(key, mode)
        }
        fun clean() { preferences.forEach(baseContext::deleteSharedPreferences); root.deleteRecursively() }
    }

    private class Fixture(val store: BookStore, val bookId: Long) {
        var now = 1_800_000_000_000L
        val db get() = store.writableDatabase
        val actions = NativeReadingActions(store) { now }
        val tasks = ReadingTaskRepository(store)
        val service = NativeChapterSelfTestService(store, NativeBookRequestExecutor { _, _ -> error("No model requests") })
        val book get() = store.all().single { it.id == bookId }
        fun snapshot(): ReadingContextSnapshot {
            val document = BookParser.inspect(book.file, book.title)
            return ReadingContextSnapshot(book.title, book.author, document.chapters[2].title,
                progressPercent = 67, readingProgress = 2.0 / 3, chapterIndex = 2, readOffset = 0)
        }
        fun candidate(): Candidate {
            val queued = service.create(service.plan(book, snapshot()), true)
            val task = tasks.transition(queued, ReadingTaskEvent.START, true)
            val resolver = NativeChapterSelfTestSourceResolver(store)
            val request = resolver.request(task)
            val source = resolver.capture(request)
            return Candidate(task, request, source, ChapterSelfTestContract.parse(response(source), source))
        }
        fun rows(table: String) = ReadingSql.rows(db, table, "book_id = ?", arrayOf(bookId.toString()))
        fun save(candidate: Candidate) = actions.selfTests.save(candidate.quiz, candidate.source, candidate.request)
    }
    private data class Candidate(val task: StoredReadingTask, val request: AiRequest,
        val source: ChapterSelfTestSource, val quiz: ChapterSelfTest)

    private fun fixture(run: (Fixture) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val context = FixtureContext(base, File(base.cacheDir, "self-test-actions-${UUID.randomUUID()}").apply { mkdirs() })
        val store = BookStore(context)
        try {
            val file = File(context.cacheDir, "test.epub")
            ZipOutputStream(file.outputStream()).use { zip ->
                fun entry(path: String, text: String) {
                    zip.putNextEntry(ZipEntry(path)); zip.write(text.toByteArray()); zip.closeEntry()
                }
                entry("META-INF/container.xml", "<container><rootfiles><rootfile full-path=\"OPS/book.opf\"/></rootfiles></container>")
                entry("OPS/book.opf", """<package><metadata><title>Self-test action fixture</title><creator>Test</creator></metadata>
                    <manifest>${(0..2).joinToString("") { "<item id=\"c$it\" href=\"c$it.xhtml\" media-type=\"application/xhtml+xml\"/>" }}</manifest>
                    <spine>${(0..2).joinToString("") { "<itemref idref=\"c$it\"/>" }}</spine></package>""")
                (0..2).forEach { index ->
                    val body = if (index == 2) "<p>Current unread material.</p>" else (0..100).joinToString("") {
                        "<p>Alice opened the archive and found a sealed letter. Bob examined ledger number $it.</p>"
                    }
                    entry("OPS/c$index.xhtml", "<html><body><h1>Chapter ${index + 1}</h1>$body</body></html>")
                }
            }
            val book = store.import(Uri.fromFile(file))
            store.savePosition(book.id, 2, progress = 2.0 / 3)
            run(Fixture(store, book.id))
        } finally { store.close(); context.clean() }
    }

    @Test fun generatedRowAndJournalCommitTogetherAndUndoOnlyThisAttempt() = fixture { f ->
        val candidate = f.candidate()
        val position = f.book.position
        val write = f.save(candidate)
        val row = f.rows("tb_reading_quizzes").single()
        assertEquals(write.quizId, row.getString("id"))
        assertEquals(0, row.getInt("completed")); assertTrue(row.isNull("mastery"))
        assertEquals("{}", row.getString("answers"))
        assertTrue(NativeChapterSelfTestCodec.decode(NativeChapterSelfTestCodec.Row(write.quizId, f.bookId,
            row.getString("chapter_href"), row.getString("chapter_title"), row.getString("questions"), row.getString("answers")),
            candidate.source) is NativeChapterSelfTestCodec.Verified)
        val action = f.rows("tb_agent_actions").single()
        assertEquals("memory", action.getString("action_type"))
        assertEquals("native.reading:self_test.generate", action.getString("session_id"))
        assertEquals(f.now + TTL, action.getLong("expires_at"))
        assertEquals(NativeReadingUndoResult.UNDONE, f.actions.undo(write.actionId))
        assertEquals(NativeReadingUndoResult.ALREADY_UNDONE, f.actions.undo(write.actionId))
        assertTrue(f.rows("tb_reading_quizzes").isEmpty())
        assertEquals(position, f.book.position)
    }

    @Test fun unauthorizedWrongWorkloadRepairAndStaleFrozenSourcesCannotWrite() = fixture { f ->
        val candidate = f.candidate()
        for (request in listOf(candidate.request.copy(userAuthorized = false), candidate.request.copy(workload = "reading.chat"),
            candidate.request.copy(id = "${candidate.request.id}:repair"), candidate.request.copy(bookId = f.bookId + 1),
            candidate.request.copy(generationAuthorization = candidate.request.generationAuthorization!!.copy(scope = GenerationScope.WHOLE_BOOK)),
            candidate.request.copy(generationSource = candidate.request.generationSource!!.copy(taskRevision = candidate.task.updatedAt + 1)))) {
            rejects { f.actions.selfTests.save(candidate.quiz, candidate.source, request) }
        }
        rejects { f.actions.selfTests.save(candidate.quiz, candidate.source.copy(chapterText = "changed"), candidate.request) }
        assertTrue(f.rows("tb_reading_quizzes").isEmpty()); assertTrue(f.rows("tb_agent_actions").isEmpty())
    }

    @Test fun pausedTaskAndChangedBookRejectWritesWithoutMovingCheckpoint() = fixture { f ->
        val candidate = f.candidate()
        val paused = f.tasks.transition(candidate.task, ReadingTaskEvent.PAUSE)
        rejects { f.save(candidate) }
        val resumed = f.tasks.transition(paused, ReadingTaskEvent.RESUME, true)
        val resolver = NativeChapterSelfTestSourceResolver(f.store)
        val request = resolver.request(resumed)
        f.book.file.appendText("changed source")
        rejects { f.actions.selfTests.save(candidate.quiz, candidate.source, request) }
        assertEquals(candidate.task.checkpoint, f.tasks.get(f.bookId, resumed.id)!!.checkpoint)
        assertTrue(f.rows("tb_reading_quizzes").isEmpty()); assertTrue(f.rows("tb_agent_actions").isEmpty())
    }

    @Test fun duplicateAttemptNeverOverwritesExistingAnswersOrJournal() = fixture { f ->
        val candidate = f.candidate()
        val write = f.save(candidate)
        f.db.update("tb_reading_quizzes", ContentValues().apply { put("answers", "{\"user\":[\"answer\"]}") },
            "id = ?", arrayOf(write.quizId))
        val before = f.rows("tb_reading_quizzes").single().toString()
        rejects { f.save(candidate) }
        assertEquals(before, f.rows("tb_reading_quizzes").single().toString())
        assertEquals(1, f.rows("tb_agent_actions").size)
    }

    @Test fun newAttemptPreservesOldAndLegacyRowsAndUndoDoesNotTouchThem() = fixture { f ->
        val first = f.candidate()
        val firstWrite = f.save(first)
        f.tasks.transition(first.task, ReadingTaskEvent.COMPLETE)
        val legacy = ContentValues().apply {
            put("id", "legacy"); put("book_id", f.bookId); put("chapter_href", first.source.chunk.chapterHref)
            put("questions", "opaque legacy questions"); put("answers", "opaque legacy answers"); put("updated_at", 1L)
        }
        f.db.insertOrThrow("tb_reading_quizzes", null, legacy)
        val second = f.candidate()
        rejects { f.actions.selfTests.save(first.quiz, second.source, second.request) }
        val secondWrite = f.save(second)
        assertNotEquals(firstWrite.quizId, secondWrite.quizId)
        assertEquals(3, f.rows("tb_reading_quizzes").size)
        assertEquals(NativeReadingUndoResult.UNDONE, f.actions.undo(secondWrite.actionId))
        assertEquals(setOf(firstWrite.quizId, "legacy"), f.rows("tb_reading_quizzes").map { it.getString("id") }.toSet())
        assertEquals("opaque legacy answers", f.rows("tb_reading_quizzes").single { it.getString("id") == "legacy" }.getString("answers"))
    }

    @Test fun journalFailureRollsBackGeneratedRow() = fixture { f ->
        val candidate = f.candidate()
        f.db.execSQL("CREATE TEMP TRIGGER reject_self_test_journal BEFORE INSERT ON tb_agent_actions BEGIN SELECT RAISE(ABORT, 'fixture'); END")
        rejects { f.save(candidate) }
        assertTrue(f.rows("tb_reading_quizzes").isEmpty()); assertTrue(f.rows("tb_agent_actions").isEmpty())
    }

    @Test fun outerCheckpointFailureRollsBackRowAndJournal() = fixture { f ->
        val candidate = f.candidate()
        f.db.execSQL("CREATE TEMP TRIGGER reject_self_test_checkpoint BEFORE UPDATE OF checkpoint_json ON tb_reading_tasks BEGIN SELECT RAISE(ABORT, 'fixture'); END")
        rejects {
            ReadingSql.transaction(f.db) {
                f.save(candidate)
                f.tasks.checkpoint(candidate.task, JSONObject().put("chunkId", candidate.source.chunk.id), 1.0)
            }
        }
        assertTrue(f.rows("tb_reading_quizzes").isEmpty()); assertTrue(f.rows("tb_agent_actions").isEmpty())
        assertEquals(candidate.task.checkpoint, f.tasks.get(f.bookId, candidate.task.id)!!.checkpoint)
    }

    @Test fun answerEditOrBookRemovalBlocksUndoWithoutDeletingQuiz() = fixture { f ->
        val candidate = f.candidate()
        val write = f.save(candidate)
        f.db.update("tb_reading_quizzes", ContentValues().apply { put("answers", "{\"later\":[]}") }, "id = ?", arrayOf(write.quizId))
        assertEquals(NativeReadingUndoResult.CONFLICT, f.actions.undo(write.actionId))
        assertEquals("{\"later\":[]}", f.rows("tb_reading_quizzes").single().getString("answers"))
        f.tasks.transition(candidate.task, ReadingTaskEvent.COMPLETE)
        val next = f.candidate()
        val nextWrite = f.save(next)
        f.store.removeBook(f.bookId)
        assertEquals(NativeReadingUndoResult.CONFLICT, f.actions.undo(nextWrite.actionId))
        assertEquals(2, f.rows("tb_reading_quizzes").size)
    }

    @Test fun unknownOrGenericQuizJournalNeverUsesGenericRestore() = fixture { f ->
        val candidate = f.candidate()
        val write = f.save(candidate)
        val original = f.rows("tb_agent_actions").single()
        val after = JSONObject(original.getString("after_snapshot"))
        after.getJSONObject("chapterSelfTestAction").put("version", 99)
        f.db.update("tb_agent_actions", ContentValues().apply { put("after_snapshot", after.toString()) }, "id = ?", arrayOf(write.actionId))
        assertEquals(NativeReadingUndoResult.UNSUPPORTED, f.actions.undo(write.actionId))
        val genericAfter = JSONObject(original.getString("after_snapshot")).apply { remove("chapterSelfTestAction") }
        val genericBefore = JSONObject(original.getString("before_snapshot")).apply { remove("chapterSelfTestAction") }
        f.db.update("tb_agent_actions", ContentValues().apply {
            put("session_id", "native.reading:unknown"); put("after_snapshot", genericAfter.toString())
            put("before_snapshot", genericBefore.toString()); put("after_hash", ReadingSql.hash(genericAfter))
        }, "id = ?", arrayOf(write.actionId))
        assertEquals(NativeReadingUndoResult.UNSUPPORTED, f.actions.undo(write.actionId))
        assertEquals(1, f.rows("tb_reading_quizzes").size)
    }

    @Test fun unexpiredSelfTestSurvivesGenericTwoHundredRowPruning() = fixture { f ->
        val write = f.save(f.candidate())
        repeat(201) { index ->
            f.db.insertOrThrow("tb_agent_actions", null, ContentValues().apply {
                put("id", "generic-$index"); put("action_type", "memory"); put("target_id", "unused"); put("book_id", f.bookId)
                put("before_snapshot", "{}"); put("after_snapshot", "{}"); put("after_hash", "fixture")
                put("status", "applied"); put("session_id", "native.reading:fixture"); put("created_at", f.now + 1)
                put("expires_at", f.now + TTL)
            })
        }
        f.now += 2
        f.actions.saveAiNote(f.bookId, "Explicit save", "Independent user note", null, f.snapshot(), true)
        assertTrue(f.actions.history(f.bookId).any { it.id == write.actionId })
        assertEquals(200, f.rows("tb_agent_actions").count { it.getString("session_id") != "native.reading:self_test.generate" })
        assertEquals(NativeReadingUndoResult.UNDONE, f.actions.undo(write.actionId))
        assertEquals(1, f.rows("tb_reading_notes").size)
    }

    @Test fun exactThirtyDayExpiryAndLaterPruningPreserveQuizData() = fixture { f ->
        val write = f.save(f.candidate())
        f.now += TTL
        assertEquals(NativeReadingUndoResult.EXPIRED, f.actions.undo(write.actionId))
        assertEquals(1, f.rows("tb_reading_quizzes").size)
        f.now++
        f.actions.saveAiNote(f.bookId, "Explicit save", "Independent user note", null, f.snapshot(), true)
        assertEquals(NativeReadingUndoResult.MISSING, f.actions.undo(write.actionId))
        assertEquals(1, f.rows("tb_reading_quizzes").size)
    }

    companion object {
        private const val TTL = 30L * 24 * 60 * 60 * 1000
        private fun rejects(block: () -> Unit) { assertTrue("Expected a rejected write", runCatching(block).isFailure) }
        private fun response(source: ChapterSelfTestSource): String {
            val questions = JSONArray()
            listOf("recall", "structure", "reflection").forEachIndexed { index, purpose ->
                val options = JSONArray()
                listOf("Supported answer", "Alternative answer", "Another answer", "Not sure").forEachIndexed { i, text ->
                    options.put(JSONObject().put("id", "o$i").put("kind", if (i == 3) "unsure" else "answer").put("text", text))
                }
                questions.put(JSONObject().put("id", "q$index").put("kind", "single_choice").put("purpose", purpose)
                    .put("question", "Which $purpose answer follows from the fragment?").put("options", options)
                    .put("correct", JSONArray(listOf("o0"))).put("evidence", "Alice opened the archive and found a sealed letter."))
            }
            return JSONObject().put("schemaVersion", 1).put("kind", "chapter_self_test").put("bookId", source.bookId)
                .put("attemptId", source.attemptId).put("chapterHref", source.chunk.chapterHref)
                .put("chapterContentHash", source.chapterContentHash).put("chunkId", source.chunk.id).put("questions", questions).toString()
        }
    }
}
