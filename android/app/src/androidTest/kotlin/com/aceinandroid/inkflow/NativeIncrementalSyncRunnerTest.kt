package com.aceinandroid.inkflow

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import com.aceinandroid.inkflow.ai.NativeReadingActions
import com.aceinandroid.inkflow.ai.NativeReaderPreferenceState
import com.aceinandroid.inkflow.core.ai.ReaderProfileStatus
import com.aceinandroid.inkflow.core.ai.ReaderProfileRules
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.UUID

/** Exercises the real runner and SQLite boundary against a conditional-write WebDAV fixture. */
@RunWith(AndroidJUnit4::class)
class NativeIncrementalSyncRunnerTest {
    private val base = InstrumentationRegistry.getInstrumentation().targetContext
    private val preferences = mutableSetOf<String>()
    private inner class LocalContext(private val dir: File) : ContextWrapper(base) {
        init { dir.mkdirs() }
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = File(dir, "files").apply { mkdirs() }
        override fun getCacheDir(): File = File(dir, "cache").apply { mkdirs() }
        override fun getDatabasePath(name: String): File = File(dir, "db/$name").apply { parentFile!!.mkdirs() }
        override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?): SQLiteDatabase =
            SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
        override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?): SQLiteDatabase =
            SQLiteDatabase.openDatabase(getDatabasePath(name).path, factory, SQLiteDatabase.CREATE_IF_NECESSARY, errorHandler)
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val key = "${dir.parentFile!!.name}-${dir.name}-$name"
            preferences += key
            return base.getSharedPreferences(key, mode)
        }
    }
    private class Server : WebDavClient {
        data class Entry(val text: String, val etag: String)
        val entries = linkedMapOf<String, Entry>()
        var revision = 0
        var rejectWrites = false
        override fun ensureDirectory(path: String) = Unit
        override fun resources(path: String, depth: Int): List<WebDavResource> = entries.filterKeys {
            it.substringBeforeLast('/') == path
        }.map { (key, value) -> WebDavResource(key.substringAfterLast('/'), false,
            value.text.toByteArray().size.toLong(), null, value.etag) }
        override fun download(path: String, target: File, maxBytes: Long) {
            val text = entries.getValue(path).text
            require(text.toByteArray().size <= maxBytes)
            target.writeText(text)
        }
        override fun upload(path: String, file: File, condition: WebDavWriteCondition?) {
            val current = entries[path]
            if (rejectWrites || when (condition) {
                WebDavWriteCondition.Absent -> current != null
                is WebDavWriteCondition.Match -> current?.etag != condition.etag
                null -> true
            }) throw IOException("WebDAV PUT failed: 412")
            entries[path] = Entry(file.readText(), "\"${++revision}\"")
        }
    }
    private fun sandbox(test: (File) -> Unit) {
        val root = File(base.cacheDir, "delta-runner-${UUID.randomUUID()}").apply { mkdirs() }
        try { test(root) } finally {
            root.deleteRecursively()
            preferences.forEach(base::deleteSharedPreferences)
        }
    }
    private fun import(context: Context, store: BookStore, text: String): StoredBook =
        store.import(Uri.fromFile(File(context.cacheDir, "Book.txt").apply { writeText(text) }))

    @Test fun twoInstallationsExchangeBookRowsWithoutReplacingReadingPosition() = sandbox { root ->
        val firstContext = LocalContext(File(root, "first"))
        val secondContext = LocalContext(File(root, "second"))
        val first = BookStore(firstContext)
        val second = BookStore(secondContext)
        try {
            val a = import(firstContext, first, "Shared text. One paragraph.")
            import(secondContext, second, "Another book, shifts the database ID.")
            val b = import(secondContext, second, "Shared text. One paragraph.")
            assertNotEquals(a.id, b.id)
            first.writableDatabase.execSQL("INSERT INTO tb_reading_memory_documents(id,book_id,title,markdown,created_at,updated_at) VALUES ('memory',?,'Title','User memory',10,100)", arrayOf(a.id))
            val server = Server()
            assertEquals(4, NativeIncrementalSync(firstContext).synchronize(first, server).uploaded)
            NativeIncrementalSync(secondContext).synchronize(second, server)
            second.readableDatabase.rawQuery("SELECT book_id,markdown FROM tb_reading_memory_documents WHERE id='memory'", null).use {
                assertTrue(it.moveToFirst()); assertEquals(b.id, it.getLong(0)); assertEquals("User memory", it.getString(1))
            }
            assertEquals(0.0, second.all().first { it.id == b.id }.progress, 0.00001)
            // The second installation also publishes its unrelated filler book branch.
            assertEquals(9, server.entries.size)
            assertEquals(2, server.entries.keys.count { it.contains("reading-skills/v1") })
            assertEquals(3, server.entries.keys.count { it.contains("reading-agent") })
            assertEquals(2, server.entries.keys.count { it.contains("vocabulary/v1") })
            assertEquals(2, server.entries.keys.count { it.contains("reader-preferences/v1") })
        } finally { first.close(); second.close() }
    }

    @Test fun futureOwnBranchAndConditionalWriteConflictsCannotBeOverwritten() = sandbox { root ->
        val context = LocalContext(File(root, "first"))
        val store = BookStore(context)
        try {
            import(context, store, "Shared text. One paragraph.")
            val sync = NativeIncrementalSync(context)
            val server = Server()
            sync.synchronize(store, server)
            val key = server.entries.keys.first { it.contains("reading-agent") }
            val old = server.entries.getValue(key)
            val future = JSONObject(old.text).put("schemaVersion", 2).toString()
            server.entries[key] = Server.Entry(future, old.etag)
            val report = sync.synchronize(store, server)
            assertTrue(report.conflicts > 0); assertTrue(report.ignored > 0)
            assertEquals(future, server.entries.getValue(key).text)
            server.rejectWrites = true
            assertTrue(sync.synchronize(store, server).conflicts >= 2)
            assertEquals(future, server.entries.getValue(key).text)
        } finally { store.close() }
    }
    @Test fun emptyLibrariesExchangeAuthorizedGlobalDecisionsAndResetWithoutRemoteActionOrAiSessionWrites() = sandbox { root ->
        val aContext = LocalContext(File(root, "first"))
        val bContext = LocalContext(File(root, "second"))
        BookStore(aContext).use { a -> BookStore(bContext).use { b ->
            val key = "explanationDepth"
            val aActions = NativeReadingActions(a) { 100L }.readerPreferences
            val bActions = NativeReadingActions(b) { 200L }.readerPreferences
            aActions.confirm(aActions.expectation(key), "brief", "device-a", true)
            val candidateKey = "explanationOrder"
            val candidate = ReaderProfileRules.recordEvidence(null, candidateKey,
                mapOf("order" to "step_by_step"), "authentic-local-session", 10L)
            val candidateState = NativeReaderPreferenceState.create(candidateKey, null, 0L, candidate)
            a.writableDatabase.insertOrThrow("tb_reader_profile_items", null,
                NativeReaderPreferenceState.values(candidateState))
            val candidateBefore = NativeReaderPreferenceState.encode(candidateState)
            val bBefore = bActions.expectation(key)
            val server = Server()
            val aSync = NativeIncrementalSync(aContext)
            val bSync = NativeIncrementalSync(bContext)
            assertEquals(3, aSync.synchronize(a, server).uploaded)
            bSync.synchronize(b, server)
            assertTrue(a.all().isEmpty()); assertTrue(b.all().isEmpty())
            fun state(store: BookStore) = store.readableDatabase.rawQuery(
                "SELECT value_json FROM tb_reader_profile_items WHERE profile_key = ?", arrayOf(key)).use {
                assertTrue(it.moveToFirst())
                requireNotNull(NativeReaderPreferenceState.parse(key, it.getString(0)))
            }
            assertEquals(ReaderProfileStatus.CONFIRMED, state(b).register!!.effective!!.status)
            assertNotEquals(bBefore, bActions.expectation(key))
            assertTrue(bActions.history().isEmpty())
            b.readableDatabase.rawQuery("SELECT count(*) FROM tb_reader_profile_items WHERE profile_key = ?",
                arrayOf(candidateKey)).use { assertTrue(it.moveToFirst()); assertEquals(0L, it.getLong(0)) }
            bActions.reject(bActions.expectation(key), "detailed", "device-b", true)
            val expiry = state(b).register!!.effective!!.rejectedUntil
            bSync.synchronize(b, server)
            aSync.synchronize(a, server)
            assertEquals(ReaderProfileStatus.REJECTED, state(a).register!!.effective!!.status)
            assertEquals(expiry, state(a).register!!.effective!!.rejectedUntil)
            aActions.reset(aActions.expectation(key), "device-a", true)
            aSync.synchronize(a, server)
            bSync.synchronize(b, server)
            assertNull(state(b).register!!.effective)
            assertEquals(2, aActions.history().size)
            assertEquals(1, bActions.history().size)
            a.readableDatabase.rawQuery("SELECT value_json FROM tb_reader_profile_items WHERE profile_key = ?",
                arrayOf(candidateKey)).use { assertTrue(it.moveToFirst()); assertEquals(candidateBefore, it.getString(0)) }
            for (store in listOf(a, b)) for (table in listOf("tb_ai_sessions")) {
                store.readableDatabase.rawQuery("SELECT count(*) FROM $table", null).use {
                    assertTrue(it.moveToFirst()); assertEquals(0L, it.getLong(0))
                }
            }
            for (context in listOf(aContext, bContext))
                assertTrue(context.getSharedPreferences("native_ai_workspace", Context.MODE_PRIVATE).all.isEmpty())
            assertEquals(2, server.entries.keys.count { it.contains("reader-preferences/v1") })
            server.entries.filterKeys { it.contains("reader-preferences/v1") }.values.forEach {
                assertFalse(it.text.contains("profileAction"))
                assertFalse(it.text.contains("before_snapshot"))
                assertFalse(it.text.contains("authentic-local-session"))
            }
        } }
    }

    @Test fun futureOwnProfileBranchIsProtectedIndependentlyOfVocabularyAndSkills() = sandbox { root ->
        val context = LocalContext(File(root, "first"))
        BookStore(context).use { store ->
            val sync = NativeIncrementalSync(context)
            val server = Server()
            sync.synchronize(store, server)
            val key = server.entries.keys.single { it.contains("reader-preferences/v1") }
            val original = server.entries.getValue(key)
            val future = JSONObject(original.text).put("schemaVersion", 99).toString()
            server.entries[key] = Server.Entry(future, original.etag)
            val report = sync.synchronize(store, server)
            assertEquals(IncrementalSyncReport(merged = 2, uploaded = 2, conflicts = 1, ignored = 1), report)
            assertEquals(future, server.entries.getValue(key).text)
            assertTrue(store.all().isEmpty())
        }
    }

}
