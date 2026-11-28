package com.aceinandroid.inkflow

import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import com.aceinandroid.inkflow.ai.NativeBookSourceResolver
import com.aceinandroid.inkflow.ai.NativeReadingOutcomeRepository
import com.aceinandroid.inkflow.ai.ReadingSql
import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import com.aceinandroid.inkflow.core.ai.BookMaterialSource
import com.aceinandroid.inkflow.core.ai.ClosurePolicyRegistry
import com.aceinandroid.inkflow.core.ai.NextReadingActionResolver
import com.aceinandroid.inkflow.core.ai.ReadingOutcome
import com.aceinandroid.inkflow.core.ai.ReadingOutcomeKind
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

/** Real v22 databases and imported text. No provider, gateway, model or UI fixture is installed. */
class NativeReadingOutcomeArchiveDeviceTest {
    private class Fixture(val store: BookStore, val root: File) {
        val now = 1_800_000_000_000L
        val book = store.import(Uri.fromFile(File(root, "Archive fixture.txt").apply {
            writeText("Archive source\n" + (0..11).joinToString("\n\n") { index ->
                "Exact selection $index. " + "Already read supporting text. ".repeat(12)
            })
        }))
        val document = BookParser.inspect(book.file, book.title)
        val chapter = document.chapters.single()
        val text = BookParser.readChapter(book.file, chapter)
        val snapshot = ReadingContextSnapshot(book.title, book.author, chapter.title,
            progressPercent = 100, readingProgress = 1.0, chapterIndex = 0, readOffset = text.length)
        val repository = NativeReadingOutcomeRepository(store)
        val db get() = store.writableDatabase

        init {
            assertEquals("Use the real application v22 schema", 22, db.version)
            store.saveTextPosition(book.id, 0, text.length, 1.0)
        }

        fun source(index: Int): BookMaterialSource {
            val quote = "Exact selection $index."
            val start = text.indexOf(quote)
            check(start >= 0 && text.indexOf(quote, start + 1) == -1)
            return BookMaterialSource(chapter.path, chapter.title, "native:chapter:0:$start", quote,
                (start + quote.length).toDouble() / text.length, 0, start + quote.length)
        }

        fun goal(status: String): String = insert("tb_reading_goals", ContentValues().apply {
            put("title", "Goal $status"); put("status", status)
        })

        fun checkpoint(status: String, href: String = chapter.path, progress: Double = 1.0): String =
            insert("tb_reading_checkpoints", ContentValues().apply {
                put("chapter_href", href); put("chapter_title", chapter.title)
                put("progress", progress); put("status", status)
            })

        fun difficulty(source: BookMaterialSource, status: String, type: String = "concept"): String =
            insert("tb_reading_difficulties", ContentValues().apply {
                put("cfi", source.cfi); put("selected_text", source.text); put("chapter_href", source.chapterHref)
                put("chapter_title", source.chapterTitle); put("difficulty_type", type); put("status", status)
            })

        fun memory(source: BookMaterialSource, type: String = "annotation", owner: Long = book.id): String {
            val hash = ReadingSql.hash(JSONObject().put("cfi", source.cfi).put("text", source.text))
            val existing = ReadingSql.rows(db, "tb_reading_memory_sources", "book_id = ? AND source_type = ? AND content_hash = ?",
                arrayOf(owner.toString(), type, hash)).singleOrNull()
            if (existing != null) return existing.getString("id")
            val id = UUID.randomUUID().toString()
            db.insertOrThrow("tb_reading_memory_sources", null, ContentValues().apply {
                put("id", id); put("book_id", owner); put("source_type", type); put("source_ref", "fixture:$id")
                put("chapter_href", source.chapterHref); put("chapter_title", source.chapterTitle)
                put("cfi", source.cfi); put("text_snapshot", source.text); put("content_hash", hash); put("created_at", now)
            })
            return id
        }

        fun card(status: String, vararg sourceIds: String): String {
            val id = insert("tb_reading_knowledge_cards", ContentValues().apply {
                put("topic_id", "fixture-topic"); put("question", "Question $status")
                put("answer", "Answer from the actual source"); put("status", status)
                put("review_stage", 2); put("next_review_at", 100L)
            })
            sourceIds.forEach { sourceId ->
                db.insertOrThrow("tb_reading_card_sources", null, ContentValues().apply {
                    put("card_id", id); put("source_id", sourceId)
                })
            }
            return id
        }

        private fun insert(table: String, values: ContentValues): String {
            val id = UUID.randomUUID().toString()
            db.insertOrThrow(table, null, values.apply {
                put("id", id); put("book_id", book.id); put("created_at", now); put("updated_at", now)
            })
            return id
        }

