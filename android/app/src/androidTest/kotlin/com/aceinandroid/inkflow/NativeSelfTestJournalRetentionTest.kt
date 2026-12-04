package com.aceinandroid.inkflow

import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aceinandroid.inkflow.ai.NativeReadingActions
import com.aceinandroid.inkflow.ai.ReadingSql
import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Actual annotation/native-reading writers over isolated SQLite; no parser, model or reader device data. */
@RunWith(AndroidJUnit4::class)
class NativeSelfTestJournalRetentionTest {
    private class FixtureContext(base: Context, val root: File) : ContextWrapper(base) {
        private val preferences = mutableSetOf<String>()
        override fun getApplicationContext(): Context = this
        override fun getFilesDir() = File(root, "files").apply { mkdirs() }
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

    private class Fixture(val store: BookStore) {
        val db get() = store.writableDatabase
        val now = System.currentTimeMillis()
        val bookId = book("Retention fixture")
        val otherBookId = book("Other retention fixture")
        private fun book(title: String) = db.insertOrThrow("tb_books", null, ContentValues().apply {
            put("title", title); put("file_path", "file/retention-fixture.txt"); put("is_deleted", 0)
        })
        fun seed(session: String, status: String = "applied", book: Long? = bookId,
                 createdAt: Long = now - 29 * DAY, expiresAt: Long = createdAt + 30 * DAY): String {
            val id = UUID.randomUUID().toString()
            db.insertOrThrow("tb_agent_actions", null, ContentValues().apply {
                put("id", id); put("action_type", if (book == null) "profile" else "memory")
                put("target_id", "retention:$id"); if (book == null) putNull("book_id") else put("book_id", book)
                put("before_snapshot", "{\"retentionFixture\":\"before:$id\"}")
                put("after_snapshot", "{\"retentionFixture\":\"after:$id\"}"); put("after_hash", "hash:$id")
                put("status", status); put("session_id", session); put("created_at", createdAt); put("expires_at", expiresAt)
                if (status == "undone") put("undone_at", createdAt + 1)
            })
            return id
        }
        fun selfTestJournals(): Map<String, String> = buildMap {
            for (book in listOf(bookId, otherBookId)) for (status in listOf("applied", "undone", "conflict")) {
                val id = seed("native.reading:self_test.generate", status, book)
                put(id, row(id)!!)
            }
            // A future self-test action remains opaque and retains the same unexpired window.
            val future = seed("native.reading:self_test.future", book = otherBookId)
            put(future, row(future)!!)
        }
        fun row(id: String): String? = ReadingSql.rows(db, "tb_agent_actions", "id = ?", arrayOf(id))
            .singleOrNull()?.let(ReadingSql::canonical)
        fun flood() {
            repeat(205) { index -> seed("native.reading:retention.fixture", book = if (index % 2 == 0) bookId else otherBookId,
                createdAt = now - 60_000 + index) }
        }
        fun annotation() {
            NativeAnnotationActions(db).save(bookId, "Exact retained annotation", "retention:${UUID.randomUUID()}",
                "Chapter", "highlight", "#FFFF00", "", null)
        }
        fun nativeReading() {
            NativeReadingActions(store).saveAiNote(bookId, "Explicit AI note save", "Saved generated text", null,
                ReadingContextSnapshot("Retention fixture", "", "Chapter", progressPercent = 50, readingProgress = .5), true)
        }
        fun unchanged(expected: Map<String, String>) {
            expected.forEach { (id, original) -> assertEquals("Protected self-test journal $id changed", original, row(id)) }
        }
        fun count(where: String): Int = db.rawQuery("SELECT COUNT(*) FROM tb_agent_actions WHERE $where", null)
            .use { it.moveToFirst(); it.getInt(0) }
    }

    private fun fixture(run: (Fixture) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val context = FixtureContext(base, File(base.cacheDir, "self-test-retention-${UUID.randomUUID()}").apply { mkdirs() })
        val store = BookStore(context)
        try { run(Fixture(store)) } finally { store.close(); context.clean() }
    }

    @Test fun annotationThenNativeReadingPreserveEveryUnexpiredSelfTestJournal() = fixture { f ->
        val retained = f.selfTestJournals()
        f.flood(); f.annotation(); f.unchanged(retained)
        assertEquals(200, f.count("session_id NOT GLOB 'native.reading:self_test.*'"))
        f.flood(); f.nativeReading(); f.unchanged(retained)
        assertEquals(200, f.count("session_id = 'native.reading:retention.fixture' OR session_id = 'native.reading:note-save'"))
        f.flood(); f.annotation(); f.unchanged(retained)
        assertEquals(200, f.count("session_id NOT GLOB 'native.reading:self_test.*'"))
    }

    @Test fun nativeReadingThenAnnotationPreserveEveryUnexpiredSelfTestJournal() = fixture { f ->
        val retained = f.selfTestJournals()
        f.flood(); f.nativeReading(); f.unchanged(retained)
        assertEquals(200, f.count("session_id = 'native.reading:retention.fixture' OR session_id = 'native.reading:note-save'"))
        f.flood(); f.annotation(); f.unchanged(retained)
        assertEquals(200, f.count("session_id NOT GLOB 'native.reading:self_test.*'"))
        f.flood(); f.nativeReading(); f.unchanged(retained)
    }

    @Test fun bothWritersStillRemoveExpiredSelfTestJournals() = fixture { f ->
        val retained = f.selfTestJournals()
        val beforeAnnotation = f.seed("native.reading:self_test.generate", expiresAt = f.now - 1)
        f.annotation()
        assertNull(f.row(beforeAnnotation)); f.unchanged(retained)
        val beforeNativeReading = f.seed("native.reading:self_test.generate", expiresAt = f.now - 1)
        f.nativeReading()
        assertNull(f.row(beforeNativeReading)); f.unchanged(retained)
    }

    @Test fun annotationCountCapStillPrunesProfilesAndOtherNonSelfTestDomains() = fixture { f ->
        val retained = f.selfTestJournals()
        val profile = f.seed("native.reading:profile.confirm", book = null)
        val coach = f.seed("native.reading:coach.reading_goal_save")
        val mystery = f.seed("native.reading:mystery.resolve")
        val lookalike = f.seed("native.reading:selfXtest.generate")
        f.flood(); f.annotation()
        for (id in listOf(profile, coach, mystery, lookalike)) assertNull(f.row(id))
        f.unchanged(retained)
        assertEquals(200, f.count("session_id NOT GLOB 'native.reading:self_test.*'"))
    }

    companion object { private const val DAY = 24L * 60 * 60 * 1000 }
}
