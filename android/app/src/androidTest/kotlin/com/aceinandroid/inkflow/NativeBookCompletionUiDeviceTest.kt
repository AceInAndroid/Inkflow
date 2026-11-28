package com.aceinandroid.inkflow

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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aceinandroid.inkflow.ai.NativeAiStore
import com.aceinandroid.inkflow.ai.NativeBookCompletionRepository
import com.aceinandroid.inkflow.ai.NativeReadingActions
import com.aceinandroid.inkflow.ai.NativeReadingOutcomeRepository
import com.aceinandroid.inkflow.core.AiProviderConfig
import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import com.aceinandroid.inkflow.core.ai.BookCompletionArchive
import com.aceinandroid.inkflow.core.ai.BookViewAuthorization
import com.aceinandroid.inkflow.core.ai.CoachGoalDraft
import com.aceinandroid.inkflow.ui.ai.BookCompletionSection
import com.aceinandroid.inkflow.ui.ai.BookHubContent
import com.aceinandroid.inkflow.ui.theme.InkflowTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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

/** Opt-in, synthetic local books only. The isolated runner never composes the application bookshelf. */
@RunWith(AndroidJUnit4::class)
class NativeBookCompletionUiDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val policy = "knowledge.argument"
    private val summary = "My own local completion reflection"
    private val goal = "Keep this unfinished goal"

    private data class Position(val chapter: Int, val cfi: String, val progressBits: Long, val offset: Int,
                                val sourceHash: String)
    private data class Source(val book: StoredBook, val snapshot: ReadingContextSnapshot)

    /** A calibrated fixture-only endpoint detects accidental model calls without using user settings. */
    private class Canary : Closeable {
        private val running = AtomicBoolean(true)
        private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
        val requests = AtomicInteger()
        val errors = AtomicInteger()
        val origin = "http://127.0.0.1:${server.localPort}/v1"
        private val worker = thread(name = "completion-ui-canary", isDaemon = true) {
            while (running.get()) {
                try {
                    server.accept().use { socket ->
                        requests.incrementAndGet()
                        socket.soTimeout = 2_000
                        val input = socket.getInputStream()
                        var last = ""
                        var read = 0
                        while (read++ < 16_384 && !last.endsWith("\r\n\r\n")) {
                            val byte = input.read()
                            if (byte < 0) break
                            last = (last + byte.toChar()).takeLast(4)
                        }
                        socket.getOutputStream().write("HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    }
                } catch (_: SocketTimeoutException) { /* Bounded accept/read; no logging. */ }
                catch (_: Exception) { if (running.get()) errors.incrementAndGet() }
            }
        }
        fun calibrate() {
            Socket(InetAddress.getByName("127.0.0.1"), server.localPort).use { socket ->
                socket.soTimeout = 2_000
                socket.getOutputStream().write("GET /calibration HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n".toByteArray())
                check(socket.getInputStream().read() == 'H'.code) { "canary_positive_control_failed" }
            }
            check(requests.get() == 1 && errors.get() == 0) { "canary_not_calibrated" }
        }
        override fun close() { running.set(false); server.close(); worker.join(3_000) }
    }

    private inner class Fixture(val context: ReaderStabilityContext, val compact: Boolean, val canary: Canary) {
        val store = BookStore(context)
        val repository = NativeBookCompletionRepository(store)
        val actions = NativeReadingActions(store)
        val outcomeRepository = NativeReadingOutcomeRepository(store)
        val deviceId = NativeProgressIdentity.getOrCreate(context)
        val ai = NativeAiStore(context).apply {
            saveConfig(AiProviderConfig(baseUrl = canary.origin, apiKey = "completion-fixture-canary",
                model = "completion-fixture-canary"))
        }
        val usageBefore = ai.usageSummary()
        val sources = listOf(importSource("First completion fixture", "Already read source A. "),
            importSource("Other completion fixture", "Already read source B. "))
        val book: MutableState<StoredBook> = mutableStateOf(sources.first().book)
        val snapshot: MutableState<ReadingContextSnapshot> = mutableStateOf(sources.first().snapshot)
        val archive = mutableStateOf<BookCompletionArchive?>(null)
        val busy = mutableStateOf(false)
        val processPending = AtomicInteger()
        val mutationFailures = AtomicInteger()
        val positions = sources.associate { it.book.id to position(it.book.id) }
        val initialOutcomes: List<Pair<String, String>>
        val baselineHistory: Int
        lateinit var scenario: ActivityScenario<MainActivity>

        init {
            actions.saveGoal(sources.first().book.id, CoachGoalDraft(goal), userAuthorized = true, deviceId = deviceId)
            initialOutcomes = outcomes()
            check(initialOutcomes.size == 1 && initialOutcomes.single().second == "active")
            baselineHistory = actions.history(sources.first().book.id).size
        }

        private fun importSource(title: String, line: String): Source {
            val file = File(context.root, "$title.txt").apply { writeText("Chapter One\n" + line.repeat(80)) }
            val imported = store.import(Uri.fromFile(file))
            val document = BookParser.inspect(imported.file, imported.title)
            val chapter = document.chapters.first()
            val text = BookParser.readChapter(imported.file, chapter)
            val offset = text.length * 3 / 5
            val progress = offset.toDouble() / text.length / document.chapters.size
            store.saveTextPosition(imported.id, 0, offset, progress)
            val fresh = store.all().single { it.id == imported.id }
            return Source(fresh, ReadingContextSnapshot(fresh.title, fresh.author, chapter.title,
                selectedText = text.substring((offset - 24).coerceAtLeast(0), offset),
                precedingContext = text.substring((offset - 160).coerceAtLeast(0), offset),
                progressPercent = (progress * 100).toInt(), readingProgress = progress, chapterIndex = 0, readOffset = offset))
        }

        fun position(id: Long): Position {
            val fresh = store.all().single { it.id == id }
            return Position(fresh.position, fresh.cfi, fresh.progress.toBits(), store.textOffset(id, fresh.position),
                MessageDigest.getInstance("SHA-256").digest(fresh.file.readBytes()).joinToString("") { "%02x".format(it) })
        }
        fun outcomes() = outcomeRepository.load(sources.first().book.id, sources.first().snapshot).map { it.id to it.status }
        fun load() = repository.load(sources.first().book.id, sources.first().snapshot)
        fun historyCount() = actions.history(sources.first().book.id).size
        fun label(id: Int) = context.getString(id)
        fun checkUnchanged() {
            positions.forEach { (id, expected) -> assertEquals("exact_source_position_changed", expected, position(id)) }
            assertEquals("unfinished_status_changed", initialOutcomes, outcomes())
            assertEquals("model_request_detected", 1, canary.requests.get()) // One positive control, zero application requests.
            assertEquals("canary_listener_failed", 0, canary.errors.get())
            assertEquals("model_usage_changed", usageBefore, ai.usageSummary())
            assertEquals("section_mutation_failed", 0, mutationFailures.get())
        }
        fun prepareAndShow(hub: Boolean = false, text: String = summary) {
            if (hub) openRecords(this)
            click(label(R.string.inkflow_book_completion_start))
            setSummary(text, label(R.string.inkflow_book_completion_preview))
            click(label(R.string.inkflow_book_completion_preview))
            awaitText(label(R.string.inkflow_book_completion_preview_title))
            if (text.isNotBlank()) awaitText(text) // Verify displayed summary before any write is authorized.
        }
        fun finish(hub: Boolean = false) {
            prepareAndShow(hub)
            assertNull("preview_wrote_archive", load())
            assertEquals("preview_wrote_history", baselineHistory, historyCount())
            click(label(R.string.inkflow_book_completion_confirm))
            await("confirmed_archive_not_persisted") { load()?.state == "completed" }
        }
        fun evidence(case: String) {
            instrumentation.sendStatus(0, Bundle().apply {
                putString("completionUiEvidence", JSONObject().put("case", case)
                    .put("locale", context.resources.configuration.locales[0].language)
                    .put("applicationRequests", canary.requests.get() - 1).put("calibrationRequests", 1)
                    .put("exactPositionUnchanged", true).put("unfinishedStatusUnchanged", true)
                    .put("historyCount", historyCount()).toString())
            })
        }

        @Composable fun Content(hub: Boolean) {
            val displayedBook = book.value
            val displayedSnapshot = snapshot.value
            val scope = rememberCoroutineScope()
            CompositionLocalProvider(LocalContext provides context, LocalActivity provides requireNotNull(LocalActivity.current),
                LocalConfiguration provides context.resources.configuration, LocalResources provides context.resources,
                LocalDensity provides Density(context.resources.displayMetrics.density, context.resources.configuration.fontScale)) {
                InkflowTheme {
                    Surface(Modifier.fillMaxSize()) {
                        if (hub) BookHubContent(displayedBook, store, displayedSnapshot,
                            viewAuthorization = BookViewAuthorization(displayedBook.id, true))
                        else Box(Modifier.widthIn(max = if (compact) 300.dp else 560.dp).fillMaxHeight()
                            .verticalScroll(rememberScrollState())) {
                            BookCompletionSection(displayedBook.id, displayedSnapshot, policy, archive.value,
                                loading = false, loadFailed = false, actionRunning = busy.value,
                                onPrepare = { userSummary -> withContext(Dispatchers.IO) {
                                    repository.prepare(displayedBook.id, displayedSnapshot, policy, userSummary)
                                } },
                                onComplete = { candidate ->
                                    busy.value = true
                                    scope.launch {
                                        try {
                                            archive.value = withContext(Dispatchers.IO) {
                                                actions.completeBook(candidate, true, deviceId)
                                                repository.load(displayedBook.id, displayedSnapshot)
                                            }
                                        } catch (cancel: CancellationException) { throw cancel }
                                        catch (_: Exception) { mutationFailures.incrementAndGet() }
                                        finally { busy.value = false }
                                    }
                                },
                                onReopen = { current ->
                                    busy.value = true
                                    scope.launch {
                                        try {
                                            archive.value = withContext(Dispatchers.IO) {
                                                actions.reopenBook(displayedBook.id, current, displayedSnapshot, true, deviceId)
                                                repository.load(displayedBook.id, displayedSnapshot)
                                            }
                                        } catch (cancel: CancellationException) { throw cancel }
                                        catch (_: Exception) { mutationFailures.incrementAndGet() }
                                        finally { busy.value = false }
                                    }
                                },
                                onProcessPending = { processPending.incrementAndGet() }, onRefresh = {})
                        }
                    }
                }
            }
        }
    }

    private fun withFixture(hub: Boolean = false, locale: String = "en", compact: Boolean = false,
                            seedCompletion: Boolean = false, test: (Fixture) -> Unit) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("exerciseBookCompletionUi") == "true")
        check(instrumentation is NativeReaderStabilityRunner) { "isolated_runner_required" }
        val bootstrap = ReaderStabilityMount.bootstrap
        val root = File(bootstrap.cacheDir, "completion-ui-${UUID.randomUUID()}")
        val config = Configuration(bootstrap.baseContext.resources.configuration).apply {
            setLocale(Locale.forLanguageTag(locale))
            if (compact) { fontScale = 1.3f; screenWidthDp = 300; screenHeightDp = minOf(screenHeightDp, 520) }
        }
        // The storage wrapper uses the real target base, not the bootstrap wrapper's preferences.
        val context = ReaderStabilityContext(bootstrap.baseContext.createConfigurationContext(config), root)
        val canary = Canary()
        var owned: Fixture? = null
        try {
            canary.calibrate()
            val fixture = Fixture(context, compact, canary)
            owned = fixture
            ReaderStabilityMount.mount = { activity ->
                activity.setContent {
                    CompositionLocalProvider(LocalActivity provides activity) { fixture.Content(hub) }
                }
            }
            if (seedCompletion) {
                val source = fixture.sources.first()
                fixture.actions.completeBook(fixture.repository.prepare(source.book.id, source.snapshot, policy, summary),
                    true, fixture.deviceId)
                fixture.archive.value = fixture.load()
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                fixture.scenario = scenario
                instrumentation.waitForIdleSync()
                test(fixture)
                fixture.checkUnchanged()
            }
        } finally {
            ReaderStabilityMount.mount = null
            canary.close()
            owned?.store?.close()
            listOf(context, bootstrap).forEach { isolated ->
                val ledger = File(isolated.root, "preference-names.txt")
                if (ledger.isFile) ledger.readLines().distinct().forEach { name ->
                    check(name.startsWith(isolated.root.name + "-")) { "fixture_preference_ownership" }
                    isolated.baseContext.deleteSharedPreferences(name)
                }
                isolated.root.deleteRecursively()
            }
        }
    }

    @Test fun actualHubCompletionNeedsExplicitConfirmationAndExistingHistoryCanUndo() = withFixture(hub = true) { f ->
        f.finish(hub = true)
        val archive = requireNotNull(f.load())
        assertEquals(summary, archive.draft.userSummary)
        val actualSnapshot = f.sources.first().snapshot
        assertFalse(actualSnapshot.precedingContext.isBlank())
        assertFalse(actualSnapshot.selectedText.isNullOrBlank())
        assertEquals(actualSnapshot.copy(selectedText = null, precedingContext = ""), archive.draft.binding.snapshot)
        assertEquals("full_view_expanded_completion_boundary", f.sources.first().snapshot.readingProgress,
            archive.draft.binding.snapshot.readingProgress, 0.0)
        assertEquals(f.initialOutcomes, archive.draft.outcomes.map { it.id to it.status })
        assertEquals(f.baselineHistory + 1, f.historyCount())
        val completedRecord = f.actions.history(f.sources.first().book.id).first()
        assertEquals("completion.complete", completedRecord.kind)
        val completionAction = completedRecord.id
        click(f.label(R.string.inkflow_book_completion_show))
        awaitText(summary)
        awaitText(f.label(R.string.inkflow_book_completion_historical))
        click(f.label(R.string.inkflow_book_completion_hide))
        assertHistoryLabels(f, listOf(f.label(R.string.inkflow_book_completion_completed), goal))
        click(f.label(R.string.p1_undo))
        await("completion_history_undo_failed") { f.load() == null &&
            f.actions.history(f.sources.first().book.id).single { it.id == completionAction }.status == "undone" }
        assertEquals("undo_deleted_history", f.baselineHistory + 1, f.historyCount())
        assertHistoryLabels(f, listOf(f.label(R.string.inkflow_book_completion_completed), goal))
        f.checkUnchanged(); f.evidence("hub_confirm_history_undo")
    }

    @Test fun actualHubCancelAndHandleUnfinishedFirstDoNotWriteOrResolveItems() = withFixture(hub = true) { f ->
        openRecords(f)
        click(f.label(R.string.inkflow_book_completion_start))
        setSummary(summary, f.label(R.string.inkflow_book_completion_preview))
        click(f.label(R.string.inkflow_book_completion_cancel))
        assertNull(f.load()); assertEquals(f.baselineHistory, f.historyCount())
        f.prepareAndShow()
        click(f.label(R.string.inkflow_book_completion_cancel))
        assertNull(f.load()); assertEquals(f.baselineHistory, f.historyCount())
        f.prepareAndShow()
        click(f.label(R.string.inkflow_book_completion_process))
        awaitText(goal)
        awaitText(f.label(R.string.p1_complete_outcome))
        assertNull("handle_first_archived_book", f.load())
        assertEquals(f.baselineHistory, f.historyCount())
        f.checkUnchanged(); f.evidence("hub_cancel_process_pending")
    }

    @Test fun actualHubReopenNeedsSeparateConfirmationAndHistoryUndoKeepsArchive() =
        withFixture(hub = true, seedCompletion = true) { f ->
            openRecords(f)
            val before = requireNotNull(f.load())
            val historyBefore = f.historyCount()
            click(f.label(R.string.inkflow_book_completion_reopen))
            awaitText(f.label(R.string.inkflow_book_completion_reopen_explanation))
            assertEquals(before, f.load())
            click(f.label(R.string.inkflow_book_completion_cancel))
            assertEquals(before, f.load()); assertEquals(historyBefore, f.historyCount())
            click(f.label(R.string.inkflow_book_completion_reopen))
            click(f.label(R.string.inkflow_book_completion_reopen_confirm))
            await("reopen_not_persisted") { f.load()?.state == "reopened" }
            val reopened = requireNotNull(f.load())
            assertEquals(before.draft, reopened.draft)
            assertEquals(before.completedAt, reopened.completedAt)
            assertEquals(historyBefore + 1, f.historyCount())
            val reopenedRecord = f.actions.history(f.sources.first().book.id).first()
            assertEquals("completion.reopen", reopenedRecord.kind)
            val reopenAction = reopenedRecord.id
            val labels = listOf(f.label(R.string.inkflow_book_completion_reopened),
                f.label(R.string.inkflow_book_completion_completed), goal)
            assertHistoryLabels(f, labels)
            click(f.label(R.string.p1_undo))
            await("reopen_history_undo_failed") { f.load()?.state == "completed" &&
                f.actions.history(f.sources.first().book.id).single { it.id == reopenAction }.status == "undone" }
            assertEquals(before.draft, requireNotNull(f.load()).draft)
            assertEquals(historyBefore + 1, f.historyCount())
            assertHistoryLabels(f, labels)
            f.checkUnchanged(); f.evidence("hub_reopen_cancel_confirm_undo")
        }

    @Test fun exactSnapshotChangeClosesPreparedConfirmationWithoutWriting() = withFixture { f ->
        f.prepareAndShow()
        f.scenario.onActivity {
            val original = f.snapshot.value
            // The binding normalization is identical, but the full UI snapshot must still go stale.
            f.snapshot.value = original.copy(selectedText = null, precedingContext = "")
        }
        await("stale_context_confirmation_survived") { findText(f.label(R.string.inkflow_book_completion_preview_title)) == null }
        awaitText(f.label(R.string.inkflow_book_completion_start))
        assertNull(f.load()); assertEquals(f.baselineHistory, f.historyCount())
        f.prepareAndShow()
        f.scenario.onActivity {
            val original = f.snapshot.value
            f.snapshot.value = original.copy(readOffset = original.readOffset - 1)
        }
        await("stale_snapshot_confirmation_survived") { findText(f.label(R.string.inkflow_book_completion_preview_title)) == null }
        awaitText(f.label(R.string.inkflow_book_completion_start))
        assertNull(f.load()); assertEquals(f.baselineHistory, f.historyCount())
        f.checkUnchanged(); f.evidence("full_snapshot_and_exact_offset_invalidate_preview")
    }

    @Test fun bookSwitchClosesPreparedConfirmationWithoutWritingEitherBook() = withFixture { f ->
        f.prepareAndShow()
        f.scenario.onActivity {
            f.book.value = f.sources.last().book
            f.snapshot.value = f.sources.last().snapshot
        }
        await("stale_book_confirmation_survived") { findText(f.label(R.string.inkflow_book_completion_preview_title)) == null }
        awaitText(f.label(R.string.inkflow_book_completion_start))
        assertNull(f.load())
        assertNull(f.repository.load(f.sources.last().book.id, f.sources.last().snapshot))
        assertEquals(f.baselineHistory, f.historyCount())
        assertEquals(0, f.actions.history(f.sources.last().book.id).size)
        f.checkUnchanged(); f.evidence("book_switch_invalidates_preview")
    }

    @Test fun englishCompactControlsReachRealConfirmAndReopen() = localizedControls("en")
    @Test fun chineseCompactControlsReachRealConfirmAndReopen() = localizedControls("zh")
    @Test fun japaneseCompactControlsReachRealConfirmAndReopen() = localizedControls("ja")
    @Test fun koreanCompactControlsReachRealConfirmAndReopen() = localizedControls("ko")

    private fun localizedControls(locale: String) = withFixture(locale = locale, compact = true) { f ->
        f.prepareAndShow()
        // Each control must expose an enabled, visible accessibility click target before activation.
        revealClickable(f.label(R.string.inkflow_book_completion_confirm))
        revealClickable(f.label(R.string.inkflow_book_completion_process))
        click(f.label(R.string.inkflow_book_completion_cancel))
        assertNull(f.load()); assertEquals(f.baselineHistory, f.historyCount())
        f.prepareAndShow()
        click(f.label(R.string.inkflow_book_completion_process))
        assertEquals(1, f.processPending.get())
        assertNull(f.load())
        f.finish()
        click(f.label(R.string.inkflow_book_completion_show))
        awaitText(summary)
        awaitText(f.context.getString(R.string.inkflow_book_completion_history_item, goal,
            f.label(R.string.inkflow_book_completion_status_active)))
        click(f.label(R.string.inkflow_book_completion_hide))
        click(f.label(R.string.inkflow_book_completion_reopen))
        click(f.label(R.string.inkflow_book_completion_cancel))
        assertEquals("completed", requireNotNull(f.load()).state)
        click(f.label(R.string.inkflow_book_completion_reopen))
        click(f.label(R.string.inkflow_book_completion_reopen_confirm))
        await("localized_reopen_not_persisted") { f.load()?.state == "reopened" }
        assertEquals(summary, requireNotNull(f.load()).draft.userSummary)
        f.checkUnchanged(); f.evidence("localized_compact_confirm_reopen")
    }

    private fun openRecords(f: Fixture) {
        val records = f.label(R.string.p1_hub_records)
        val chapters = f.label(R.string.p1_hub_chapters)
        await("records_category_unreachable") {
            val root = root()
            val target = find(root) { it.text?.toString()?.startsWith("$records (") == true }
            clickable(target)?.let { return@await it.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
            var anchor = target ?: find(root) { it.text?.toString()?.startsWith("$chapters (") == true }
            while (anchor != null && !anchor.isScrollable) anchor = anchor.parent
            anchor?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            false
        }
        await("completion_section_not_loaded") {
            if (findText(f.label(R.string.inkflow_book_completion_start)) != null ||
                findText(f.label(R.string.inkflow_book_completion_reopen)) != null) true
            else { scroll(root(), forward = true); false }
        }
    }

    private fun assertHistoryLabels(f: Fixture, labels: List<String>) {
        val historyTitle = f.label(R.string.p1_history)
        awaitText(historyTitle)
        await("localized_history_action_label_missing") {
            val window = root()
            val header = find(window) { it.text?.toString() == historyTitle && visible(it) }
            val headerBounds = header?.let { Rect().also(it::getBoundsInScreen) }
            val shown = headerBounds != null && labels.all { label ->
                find(window) { node ->
                    val bounds = Rect().also(node::getBoundsInScreen)
                    node.text?.toString() == label && visible(node) && bounds.top >= headerBounds.bottom
                } != null
            }
            // The archive status above the history heading can have the same localized text.
            // Only labels physically below this heading count as history evidence.
            if (!shown) scroll(window, true)
            shown
        }
    }

    private fun setSummary(value: String, editorAction: String) {
        fun editorRoot(): AccessibilityNodeInfo? {
            val window = root()
            // BookHub also has an editable search field. A successful ACTION_CLICK does not
            // guarantee the Dialog is already the active window; its exclusive preview control does.
            return window.takeIf { find(it) { node ->
                (node.text?.toString() == editorAction || node.contentDescription?.toString() == editorAction) && visible(node)
            } != null }
        }
        await("summary_editor_input_unreachable") {
            val window = editorRoot() ?: return@await false
            val input = find(window) { it.isEditable && visible(it) }
            if (input == null) { scroll(window, true); false }
            else input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
            })
        }
        await("summary_editor_value_not_applied") {
            val window = editorRoot() ?: return@await false
            find(window) { it.isEditable && visible(it) && it.text?.toString()?.contains(value) == true } != null
        }
    }
    private fun awaitText(text: String) {
        var forward = true
        await("expected_local_ui_unreachable") {
            if (findText(text) != null) true else {
                if (!scroll(root(), forward)) forward = !forward
                false
            }
        }
    }
    private fun revealClickable(text: String): AccessibilityNodeInfo {
        var result: AccessibilityNodeInfo? = null
        var forward = true
        await("enabled_visible_control_unreachable") {
            result = clickable(findText(text))
            if (result != null) true else {
                if (!scroll(root(), forward)) forward = !forward
                false
            }
        }
        return requireNotNull(result)
    }
    private fun click(text: String) {
        check(revealClickable(text).performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "local_control_click_failed" }
        runCatching { instrumentation.uiAutomation.waitForIdle(100, 1_000) }
    }
    private fun clickable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var current = node
        while (current != null) {
            if (current.isClickable && current.isEnabled && visible(current)) return current
            current = current.parent
        }
        return null
    }
    private fun visible(node: AccessibilityNodeInfo): Boolean {
        val bounds = Rect().also(node::getBoundsInScreen)
        val screen = Rect().also { instrumentation.uiAutomation.rootInActiveWindow?.getBoundsInScreen(it) }
        return node.isVisibleToUser && !bounds.isEmpty && Rect.intersects(bounds, screen)
    }
    private fun root(): AccessibilityNodeInfo? {
        if (Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
        return instrumentation.uiAutomation.rootInActiveWindow
    }
    private fun findText(text: String) = find(root()) {
        (it.text?.toString() == text || it.contentDescription?.toString() == text) && visible(it)
    }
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
        val deadline = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(100)
        }
        fail(category) // Fixed diagnostic category only; never dump UI/config/provider state.
    }
}
