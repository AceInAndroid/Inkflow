package com.aceinandroid.inkflow

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aceinandroid.inkflow.ai.*
import com.aceinandroid.inkflow.core.AiProviderConfig
import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import com.aceinandroid.inkflow.core.ai.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class NativeAiAttemptJournalTest {
    private val base = InstrumentationRegistry.getInstrumentation().targetContext
    private val files = mutableSetOf<String>()
    private val accessedNames = mutableSetOf<String>()
    private val journalReadOnMain = java.util.Collections.synchronizedList(mutableListOf<Boolean>())
    private inner class LocalContext : ContextWrapper(base) {
        private val prefix = "attempt-test-${UUID.randomUUID()}"
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            accessedNames += name
            val file = "$prefix-$name"; files += file
            val delegate = base.getSharedPreferences(file, mode)
            return java.lang.reflect.Proxy.newProxyInstance(SharedPreferences::class.java.classLoader,
                arrayOf(SharedPreferences::class.java)) { _, method, args ->
                if (method.name == "getString" && args?.getOrNull(0) == NativeAiAttemptJournal.KEY)
                    journalReadOnMain += android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
                try { method.invoke(delegate, *(args ?: emptyArray())) }
                catch (failure: java.lang.reflect.InvocationTargetException) { throw failure.targetException }
            } as SharedPreferences
        }
    }
    @After fun cleanUp() { files.forEach(base::deleteSharedPreferences) }
    private fun prefs(context: Context) = context.getSharedPreferences("native_ai_workspace", Context.MODE_PRIVATE)
    private fun health(context: Context, now: Long = System.currentTimeMillis()) = NativeAiAttemptJournal.read(prefs(context), now)
    private fun event(status: AiTransportAttemptStatus = AiTransportAttemptStatus.STARTED, ordinal: Int = 1,
                      partial: Boolean = false) = AiTransportAttempt("request", "reading.chat", AiProviderRole.CONVERSATION,
        "actual.provider", "model", ordinal, status, partial, 42, "task")

    private fun preferenceProjection(key: String, choice: String) = ReaderPreferenceContext.project(listOf(
        ReaderPreferenceRegister.decide(key, ReaderPreferenceRegister.Decision(ReaderProfileStatus.CONFIRMED,
            ReaderPreferenceVocabulary.value(key, choice)!!, 10, 20), "device-a")))
    private fun adoptedKeys(row: JSONObject): List<String> = row.getJSONArray("adoptedPreferenceKeys").let { keys ->
        (0 until keys.length()).map { keys.getString(it) }
    }

    @Test fun startTerminalAndReplaysAreIdempotentAndDoNotWriteTokenUsage() {
        val context = LocalContext(); val journal = NativeAiAttemptJournal(context)
        val trace = UUID.randomUUID().toString()
        assertTrue(journal.record(trace, event()))
        assertEquals(1, health(context).unfinished)
        assertTrue(journal.record(trace, event(AiTransportAttemptStatus.SUCCEEDED, partial = true)))
        assertTrue(journal.record(trace, event(AiTransportAttemptStatus.SUCCEEDED, partial = true)))
        assertTrue(journal.record(trace, event()))
        assertFalse(journal.record(trace, event(AiTransportAttemptStatus.CANCELLED)))
        val view = health(context)
        assertEquals(1, view.observed); assertEquals(1, view.succeeded); assertEquals(0, view.unfinished)
        assertFalse(prefs(context).contains("token_usage"))
        assertFalse(prefs(context).contains(NativeAiUsageJournal.KEY))
    }
    @Test fun repeatedRequestIdUsesSeparateInvocationIdentity() {
        val context = LocalContext(); val journal = NativeAiAttemptJournal(context)
        repeat(2) { journal.observer().observe(event(AiTransportAttemptStatus.TRANSPORT_FAILURE)) }
        assertEquals(2, health(context).failed)
        assertEquals(2, health(context).observed)
    }
    @Test fun actualGatewayRetryAndPartialFailureKeepUnknownTokensSeparate() = runBlocking {
        val context = LocalContext(); val journal = NativeAiAttemptJournal(context)
        val request = AiRequest("request", "reading.chat", ReadingContextSnapshot("private book", "private author", "private chapter"),
            "private prompt", userAuthorized = true, bookId = 42)
        val registry = AiProviderRegistry(listOf(RegisteredAiProvider("actual.provider", "Provider",
            AiProviderConfig(model = "model", apiKey = "PRIVATE-KEY-DO-NOT-RECORD"), listOf("PRIVATE-KEY-DO-NOT-RECORD", "second-key"))))
        var calls = 0
        val preparedRequests = mutableListOf<PreparedAiRequest>()
        var preferenceReads = 0
        val projections = listOf(preferenceProjection("explanationDepth", "brief"),
            preferenceProjection("outputStructure", "outline"))
        val gateway = AiRequestGateway(registry, AiStreamTransport { _, prepared, emit ->
            preparedRequests += prepared
            calls++
            if (calls == 1) throw AiTransportFailure("private exception content", true, 503)
            emit("private generated answer")
            throw AiTransportFailure("partial failed", true)
        }, assembler = AiContextAssembler(readerPreferences = { projections[preferenceReads++] }),
            attemptObserver = journal.observer())
        try { gateway.execute(request) {}; fail("Expected transport failure") } catch (_: AiTransportFailure) { }
        val view = NativeAiCostRepository(context).read()
        assertEquals(2, calls); assertEquals(2, view.attemptHealth.failed)
        assertEquals(1, view.attemptHealth.retries); assertEquals(1, view.attemptHealth.partialFailures)
        assertEquals(0L, view.summarize().totals.tokens.total)
        assertTrue(NativeAiCostGap.FAILED_REQUEST_USAGE_UNAVAILABLE in view.gaps)
        val raw = prefs(context).getString(NativeAiAttemptJournal.KEY, null)!!
        val rows = JSONObject(raw).getJSONArray("attempts")
        assertEquals(2, preferenceReads)
        repeat(2) { index ->
            val row = rows.getJSONObject(index)
            assertEquals(index + 1, row.getInt("ordinal"))
            assertEquals(projections[index].adoptedKeys, preparedRequests[index].adoptedPreferenceKeys)
            assertEquals(preparedRequests[index].adoptedPreferenceKeys, adoptedKeys(row))
            projections[index].instructions.forEach { hint ->
                assertTrue(preparedRequests[index].systemPrompt.contains(hint))
                assertFalse(raw.contains(hint))
            }
        }
        assertFalse(raw.contains("brief")); assertFalse(raw.contains("outline"))
        val failedRow = rows.getJSONObject(0)
        assertEquals(503, failedRow.getInt("httpStatus"))
        assertTrue(failedRow.getBoolean("retryable"))
        listOf("private book", "private author", "private chapter", "private prompt", "private exception content",
            "private generated answer", "PRIVATE-KEY-DO-NOT-RECORD", "second-key").forEach { assertFalse(it, raw.contains(it)) }
    }
    @Test fun nativeProviderDiagnosticRecordsActualHttpStatusWithoutResponseBody() = runBlocking {
        val context = LocalContext()
        val server = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        server.soTimeout = 10_000
        val serverFailure = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        val worker = kotlin.concurrent.thread(isDaemon = true, name = "attempt-http503") {
            try {
                server.accept().use { socket ->
                    socket.soTimeout = 5000
                    val input = socket.getInputStream().buffered()
                    fun line(): String = buildString {
                        while (true) {
                            val value = input.read(); check(value >= 0 && length < 16_384)
                            if (value == 10) break
                            if (value != 13) append(value.toChar())
                        }
                    }
                    line()
                    var length = 0
                    var headers = 0
                    while (true) {
                        val header = line(); if (header.isEmpty()) break
                        check(++headers <= 64)
                        if (header.startsWith("Content-Length:", true)) length = header.substringAfter(':').trim().toInt()
                    }
                    check(length in 1..65_536)
                    repeat(length) { check(input.read() >= 0) }
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                        flush()
                    }
                }
            } catch (failure: Throwable) { serverFailure.set(failure) }
        }
        try {
            val provider = RegisteredAiProvider("loopback-diagnostic", "Test", AiProviderConfig(
                baseUrl = "http://127.0.0.1:${server.localPort}/v1", model = "test-model", apiKey = "loopback-only-key"))
            try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { NativeAiGateway(context).testProvider(provider) }
                fail("Expected HTTP failure")
            }
            catch (failure: AiTransportFailure) { assertEquals(503, failure.httpStatus); assertTrue(failure.retryable) }
            worker.join(5000); assertFalse(worker.isAlive); assertNull(serverFailure.get())
            assertTrue(journalReadOnMain.size >= 2)
            assertFalse("Diagnostic persistence must stay off Main", journalReadOnMain.any { it })
            val health = health(context)
            assertEquals(1, health.observed); assertEquals(1, health.failed)
            val raw = prefs(context).getString(NativeAiAttemptJournal.KEY, null)!!
            val row = JSONObject(raw).getJSONArray("attempts").getJSONObject(0)
            assertEquals("provider.test", row.getString("workload"))
            assertEquals(503, row.getInt("httpStatus"))
            assertFalse(raw.contains("loopback-only-key")); assertFalse(raw.contains("127.0.0.1"))
            assertFalse(prefs(context).contains("token_usage"))
        } finally { server.close(); worker.join(2000) }
    }

    @Test fun cancelledAndUnfinishedAreNotInferredFailures() {
        val context = LocalContext(); val journal = NativeAiAttemptJournal(context)
        journal.observer().observe(event())
        journal.observer().observe(event(AiTransportAttemptStatus.CANCELLED))
        val view = health(context)
        assertEquals(1, view.cancelled); assertEquals(1, view.unfinished)
        assertEquals(0, view.failed); assertEquals(0, view.succeeded)
    }
    @Test fun exactMetadataCannotChangeAcrossOneAttempt() {
        val context = LocalContext(); val journal = NativeAiAttemptJournal(context)
        val trace = UUID.randomUUID().toString(); journal.record(trace, event())
        listOf(event().copy(requestId = "different"), event().copy(providerId = "different"),
            event().copy(bookId = 99), event().copy(taskId = "different"), event().copy(model = "different"))
            .forEach { assertFalse(journal.record(trace, it.copy(status = AiTransportAttemptStatus.SUCCEEDED))) }
        assertEquals(1, health(context).unfinished); assertTrue(health(context).writeFailed)
    }
    @Test fun malformedUnknownAndOverflowRowsAreNotRewrittenOrCredited() {
        val context = LocalContext(); val journal = NativeAiAttemptJournal(context)
        journal.observer().observe(event())
        val valid = prefs(context).getString(NativeAiAttemptJournal.KEY, null)!!
        for ((key, value) in listOf("ordinal" to 4294967297L, "status" to "future-status", "startedAt" to -1L,
            "unexpected" to "private-data")) {
            val root = JSONObject(valid); root.getJSONArray("attempts").getJSONObject(0).put(key, value)
            val invalid = root.toString(); prefs(context).edit().putString(NativeAiAttemptJournal.KEY, invalid).commit()
            assertTrue(health(context).unreadable); assertEquals(0, health(context).observed)
            assertFalse(journal.record(UUID.randomUUID().toString(), event()))
            assertEquals(invalid, prefs(context).getString(NativeAiAttemptJournal.KEY, null))
        }
    }

    @Test fun versionOneRowsWithoutAdoptionRemainReadableAndRetained() {
        val context = LocalContext(); val journal = NativeAiAttemptJournal(context)
        val oldTrace = UUID.randomUUID().toString()
        assertTrue(journal.record(oldTrace, event(AiTransportAttemptStatus.SUCCEEDED)))
        val root = JSONObject(prefs(context).getString(NativeAiAttemptJournal.KEY, null)!!)
        root.getJSONArray("attempts").getJSONObject(0).remove("adoptedPreferenceKeys")
        val legacy = root.toString()
        prefs(context).edit().putString(NativeAiAttemptJournal.KEY, legacy).commit()
        assertEquals(1, health(context).succeeded); assertFalse(health(context).unreadable)
        assertEquals(legacy, prefs(context).getString(NativeAiAttemptJournal.KEY, null))
        assertTrue(journal.record(oldTrace, event(AiTransportAttemptStatus.SUCCEEDED)))
        assertEquals(legacy, prefs(context).getString(NativeAiAttemptJournal.KEY, null))
        assertFalse(journal.record(oldTrace, event().copy(adoptedPreferenceKeys = listOf("explanationDepth"))))
        assertEquals(legacy, prefs(context).getString(NativeAiAttemptJournal.KEY, null))
        assertTrue(journal.record(UUID.randomUUID().toString(), event(AiTransportAttemptStatus.CANCELLED)))
        val saved = JSONObject(prefs(context).getString(NativeAiAttemptJournal.KEY, null)!!)
        assertEquals(1, saved.getInt("version"))
        val rows = saved.getJSONArray("attempts")
        val oldRow = (0 until rows.length()).map(rows::getJSONObject).single { it.getString("traceId") == oldTrace }
        assertFalse(oldRow.has("adoptedPreferenceKeys"))
        assertEquals(1, health(context).succeeded); assertEquals(1, health(context).cancelled)
    }

    @Test fun legacyUnfinishedAttemptCanFinishOnlyWithEmptyAdoption() {
        val context = LocalContext(); val journal = NativeAiAttemptJournal(context)
        val trace = UUID.randomUUID().toString()
        assertTrue(journal.record(trace, event()))
        val root = JSONObject(prefs(context).getString(NativeAiAttemptJournal.KEY, null)!!)
        root.getJSONArray("attempts").getJSONObject(0).remove("adoptedPreferenceKeys")
        val legacy = root.toString()
        prefs(context).edit().putString(NativeAiAttemptJournal.KEY, legacy).commit()
        assertFalse(journal.record(trace, event(AiTransportAttemptStatus.SUCCEEDED)
            .copy(adoptedPreferenceKeys = listOf("explanationDepth"))))
        assertEquals(legacy, prefs(context).getString(NativeAiAttemptJournal.KEY, null))
        assertTrue(journal.record(trace, event(AiTransportAttemptStatus.SUCCEEDED)))
        assertEquals(emptyList<String>(), adoptedKeys(JSONObject(prefs(context)
            .getString(NativeAiAttemptJournal.KEY, null)!!).getJSONArray("attempts").getJSONObject(0)))
    }

    @Test fun adoptionKeysMustStayExactAcrossStartTerminalAndReplaysButCanRefreshPerAttempt() {
        val context = LocalContext(); val journal = NativeAiAttemptJournal(context)
        val allKeys = listOf("explanationDepth", "explanationOrder", "outputStructure", "teachingStyle")
        for (terminal in AiTransportAttemptStatus.entries.filter { it != AiTransportAttemptStatus.STARTED }) {
            val trace = UUID.randomUUID().toString()
            val started = event().copy(adoptedPreferenceKeys = allKeys)
            val finished = started.copy(status = terminal)
            assertTrue(journal.record(trace, started))
            val before = prefs(context).getString(NativeAiAttemptJournal.KEY, null)
            assertFalse(journal.record(trace, finished.copy(adoptedPreferenceKeys = listOf("explanationDepth"))))
            assertEquals(before, prefs(context).getString(NativeAiAttemptJournal.KEY, null))
            assertTrue(journal.record(trace, finished))
            assertTrue(journal.record(trace, finished)); assertTrue(journal.record(trace, started))
            val completed = prefs(context).getString(NativeAiAttemptJournal.KEY, null)
            assertFalse(journal.record(trace, started.copy(adoptedPreferenceKeys = emptyList())))
            assertFalse(journal.record(trace, finished.copy(adoptedPreferenceKeys = emptyList())))
            assertEquals(completed, prefs(context).getString(NativeAiAttemptJournal.KEY, null))
            assertTrue(journal.record(trace, event(ordinal = 2).copy(adoptedPreferenceKeys = listOf("teachingStyle"))))
            assertTrue(journal.record(trace, event(AiTransportAttemptStatus.SUCCEEDED, ordinal = 2)
                .copy(adoptedPreferenceKeys = listOf("teachingStyle"))))
        }
    }

    @Test fun malformedAdoptionArraysAreUnreadableRetainedAndNeverRewritten() {
        val context = LocalContext(); val journal = NativeAiAttemptJournal(context)
        assertTrue(journal.record(UUID.randomUUID().toString(), event()))
        val valid = prefs(context).getString(NativeAiAttemptJournal.KEY, null)!!
        val malformed = listOf<Any>(JSONObject.NULL, "[]", JSONObject(), 1, true,
            JSONArray().put(JSONObject.NULL), JSONArray().put(1), JSONArray().put(true), JSONArray().put(JSONArray()),
            JSONArray().put("futureKey"), JSONArray().put("interruptionTolerance"),
            JSONArray().put("explanationDepth "), JSONArray().put("ExplanationDepth"),
            JSONArray().put("explanationDepth").put("explanationDepth"),
            JSONArray().put("teachingStyle").put("explanationDepth"),
            JSONArray(List(5) { "explanationDepth" }))
        for (value in malformed) {
            val root = JSONObject(valid)
            root.getJSONArray("attempts").getJSONObject(0).put("adoptedPreferenceKeys", value)
            val raw = root.toString()
            prefs(context).edit().putString(NativeAiAttemptJournal.KEY, raw).commit()
            assertTrue("Malformed adoption: $value", health(context).unreadable)
            assertEquals(0, health(context).observed)
            assertFalse(journal.record(UUID.randomUUID().toString(), event()))
            assertEquals(raw, prefs(context).getString(NativeAiAttemptJournal.KEY, null))
        }
    }

    @Test fun invalidObservedAdoptionCannotChangeStoredAttempts() {
        val context = LocalContext(); val journal = NativeAiAttemptJournal(context)
        assertTrue(journal.record(UUID.randomUUID().toString(), event()))
        val before = prefs(context).getString(NativeAiAttemptJournal.KEY, null)
        for (keys in listOf(listOf("interruptionTolerance"), listOf("unknown"), listOf("explanationDepth "),
            listOf("explanationDepth", "explanationDepth"), listOf("teachingStyle", "explanationDepth"),
            List(5) { "explanationDepth" })) {
            assertFalse(journal.record(UUID.randomUUID().toString(), event().copy(adoptedPreferenceKeys = keys)))
            assertEquals(before, prefs(context).getString(NativeAiAttemptJournal.KEY, null))
        }
        assertTrue(health(context).writeFailed)
        assertEquals(1, health(context).unfinished)
    }

    @Test fun ageAndCapacityRetentionAreExplicitAndNeverAffectTokenJournal() {
        val context = LocalContext(); var now = 1000L
        val journal = NativeAiAttemptJournal(context) { now }
        journal.observer().observe(event(AiTransportAttemptStatus.SUCCEEDED))
        now += NativeAiAttemptJournal.MAX_AGE_MS + 1
        assertEquals(0, health(context, now).observed); assertTrue(health(context, now).truncated)
        journal.observer().observe(event(AiTransportAttemptStatus.CANCELLED))
        assertEquals(1, health(context, now).observed); assertTrue(health(context, now).truncated)
        val root = JSONObject(prefs(context).getString(NativeAiAttemptJournal.KEY, null)!!)
        val row = root.getJSONArray("attempts").getJSONObject(0)
        val rows = root.getJSONArray("attempts"); rows.remove(0)
        repeat(NativeAiAttemptJournal.MAX_RECORDS) {
            rows.put(JSONObject(row.toString()).put("traceId", UUID.randomUUID().toString()))
        }
        prefs(context).edit().putString(NativeAiAttemptJournal.KEY, root.toString()).commit()
        journal.observer().observe(event(AiTransportAttemptStatus.FAILURE))
        val bounded = health(context, now)
        assertEquals(NativeAiAttemptJournal.MAX_RECORDS, bounded.observed)
        assertEquals(1, bounded.failed); assertTrue(bounded.truncated)
        assertFalse(prefs(context).contains("token_usage"))
    }
    @Test fun unknownRootFieldsAndVersionsStayUnreadableAndUnchanged() {
        val context = LocalContext(); val journal = NativeAiAttemptJournal(context)
        journal.observer().observe(event())
        val valid = prefs(context).getString(NativeAiAttemptJournal.KEY, null)!!
        for ((key, value) in listOf("futureField" to "opaque", "version" to 2)) {
            val raw = JSONObject(valid).put(key, value).toString()
            prefs(context).edit().putString(NativeAiAttemptJournal.KEY, raw).commit()
            assertTrue(health(context).unreadable)
            assertFalse(journal.record(UUID.randomUUID().toString(), event()))
            assertEquals(raw, prefs(context).getString(NativeAiAttemptJournal.KEY, null))
        }
    }

    @Test fun byteRetentionEvictsOldestWithoutCrossingRecordCountLimit() {
        val context = LocalContext(); val journal = NativeAiAttemptJournal(context)
        val large = event().copy(requestId = "r".repeat(512), providerId = "p".repeat(512),
            model = "m".repeat(512), taskId = "t".repeat(512))
        journal.observer().observe(large)
        val root = JSONObject(prefs(context).getString(NativeAiAttemptJournal.KEY, null)!!)
        val row = root.getJSONArray("attempts").getJSONObject(0)
        val rowBytes = row.toString().toByteArray(Charsets.UTF_8).size + 1
        val count = (NativeAiAttemptJournal.MAX_BYTES - 128) / rowBytes
        assertTrue(count in 2 until NativeAiAttemptJournal.MAX_RECORDS)
        val rows = org.json.JSONArray()
        repeat(count) { rows.put(JSONObject(row.toString()).put("traceId", UUID.randomUUID().toString())) }
        val raw = root.put("attempts", rows).toString()
        assertTrue(raw.toByteArray(Charsets.UTF_8).size <= NativeAiAttemptJournal.MAX_BYTES)
        prefs(context).edit().putString(NativeAiAttemptJournal.KEY, raw).commit()
        assertTrue(journal.record(UUID.randomUUID().toString(), large.copy(status = AiTransportAttemptStatus.FAILURE)))
        val view = health(context)
        assertEquals(count, view.observed); assertEquals(1, view.failed); assertTrue(view.truncated)
        assertTrue(prefs(context).getString(NativeAiAttemptJournal.KEY, null)!!.toByteArray(Charsets.UTF_8).size <= NativeAiAttemptJournal.MAX_BYTES)
    }

    @Test fun attemptMetadataStaysOutsidePortableSettings() {
        val context = LocalContext(); val journal = NativeAiAttemptJournal(context)
        val trace = UUID.randomUUID().toString()
        assertTrue(journal.record(trace, event(AiTransportAttemptStatus.SUCCEEDED)))
        val before = prefs(context).all
        val backup = NativeSettingsBackup.capture(context)
        assertEquals(5, backup.getInt("version"))
        assertFalse(backup.has("native_ai_workspace"))
        assertFalse(backup.toString().contains(trace))
        assertFalse(backup.toString().contains(NativeAiAttemptJournal.KEY))
        assertEquals(before, prefs(context).all)
    }

    @Test fun readingHealthIsReadOnlyAndCannotStartRequestOrLoadProviderConfig() {
        val context = LocalContext()
        val before = prefs(context).all
        repeat(3) { assertEquals(0, NativeAiCostRepository(context).read().attemptHealth.observed) }
        assertEquals(before, prefs(context).all)
        assertEquals(setOf("native_ai_workspace"), accessedNames)
    }
}
