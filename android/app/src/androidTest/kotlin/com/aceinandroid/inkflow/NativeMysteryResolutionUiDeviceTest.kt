package com.aceinandroid.inkflow

import android.content.ContentValues
import android.content.res.Configuration
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aceinandroid.inkflow.ai.BookWikiRepository
import com.aceinandroid.inkflow.ai.NativeAiStore
import com.aceinandroid.inkflow.ai.NativeReadingActions
import com.aceinandroid.inkflow.ai.ReadingSql
import com.aceinandroid.inkflow.core.AiProviderConfig
import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import com.aceinandroid.inkflow.core.ai.BookMaterialSource
import com.aceinandroid.inkflow.core.ai.MysteryResolution
import com.aceinandroid.inkflow.ui.ai.BookHubContent
import com.aceinandroid.inkflow.ui.theme.InkflowTheme
import org.json.JSONObject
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
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Opt in with NativeReaderStabilityRunner and -e exerciseMysteryResolutionUi true.
 * Synthetic local BookHub only; run explicitly on emulator-5554 (API34) / emulator-5556 (API31).
 * Locale, 360dp width and 1.3 text scale are composition-local; no device settings are changed.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalComposeUiApi::class)
class NativeMysteryResolutionUiDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val mysteryId = "ui-mystery"
    private val otherId = "untouched-mystery"
    private val mysteryTitle = "Who left the envelope?"

    private data class Position(val chapter: Int, val cfi: String, val progressBits: Long,
                                val offset: Int, val sourceHash: String)

    /** One positive control, then zero application requests to this fixture-only endpoint. */
    private class Canary : Closeable {
        private val running = AtomicBoolean(true)
        private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
        val requests = AtomicInteger()
        val errors = AtomicInteger()
        val origin = "http://127.0.0.1:${server.localPort}/v1"
        private val worker = thread(name = "mystery-ui-canary", isDaemon = true) {
            while (running.get()) {
                try {
                    server.accept().use { socket ->
                        requests.incrementAndGet()
                        socket.soTimeout = 2_000
                        val input = socket.getInputStream()
                        var tail = ""
                        var count = 0
                        while (count++ < 16_384 && !tail.endsWith("\r\n\r\n")) {
                            val byte = input.read()
                            if (byte < 0) break
                            tail = (tail + byte.toChar()).takeLast(4)
                        }
                        socket.getOutputStream().write(("HTTP/1.1 503 Service Unavailable\r\n" +
                            "Content-Length: 0\r\nConnection: close\r\n\r\n").toByteArray())
                    }
                } catch (_: SocketTimeoutException) { /* Bounded, local listener. */ }
                catch (_: Exception) { if (running.get()) errors.incrementAndGet() }
            }
        }
        fun calibrate() {
            Socket(InetAddress.getByName("127.0.0.1"), server.localPort).use { socket ->
                socket.soTimeout = 2_000
                socket.getOutputStream().write(("GET /calibration HTTP/1.1\r\n" +
                    "Host: 127.0.0.1\r\nConnection: close\r\n\r\n").toByteArray())
                check(socket.getInputStream().readBytes().toString(Charsets.US_ASCII).startsWith("HTTP/1.1 503"))
            }
            check(requests.get() == 1 && errors.get() == 0) { "canary_positive_control_failed" }
        }
        override fun close() { running.set(false); server.close(); worker.join(3_000) }
    }

    private inner class Fixture(val context: ReaderStabilityContext, val canary: Canary) {
        val store = BookStore(context)
        val actions = NativeReadingActions(store)
        val repository = BookWikiRepository(store)
        val ai = NativeAiStore(context).apply {
            saveConfig(AiProviderConfig(baseUrl = canary.origin, apiKey = "mystery-fixture-canary",
                model = "mystery-fixture-canary"))
        }
        val usageBefore = ai.usageSummary()
        private val aiPreferences = context.getSharedPreferences("native_ai_workspace", 0)
        private val preferencesBefore = aiPreferences.all.toMap()
        val book: StoredBook
        val snapshot: ReadingContextSnapshot
        val originalPosition: Position
        val originalRaw: String
        val otherRaw: String
        val originalPayload: String

        init {
            val imported = store.import(Uri.fromFile(File(context.root, "Mystery UI fixture.txt").apply {
                writeText("Chapter One\nAn unsigned envelope arrived. A silver key was inside. " +
                    "The reader continues. ".repeat(80))
            }))
            val document = BookParser.inspect(imported.file, imported.title)
            val chapter = document.chapters.first()
            val text = BookParser.readChapter(imported.file, chapter)
            val quote = "An unsigned envelope arrived."
            val start = text.indexOf(quote)
            check(start >= 0)
            val source = BookMaterialSource(chapter.path, chapter.title, "native:chapter:0:$start", quote,
                (start + quote.length).toDouble() / text.length / document.chapters.size, 0, start + quote.length)
            val offset = text.length * 3 / 5
            val progress = offset.toDouble() / text.length / document.chapters.size
            store.saveTextPosition(imported.id, 0, offset, progress)
            book = store.all().single { it.id == imported.id }
            snapshot = ReadingContextSnapshot(book.title, book.author, chapter.title,
                progressPercent = (progress * 100).toInt(), readingProgress = progress,
                chapterIndex = 0, readOffset = offset)
            listOf(mysteryId to mysteryTitle, otherId to "Untouched local mystery").forEach { (id, title) ->
                store.writableDatabase.insertOrThrow("tb_reading_artifacts", null, ContentValues().apply {
                    put("id", id); put("book_id", book.id); put("module_id", "fiction")
                    put("artifact_kind", "fiction.mystery")
                    // A revelation is deliberately present: it must never decide for the reader.
                    put("payload_json", JSONObject().put("title", title).put("stage", "stage.revelation")
                        .put("workId", "work").put("arcId", "arc")
                        .put("futureExtension", JSONObject().put("keep", true))
                        .put("nativeSource", JSONObject().put("chapterIndex", source.chapterIndex)
                            .put("endOffset", source.endOffset)).toString())
                    put("epistemic_status", "agentInference"); put("source_text_snapshot", source.text)
                    put("chapter_href", source.chapterHref); put("chapter_title", source.chapterTitle)
                    put("source_start_cfi", source.cfi); put("source_end_cfi", source.cfi)
                    put("source_progress", source.progress); put("visible_from_progress", source.progress)
                    val now = System.currentTimeMillis()
                    put("ingested_at", now); put("created_at", now); put("updated_at", now)
                })
            }
            originalPosition = position()
            originalRaw = ReadingSql.canonical(raw(mysteryId))
            otherRaw = ReadingSql.canonical(raw(otherId))
            originalPayload = ReadingSql.canonical(JSONObject(raw(mysteryId).getString("payload_json")))
            assertNull(material().story!!.readerDecision)
            assertTrue(actions.history(book.id).isEmpty())
        }

        fun raw(id: String) = ReadingSql.rows(store.readableDatabase, "tb_reading_artifacts",
            "id = ? AND book_id = ?", arrayOf(id, book.id.toString())).single()
        fun material() = repository.materials(book.id, snapshot.readingProgress, snapshot).single { it.id == mysteryId }
        fun position(): Position {
            val fresh = store.all().single { it.id == book.id }
            return Position(fresh.position, fresh.cfi, fresh.progress.toBits(), store.textOffset(book.id, fresh.position),
                MessageDigest.getInstance("SHA-256").digest(fresh.file.readBytes()).joinToString("") { "%02x".format(it) })
        }
        fun label(id: Int) = context.getString(id)
        fun resolution() = material().story!!.readerDecision?.resolution
        fun history() = actions.history(book.id)
        fun checkInvariants() {
            assertEquals("exact_reading_position_or_source_changed", originalPosition, position())
            assertEquals("unrelated_mystery_changed", otherRaw, ReadingSql.canonical(raw(otherId)))
            assertEquals("opaque_payload_changed", originalPayload,
                ReadingSql.canonical(JSONObject(raw(mysteryId).getString("payload_json")).apply { remove("readerDecision") }))
            assertEquals("application_model_request_detected", 1, canary.requests.get())
            assertEquals("canary_listener_failed", 0, canary.errors.get())
            assertEquals("usage_changed", usageBefore, ai.usageSummary())
            assertEquals("ai_preferences_or_attempt_journal_changed", preferencesBefore, aiPreferences.all)
            listOf("tb_ai_sessions", "tb_reading_tasks").forEach { table ->
                assertTrue("unexpected_$table", ReadingSql.rows(store.readableDatabase, table, "1 = 1", emptyArray()).isEmpty())
            }
        }
        fun assertUntouched(rawBefore: String, historyBefore: String) {
            assertEquals("unconfirmed_mystery_write", rawBefore, ReadingSql.canonical(raw(mysteryId)))
            assertEquals("unconfirmed_history_write", historyBefore, history().toString())
            checkInvariants()
        }
    }

    private fun withFixture(locale: String, test: (Fixture) -> Unit) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("exerciseMysteryResolutionUi") == "true")
        check(instrumentation is NativeReaderStabilityRunner) { "isolated_runner_required" }
        val bootstrap = ReaderStabilityMount.bootstrap
        val config = Configuration(bootstrap.baseContext.resources.configuration).apply {
            setLocale(Locale.forLanguageTag(locale)); fontScale = 1.3f; screenWidthDp = 360
        }
        val context = ReaderStabilityContext(bootstrap.baseContext.createConfigurationContext(config),
            File(bootstrap.baseContext.cacheDir, "mystery-ui-${UUID.randomUUID()}"))
        val canary = Canary()
        var fixture: Fixture? = null
        try {
            canary.calibrate()
            val f = Fixture(context, canary)
            fixture = f
            ReaderStabilityMount.mount = { activity ->
                activity.setContent {
                    CompositionLocalProvider(LocalActivity provides activity, LocalContext provides context,
                        LocalConfiguration provides context.resources.configuration, LocalResources provides context.resources,
                        LocalDensity provides Density(context.resources.displayMetrics.density, 1.3f)) {
                        InkflowTheme {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                                Surface(Modifier.widthIn(max = 360.dp).fillMaxWidth().fillMaxHeight()
                                    .semantics { testTagsAsResourceId = true }.testTag("mystery_fixture_viewport")) {
                                    BookHubContent(f.book, f.store, f.snapshot)
                                }
                            }
                        }
                    }
                }
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                instrumentation.waitForIdleSync()
                await("compact_viewport_missing") { findTag("mystery_fixture_viewport") != null }
                val viewport = bounds(requireNotNull(findTag("mystery_fixture_viewport")))
                assertTrue("viewport_exceeds_360dp", viewport.width() / context.resources.displayMetrics.density <= 361f)
                assertEquals(1.3f, context.resources.configuration.fontScale, 0f)
                assertEquals(locale, context.resources.configuration.locales[0].language)
                test(f)
                f.checkInvariants()
                instrumentation.sendStatus(0, Bundle().apply {
                    putString("mysteryResolutionUiEvidence", JSONObject().put("locale", locale)
                        .put("sdk", Build.VERSION.SDK_INT).put("viewportDp", viewport.width() / context.resources.displayMetrics.density)
                        .put("fontScale", 1.3).put("applicationRequests", canary.requests.get() - 1)
                        .put("exactPositionUnchanged", true).put("historyCount", f.history().size).toString())
                })
            }
        } finally {
            ReaderStabilityMount.mount = null
            canary.close()
            fixture?.store?.close()
            listOf(context, bootstrap).forEach { isolated ->
                val ledger = File(isolated.root, "preference-names.txt")
                if (ledger.isFile) ledger.readLines().distinct().forEach { name ->
                    check(name.startsWith(isolated.root.name + "-")) { "fixture_preference_ownership" }
                    isolated.baseContext.deleteSharedPreferences(name)
                }
                // The runner's live Application still owns bootstrap as its base Context.
                // Configuration callbacks may access it between cases; only the per-case root
                // can be deleted here. Clear the synthetic bootstrap preferences above.
                if (isolated === context) check(isolated.root.deleteRecursively())
                else check(isolated.root.isDirectory)
            }
        }
    }

    @Test fun englishCompactConfirmationAndHistoryUndo() = acceptance("en")
    @Test fun chineseCompactConfirmationAndHistoryUndo() = acceptance("zh")
    @Test fun japaneseCompactConfirmationAndHistoryUndo() = acceptance("ja")
    @Test fun koreanCompactConfirmationAndHistoryUndo() = acceptance("ko")

    private fun acceptance(locale: String) = withFixture(locale) { f ->
        openTimeline(f)
        assertState(f, MysteryResolution.OPEN)
        f.assertUntouched(f.originalRaw, "[]")

        cancelDecision(f, MysteryResolution.RESOLVED)
        confirmDecision(f, MysteryResolution.RESOLVED, expectedHistory = 1)
        val firstResolve = f.history().single()
        assertEquals("mystery.resolve", firstResolve.kind)
        assertEquals(mysteryId, firstResolve.targetId)
        val decision = requireNotNull(f.material().story!!.readerDecision)
        assertEquals(f.snapshot.readingProgress, decision.progress, 0.0)
        assertEquals(f.snapshot.chapterIndex, decision.chapterIndex)
        assertEquals(f.snapshot.readOffset, decision.readOffset)

        // Exercise the production history button, not NativeReadingActions.undo directly.
        undoFromHistory(f, firstResolve.id, R.string.mystery_reader_resolved)
        assertNull("undo_did_not_restore_original_decision", f.resolution())
        assertEquals(f.originalPayload, ReadingSql.canonical(JSONObject(f.raw(mysteryId).getString("payload_json"))))
        assertState(f, MysteryResolution.OPEN)

        confirmDecision(f, MysteryResolution.RESOLVED, expectedHistory = 2)
        cancelDecision(f, MysteryResolution.OPEN)
        confirmDecision(f, MysteryResolution.OPEN, expectedHistory = 3)
        val reopen = f.history().single { it.kind == "mystery.reopen" }
        assertEquals(mysteryId, reopen.targetId)
        undoFromHistory(f, reopen.id, R.string.mystery_reader_open)
        assertEquals("undo_reopen_did_not_restore_resolved", MysteryResolution.RESOLVED, f.resolution())
        assertState(f, MysteryResolution.RESOLVED)
        assertEquals(3, f.history().size)
    }

    private fun openTimeline(f: Fixture) {
        val timeline = f.label(R.string.p1_hub_timeline)
        var forward = true
        await("localized_timeline_unreachable") {
            val window = root()
            val target = find(window) { it.text?.toString()?.startsWith("$timeline (") == true && visible(it) }
            if (clickable(target)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) true
            else { if (!scroll(window, forward)) forward = !forward; false }
        }
        reveal { findTag("mystery_change:$mysteryId") }
    }

    private fun assertState(f: Fixture, expected: MysteryResolution) {
        val label = f.label(if (expected == MysteryResolution.RESOLVED) R.string.mystery_reader_resolved else R.string.mystery_reader_open)
        var forward = true
        await("localized_reader_state_missing") {
            val node = findTag("mystery_state:$mysteryId")
            if (node != null && visible(node)) find(node) { it.text?.toString() == label } != null
            else { if (!scroll(root(), forward)) forward = !forward; false }
        }
    }

    private fun showDecision(f: Fixture, expected: MysteryResolution) {
        val button = reveal { findTag("mystery_change:$mysteryId") }
        val label = f.label(if (expected == MysteryResolution.RESOLVED) R.string.mystery_resolve else R.string.mystery_reopen)
        assertNotNull("localized_change_label_missing", find(button) { it.text?.toString() == label })
        assertTrue("change_button_not_clickable", requireNotNull(clickable(button)).performAction(AccessibilityNodeInfo.ACTION_CLICK))
        // Dialogs have a separate accessibility root; exported hub test tags do not always propagate.
        val question = f.context.getString(R.string.mystery_decision_confirm, mysteryTitle)
        await("localized_confirmation_missing") { findText(question) != null }
        assertNotNull("confirmation_title_missing", findText(label))
        assertNotNull("confirmation_save_unreachable", clickable(findText(f.label(R.string.p1_save))))
        assertNotNull("confirmation_cancel_unreachable", clickable(findText(f.label(R.string.p1_cancel))))
    }

    private fun cancelDecision(f: Fixture, target: MysteryResolution) {
        val before = ReadingSql.canonical(f.raw(mysteryId))
        val history = f.history().toString()
        val previous = f.resolution()
        showDecision(f, target)
        f.assertUntouched(before, history)
        clickDialog(f, confirm = false)
        f.assertUntouched(before, history)
        assertEquals(previous, f.resolution())
        assertState(f, previous ?: MysteryResolution.OPEN)
    }

    private fun confirmDecision(f: Fixture, target: MysteryResolution, expectedHistory: Int) {
        val before = ReadingSql.canonical(f.raw(mysteryId))
        val history = f.history().toString()
        showDecision(f, target)
        f.assertUntouched(before, history)
        clickDialog(f, confirm = true)
        await("confirmed_decision_not_persisted") { f.resolution() == target && f.history().size == expectedHistory }
        assertState(f, target)
        f.checkInvariants()
    }

    private fun clickDialog(f: Fixture, confirm: Boolean) {
        val tag = if (confirm) "mystery_confirm" else "mystery_cancel"
        val label = f.label(if (confirm) R.string.p1_save else R.string.p1_cancel)
        val control = clickable(findTag(tag) ?: findText(label))
        assertTrue("dialog_control_not_activated", requireNotNull(control).performAction(AccessibilityNodeInfo.ACTION_CLICK))
        val question = f.context.getString(R.string.mystery_decision_confirm, mysteryTitle)
        await("confirmation_not_closed") { findText(question) == null && findTag("mystery_fixture_viewport") != null }
    }

    private fun undoFromHistory(f: Fixture, actionId: String, labelId: Int) {
        var forward = true
        await("existing_history_undo_unreachable") {
            val window = root()
            val undo = find(window) { node ->
                node.text?.toString() == f.label(R.string.p1_undo) && clickable(node) != null &&
                    find(window) { label ->
                        val buttonBounds = bounds(node)
                        val labelBounds = bounds(label)
                        label.text?.toString() == f.label(labelId) && visible(label) &&
                            labelBounds.top < buttonBounds.bottom && labelBounds.bottom > buttonBounds.top &&
                            labelBounds.left < buttonBounds.left
                    } != null
            }
            if (clickable(undo)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) true
            else { if (!scroll(window, forward)) forward = !forward; false }
        }
        await("history_undo_not_persisted") { f.history().single { it.id == actionId }.status == "undone" }
        f.checkInvariants()
    }

    private fun reveal(lookup: () -> AccessibilityNodeInfo?): AccessibilityNodeInfo {
        var result: AccessibilityNodeInfo? = null
        var forward = true
        await("visible_mystery_control_unreachable") {
            result = lookup()?.takeIf(::visible)
            if (result != null) true else { if (!scroll(root(), forward)) forward = !forward; false }
        }
        return requireNotNull(result)
    }
    private fun bounds(node: AccessibilityNodeInfo) = Rect().also(node::getBoundsInScreen)
    private fun visible(node: AccessibilityNodeInfo): Boolean {
        val screen = instrumentation.uiAutomation.rootInActiveWindow?.let(::bounds) ?: return false
        val rect = bounds(node)
        return node.isVisibleToUser && !rect.isEmpty && Rect.intersects(rect, screen)
    }
    private fun clickable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var current = node
        while (current != null && current.refresh()) {
            if (current.isClickable) return current.takeIf { it.isEnabled && visible(it) }
            current = current.parent
        }
        return null
    }
    private fun root(): AccessibilityNodeInfo? {
        if (Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
        return instrumentation.uiAutomation.rootInActiveWindow
    }
    private fun findTag(tag: String) = find(root()) { it.viewIdResourceName == tag && it.isVisibleToUser }
    private fun findText(text: String) = find(root()) { it.text?.toString() == text && it.isVisibleToUser }
    private fun find(node: AccessibilityNodeInfo?, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (node == null || !node.refresh()) return null
        if (predicate(node)) return node
        for (index in 0 until node.childCount) find(node.getChild(index), predicate)?.let { return it }
        return null
    }
    private fun scroll(node: AccessibilityNodeInfo?, forward: Boolean): Boolean {
        if (node == null || !node.refresh()) return false
        for (index in 0 until node.childCount) if (scroll(node.getChild(index), forward)) return true
        return node.isScrollable && node.performAction(if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
    }
    private fun await(category: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(100)
        }
        fail(category) // Synthetic diagnostic categories only; never dump provider or user data.
    }
}