        fun archive(snapshot: ReadingContextSnapshot = this.snapshot) = repository.archive(book.id, snapshot)

        fun assertSources(outcomes: List<ReadingOutcome>, snapshot: ReadingContextSnapshot = this.snapshot) {
            outcomes.forEach { outcome ->
                assertEquals(book.id, outcome.bookId)
                if (outcome.kind == ReadingOutcomeKind.GOAL) {
                    assertNull(outcome.source)
                } else {
                    val source = requireNotNull(outcome.source)
                    val start = source.endOffset - source.text.length
                    assertEquals(chapter.path, source.chapterHref)
                    assertEquals(chapter.title, source.chapterTitle)
                    assertEquals("native:chapter:0:$start", source.cfi)
                    assertEquals(text.substring(start, source.endOffset), source.text)
                    assertNotNull(NativeBookSourceResolver(store).resolve(book.id, source, snapshot))
                }
            }
        }

        fun unchangedState(): String = ReadingSql.hash(JSONObject().apply {
            listOf("tb_books", "tb_reading_goals", "tb_reading_checkpoints", "tb_reading_difficulties",
                "tb_reading_knowledge_cards", "tb_reading_memory_sources", "tb_reading_card_sources",
                "tb_agent_actions", "tb_ai_sessions", "tb_reading_tasks").forEach { table ->
                put(table, ReadingSql.array(ReadingSql.rows(db, table, "1 = 1", emptyArray())))
            }
        })
    }

    private fun fixture(test: (Fixture) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(base.cacheDir, "outcome-archive-${UUID.randomUUID()}").apply { mkdirs() }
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
        try { test(Fixture(store, root)) }
        finally { store.close(); preferences.forEach(base::deleteSharedPreferences); root.deleteRecursively() }
    }

    @Test fun archiveRetainsOriginalStatusesAndVersionsWithoutChangingInteractiveDefaults() = fixture { f ->
        val activeGoal = f.goal("active")
        val completedGoal = f.goal("completed")
        val checkpoint = f.checkpoint("skipped")
        val unresolved = f.difficulty(f.source(0), "unresolved")
        val resolved = f.difficulty(f.source(1), "resolved")
        val futureDifficulty = f.difficulty(f.source(2), "future-status")
        val memory = f.memory(f.source(3))
        val activeCard = f.card("active", memory)
        val suggestedCard = f.card("suggested", memory)
        val futureCard = f.card("future-status", memory)
        val before = f.unchangedState()
        val archive = f.archive()
        assertEquals(mapOf(activeGoal to "active", completedGoal to "completed", checkpoint to "skipped",
            unresolved to "unresolved", resolved to "resolved", futureDifficulty to "future-status",
            activeCard to "active", suggestedCard to "suggested", futureCard to "future-status"), archive.associate { it.id to it.status })
        assertTrue(archive.all { it.version == f.now })
        f.assertSources(archive)
        // The existing same-chapter checkpoint rule and live status filters remain unchanged.
        assertEquals(setOf(activeGoal, completedGoal, unresolved, resolved, activeCard),
            f.repository.load(f.book.id, f.snapshot).map { it.id }.toSet())
        assertEquals(setOf(activeGoal, completedGoal), f.repository.goals(f.book.id).map { it.id }.toSet())
        assertEquals(activeGoal, f.repository.activeGoal(f.book.id)!!.id)
        assertEquals(listOf(activeCard), f.repository.cards(f.book.id, f.snapshot).map { it.id })
        assertEquals(before, f.unchangedState())
    }

    @Test fun completedAndUnknownStatusesSurviveButAreNeverImplicitlyRecommended() = fixture { f ->
        val ids = setOf(f.goal("completed"), f.checkpoint("completed"),
            f.difficulty(f.source(0), "future-status"), f.difficulty(f.source(1), "resolved"),
            f.card("future-status", f.memory(f.source(2))), f.card("suggested", f.memory(f.source(3))))
        val before = f.unchangedState()
        val archive = f.archive()
        assertEquals(ids, archive.map { it.id }.toSet())
        f.assertSources(archive)
        ClosurePolicyRegistry().policies.forEach { policy ->
            assertNull(policy.id, NextReadingActionResolver().resolve(f.book.id, policy, archive, f.now,
                f.snapshot.readingProgress, f.snapshot.chapterIndex, f.snapshot.readOffset).outcome)
        }
        assertEquals(before, f.unchangedState())
    }

