package com.aceinandroid.inkflow

import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aceinandroid.inkflow.ai.*
import com.aceinandroid.inkflow.core.AiProviderConfig
import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import com.aceinandroid.inkflow.core.ai.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** Real preference transactions, gateway, client and journal; only dummy keys and loopback HTTP. */
@RunWith(AndroidJUnit4::class)
class NativeReaderPreferenceGatewayTest {
    private companion object {
        const val KEY = "explanationDepth"
        const val HINT = "Keep explanations concise."
        const val PROVIDER = "preference-loopback"
        const val MODEL = "fixture-model"
        const val FIRST_KEY = "dummy-preference-first"
        const val SECOND_KEY = "dummy-preference-second"
    }

    @Test fun confirmedPreferenceIsAbsentFromWireAndAuditByDefault() = runBlocking { fixture { f ->
        assertFalse(f.settings.readingPreferencesEnabled())
        f.confirm()
        f.assertIdle()
        f.execute("reading.chat")
        f.assertAttempt(0, emptyList())
        assertFalse(NativeAiStore(f.context).readingPreferencesEnabled())
    } }

    @Test fun enablingPersistsAcrossStoreInstancesWithoutStartingTransport() = runBlocking { fixture { f ->
        f.confirm()
        f.settings.setReadingPreferencesEnabled(true)
        val reopened = NativeAiStore(f.context)
        assertTrue(reopened.readingPreferencesEnabled())
        reopened.setReadingPreferencesEnabled(false)
        assertFalse(NativeAiStore(f.context).readingPreferencesEnabled())
        reopened.setReadingPreferencesEnabled(true)
        assertTrue(NativeAiStore(f.context).readingPreferencesEnabled())
        f.assertIdle()
        f.execute("reading.chat")
        f.assertAttempt(0, listOf(KEY))
    } }

    @Test fun chatResetAndUndoChangeSubsequentWirePromptsAndExactAuditKeys() = runBlocking { fixture { f ->
        f.confirm()
        f.settings.setReadingPreferencesEnabled(true)
        f.assertIdle()
        f.execute("reading.chat")
        f.assertAttempt(0, listOf(KEY))

        val reset = f.preferences.reset(f.preferences.presentation(KEY).expectation, "fixture-device", true)
        assertNull(f.preferences.presentation(KEY).status)
        assertEquals(1, f.server.requests.size)
        assertEquals(1, f.rows().size)
        f.execute("reading.chat")
        f.assertAttempt(1, emptyList())

        assertEquals(NativeReadingUndoResult.UNDONE,
            f.preferences.undo(reset, f.preferences.presentation(KEY).expectation, "fixture-device", true))
        assertEquals(ReaderProfileStatus.CONFIRMED, f.preferences.presentation(KEY).status)
        assertEquals(2, f.server.requests.size)
        assertEquals(2, f.rows().size)
        f.execute("reading.chat")
        f.assertAttempt(2, listOf(KEY))
        assertEquals(3, f.server.requests.size)
        assertEquals(3, f.rows().size)
    } }

    @Test fun explainAdoptsTheConfirmedFixedHintAndOnlyItsExactKey() = runBlocking { fixture { f ->
        f.confirm()
        // This confirmed local setting has no prompt instruction and must not enter adoption audit.
        val localKey = "interruptionTolerance"
        f.preferences.confirm(f.preferences.presentation(localKey).expectation, "high", "fixture-device", true)
        f.settings.setReadingPreferencesEnabled(true)
        f.assertIdle()
        f.execute("reading.explain")
        f.assertAttempt(0, listOf(KEY))
    } }

