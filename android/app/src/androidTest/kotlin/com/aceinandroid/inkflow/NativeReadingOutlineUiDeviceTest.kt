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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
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
import com.aceinandroid.inkflow.ui.ai.AiReadingSheet
import com.aceinandroid.inkflow.ui.ai.BookHubContent
import com.aceinandroid.inkflow.ui.theme.InkflowTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONArray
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
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Opt in: -e class com.aceinandroid.inkflow.NativeReadingOutlineUiDeviceTest
 * -e exerciseReadingOutlineUi true, with com.aceinandroid.inkflow.NativeReaderStabilityRunner.
 * The dedicated runner is required because MainActivity runs backup recovery before setContent;
 * it isolates startup as well as these synthetic BookStore/Wiki fixtures. The ordinary
 * AndroidJUnitRunner safely skips this suite unless opted in, then rejects the unsafe fixture.
 * No real provider, private book, generation confirmation, or ReaderScreen fixture is used.
 * The TOC and AiReadingSheet cases cover those components, not the full EPUB reader route.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalComposeUiApi::class)
class NativeReadingOutlineUiDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val earlyId = "native:0000000000000011"
    private val conceptId = "native:0000000000000012"
    private val lateId = "native:0000000000000013"
    private val earlyTitle = "Outline fixture safe chapter"
    private val conceptTitle = "Outline fixture safe concept"
    private val lateTitle = "Outline fixture unread chapter"
    private val earlyQuote = "Exact safe outline evidence."
    private val lateQuote = "Exact unread outline evidence."
    private val lateSummary = "Unread outline summary"
    private val lateBody = "Unread outline body"

    /** Independent transport canary: rejected/pre-usage requests must still fail the test. */
    private class Canary : Closeable {
        private val running = AtomicBoolean(true)
        private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
        val requests = AtomicInteger()
        val errors = AtomicInteger()
        val origin = "http://127.0.0.1:${server.localPort}/v1"
        private val worker = thread(name = "reading-outline-ui-canary", isDaemon = true) {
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
                        socket.getOutputStream().write(
                            "HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    }
                } catch (_: SocketTimeoutException) { /* Bounded accept; never log request bodies. */ }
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
                                val surface: String, val pollingJob: Job?, val store: BookStore) {
        val db get() = store.writableDatabase
        val repository = BookWikiRepository(store)
        val ai = NativeAiStore(context).apply {
            saveConfig(AiProviderConfig(baseUrl = canary.origin, apiKey = "outline-ui-fixture", model = "outline-ui-fixture"))
        }
        private val aiPrefs = context.getSharedPreferences("native_ai_workspace", 0)
        private val imported = store.import(Uri.fromFile(File(context.root, "outline.txt").apply {
            writeText("Chapter 1 Safe start\n" + "Previously read local text. ".repeat(100) +
                "\n\nChapter 2 Current chapter\n$earlyQuote\n\n" + "Already read local filler. ".repeat(100) +
                "\n\n$lateQuote\n\n" + "Later local filler. ".repeat(100))
        }))
        val document = BookParser.inspect(imported.file, imported.title)
        private val chapter = document.chapters[1]
        private val text = BookParser.readChapter(imported.file, chapter)
        private val earlyOffset = text.indexOf(lateQuote) - 100
        private val lateOffset = text.indexOf(lateQuote) + lateQuote.length + 100
        val book = mutableStateOf(imported)
        val snapshot = mutableStateOf(snapshotAt(earlyOffset))
        val authorization = mutableStateOf<BookViewAuthorization?>(null)
        val outlineMode = mutableStateOf(true)
        val listState = LazyListState()
        val taskJobState = mutableStateOf<Job?>(null)
        val openedSource = AtomicReference<BookMaterialSource?>()
        val sourceOpens = AtomicInteger()
        val tocNavigations = AtomicInteger()
        val tocOutlineOpens = AtomicInteger()
        val tocVisible = mutableStateOf(true)
        val sheetVisible = mutableStateOf(true)
        val hubVisible = mutableStateOf(true)
        val hubQuery = mutableStateOf("")
        val activityMounts = AtomicInteger()
        var scenario: ActivityScenario<MainActivity>? = null
        val sheetRequest = mutableStateOf(1)
        val sheetAsOutline = mutableStateOf(true)
        private var databaseBefore: Map<String, String> = emptyMap()
        private var preferencesBefore: Map<String, *> = emptyMap<String, Any>()
        private var usageBefore = emptyList<String>()

        init {
            assertEquals("actual_v22_schema", 22, db.version)
            assertEquals("fixture_has_completed_and_current_chapters", 2, document.chapters.size)
            check(earlyOffset > text.indexOf(earlyQuote) + earlyQuote.length && lateOffset < text.length)
            setPosition(earlyOffset)
            seed(earlyId, "wiki.chapter", earlyTitle, "Safe chapter summary", "Safe chapter body", earlyQuote)
            seed(conceptId, "wiki.concept", conceptTitle, "Safe concept summary", "Safe concept body", earlyQuote)
            seed(lateId, "wiki.chapter", lateTitle, lateSummary, lateBody, lateQuote)
            assertEquals(setOf(earlyId, conceptId), repository.materials(imported.id, snapshot.value.readingProgress,
                snapshot.value).map { it.id }.toSet())
            assertEquals(setOf(earlyId, conceptId, lateId), repository.materials(imported.id,
                snapshot.value.readingProgress, snapshot.value, BookViewAuthorization(imported.id, true)).map { it.id }.toSet())
            if (surface == "deepHub") repeat(18) { index ->
                seed("native:" + (0x20L + index).toString(16).padStart(16, '0'), "wiki.chapter",
                    "Scroll fixture $index", "Safe scroll summary", "Safe scroll body. ".repeat(20), earlyQuote)
            }
            databaseBefore = databaseSnapshot()
            preferencesBefore = aiPrefs.all.toMap()
            usageBefore = ai.usageSummary()
        }
        private fun snapshotAt(offset: Int): ReadingContextSnapshot {
            val progress = (1 + offset.toDouble() / text.length) / document.chapters.size
            return ReadingContextSnapshot(imported.title, imported.author, chapter.title,
                precedingContext = text.substring(offset - 80, offset), progressPercent = (progress * 100).toInt(),
                readingProgress = progress, chapterIndex = 1, readOffset = offset)
        }
        private fun setPosition(offset: Int) {
            val next = snapshotAt(offset)
            store.saveTextPosition(imported.id, 1, offset, next.readingProgress)
            val fresh = store.all().single { it.id == imported.id }
            instrumentation.runOnMainSync { book.value = fresh; snapshot.value = next }
        }
        fun moveReadingPosition(late: Boolean) {
            assertPassive()
            setPosition(if (late) lateOffset else earlyOffset)
            // The explicit fixture reading-position write is the only accepted mutation.
            databaseBefore = databaseSnapshot()
        }
        private fun seed(id: String, kind: String, title: String, summary: String, body: String, quote: String) {
            val start = text.indexOf(quote)
            check(start >= 0 && text.indexOf(quote, start + 1) == -1)
            val source = BookMaterialSource(chapter.path, chapter.title, "native:chapter:1:$start", quote,
                (1 + (start + quote.length).toDouble() / text.length) / document.chapters.size, 1, start + quote.length)
            val verified = requireNotNull(NativeBookSourceResolver(store).resolve(imported.id, source,
                snapshotAt(lateOffset), BookViewAuthorization(imported.id, true)))
            assertEquals("fixture_exact_evidence", quote, verified.text)
            val now = System.currentTimeMillis()
            ReadingSql.transaction(db) {
                db.insertOrThrow("tb_book_wiki_entries", null, ContentValues().apply {
                    put("id", id); put("book_id", imported.id); put("kind", kind); put("title", title)
                    put("summary", summary); put("content_markdown", body); put("visible_from_progress", source.progress)
                    put("epistemic_status", "textFact"); put("status", "active"); put("version", 1); put("user_corrected", 0)
                    put("sort_key", start.toString()); put("created_at", now); put("updated_at", now)
                })
                db.insertOrThrow("tb_book_wiki_entry_sources", null, ContentValues().apply {
                    put("id", "$id:source:1:${source.endOffset}"); put("entry_id", id); put("book_id", imported.id)
                    put("chapter_href", source.chapterHref); put("chapter_title", source.chapterTitle); put("cfi", source.cfi)
                    put("text_snapshot", quote); put("source_progress", source.progress); put("created_at", now)
                })
            }
        }
        private fun databaseSnapshot(): Map<String, String> {
            val tables = db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table' AND name LIKE 'tb_%'", null).use {
                buildList { while (it.moveToNext()) add(it.getString(0)) }
            }
            return tables.associateWith { ReadingSql.canonical(ReadingSql.array(ReadingSql.rows(db, it, "1 = 1", emptyArray()))) }
        }
        fun assertPassive() {
            assertEquals("zero_app_transport_requests_after_calibration", 1, canary.requests.get())
            assertEquals("canary_listener_errors", 0, canary.errors.get())
            assertEquals("all_application_tables_unchanged", databaseBefore, databaseSnapshot())
            assertEquals("ai_preferences_including_attempt_journal_unchanged", preferencesBefore, aiPrefs.all)
            assertEquals("usage_unchanged", usageBefore, ai.usageSummary())
            listOf("tb_ai_sessions", "tb_reading_tasks", "tb_agent_actions").forEach {
                assertTrue("no_implicit_registration_$it", ReadingSql.rows(db, it, "1 = 1", emptyArray()).isEmpty())
            }
        }
        fun label(id: Int) = context.getString(id)
        fun startPolling() {
            val job = requireNotNull(pollingJob)
            instrumentation.runOnMainSync { taskJobState.value = job }
            instrumentation.waitForIdleSync()
            assertTrue("fixture_polling_job_active", job.isActive)
        }
        private fun sourceOpened(source: BookMaterialSource) {
            openedSource.set(source)
            sourceOpens.incrementAndGet()
            if (surface == "sheet") sheetVisible.value = false
        }
        @Composable fun Content(activity: MainActivity) {
            CompositionLocalProvider(LocalContext provides context, LocalActivity provides activity,
                LocalConfiguration provides context.resources.configuration, LocalResources provides context.resources) {
                InkflowTheme {
                    Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
                        when (surface) {
                            "toc" -> if (tocVisible.value) ReaderTocDialog(document.copy(toc = emptyList()), 1,
                                onDismiss = { tocVisible.value = false }, onOutline = {
                                    tocOutlineOpens.incrementAndGet(); tocVisible.value = false
                                }, onNavigate = { tocNavigations.incrementAndGet() })
                            "sheet" -> {
                                if (!sheetVisible.value) TextButton(onClick = { sheetVisible.value = true },
                                    modifier = Modifier.testTag("outline_fixture_return")) { Text("Return to fixture workspace") }
                                AiReadingSheet(book.value.id, snapshot.value, initialQuickAction = null,
                                    onSaveToNotes = { _, _, _, _ -> error("unexpected_save") },
                                    onDismiss = { sheetVisible.value = false }, book = book.value, store = store,
                                    docked = true, visible = sheetVisible.value, onOpenSource = ::sourceOpened,
                                    openMaterialsRequest = sheetRequest.value, openMaterialsAsOutline = sheetAsOutline.value)
                            }
                            else -> if (hubVisible.value) BookHubContent(book.value, store, snapshot.value, onOpenSource = ::sourceOpened,
                                viewAuthorization = authorization.value, onViewAuthorizationChange = { authorization.value = it },
                                taskJobState = taskJobState, outlineModeState = outlineMode, contentListState = listState,
                                contentQueryState = hubQuery)
                            else TextButton(onClick = { hubVisible.value = true }, Modifier.testTag("outline_fixture_remount")) {
                                Text("Return to fixture outline")
                            }
                        }
                    }
                }
            }
        }
    }

    private fun withFixture(locale: String = "en", surface: String = "hub", polling: Boolean = false,
                            test: (Fixture) -> Unit) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("exerciseReadingOutlineUi") == "true")
        check(instrumentation is NativeReaderStabilityRunner) { "isolated_runner_required_for_main_activity_startup" }
        val bootstrap = ReaderStabilityMount.bootstrap
        check(ReaderStabilityMount.mount == null) { "another_fixture_owns_activity_mount" }
        val context = ReaderStabilityContext(bootstrap.baseContext.createConfigurationContext(
            Configuration(bootstrap.baseContext.resources.configuration).apply { setLocale(Locale.forLanguageTag(locale)) }),
            File(bootstrap.cacheDir, "reading-outline-ui-${UUID.randomUUID()}"))
        val canary = Canary()
        val job = if (polling) Job() else null
        var ownedStore: BookStore? = null
        try {
            canary.calibrate()
            val store = BookStore(context)
            ownedStore = store
            val fixture = Fixture(context, canary, surface, job, store)
            ReaderStabilityMount.mount = { activity ->
                fixture.activityMounts.incrementAndGet()
                activity.setContent { fixture.Content(activity) }
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                fixture.scenario = scenario
                instrumentation.waitForIdleSync()
                try { test(fixture); fixture.assertPassive() }
                catch (failure: Throwable) {
                    instrumentation.sendStatus(0, Bundle().apply {
                        putString("readingOutlineFixtureUi", JSONArray().apply {
                            nodes().take(80).forEach { node -> put(JSONObject()
                                .put("text", text(node)?.take(180)).put("tag", node.viewIdResourceName)
                                .put("editable", node.isEditable)) }
                        }.toString())
                    })
                    throw failure
                }
            }
        } finally {
            ReaderStabilityMount.mount = null
            job?.cancel()
            try { canary.close() } finally {
                ownedStore?.close()
                listOf(context, bootstrap).forEach { scoped ->
                    scoped.flushPreferences()
                    val ledger = File(scoped.root, "preference-names.txt")
                    if (ledger.isFile) ledger.readLines().distinct().forEach { name ->
                        check(name.startsWith(scoped.root.name + "-"))
                        scoped.baseContext.deleteSharedPreferences(name)
                    }
                    check(scoped.root.deleteRecursively())
                }
            }
        }
    }

    @Test fun safeChapterAndConceptExposeExactSourcesOnlyAfterExplicitNavigation() = withFixture { f ->
        scanSafeOutline(f)
        reachTag("book_outline:$earlyId", forward = false)
        assertNotNull(findText(earlyTitle))
        reachTag("book_outline:$conceptId")
        assertNotNull(findText(conceptTitle))
        reachTag("book_outline_sources:$conceptId")
        clickTag("book_outline_sources:$conceptId")
        awaitText(f.label(R.string.p1_source_title))
        awaitText(earlyQuote)
        assertEquals("opening_excerpt_is_not_navigation", 0, f.sourceOpens.get())
        f.assertPassive()
        clickText(f.label(R.string.p1_open_source))
        await("verified_source_callback") { f.sourceOpens.get() == 1 }
        val source = requireNotNull(f.openedSource.get())
        assertEquals(earlyQuote, source.text)
        assertEquals(1, source.chapterIndex)
        assertEquals(f.document.chapters[1].path, source.chapterHref)
        assertTrue(source.endOffset <= f.snapshot.value.readOffset)
        await("source_modal_closed") { findText(f.label(R.string.p1_source_title)) == null }
    }

    @Test fun revocationAndReadingRewindDismissLateSourcesWithoutPollingResurrection() = withFixture(polling = true) { f ->
        grant(f)
        f.startPolling()
        openLateSource(f)
        instrumentation.runOnMainSync { f.authorization.value = null }
        scanSafeOutline(f)
        grant(f)
        reachTag("book_outline:$lateId")
        assertNull("regrant_never_reopens_source_modal", findText(f.label(R.string.p1_source_title)))
        assertNull(findText(lateQuote))
        f.moveReadingPosition(late = true)
        instrumentation.runOnMainSync { f.authorization.value = null }
        openLateSource(f)
        f.moveReadingPosition(late = false)
        scanSafeOutline(f)
        assertTrue(requireNotNull(f.pollingJob).isActive)
        assertSame(f.pollingJob, f.taskJobState.value)
        assertEquals("excerpt_never_navigates", 0, f.sourceOpens.get())
    }

    @Test fun modeTogglesAndLocalSearchAreReadOnly() = withFixture { f ->
        reachTag("book_materials_mode")
        clickTag("book_materials_mode")
        await("materials_mode_selected") { !f.outlineMode.value }
        reachText(earlyTitle)
        reachTag("book_outline_mode", forward = false)
        clickTag("book_outline_mode")
        await("outline_mode_selected") { f.outlineMode.value }
        setSearch(conceptTitle)
        reachTag("book_outline:$conceptId")
        assertNotNull("matching_child_keeps_parent", findTag("book_outline:$earlyId") ?: run {
            reachTag("book_outline:$earlyId", forward = false); findTag("book_outline:$earlyId")
        })
        setSearch("synthetic-no-outline-match")
        reachTag("book_outline_empty")
        assertNotNull(findText(f.label(R.string.inkflow_outline_empty)))
        setSearch("")
        reachTag("book_outline:$earlyId")
        assertEquals(0, f.sourceOpens.get())
        f.assertPassive()
    }

    @Test fun everyGenerationScopePlansButNeverRegistersBeforeFinalConfirmation() = withFixture { f ->
        listOf(R.string.inkflow_scope_read, R.string.inkflow_scope_selected, R.string.inkflow_scope_whole).forEach { scope ->
            reachScope(f, scope)
            clickText(f.label(scope))
            reachText(f.label(R.string.inkflow_outline_generate))
            clickText(f.label(R.string.inkflow_outline_generate))
            if (scope == R.string.inkflow_scope_selected) {
                awaitText(f.document.chapters.first().title)
                f.assertPassive()
                clickText(f.document.chapters.first().title)
                clickText(f.label(R.string.p1_generate_confirm))
            }
            awaitText(f.label(R.string.p1_generate_start))
            awaitText(f.label(R.string.p1_generate_confirm))
            if (scope != R.string.inkflow_scope_read) awaitText(f.label(R.string.inkflow_scope_warning))
            f.assertPassive()
            clickText(f.label(R.string.p1_cancel))
            await("generation_plan_cancelled") { findText(f.label(R.string.p1_generate_start)) == null }
            f.assertPassive()
        }
    }

    @Test fun fourLanguageOutlineControlsAndEmptySearchRemainReachableAndReadOnly() {
        listOf("en", "zh", "ja", "ko").forEach { language ->
            withFixture(locale = language) { f ->
                reachTag("book_outline_mode")
                assertNotNull(findText(f.label(R.string.inkflow_ai_outline)))
                reachText(f.label(R.string.inkflow_outline_generate))
                setSearch("synthetic-no-match-$language")
                reachTag("book_outline_empty")
                assertNotNull(findText(f.label(R.string.inkflow_outline_empty)))
                setSearch("")
                reachText(f.label(R.string.p1_sources))
                assertNotNull(findTag("book_outline_sources:$earlyId"))
                f.assertPassive()
            }
        }
    }

    @Test fun emptyTocStillOffersOutlineWithoutNavigatingAChapter() = withFixture(surface = "toc") { f ->
        awaitText(f.label(R.string.inkflow_ai_outline))
        assertEquals(0, f.tocNavigations.get())
        clickText(f.label(R.string.inkflow_ai_outline))
        await("empty_toc_outline_callback") { f.tocOutlineOpens.get() == 1 && !f.tocVisible.value }
        assertEquals("outline_button_never_selects_toc_entry", 0, f.tocNavigations.get())
        assertEquals(0, f.sourceOpens.get())
    }

    @Test fun actualSheetOutlineRequestSurvivesSourceReturnAndModeDismissal() = withFixture(surface = "sheet") { f ->
        reachTag("book_outline_mode")
        setSearch(conceptTitle)
        reachTag("book_outline_sources:$conceptId")
        clickTag("book_outline_sources:$conceptId")
        awaitText(earlyQuote)
        clickText(f.label(R.string.p1_open_source))
        await("sheet_source_navigation_callback") { f.sourceOpens.get() == 1 && !f.sheetVisible.value }
        assertEquals(earlyQuote, requireNotNull(f.openedSource.get()).text)
        clickTag("outline_fixture_return")
        reachTag("book_outline:$conceptId")
        assertNull("source_modal_not_restored", findText(f.label(R.string.p1_source_title)))
        reachTag("book_materials_mode", forward = false)
        assertTrue("query_retained_after_source_return", searchInput().text?.contains(conceptTitle) == true)
        setSearch("")
        reachTag("book_materials_mode")
        clickTag("book_materials_mode")
        reachText(earlyTitle)
        clickText(f.label(R.string.close))
        await("sheet_dismissed") { !f.sheetVisible.value }
        clickTag("outline_fixture_return")
        reachTag("book_materials_mode", forward = false)
        assertTrue("chosen_materials_mode_retained", selectedTag("book_materials_mode"))
        instrumentation.runOnMainSync { f.sheetRequest.value++ }
        reachTag("book_outline_mode")
        await("new_explicit_request_opens_outline") { selectedTag("book_outline_mode") }
        f.assertPassive()
    }

    private fun reachScope(f: Fixture, scope: Int) {
        reachText(f.book.value.title, forward = false)
        val labels = listOf(R.string.inkflow_scope_read, R.string.inkflow_scope_selected,
            R.string.inkflow_scope_whole).map(f::label)
        await("generation_scope_control_reachable") {
            if (findText(f.label(scope)) != null) true else {
                nodes().firstOrNull { it.isScrollable && bounds(it).height() in 24..180 &&
                    nodes(it).any { child -> text(child) in labels } }
                    ?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                false
            }
        }
    }
    @Test fun activityRecreationDoesNotReplayConsumedEntryOrLoseQuery() = withFixture(surface = "sheet") { f ->
        reachTag("book_outline_mode")
        clickTag("book_materials_mode")
        setSearch(conceptTitle)
        assertTrue(selectedTag("book_materials_mode"))
        // The isolated runner replaces content before Window attachment. Recreate from
        // stopped state to avoid Android preserving an attached Window (same lifecycle
        // path as NativeNextReadingActionUiDeviceTest, with no production test hooks).
        val scenario = requireNotNull(f.scenario)
        val mounts = f.activityMounts.get()
        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.onActivity { it.recreate() }
        await("real_stopped_activity_recreated") { f.activityMounts.get() == mounts + 1 }
        scenario.moveToState(Lifecycle.State.RESUMED)
        reachTag("book_materials_mode")
        await("recreation_retains_user_selected_materials_mode") { selectedTag("book_materials_mode") }
        assertTrue("query_survives_activity_recreation", searchInput().text?.contains(conceptTitle) == true)
        instrumentation.runOnMainSync { f.sheetRequest.value++ }
        reachTag("book_outline_mode")
        await("new_request_still_opens_outline_after_recreation") { selectedTag("book_outline_mode") }
    }

    @Test fun deepOutlineRemountRetainsExactScrollUntilSafeProjectionLoads() = withFixture(surface = "deepHub") { f ->
        val target = "book_outline:native:000000000000002a"
        reachTag("book_outline:$earlyId")
        // This case tests loading/remount retention, not gesture travel time. Drive
        // the actual LazyListState to a deep fixture row and verify its visible UI.
        requireNotNull(f.scenario).onActivity { activity ->
            activity.lifecycleScope.launch { f.listState.scrollToItem(13, 37) }
        }
        await("deep_fixture_row_reached") { findTag(target) != null }
        instrumentation.waitForIdleSync()
        var before = 0 to 0
        instrumentation.runOnMainSync {
            before = f.listState.firstVisibleItemIndex to f.listState.firstVisibleItemScrollOffset
            assertTrue("deep_outline_has_scrolled_past_header", before.first >= 8)
            f.hubVisible.value = false
        }
        await("hub_was_removed_from_composition") { findTag("outline_fixture_remount") != null }
        instrumentation.runOnMainSync {
            assertEquals("detached_list_retains_index", before.first, f.listState.firstVisibleItemIndex)
            assertEquals("detached_list_retains_offset", before.second, f.listState.firstVisibleItemScrollOffset)
        }
        clickTag("outline_fixture_remount")
        // Do not scroll to find the target: it must reappear at the retained viewport.
        await("deep_anchor_reappears_without_navigation") { findTag(target) != null }
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync {
            assertEquals("fresh_safe_projection_preserves_exact_index", before.first, f.listState.firstVisibleItemIndex)
            assertEquals("fresh_safe_projection_preserves_exact_offset", before.second, f.listState.firstVisibleItemScrollOffset)
        }
    }

    private fun grant(f: Fixture) {
        reachText(f.label(R.string.inkflow_view_all), forward = false)
        clickText(f.label(R.string.inkflow_view_all))
        awaitText(f.label(R.string.inkflow_view_all_warning))
        clickText(f.label(R.string.inkflow_view_all))
        await("explicit_whole_view_granted") { f.authorization.value == BookViewAuthorization(f.book.value.id, true) }
        reachText(f.label(R.string.inkflow_all_content_active), forward = false)
    }
    private fun openLateSource(f: Fixture) {
        reachTag("book_outline_sources:$lateId")
        clickTag("book_outline_sources:$lateId")
        awaitText(lateQuote)
        awaitText(f.label(R.string.p1_source_title))
    }
    private fun assertNoUnread(f: Fixture) {
        assertNull("revoked_source_dialog", findText(f.label(R.string.p1_source_title)))
        assertNull(findTag("book_outline:$lateId"))
        assertNull(findTag("book_outline_sources:$lateId"))
        val shown = nodes().mapNotNull(::text)
        listOf(lateTitle, lateSummary, lateBody, lateQuote).forEach { forbidden ->
            assertFalse("unread_outline_content_visible", shown.any { it.contains(forbidden) })
        }
    }
    private fun scanSafeOutline(f: Fixture) {
        await("revoked_excerpt_dismissed") { findText(lateQuote) == null && findText(f.label(R.string.p1_source_title)) == null }
        reachTag("book_outline_mode", forward = false)
        var previous: List<String>? = null
        var sawSafe = false
        var sawConcept = false
        repeat(70) {
            assertNoUnread(f)
            sawSafe = sawSafe || findTag("book_outline:$earlyId") != null
            sawConcept = sawConcept || findTag("book_outline:$conceptId") != null
            val shown = nodes().map { "${it.viewIdResourceName}:${text(it)}:${bounds(it)}" }
            if (previous == shown && sawSafe && sawConcept) {
                // Two production 500 ms refresh intervals cannot resurrect stale rows/modal.
                val until = SystemClock.uptimeMillis() + 1_200
                while (SystemClock.uptimeMillis() < until) { assertNoUnread(f); SystemClock.sleep(100) }
                f.assertPassive()
                return
            }
            previous = shown
            scrollStep(true)
            SystemClock.sleep(100)
        }
        fail("safe_outline_scan_did_not_reach_end_or_both_known_kinds")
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
    private fun findTag(tag: String) = nodes().firstOrNull { it.viewIdResourceName == tag }
    private fun selectedTag(tag: String) = findTag(tag)?.let { it.isSelected || it.isChecked } == true
    private fun clickable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var current = node
        while (current != null && current.refresh()) {
            if (current.isClickable) return current.takeIf { it.isEnabled && visible(it) }
            current = current.parent
        }
        return null
    }
    private fun clickTag(tag: String) = await("clickable_tag_$tag") {
        clickable(findTag(tag))?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }
    private fun clickText(label: String) = await("clickable_localized_control") {
        nodes().filter { text(it) == label }.firstNotNullOfOrNull(::clickable)
            ?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }
    private fun awaitText(label: String) = await("expected_localized_or_fixture_text") { findText(label) != null }
    private fun reachText(label: String, forward: Boolean = true) = await("scroll_to_text") {
        if (findText(label) != null) true else { scrollStep(forward); false }
    }
    private fun reachTag(tag: String, forward: Boolean = true, timeoutMillis: Long = 15_000) = await("scroll_to_tag_$tag", timeoutMillis) {
        if (findTag(tag) != null) true else { scrollStep(forward); false }
    }
    private fun searchInput(): AccessibilityNodeInfo {
        await("editable_local_search_reachable") {
            if (nodes().any { it.isEditable }) true else { scrollStep(false); false }
        }
        return nodes().first { it.isEditable }
    }
    private fun setSearch(value: String) {
        val input = searchInput()
        assertTrue("accessibility_set_search_text", input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) }))
        if (value.isNotEmpty()) await("search_query_updated") {
            nodes().any { it.isEditable && it.text?.contains(value) == true }
        }
        instrumentation.waitForIdleSync()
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
            // Rest at the endpoint before release, avoiding a fling past short controls.
            SystemClock.sleep(if (step >= 8) 60 else 25)
        }
        return true
    }
    private fun await(category: String, timeoutMillis: Long = 15_000, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMillis
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(100)
        }
        fail(category)
    }
}