    @Test fun forgedCfiQuoteChapterAndForeignBookSourcesStayOutOfArchive() = fixture { f ->
        val source = f.source(0)
        val safe = f.difficulty(source, "future-status")
        f.difficulty(f.source(1).copy(text = "A forged quotation."), "future-status")
        f.difficulty(f.source(2).copy(cfi = source.cfi), "future-status")
        f.difficulty(f.source(3).copy(chapterHref = "missing-chapter"), "future-status")
        f.card("future-status", f.memory(f.source(4).copy(text = "Another forged quotation.")))
        f.card("future-status", f.memory(f.source(5).copy(cfi = source.cfi)))
        f.card("future-status")
        val foreign = f.store.import(Uri.fromFile(File(f.root, "Foreign fixture.txt").apply {
            writeText("A separate book with a different content identity.")
        }))
        f.card("future-status", f.memory(source, owner = foreign.id))
        val before = f.unchangedState()
        val archive = f.archive()
        assertEquals(setOf(safe), archive.map { it.id }.toSet())
        f.assertSources(archive)
        assertEquals(before, f.unchangedState())
    }

    @Test fun rewindUsesExactOffsetAndChecksEveryCardSourceEvenAtTheSameProgress() = fixture { f ->
        val early = f.source(0)
        val late = f.source(9)
        val goal = f.goal("completed")
        val earlyDifficulty = f.difficulty(early, "future-status")
        val lateDifficulty = f.difficulty(late, "future-status")
        val earlyMemory = f.memory(early)
        val lateMemory = f.memory(late)
        val earlyCard = f.card("future-status", earlyMemory)
        val lateCard = f.card("future-status", lateMemory)
        val mixedCard = f.card("future-status", earlyMemory, lateMemory)
        val checkpoint = f.checkpoint("pending")
        assertEquals(setOf(goal, earlyDifficulty, lateDifficulty, earlyCard, lateCard, mixedCard, checkpoint),
            f.archive().map { it.id }.toSet())
        val before = f.unchangedState()
        val rewind = f.snapshot.copy(readOffset = early.endOffset)
        val archive = f.archive(rewind)
        assertEquals(setOf(goal, earlyDifficulty, earlyCard), archive.map { it.id }.toSet())
        f.assertSources(archive, rewind)
        assertEquals(setOf(goal), f.archive(rewind.copy(readOffset = early.endOffset - 1)).map { it.id }.toSet())
        assertEquals(setOf(goal), f.archive(f.snapshot.copy(readingProgress = 0.0, progressPercent = 0)).map { it.id }.toSet())
        assertEquals(before, f.unchangedState())
        // A stale larger snapshot cannot widen the actual persisted progress either.
        f.store.saveTextPosition(f.book.id, 0, early.endOffset, early.progress)
        val persistedBefore = f.unchangedState()
        assertEquals(setOf(goal, earlyDifficulty, earlyCard), f.archive().map { it.id }.toSet())
        assertEquals(persistedBefore, f.unchangedState())
    }

    @Test fun unknownDifficultyAndMemoryTypesRemainOpaqueAndUnchangedWithoutRecommendation() = fixture { f ->
        f.difficulty(f.source(0), "unresolved", type = "future-difficulty-type")
        f.card("active", f.memory(f.source(1), type = "future-source-type"))
        val before = f.unchangedState()
        assertTrue(f.archive().isEmpty())
        assertTrue(f.repository.load(f.book.id, f.snapshot).isEmpty())
        assertTrue(f.repository.cards(f.book.id, f.snapshot).isEmpty())
        ClosurePolicyRegistry().policies.forEach { policy ->
            assertNull(NextReadingActionResolver().resolve(f.book.id, policy, f.archive(), f.now).outcome)
        }
        assertEquals(before, f.unchangedState())
    }

    @Test fun checkpointRequiresAnActuallyReadWholeChapterWithoutBorrowingWikiEvidence() = fixture { f ->
        val checkpoint = f.checkpoint("pending")
        val before = f.unchangedState()
        assertTrue(f.archive(f.snapshot.copy(readOffset = f.text.length - 1)).isEmpty())
        val archive = f.archive()
        assertEquals(listOf(checkpoint), archive.map { it.id })
        assertEquals(f.text.length, archive.single().source!!.endOffset)
        assertEquals(f.text.takeLast(160), archive.single().source!!.text)
        f.assertSources(archive)
        assertEquals(checkpoint, NextReadingActionResolver().resolve(f.book.id,
            ClosurePolicyRegistry().find("knowledge.argument")!!, archive, f.now,
            1.0, 0, f.text.length).outcome!!.id)
        assertEquals(before, f.unchangedState())
    }
}