    @Test fun candidateRejectedAndUnknownStoredPreferenceNeverReachWireOrAudit() = runBlocking { fixture { f ->
        val candidate = ReaderProfileRules.recordEvidence(null, KEY, mapOf("depth" to "brief"),
            "fixture-reading-session", System.currentTimeMillis(), explicit = true)
        f.store.writableDatabase.insertOrThrow("tb_reader_profile_items", null,
            NativeReaderPreferenceState.values(NativeReaderPreferenceState.create(KEY, null, 0, candidate)))
        assertEquals(ReaderProfileStatus.CANDIDATE, f.preferences.presentation(KEY).status)
        f.settings.setReadingPreferencesEnabled(true)
        f.assertIdle()
        f.execute("reading.chat")
        f.assertAttempt(0, emptyList())

        f.preferences.reject(f.preferences.presentation(KEY).expectation, "brief", "fixture-device", true)
        assertEquals(ReaderProfileStatus.REJECTED, f.preferences.presentation(KEY).status)
        assertEquals(1, f.server.requests.size)
        f.execute("reading.explain")
        f.assertAttempt(1, emptyList())

        f.confirm()
        val unknown = f.store.readableDatabase.rawQuery(
            "SELECT value_json FROM tb_reader_profile_items WHERE profile_key = ?", arrayOf(KEY)).use {
            check(it.moveToFirst())
            JSONObject(it.getString(0)).put("schemaVersion", 999).toString()
        }
        assertEquals(1, f.store.writableDatabase.update("tb_reader_profile_items",
            ContentValues().apply { put("value_json", unknown) }, "profile_key = ?", arrayOf(KEY)))
        assertEquals(2, f.server.requests.size)
        f.execute("reading.chat")
        f.assertAttempt(2, emptyList())
        f.store.readableDatabase.rawQuery(
            "SELECT value_json FROM tb_reader_profile_items WHERE profile_key = ?", arrayOf(KEY)).use {
            assertTrue(it.moveToFirst()); assertEquals(unknown, it.getString(0))
        }
        assertEquals(3, f.server.requests.size)
        assertEquals(3, f.rows().size)
    } }

    @Test fun translationExcludesConfirmedPreferencesWithBetaEnabled() = runBlocking { fixture { f ->
        f.confirm()
        f.settings.setReadingPreferencesEnabled(true)
        f.assertIdle()
        f.execute("reading.translate")
        f.assertAttempt(0, emptyList())
        assertEquals("reading.translate", f.rows().single().getString("workload"))
        assertEquals(AiProviderRole.LIGHTWEIGHT.name, f.rows().single().getString("role"))
    } }

    @Test fun disablingBetaRemovesConfirmedHintFromNextActualRequest() = runBlocking { fixture { f ->
        f.confirm()
        f.settings.setReadingPreferencesEnabled(true)
        f.assertIdle()
        f.execute("reading.chat")
        f.assertAttempt(0, listOf(KEY))
        f.settings.setReadingPreferencesEnabled(false)
        assertEquals(ReaderProfileStatus.CONFIRMED, f.preferences.presentation(KEY).status)
        assertEquals(1, f.server.requests.size)
        assertEquals(1, f.rows().size)
        f.execute("reading.explain")
        f.assertAttempt(1, emptyList())
        assertEquals(2, f.server.requests.size)
        assertEquals(2, f.rows().size)
    } }

    @Test fun retryAfter429RechecksBetaBeforeSecondKeyAndAuditsEachAttempt() = runBlocking {
        retryAfter429 { settings.setReadingPreferencesEnabled(false) }
    }

    @Test fun retryAfter429ReprojectsResetBeforeSecondKeyAndAuditsEachAttempt() = runBlocking {
        retryAfter429 { preferences.reset(preferences.presentation(KEY).expectation, "fixture-device", true) }
    }

