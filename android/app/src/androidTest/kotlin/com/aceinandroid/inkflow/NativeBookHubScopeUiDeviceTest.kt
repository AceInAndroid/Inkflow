package com.aceinandroid.inkflow

import android.content.ContentValues
import android.content.res.Configuration
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aceinandroid.inkflow.ai.BookWikiRepository
import com.aceinandroid.inkflow.ai.NativeAiStore
import com.aceinandroid.inkflow.ai.NativeBookSourceResolver
import com.aceinandroid.inkflow.ai.ReadingSql
import com.aceinandroid.inkflow.core.AiProviderConfig
import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import com.aceinandroid.inkflow.core.ai.BookMaterialSource
import com.aceinandroid.inkflow.core.ai.BookViewAuthorization
import com.aceinandroid.inkflow.ui.ai.BookHubContent
import com.aceinandroid.inkflow.ui.theme.InkflowTheme
import kotlinx.coroutines.Job
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray
import org.json.JSONObject
import kotlin.concurrent.thread

/**
 * Production BookHubContent, real accessibility input, and disposable v22 sources only.
 * Opt in with NativeReaderStabilityRunner and -e exerciseBookHubScopeUi true.
 * Reverse-order load publication is covered separately; these tests never delay production IO.
 */
@RunWith(AndroidJUnit4::class)
class NativeBookHubScopeUiDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val earlyTitle = "Scope fixture early material"
    private val lateTitle = "Scope fixture late material"
    private val lateSummary = "Scope fixture late summary"
    private val lateBody = "Scope fixture late body"
    private val earlyQuote = "Scope fixture early exact source."
    private val lateQuote = "Scope fixture late exact source."

    private class Canary : Closeable {
        private val running = AtomicBoolean(true)
        private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
        val requests = AtomicInteger()
        val errors = AtomicInteger()
        val origin = "http://127.0.0.1:${server.localPort}/v1"
        private val worker = thread(name = "book-hub-scope-ui-canary", isDaemon = true) {
            while (running.get()) {
                try {
                    server.accept().use { socket ->
                        requests.incrementAndGet()
                        socket.soTimeout = 2_000
                        var tail = ""
                        var count = 0
                        val input = socket.getInputStream()
                        while (count++ < 16_384 && !tail.endsWith("\r\n\r\n")) {
                            val byte = input.read()
                            if (byte < 0) break
                            tail = (tail + byte.toChar()).takeLast(4)
                        }
                        socket.getOutputStream().write(
                            "HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    }
                } catch (_: SocketTimeoutException) { /* Bounded listener; no request payload logging. */ }
                catch (_: Exception) { if (running.get()) errors.incrementAndGet() }
            }
        }
        fun calibrate() {
            Socket(InetAddress.getByName("127.0.0.1"), server.localPort).use { socket ->
                socket.soTimeout = 2_000
                socket.getOutputStream().write(
                    "GET /calibration HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n".toByteArray())
                check(socket.getInputStream().read() == 'H'.code)
            }
            check(requests.get() == 1 && errors.get() == 0)
        }
        override fun close() {
            running.set(false)
            server.close()
            worker.join(3_000)
            check(!worker.isAlive)
        }
    }

    private inner class Fixture(val context: ReaderStabilityContext, val canary: Canary,
                                startLate: Boolean, val pollingJob: Job?) {
        val store = BookStore(context)
        val repository = BookWikiRepository(store)
        val db get() = store.writableDatabase
        val ai = NativeAiStore(context).apply {
            saveConfig(AiProviderConfig(baseUrl = canary.origin, apiKey = "book-hub-scope-fixture",
                model = "book-hub-scope-fixture"))
        }
        val usageBefore = ai.usageSummary()
        private val imported = store.import(Uri.fromFile(File(context.root, "scope-materials.txt").apply {
            writeText("Scope fixture\n$earlyQuote\n\n" + "Already read local filler. ".repeat(100) +
                "\n\n$lateQuote\n\n" + "Later local filler. ".repeat(100))
        }))
        private val chapter = BookParser.inspect(imported.file, imported.title).chapters.single()
        private val text = BookParser.readChapter(imported.file, chapter)
        private val lateStart = text.indexOf(lateQuote)
        private val earlyOffset = lateStart - 100
        private val lateOffset = lateStart + lateQuote.length + 100
        val book = mutableStateOf(imported)
        val snapshot = mutableStateOf(snapshotAt(if (startLate) lateOffset else earlyOffset))
        val authorization = mutableStateOf<BookViewAuthorization?>(null)
        // A live fixture job exercises the real activeJob polling effect without starting generation.
        val taskJobState = mutableStateOf<Job?>(null)
        val sourceOpens = AtomicInteger()
        val mounts = AtomicInteger()

        init {
            assertEquals("actual_v22_schema", 22, db.version)
            check(text.indexOf(earlyQuote) >= 0 && earlyOffset > text.indexOf(earlyQuote) + earlyQuote.length)
            check(lateOffset < text.length)
            setPosition(if (startLate) lateOffset else earlyOffset)
            seed("native:0000000000000001", earlyTitle, "Early fixture summary", "Early fixture body", earlyQuote)
            seed("native:0000000000000002", lateTitle, lateSummary, lateBody, lateQuote)
            val early = snapshotAt(earlyOffset)
            val late = snapshotAt(lateOffset)
            assertEquals(listOf(earlyTitle), repository.materials(imported.id, early.readingProgress, early).map { it.title })
            assertEquals(listOf(earlyTitle, lateTitle), repository.materials(imported.id, late.readingProgress, late).map { it.title })
            assertEquals(listOf(earlyTitle, lateTitle), repository.materials(imported.id, early.readingProgress,
                early, BookViewAuthorization(imported.id, true)).map { it.title })
        }
        private fun snapshotAt(offset: Int) = ReadingContextSnapshot(imported.title, imported.author, chapter.title,
            precedingContext = text.substring(offset - 80, offset),
            progressPercent = (offset.toDouble() / text.length * 100).toInt(),
            readingProgress = offset.toDouble() / text.length, chapterIndex = 0, readOffset = offset)

        private fun seed(id: String, title: String, summary: String, body: String, quote: String) {
            val start = text.indexOf(quote)
            check(start >= 0 && text.indexOf(quote, start + 1) == -1)
            val source = BookMaterialSource(chapter.path, chapter.title, "native:chapter:0:$start", quote,
                (start + quote.length).toDouble() / text.length, 0, start + quote.length)
            val verified = requireNotNull(NativeBookSourceResolver(store).resolve(imported.id, source,
                snapshotAt(lateOffset), BookViewAuthorization(imported.id, true)))
            assertEquals("fixture_exact_source", quote, verified.text)
            val now = System.currentTimeMillis()
            ReadingSql.transaction(db) {
                db.insertOrThrow("tb_book_wiki_entries", null, ContentValues().apply {
                    put("id", id); put("book_id", imported.id); put("kind", "wiki.chapter"); put("title", title)
                    put("summary", summary); put("content_markdown", body)
                    put("visible_from_progress", source.progress); put("epistemic_status", "textFact")
                    put("status", "active"); put("version", 1); put("user_corrected", 0)
                    put("sort_key", start.toString()); put("created_at", now); put("updated_at", now)
                })
                db.insertOrThrow("tb_book_wiki_entry_sources", null, ContentValues().apply {
                    put("id", "$id:source:0:${source.endOffset}"); put("entry_id", id); put("book_id", imported.id)
                    put("chapter_href", source.chapterHref); put("chapter_title", source.chapterTitle)
                    put("cfi", source.cfi); put("text_snapshot", quote); put("source_progress", source.progress)
                    put("created_at", now)
                })
            }
        }
        private fun setPosition(offset: Int) {
            val next = snapshotAt(offset)
            store.saveTextPosition(imported.id, 0, offset, next.readingProgress)
            val fresh = store.all().single { it.id == imported.id }
            instrumentation.runOnMainSync { book.value = fresh; snapshot.value = next }
        }
        fun startPolling() {
            pollingJob?.let { job ->
                instrumentation.runOnMainSync { taskJobState.value = job }
                instrumentation.waitForIdleSync()
                assertTrue("fixture_polling_job_active", job.isActive)
                assertSame("production_received_fixture_polling_job", job, taskJobState.value)
            }
        }
        fun rewind() {
            setPosition(earlyOffset)
            val stored = store.all().single { it.id == imported.id }
            assertEquals("stored_progress_actually_rewound", snapshot.value.readingProgress, stored.progress, 0.0)
            assertEquals("snapshot_actually_rewound", earlyOffset, snapshot.value.readOffset)
            assertEquals("stored_offset_actually_rewound", earlyOffset, store.textOffset(imported.id, 0))
            assertEquals(listOf(earlyTitle), repository.materials(imported.id, stored.progress, snapshot.value).map { it.title })
        }
        fun label(id: Int) = context.getString(id)
        fun noRequests() {
            assertEquals("zero_application_requests_after_calibration", 1, canary.requests.get())
            assertEquals("canary_listener_failed", 0, canary.errors.get())
            assertEquals("usage_unchanged", usageBefore, ai.usageSummary())
            listOf("tb_ai_sessions", "tb_reading_tasks", "tb_agent_actions").forEach { table ->
                assertTrue("unexpected_implicit_write_$table", ReadingSql.rows(db, table, "1 = 1", emptyArray()).isEmpty())
            }
            assertEquals("displaying_sources_never_navigates", 0, sourceOpens.get())
            assertEquals("scope_change_keeps_same_composition_mount", 1, mounts.get())
            pollingJob?.let {
                assertTrue("fixture_polling_job_still_active", it.isActive)
                if (taskJobState.value != null) {
                    assertSame("scope_changes_keep_original_polling_job", it, taskJobState.value)
                }
            }
        }
        @Composable fun Content(activity: MainActivity) {
            CompositionLocalProvider(LocalContext provides context, LocalActivity provides activity,
                LocalConfiguration provides context.resources.configuration, LocalResources provides context.resources) {
                InkflowTheme {
                    Surface(Modifier.fillMaxSize()) {
                        BookHubContent(book.value, store, snapshot.value,
                            onOpenSource = { sourceOpens.incrementAndGet() }, viewAuthorization = authorization.value,
                            onViewAuthorizationChange = { authorization.value = it }, taskJobState = taskJobState)
                    }
                }
            }
        }
    }

    private fun withFixture(startLate: Boolean = false, polling: Boolean = false, test: (Fixture) -> Unit) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("exerciseBookHubScopeUi") == "true")
        check(instrumentation is NativeReaderStabilityRunner) { "isolated_runner_required" }
        val bootstrap = ReaderStabilityMount.bootstrap
        val context = ReaderStabilityContext(bootstrap.baseContext.createConfigurationContext(
            Configuration(bootstrap.baseContext.resources.configuration).apply { setLocale(Locale.ENGLISH) }),
            File(bootstrap.cacheDir, "book-hub-scope-ui-${UUID.randomUUID()}"))
        val canary = Canary()
        val pollingJob = if (polling) Job() else null
        var owned: Fixture? = null
        try {
            canary.calibrate()
            val fixture = Fixture(context, canary, startLate, pollingJob)
            owned = fixture
            ReaderStabilityMount.mount = { activity ->
                activity.setContent { fixture.Content(activity) }
                fixture.mounts.incrementAndGet()
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                instrumentation.waitForIdleSync()
                try { test(fixture) }
                catch (failure: Throwable) {
                    // Only this disposable synthetic fixture is mounted. Keep a bounded semantic
                    // diagnostic before ActivityScenario closes the editor/dialog.
                    instrumentation.sendStatus(0, Bundle().apply {
                        putString("bookHubScopeFixtureUi", JSONArray().apply {
                            nodes().take(100).forEach { node -> put(JSONObject()
                                .put("text", text(node)?.take(240)).put("editable", node.isEditable)
                                .put("class", node.className?.toString())) }
                        }.toString())
                    })
                    throw failure
                }
                pollingJob?.let { assertSame("polling_scenario_was_activated", it, fixture.taskJobState.value) }
                fixture.noRequests()
            }
        } finally {
            ReaderStabilityMount.mount = null
            pollingJob?.cancel()
            try { canary.close() } finally {
                owned?.store?.close()
                listOf(context, bootstrap).forEach { scoped ->
                    val ledger = File(scoped.root, "preference-names.txt")
                    if (ledger.isFile) ledger.readLines().distinct().forEach { name ->
                        check(name.startsWith(scoped.root.name + "-"))
                        scoped.baseContext.deleteSharedPreferences(name)
                    }
                    scoped.root.deleteRecursively()
                }
            }
        }
    }

    @Test fun revocationHidesMaterialAndOpenExcerptAndRegrantDoesNotReopenDialogWhilePolling() = withFixture(polling = true) { f ->
        assertSafeProjection(f)
        grantThroughUi(f)
        openLateSource(f)
        instrumentation.runOnMainSync { f.authorization.value = null }
        assertSafeProjection(f)
        grantThroughUi(f)
        showLateMaterial()
        assertNoDialogOrExcerpt(f)
        // Only a new explicit source click may reveal the old excerpt again.
        openLateSource(f)
        click(f.label(R.string.p1_close))
        await("explicit_source_close_settled") { findText(f.label(R.string.p1_source_title)) == null && findText(lateQuote) == null }
        assertNoDialogOrExcerpt(f)
    }

    @Test fun snapshotAndStoredProgressRewindDismissOpenSourceAndHidePriorLateMaterialWhilePolling() = withFixture(startLate = true, polling = true) { f ->
        grantThroughUi(f)
        showLateMaterial()
        scrollTo(f.label(R.string.inkflow_return_safe_view), forward = false)
        click(f.label(R.string.inkflow_return_safe_view))
        await("full_view_revoked_through_ui") { f.authorization.value == null }
        // Still read at the late position: removing the grant alone must retain this material.
        openLateSource(f)
        f.rewind()
        assertSafeProjection(f)
    }

    @Test fun revocationClosesCopiedCorrectionBodyAndRegrantDoesNotRestoreEditor() = withFixture { f ->
        grantThroughUi(f)
        showLateMaterial()
        clickMaterialControl(lateTitle, f.label(R.string.p1_correct))
        awaitText(f.label(R.string.p1_edit_label))
        await("actual_correction_editor_contains_late_body") {
            // Older Android merges the input's label with its editable semantic text.
            nodes().any { it.isEditable && text(it)?.contains(lateBody) == true }
        }
        instrumentation.runOnMainSync { f.authorization.value = null }
        assertSafeProjection(f)
        grantThroughUi(f)
        showLateMaterial()
        assertNoDialogOrExcerpt(f)
    }

    private fun grantThroughUi(f: Fixture) {
        scrollTo(f.label(R.string.inkflow_view_all), forward = false)
        click(f.label(R.string.inkflow_view_all))
        awaitText(f.label(R.string.inkflow_view_all_warning))
        // The title shares this label; click() selects only a node with a clickable ancestor.
        click(f.label(R.string.inkflow_view_all))
        await("explicit_ui_full_view_authorization") {
            f.authorization.value == BookViewAuthorization(f.book.value.id, true)
        }
        scrollTo(f.label(R.string.inkflow_all_content_active), forward = false)
        // Start the polling coroutine in the permissive scope so a captured old loader would leak.
        f.startPolling()
    }
    private fun showLateMaterial() {
        scrollTo(lateTitle)
        awaitText(lateTitle)
        scrollTo(lateBody)
        awaitText(lateBody)
    }
    private fun openLateSource(f: Fixture) {
        showLateMaterial()
        clickMaterialControl(lateTitle, f.label(R.string.p1_sources))
        awaitText(f.label(R.string.p1_source_title))
        awaitText(lateQuote)
    }
    private fun assertNoDialogOrExcerpt(f: Fixture) {
        assertNull("stale_source_dialog", findText(f.label(R.string.p1_source_title)))
        assertNull("stale_source_excerpt", findText(lateQuote))
        assertNull("stale_correction_editor", findText(f.label(R.string.p1_edit_label)))
        assertFalse("stale_copied_correction_body", nodes().any { it.isEditable && text(it)?.contains(lateBody) == true })
    }
    private fun assertSafeProjection(f: Fixture) {
        await("source_dialog_dismissed_on_scope_change") {
            findText(f.label(R.string.p1_source_title)) == null && findText(lateQuote) == null &&
                findText(f.label(R.string.p1_edit_label)) == null
        }
        scrollTo(f.label(R.string.inkflow_view_all), forward = false)
        assertNoDialogOrExcerpt(f)
        // Traverse the real LazyColumn, rather than treating offscreen lazy items as absent.
        var previous = emptyList<String>()
        var unchanged = 0
        var sawEarly = false
        val deadline = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < deadline) {
            val shown = texts()
            listOf(lateTitle, lateSummary, lateBody, lateQuote).forEach { forbidden ->
                assertFalse("out_of_scope_content_rendered", shown.any { it.contains(forbidden) })
            }
            if (shown.any { it.contains(earlyTitle) }) sawEarly = true
            unchanged = if (shown == previous) unchanged + 1 else 0
            if (unchanged >= 3) {
                assertTrue("safe_projection_finished_and_early_material_seen", sawEarly)
                // At least two normal 500 ms polling intervals must not resurrect revoked content.
                val quietUntil = SystemClock.uptimeMillis() + 1_200
                while (SystemClock.uptimeMillis() < quietUntil) {
                    assertNoDialogOrExcerpt(f)
                    val current = texts()
                    listOf(lateTitle, lateSummary, lateBody, lateQuote).forEach { forbidden ->
                        assertFalse("polling_restored_out_of_scope_content", current.any { it.contains(forbidden) })
                    }
                    SystemClock.sleep(100)
                }
                f.noRequests()
                return
            }
            previous = shown
            scrollStep(true)
            SystemClock.sleep(100)
        }
        fail("safe_projection_scan_did_not_reach_end")
    }

    private fun root(): AccessibilityNodeInfo? {
        if (Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
        return instrumentation.uiAutomation.rootInActiveWindow
    }
    private fun bounds(node: AccessibilityNodeInfo) = Rect().also(node::getBoundsInScreen)
    private fun visible(node: AccessibilityNodeInfo) = node.isVisibleToUser && !bounds(node).isEmpty
    private fun text(node: AccessibilityNodeInfo) = node.text?.toString() ?: node.contentDescription?.toString()
    private fun nodes(node: AccessibilityNodeInfo? = root()): List<AccessibilityNodeInfo> {
        if (node == null || !node.refresh()) return emptyList()
        return buildList {
            if (visible(node)) add(node)
            for (index in 0 until node.childCount) addAll(nodes(node.getChild(index)))
        }
    }
    private fun findText(label: String) = nodes().firstOrNull { text(it) == label }
    private fun texts() = nodes().mapNotNull(::text)
    private fun clickable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var current = node
        while (current != null && current.refresh()) {
            if (current.isClickable) return current.takeIf { it.isEnabled && visible(it) }
            current = current.parent
        }
        return null
    }
    private fun click(label: String) {
        await("actual_clickable_ui_control") {
            nodes().filter { text(it) == label }.firstNotNullOfOrNull(::clickable)
                ?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }
    }
    private fun clickMaterialControl(title: String, control: String) {
        scrollTo(title, forward = false)
        await("actual_material_source_button") {
            for (node in nodes().filter { text(it) == title }) {
                val titleBottom = bounds(node).bottom
                var ancestor: AccessibilityNodeInfo? = node
                while (ancestor != null && !ancestor.isScrollable) {
                    // API 31 can expose both cards under one accessibility ancestor. When
                    // this card's action row is still offscreen, do not click the preceding
                    // card's identically labelled control; scroll until this row is visible.
                    val button = nodes(ancestor).firstOrNull {
                        text(it) == control && bounds(it).top >= titleBottom
                    }?.let(::clickable)
                    if (button != null) return@await button.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    ancestor = ancestor.parent
                }
            }
            scrollStep(true)
            false
        }
    }
    private fun awaitText(label: String) = await("expected_fixture_ui_text") { findText(label) != null }
    private fun scrollTo(label: String, forward: Boolean = true) = await("required_ui_text_reachable") {
        if (findText(label) != null) true else { scrollStep(forward); false }
    }
    private fun scrollStep(forward: Boolean): Boolean {
        val list = nodes().firstOrNull { it.isScrollable && bounds(it).height() > 180 } ?: return false
        val rect = bounds(list)
        val distance = minOf(480, rect.height() / 3) * if (forward) -1 else 1
        val started = SystemClock.uptimeMillis()
        for (step in 0..10) {
            val action = when (step) { 0 -> MotionEvent.ACTION_DOWN; 10 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
            val event = MotionEvent.obtain(started, SystemClock.uptimeMillis(), action,
                rect.centerX().toFloat(), rect.centerY() + distance * minOf(step, 8) / 8f, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            try { check(instrumentation.uiAutomation.injectInputEvent(event, true)) }
            finally { event.recycle() }
            SystemClock.sleep(if (step >= 8) 60 else 25)
        }
        return true
    }
    private fun await(category: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(100)
        }
        fail(category)
    }
}