    private suspend fun retryAfter429(change: Fixture.() -> Unit) = fixture { f ->
        f.confirm()
        f.settings.setReadingPreferencesEnabled(true)
        f.server.beforeFirst429 = {
            // Mutation happens after the first actual request, before the retryable response.
            val started = f.rows().single()
            assertEquals(AiTransportAttemptStatus.STARTED.name, started.getString("status"))
            assertEquals(listOf(KEY), started.getJSONArray("adoptedPreferenceKeys").strings())
            f.change()
        }
        f.assertIdle()
        val result = f.execute("reading.chat", expectedAttempts = 2)
        assertEquals(PROVIDER, result.providerId)
        assertEquals(2, f.server.requests.size)
        assertEquals(2, f.rows().size)
        f.assertAttempt(0, listOf(KEY), AiTransportAttemptStatus.TRANSPORT_FAILURE)
        f.assertAttempt(1, emptyList())
        val (first, second) = f.rows()
        assertEquals(429, first.getInt("httpStatus"))
        assertTrue(first.getBoolean("retryable"))
        assertEquals(first.getString("traceId"), second.getString("traceId"))
        assertEquals(first.getString("requestId"), second.getString("requestId"))
        assertEquals(1, first.getInt("ordinal"))
        assertEquals(2, second.getInt("ordinal"))
        assertEquals("Bearer $FIRST_KEY", f.server.requests[0].authorization)
        assertEquals("Bearer $SECOND_KEY", f.server.requests[1].authorization)
    }

    private class FixtureContext(base: Context, val root: File) : ContextWrapper(base) {
        private val preferenceNames = Collections.synchronizedSet(mutableSetOf<String>())
        override fun getApplicationContext(): Context = this
        override fun getFilesDir() = File(root, "files").apply { mkdirs() }
        override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
        override fun getDatabasePath(name: String) = File(root, "databases/$name").apply { parentFile!!.mkdirs() }
        override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?) =
            SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
        override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?) =
            SQLiteDatabase.openDatabase(getDatabasePath(name).path, factory, SQLiteDatabase.CREATE_IF_NECESSARY, errorHandler)
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val scoped = "${root.name}-$name"
            preferenceNames += scoped
            return baseContext.getSharedPreferences(scoped, mode)
        }
        fun clean() {
            preferenceNames.forEach(baseContext::deleteSharedPreferences)
            root.deleteRecursively()
        }
    }

    private class Fixture(val context: FixtureContext, val store: BookStore, val server: LoopbackServer) {
        val settings = NativeAiStore(context)
        val preferences = NativeReadingActions(store).readerPreferences
        private val bookId: Long
        private val snapshot: ReadingContextSnapshot
        private val gateway: NativeAiGateway
        init {
            val source = File(context.cacheDir, "preference-fixture.txt").apply {
                writeText("Chapter 1\nThe small lantern lights the reader's desk.\n")
            }
            val imported = store.import(Uri.fromFile(source))
            bookId = imported.id
            val chapter = BookParser.inspect(imported.file, imported.title).chapters.first()
            val text = BookParser.readChapter(imported.file, chapter)
            check(text.contains("small lantern"))
            store.savePosition(bookId, 0, progress = 1.0)
            val book = store.all().single { it.id == bookId }
            snapshot = ReadingContextSnapshot(book.title, book.author, chapter.title,
                progressPercent = 100, readingProgress = 1.0, chapterIndex = 0, readOffset = text.length)
            val provider = RegisteredAiProvider(PROVIDER, "Loopback fixture",
                AiProviderConfig(baseUrl = "http://127.0.0.1:${server.port}/v1", apiKey = FIRST_KEY, model = MODEL),
                listOf(FIRST_KEY, SECOND_KEY))
            settings.saveRegistry(AiProviderRegistry(listOf(provider), PROVIDER, PROVIDER))
            check(settings.loadRegistry().providers == listOf(provider))
            gateway = NativeAiGateway(context, store)
        }
        fun confirm() {
            preferences.confirm(preferences.presentation(KEY).expectation, "brief", "fixture-device", true)
            assertEquals("brief", preferences.presentation(KEY).choice)
            assertEquals(ReaderProfileStatus.CONFIRMED, preferences.presentation(KEY).status)
        }
        fun rows(): List<JSONObject> {
            val prefs = context.getSharedPreferences("native_ai_workspace", Context.MODE_PRIVATE)
            val raw = prefs.getString(NativeAiAttemptJournal.KEY, null) ?: return emptyList()
            val root = JSONObject(raw)
            assertEquals(1, root.getInt("version"))
            assertFalse(root.getBoolean("truncated"))
            val attempts = root.getJSONArray("attempts")
            return (0 until attempts.length()).map(attempts::getJSONObject)
        }
        fun assertIdle() {
            server.assertHealthy()
            assertEquals("Local setup/choice/gate must not invoke transport", 0, server.requests.size)
            assertTrue(rows().isEmpty())
            assertFalse(context.getSharedPreferences("native_ai_workspace", Context.MODE_PRIVATE)
                .contains(NativeAiAttemptJournal.KEY))
        }
        suspend fun execute(workload: String, expectedAttempts: Int = 1): AiRequestResult {
            val request = AiRequest("preference-${UUID.randomUUID()}", workload, snapshot,
                "Explain the small lantern.", userAuthorized = true, bookId = bookId)
            val answer = StringBuilder()
            val result = try {
                withTimeout(20_000) { gateway.execute(request) { answer.append(it) } }
            } finally { server.assertHealthy() }
            assertEquals("Fixture answer", answer.toString())
            assertEquals(expectedAttempts, result.attempts)
            assertEquals(PROVIDER, result.providerId)
            assertEquals(MODEL, result.model)
            val journal = rows()
            assertEquals(server.requests.size, journal.size)
            val attempts = journal.filter { it.getString("requestId") == request.id }
            assertEquals(expectedAttempts, attempts.size)
            attempts.forEachIndexed { index, row ->
                assertEquals(workload, row.getString("workload"))
                assertEquals(index + 1, row.getInt("ordinal"))
            }
            return result
        }
        fun assertAttempt(index: Int, adopted: List<String>, status: AiTransportAttemptStatus = AiTransportAttemptStatus.SUCCEEDED) {
            server.assertHealthy()
            val wire = server.requests[index]
            assertEquals("POST /v1/chat/completions HTTP/1.1", wire.start)
            assertEquals(MODEL, wire.body.getString("model"))
            assertTrue(wire.body.getBoolean("stream"))
            val messages = wire.body.getJSONArray("messages")
            assertEquals("system", messages.getJSONObject(0).getString("role"))
            val system = messages.getJSONObject(0).getString("content")
            assertTrue(system.contains("Reading method:"))
            assertEquals("user", messages.getJSONObject(messages.length() - 1).getString("role"))
            assertEquals("Explain the small lantern.", messages.getJSONObject(messages.length() - 1).getString("content"))
            if (KEY in adopted) {
                assertTrue(system.contains(HINT))
                assertEquals(system.indexOf(HINT), system.lastIndexOf(HINT))
            } else {
                // Check every known fixed hint in the entire wire body, not only a label or key.
                ReaderPreferenceVocabulary.choices.forEach { (key, choices) -> choices.forEach { choice ->
                    ReaderPreferenceVocabulary.instruction(key, ReaderPreferenceVocabulary.value(key, choice)!!)?.let {
                        assertFalse("Ineligible preference hint in wire: $key", wire.body.toString().contains(it))
                    }
                } }
            }
            val row = rows()[index]
            assertEquals(adopted, row.getJSONArray("adoptedPreferenceKeys").strings())
            assertEquals(PROVIDER, row.getString("providerId"))
            assertEquals(MODEL, row.getString("model"))
            assertEquals(bookId, row.getLong("bookId"))
            assertEquals(status.name, row.getString("status"))
            assertEquals(status == AiTransportAttemptStatus.SUCCEEDED, row.getBoolean("partialOutput"))
        }
    }

    private data class WireRequest(val start: String, val authorization: String, val body: JSONObject)

    private class LoopbackServer : Closeable {
        private val endpoint = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 500 }
        val port get() = endpoint.localPort
        val requests = CopyOnWriteArrayList<WireRequest>()
        private val failure = AtomicReference<Throwable?>()
        @Volatile var beforeFirst429: (() -> Unit)? = null
        private val worker = thread(isDaemon = true, name = "preference-gateway-loopback") {
            try {
                while (!endpoint.isClosed) {
                    val socket = try { endpoint.accept() }
                    catch (_: SocketTimeoutException) { continue }
                    catch (closed: SocketException) {
                        if (endpoint.isClosed) break else throw closed
                    }
                    socket.use {
                        it.soTimeout = 2_000
                        check(it.inetAddress.isLoopbackAddress)
                        val input = it.getInputStream().buffered()
                        var headerBytes = 0
                        fun line(): String = buildString {
                            while (true) {
                                val byte = input.read()
                                check(byte >= 0) { "Truncated HTTP header" }
                                check(++headerBytes <= 65_536 && length < 8_192) { "Oversized HTTP header" }
                                if (byte == 10) break
                                if (byte != 13) append(byte.toChar())
                            }
                        }
                        val start = line()
                        val headers = mutableMapOf<String, String>()
                        var count = 0
                        while (true) {
                            val header = line()
                            if (header.isEmpty()) break
                            check(++count <= 64 && ':' in header) { "Invalid HTTP headers" }
                            val name = header.substringBefore(':').trim().lowercase()
                            check(headers.put(name, header.substringAfter(':').trim()) == null) { "Duplicate HTTP header" }
                        }
                        check("transfer-encoding" !in headers) { "Chunked fixture request is unsupported" }
                        val length = requireNotNull(headers["content-length"]?.toIntOrNull())
                        check(length in 1..65_536) { "Invalid HTTP body length" }
                        val bytes = ByteArray(length)
                        var offset = 0
                        while (offset < length) {
                            val read = input.read(bytes, offset, length - offset)
                            check(read > 0) { "Truncated HTTP body" }
                            offset += read
                        }
                        check(requests.size < 16) { "Unexpected transport loop" }
                        requests += WireRequest(start, headers["authorization"].orEmpty(), JSONObject(String(bytes, Charsets.UTF_8)))
                        val change = beforeFirst429.takeIf { requests.size == 1 }
                        change?.invoke()
                        val code = if (change != null) "429 Too Many Requests" else "200 OK"
                        val body = if (change != null) "{\"error\":\"fixture retry\"}" else JSONObject()
                            .put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("content", "Fixture answer"))))
                            .put("usage", JSONObject().put("prompt_tokens", 12).put("completion_tokens", 2)).toString()
                        val response = body.toByteArray(Charsets.UTF_8)
                        it.getOutputStream().apply {
                            write("HTTP/1.1 $code\r\nContent-Type: application/json\r\nContent-Length: ${response.size}\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                            write(response); flush()
                        }
                    }
                }
            } catch (problem: Throwable) {
                failure.set(problem)
            }
        }
        fun assertHealthy() { failure.get()?.let { throw AssertionError("Loopback worker failed", it) } }
        override fun close() {
            endpoint.close()
            worker.join(3_000)
            assertFalse("Loopback worker did not stop", worker.isAlive)
            assertHealthy()
        }
    }

    private suspend fun fixture(block: suspend (Fixture) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val context = FixtureContext(base, File(base.cacheDir, "preference-gateway-${UUID.randomUUID()}").apply { mkdirs() })
        val store = BookStore(context)
        try {
            LoopbackServer().use { server -> block(Fixture(context, store, server)) }
        } finally {
            try { store.close() } finally { context.clean() }
        }
    }
}

private fun JSONArray.strings(): List<String> = (0 until length()).map(::getString)
