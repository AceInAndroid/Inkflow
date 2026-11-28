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
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aceinandroid.inkflow.ai.NativeAiStore
import com.aceinandroid.inkflow.ai.NativeBookSourceResolver
import com.aceinandroid.inkflow.ai.NativeBookCompletionRepository
import com.aceinandroid.inkflow.ai.NativeReadingActions
import com.aceinandroid.inkflow.ai.NativeReadingOutcomeRepository
import com.aceinandroid.inkflow.ai.ReadingSql
import com.aceinandroid.inkflow.core.AiProviderConfig
import com.aceinandroid.inkflow.core.ReaderEngineMode
import com.aceinandroid.inkflow.ui.reader.ReaderPageTurnAnimation
import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import com.aceinandroid.inkflow.core.ai.BookMaterialSource
import com.aceinandroid.inkflow.core.ai.BookViewAuthorization
import com.aceinandroid.inkflow.core.ai.CoachGoalDraft
import com.aceinandroid.inkflow.core.ai.ReadingOutcomeKind
import com.aceinandroid.inkflow.ui.ai.AiReadingSheet
import com.aceinandroid.inkflow.ui.ai.BookHubContent
import com.aceinandroid.inkflow.ui.reader.ReaderScreen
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
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Actual sheet/hub/practice/reader UI over disposable v22 books and validated local sources.
 * Run with NativeReaderStabilityRunner and -e exerciseNextReadingActionUi true. No live model.
 */
@RunWith(AndroidJUnit4::class)
class NativeNextReadingActionUiDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val questionA = "Next-action card A"
    private val questionB = "Next-action card B"
    private val answerA = "Hidden answer alpha"
    private val answerB = "Hidden answer beta"

    private class Canary : Closeable {
        private val running = AtomicBoolean(true)
        private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
        val requests = AtomicInteger()
        val errors = AtomicInteger()
        val origin = "http://127.0.0.1:${server.localPort}/v1"
        private val worker = thread(name = "next-action-ui-canary", isDaemon = true) {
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
                } catch (_: SocketTimeoutException) { /* Bounded fixture listener; no payload logging. */ }
                catch (_: Exception) { if (running.get()) errors.incrementAndGet() }
            }
        }
        fun calibrate() {
            Socket(InetAddress.getByName("127.0.0.1"), server.localPort).use { socket ->
                socket.soTimeout = 2_000
                socket.getOutputStream().write("GET /calibration HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n".toByteArray())
                check(socket.getInputStream().read() == 'H'.code)
            }
            check(requests.get() == 1 && errors.get() == 0)
        }
        override fun close() { running.set(false); server.close(); worker.join(3_000); check(!worker.isAlive) }
    }

    private data class SourceBook(val book: StoredBook, val text: String, val source: BookMaterialSource,
                                  val snapshot: ReadingContextSnapshot)

    private inner class Fixture(val context: ReaderStabilityContext, val canary: Canary) {
        val store = BookStore(context)
        val repository = NativeReadingOutcomeRepository(store)
        val actions = NativeReadingActions(store)
        val db get() = store.writableDatabase
        val deviceId = NativeProgressIdentity.getOrCreate(context)
        val ai = NativeAiStore(context).apply {
            saveConfig(AiProviderConfig(baseUrl = canary.origin, apiKey = "next-action-fixture",
                model = "next-action-fixture"))
        }
        val usageBefore = ai.usageSummary()
        val original = importBook("Next action original", "Verified original source alpha.")
        val other = importBook("Next action other", "Verified other source beta.")
        val book = mutableStateOf(original.book)
        val snapshot = mutableStateOf(original.snapshot)
        val visible = mutableStateOf(true)
        val policy = mutableStateOf("fiction.immersion")
        val fullView = mutableStateOf<BookViewAuthorization?>(null)
        val openedSource = AtomicReference<BookMaterialSource?>()
        val activityMounts = AtomicInteger()
        lateinit var scenario: ActivityScenario<MainActivity>
        var cardA = ""
        var cardB = ""

        init {
            assertEquals("actual_v22_schema", 22, db.version)
            ReaderControlsStore(context).apply {
                setReaderEngineMode(ReaderEngineMode.NATIVE_PAGED)
                setPageTurnAnimation(ReaderPageTurnAnimation.NONE)
            }
        }
        private fun importBook(title: String, quote: String): SourceBook {
            val file = File(context.root, "$title.txt").apply {
                writeText("Local next-action fixture\n" + quote + "\n\n" +
                    (0..59).joinToString("\n\n") { "Paragraph $it. " + "Already read local text. ".repeat(9) })
            }
            check(file.readText().length in 2_401..19_999) { "single_txt_chapter_fixture_required" }
            val imported = store.import(Uri.fromFile(file))
            val document = BookParser.inspect(imported.file, imported.title)
            val chapter = document.chapters.single()
            val text = BookParser.readChapter(imported.file, chapter)
            val offset = 2400
            val start = text.indexOf(quote)
            check(start >= 0 && text.indexOf(quote, start + 1) == -1 && start + quote.length < offset)
            val progress = offset.toDouble() / text.length
            store.saveTextPosition(imported.id, 0, offset, progress)
            val fresh = store.all().single { it.id == imported.id }
            val snapshot = ReadingContextSnapshot(fresh.title, fresh.author, chapter.title,
                precedingContext = text.substring(offset - 120, offset), progressPercent = (progress * 100).toInt(),
                readingProgress = progress, chapterIndex = 0, readOffset = offset)
            val source = BookMaterialSource(chapter.path, chapter.title, "native:chapter:0:$start", quote,
                (start + quote.length).toDouble() / text.length, 0, start + quote.length)
            val verified = requireNotNull(NativeBookSourceResolver(store).resolve(fresh.id, source, snapshot))
            assertEquals("fixture_source_exact_quote", quote, verified.text)
            assertEquals("fixture_source_exact_cfi", source.cfi, verified.cfi)
            return SourceBook(fresh, text, verified, snapshot)
        }
        fun rows(table: String) = ReadingSql.rows(db, table, "1 = 1", emptyArray())
        fun card(question: String, answer: String, due: Long, sourceBook: SourceBook = original,
                 status: String = "active", sourceType: String = "annotation"): String {
            val id = UUID.randomUUID().toString()
            val source = sourceBook.source
            val contentHash = ReadingSql.hash(JSONObject().put("cfi", source.cfi).put("text", source.text))
            val existingMemory = ReadingSql.rows(db, "tb_reading_memory_sources",
                "book_id = ? AND source_type = ? AND content_hash = ?",
                arrayOf(sourceBook.book.id.toString(), sourceType, contentHash)).singleOrNull()
            val memory = existingMemory?.getString("id") ?: UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            if (existingMemory == null) db.insertOrThrow("tb_reading_memory_sources", null, ContentValues().apply {
                put("id", memory); put("book_id", sourceBook.book.id); put("source_type", sourceType)
                put("source_ref", "fixture:$memory"); put("chapter_href", source.chapterHref)
                put("chapter_title", source.chapterTitle); put("cfi", source.cfi); put("text_snapshot", source.text)
                put("content_hash", contentHash)
                put("created_at", now)
            })
            db.insertOrThrow("tb_reading_knowledge_cards", null, ContentValues().apply {
                put("id", id); put("book_id", sourceBook.book.id); put("topic_id", "fixture-topic")
                put("question", question); put("answer", answer); put("status", status); put("review_stage", 2)
                put("next_review_at", due); put("created_at", now); put("updated_at", now)
            })
            db.insertOrThrow("tb_reading_card_sources", null, ContentValues().apply {
                put("card_id", id); put("source_id", memory)
            })
            if (status == "active" && sourceType == "annotation") {
                val projected = repository.cards(sourceBook.book.id, sourceBook.snapshot).single { it.id == id }
                assertEquals("fixture_uses_validated_actual_source", source.text, projected.sources.single().text)
            }
            return id
        }
        fun seedCards() { cardA = card(questionA, answerA, 1); cardB = card(questionB, answerB, 2) }
        fun seedDifficulty() {
            val selection = original.snapshot.copy(selectedText = original.source.text)
            val evidence = requireNotNull(repository.difficultyEvidence(original.book.id, original.source, selection))
            actions.saveDifficulty(original.book.id, original.source, evidence, selection,
                userAuthorized = true, deviceId = deviceId)
            assertEquals(original.source.text, repository.load(original.book.id, original.snapshot)
                .single { it.kind == ReadingOutcomeKind.DIFFICULTY }.source?.text)
        }
        fun label(id: Int) = context.getString(id)
        fun switchTo(value: SourceBook) {
            instrumentation.runOnMainSync { book.value = value.book; snapshot.value = value.snapshot }
            instrumentation.waitForIdleSync()
        }
        fun noRequests() {
            assertEquals("zero_application_model_requests", 1, canary.requests.get()) // One calibrated request only.
            assertEquals("canary_listener_failed", 0, canary.errors.get())
            assertEquals("usage_unchanged", usageBefore, ai.usageSummary())
            assertTrue("no_implicit_ai_session", rows("tb_ai_sessions").isEmpty())
            assertTrue("no_implicit_generation_task", rows("tb_reading_tasks").isEmpty())
        }
        @Composable fun Content(activity: MainActivity, reader: Boolean, directHub: Boolean) {
            CompositionLocalProvider(LocalContext provides context, LocalActivity provides activity,
                LocalConfiguration provides context.resources.configuration, LocalResources provides context.resources) {
                InkflowTheme {
                    Surface(Modifier.fillMaxSize()) {
                        when {
                            reader -> ReaderScreen(original.book, store, remember { SnackbarHostState() },
                                original.snapshot.readOffset, {})
                            directHub -> BookHubContent(book.value, store, snapshot.value,
                                onOpenSource = { openedSource.set(it) }, viewAuthorization = fullView.value,
                                onViewAuthorizationChange = { fullView.value = it }, closurePolicyId = policy.value,
                                onClosurePolicyChange = { policy.value = it })
                            else -> AiReadingSheet(bookId = book.value.id, snapshot = snapshot.value,
                                initialQuickAction = null, onSaveToNotes = { _, _, _, _ -> error("unexpected_note_write") },
                                onDismiss = { visible.value = false }, book = book.value, store = store,
                                docked = true, visible = visible.value, openMaterialsRequest = 1,
                                onOpenSource = { openedSource.set(it); visible.value = false })
                        }
                    }
                }
            }
        }
    }

    private fun withFixture(reader: Boolean = false, directHub: Boolean = false,
                            seed: (Fixture) -> Unit = {}, test: (Fixture) -> Unit) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("exerciseNextReadingActionUi") == "true")
        check(instrumentation is NativeReaderStabilityRunner) { "isolated_runner_required" }
        val bootstrap = ReaderStabilityMount.bootstrap
        val context = ReaderStabilityContext(bootstrap.baseContext.createConfigurationContext(
            Configuration(bootstrap.baseContext.resources.configuration).apply { setLocale(Locale.ENGLISH) }),
            File(bootstrap.cacheDir, "next-action-ui-${UUID.randomUUID()}"))
        val canary = Canary()
        var owned: Fixture? = null
        try {
            canary.calibrate()
            val fixture = Fixture(context, canary)
            owned = fixture
            seed(fixture)
            ReaderStabilityMount.mount = { activity ->
                activity.setContent { fixture.Content(activity, reader, directHub) }
                fixture.activityMounts.incrementAndGet()
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                fixture.scenario = scenario
                instrumentation.waitForIdleSync()
                try {
                    test(fixture)
                    fixture.noRequests()
                } catch (failure: Throwable) {
                    // Capture the actual failing UI before ActivityScenario closes it. Only this
                    // isolated fixture's synthetic labels are included; no storage/provider data.
                    runCatching { capture(fixture, "failure"); captureTree("failure") }
                    throw failure
                }
            }
        } finally {
            ReaderStabilityMount.mount = null
            canary.close()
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

    @Test fun reviewARecomputesBAndUndoRestoresAThroughTheSamePracticeFlow() = withFixture(seed = { it.seedCards() }) { f ->
        records(f)
        selectPolicy(f, R.string.p1_closure_knowledge)
        awaitNext(f, questionA)
        click(f.label(R.string.inkflow_next_action_open))
        scrollTo(questionA)
        assertNull("opening_exact_A_keeps_answer_hidden", findText(answerA))
        assertNull("opening_never_reveals_B", findText(answerB))
        assertTrue(f.rows("tb_reading_card_reviews").isEmpty())
        cardClick(questionA, f.label(R.string.inkflow_practice_show_answer))
        awaitText(answerA)
        scrollTo(f.label(R.string.inkflow_practice_remembered))
        click(f.label(R.string.inkflow_practice_remembered))
        await("review_A_persisted") { f.rows("tb_reading_card_reviews").singleOrNull()?.getString("card_id") == f.cardA }
        assertTrue(f.repository.cards(f.original.book.id, f.original.snapshot).single { it.id == f.cardA }.nextReviewAt > System.currentTimeMillis())
        awaitNext(f, questionB, backwards = true)
        click(f.label(R.string.inkflow_next_action_open))
        scrollTo(questionB)
        assertNull("switching_to_exact_B_resets_revealed_A", findText(answerA))
        assertNull("B_answer_is_hidden", findText(answerB))
        cardClick(questionB, f.label(R.string.inkflow_practice_show_answer))
        awaitText(answerB)
        scrollTo(f.label(R.string.inkflow_practice_undo), forward = false)
        click(f.label(R.string.inkflow_practice_undo))
        await("undo_removes_actual_A_review") { f.rows("tb_reading_card_reviews").isEmpty() }
        assertEquals(1L, f.repository.cards(f.original.book.id, f.original.snapshot).single { it.id == f.cardA }.nextReviewAt)
        awaitNext(f, questionA, backwards = true)
        capture(f, "review-b-undo-a")
    }

    @Test fun selectionOnlySnapshotChangeReloadsLiveActionAtTheSameReadingAnchor() = withFixture(seed = { it.seedCards() }) { f ->
        records(f)
        selectPolicy(f, R.string.p1_closure_knowledge)
        awaitNext(f, questionA)
        val before = f.snapshot.value
        instrumentation.runOnMainSync {
            f.snapshot.value = before.copy(selectedText = f.original.source.text,
                precedingContext = before.precedingContext + " local selection context")
        }
        instrumentation.waitForIdleSync()
        awaitNext(f, questionA, backwards = true)
        click(f.label(R.string.inkflow_next_action_open))
        scrollTo(questionA)
        assertNull("selection_refresh_keeps_answer_hidden", findText(answerA))
        assertTrue(f.rows("tb_reading_card_reviews").isEmpty())
        assertEquals(before.readOffset, f.snapshot.value.readOffset)
        assertEquals(before.chapterIndex, f.snapshot.value.chapterIndex)
        capture(f, "selection-only-refresh")
    }

    @Test fun goalOpensExactCurrentGoalWithoutCompletingOrWritingAnything() = withFixture(seed = { f ->
        f.actions.saveGoal(f.original.book.id, CoachGoalDraft("Exact current local goal", timeBudgetMinutes = 17),
            userAuthorized = true, deviceId = f.deviceId)
        f.seedCards()
    }) { f ->
        val goal = requireNotNull(f.repository.activeGoal(f.original.book.id))
        val before = ReadingSql.canonical(ReadingSql.array(f.rows("tb_agent_actions")))
        records(f)
        awaitNext(f, goal.draft.title)
        click(f.label(R.string.inkflow_next_action_open))
        scrollTo(goal.draft.title)
        awaitText(f.label(R.string.inkflow_practice_goal_edit))
        assertEquals("exact_goal_version_unchanged", goal, f.repository.activeGoal(f.original.book.id))
        assertEquals("entry_is_not_a_mutation", before, ReadingSql.canonical(ReadingSql.array(f.rows("tb_agent_actions"))))
        assertNull(findText(answerA)); assertNull(findText(answerB))
        capture(f, "exact-goal")
    }

    @Test fun deletedDisplayedCandidateIsRejectedAndFreshCandidateIsRecomputed() = withFixture(seed = { it.seedCards() }) { f ->
        records(f)
        selectPolicy(f, R.string.p1_closure_knowledge)
        awaitNext(f, questionA)
        assertEquals(1, f.db.delete("tb_reading_knowledge_cards", "id = ?", arrayOf(f.cardA)))
        click(f.label(R.string.inkflow_next_action_open))
        scrollTo(f.label(R.string.inkflow_next_action_changed), forward = false)
        awaitNext(f, questionB)
        assertNull("stale_click_did_not_open_practice", findText(f.label(R.string.inkflow_practice_local)))
        assertTrue(f.rows("tb_reading_card_reviews").isEmpty())
        assertTrue(f.rows("tb_agent_actions").isEmpty())
        click(f.label(R.string.inkflow_next_action_open))
        scrollTo(questionB)
        assertNull(findText(answerB))
        capture(f, "deleted-target-rejected")
    }

    @Test fun rewindRevokesOldCardEvenWithFullViewAndForegroundRefreshSeesDeletion() = withFixture(directHub = true,
        seed = { it.seedCards(); it.policy.value = "knowledge.argument" }) { f ->
        records(f)
        awaitNext(f, questionA)
        instrumentation.runOnMainSync {
            f.fullView.value = BookViewAuthorization(f.original.book.id, true)
            f.snapshot.value = f.original.snapshot.copy(readOffset = f.original.source.endOffset - 1)
        }
        passive(f)
        assertNull(findText(questionA)); assertNull(findText(answerA)); assertNull(findText(questionB))
        assertTrue(f.repository.cards(f.original.book.id, f.snapshot.value).isEmpty())
        assertTrue(f.rows("tb_reading_card_reviews").isEmpty())
        instrumentation.runOnMainSync { f.snapshot.value = f.original.snapshot }
        awaitNext(f, questionA)
        f.scenario.moveToState(Lifecycle.State.STARTED)
        assertEquals(1, f.db.delete("tb_reading_knowledge_cards", "id = ?", arrayOf(f.cardA)))
        f.scenario.moveToState(Lifecycle.State.RESUMED)
        awaitNext(f, questionB, backwards = true)
        capture(f, "rewind-foreground")
    }

    @Test fun unknownPolicyStatusAndSourceStayOpaqueAndDoNotBecomeRecommended() = withFixture(directHub = true, seed = { f ->
        f.card("Unknown-status card", "Unknown-status answer", 1, status = "future-paused")
        f.card("Unknown-source card", "Unknown-source answer", 1, sourceType = "future-source")
        f.policy.value = "future.unknown-policy"
    }) { f ->
        val before = ReadingSql.canonical(ReadingSql.array(f.rows("tb_reading_knowledge_cards")))
        records(f)
        passive(f)
        assertEquals("future.unknown-policy", f.policy.value)
        assertNull(findText("Unknown-status card")); assertNull(findText("Unknown-source card"))
        assertNull(findText("Unknown-status answer")); assertNull(findText("Unknown-source answer"))
        selectPolicy(f, R.string.p1_closure_knowledge)
        passive(f)
        assertEquals(before, ReadingSql.canonical(ReadingSql.array(f.rows("tb_reading_knowledge_cards"))))
        assertTrue(f.rows("tb_agent_actions").isEmpty())
        capture(f, "unknown-data-passive")
    }

    @Test fun closurePoliciesRemainBookIsolatedAcrossSwitchAndHiddenSheetReturn() = withFixture(seed = { f ->
        f.seedCards()
        f.card("Other-book exact card", "Other-book hidden answer", 1, sourceBook = f.other)
    }) { f ->
        records(f)
        passive(f) // The fiction policy does not recommend a card.
        selectPolicy(f, R.string.p1_closure_knowledge)
        awaitNext(f, questionA)
        f.switchTo(f.other)
        records(f)
        passive(f)
        selectPolicy(f, R.string.p1_closure_reflection)
        awaitNext(f, "Other-book exact card")
        f.switchTo(f.original)
        records(f)
        awaitNext(f, questionA)
        assertPolicy(f, R.string.p1_closure_knowledge, "A_keeps_knowledge_policy")
        instrumentation.runOnMainSync { f.visible.value = false }
        await("sheet_hidden") { findText(f.label(R.string.ai_assistant)) == null }
        instrumentation.runOnMainSync { f.visible.value = true }
        records(f)
        awaitNext(f, questionA)
        f.switchTo(f.other)
        records(f)
        awaitNext(f, "Other-book exact card")
        assertPolicy(f, R.string.p1_closure_reflection, "B_keeps_reflection_policy")
        assertNull(findText(answerA)); assertNull(findText("Other-book hidden answer"))
        // The isolated runner mounts before Window attachment. Recreate from a genuinely
        // stopped Activity so Android does not reuse an already attached preserved Window.
        val mountsBeforeRecreation = f.activityMounts.get()
        f.scenario.moveToState(Lifecycle.State.CREATED)
        // ActivityScenario.recreate() itself resumes first, so call the real Activity API
        // while stopped and observe the runner mounting a new Activity before resuming it.
        f.scenario.onActivity { it.recreate() }
        await("real_stopped_activity_recreated") { f.activityMounts.get() == mountsBeforeRecreation + 1 }
        f.scenario.moveToState(Lifecycle.State.RESUMED)
        records(f)
        awaitNext(f, "Other-book exact card")
        assertPolicy(f, R.string.p1_closure_reflection, "B_policy_survives_saved_state_restore")
        f.switchTo(f.original)
        records(f)
        awaitNext(f, questionA)
        assertPolicy(f, R.string.p1_closure_knowledge, "A_policy_survives_saved_state_restore")
        capture(f, "book-policy-return")
    }

    @Test fun historicalArchivePlanCannotReplaceTheFreshLiveCandidate() = withFixture(directHub = true, seed = { f ->
        f.seedCards()
        f.policy.value = "knowledge.argument"
        val repository = NativeBookCompletionRepository(f.store)
        val displayed = repository.prepare(f.original.book.id, f.original.snapshot, "knowledge.argument", "Local historical plan")
        assertEquals("archive_plan_originally_A", f.cardA, displayed.preview.nextPlan.outcome?.id)
        f.actions.completeBook(displayed, userAuthorized = true, deviceId = f.deviceId)
        assertEquals(f.cardA, repository.load(f.original.book.id, f.original.snapshot)?.nextPlan?.outcome?.id)
        assertEquals(1, f.db.update("tb_reading_knowledge_cards", ContentValues().apply { put("status", "future-paused") },
            "id = ?", arrayOf(f.cardA)))
    }) { f ->
        records(f)
        awaitNext(f, questionB)
        click(f.label(R.string.inkflow_next_action_open))
        scrollTo(questionB)
        cardClick(questionB, f.label(R.string.inkflow_practice_show_answer))
        awaitText(answerB)
        assertNull("historical_A_answer_stays_hidden", findText(answerA))
        assertTrue(f.rows("tb_reading_card_reviews").isEmpty())
        assertEquals("unknown_status_is_preserved", "future-paused", f.rows("tb_reading_knowledge_cards")
            .single { it.getString("id") == f.cardA }.getString("status"))
        capture(f, "historical-plan-not-executed")
    }

    @Test fun difficultyUsesActualReaderQueryBackAndReturnsToExactOriginalAnchorWithoutCompletion() = withFixture(
        reader = true, seed = { it.seedDifficulty() }) { f ->
        val originalOffset = f.original.snapshot.readOffset
        val source = f.original.source
        val start = source.endOffset - source.text.length
        val before = ReadingSql.canonical(ReadingSql.array(f.rows("tb_reading_difficulties")))
        val journalBefore = ReadingSql.canonical(ReadingSql.array(f.rows("tb_agent_actions")))
        await("original_reader_exact_anchor_visible") {
            f.store.textOffset(f.original.book.id, 0) == originalOffset && findNode {
                it.text?.contains(f.original.text.substring(originalOffset, originalOffset + 30)) == true
            } != null
        }
        click(f.label(R.string.inkflow_quick_ai))
        click(f.label(R.string.ai_book_hub))
        records(f)
        selectPolicy(f, R.string.p1_closure_reflection)
        awaitNext(f, source.text)
        click(f.label(R.string.inkflow_next_action_open))
        await("source_exact_anchor_and_phone_sheet_collapsed") {
            f.store.textOffset(f.original.book.id, 0) == start && findText(f.label(R.string.inkflow_query_back_ai)) != null &&
                findNode { it.isEditable } == null && findNode { it.text?.contains(source.text) == true } != null
        }
        capture(f, "difficulty-source")
        assertEquals(before, ReadingSql.canonical(ReadingSql.array(f.rows("tb_reading_difficulties"))))
        click(f.label(R.string.inkflow_query_back_ai))
        awaitText(f.label(R.string.ai_assistant))
        records(f)
        assertPolicy(f, R.string.p1_closure_reflection, "source_return_keeps_policy")
        click(f.label(R.string.close))
        click(f.label(R.string.inkflow_query_back_reading))
        await("return_exact_original_anchor") {
            f.store.textOffset(f.original.book.id, 0) == originalOffset && findNode {
                it.text?.contains(f.original.text.substring(originalOffset, originalOffset + 30)) == true
            } != null
        }
        val returned = f.store.all().single { it.id == f.original.book.id }
        assertEquals("exact_original_chapter", 0, returned.position)
        assertEquals("exact_original_progress", f.original.snapshot.readingProgress, returned.progress, 0.0)
        assertEquals("exact_txt_cfi_is_unchanged", f.original.book.cfi, returned.cfi)
        assertEquals("difficulty_not_completed_by_navigation", before,
            ReadingSql.canonical(ReadingSql.array(f.rows("tb_reading_difficulties"))))
        assertEquals("navigation_does_not_journal_mutations", journalBefore,
            ReadingSql.canonical(ReadingSql.array(f.rows("tb_agent_actions"))))
        capture(f, "difficulty-original-return")
    }

    private fun records(f: Fixture) {
        scrollTo(f.book.value.title, forward = false)
        val prefix = f.label(R.string.p1_hub_records) + " ("
        await("records_tab_reachable") {
            val target = find(root()) { it.text?.toString()?.startsWith(prefix) == true }
            clickable(target)?.let { return@await it.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
            var anchor = target ?: find(root()) { it.text?.toString()?.startsWith(f.label(R.string.p1_hub_chapters) + " (") == true }
            while (anchor != null && !anchor.isScrollable) anchor = anchor.parent
            if (anchor != null && visible(anchor) && bounds(anchor).height() < 180)
                anchor.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            else scrollStep(forward = true)
            false
        }
        scrollTo(f.label(R.string.p1_reading_outcomes))
    }
    private fun revealPolicy(f: Fixture, label: Int) {
        val choices = listOf(R.string.p1_closure_fiction, R.string.p1_closure_knowledge,
            R.string.p1_closure_reflection).map(f::label)
        val target = f.label(label)
        // Restore the vertical anchor before navigating the nested horizontal policy row.
        scrollTo(f.label(R.string.p1_reading_outcomes), forward = false)
        await("policy_chip_reachable") {
            if (clickable(findText(target)) != null) return@await true
            val raw = find(root()) { text(it) == target }
            val shown = choices.mapIndexedNotNull { index, choice -> findText(choice)?.let { index to it } }
            var row = (raw ?: shown.firstOrNull()?.second)?.parent
            while (row != null && !row.isScrollable) row = row.parent
            if (row != null && visible(row) && bounds(row).height() < 180) {
                val backwards = if (raw != null) bounds(raw).left < bounds(row).left
                    else choices.indexOf(target) < (shown.firstOrNull()?.first ?: 0)
                row.performAction(if (backwards) AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                    else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            } else scrollStep(forward = true)
            false
        }
    }
    private fun selectPolicy(f: Fixture, label: Int) {
        revealPolicy(f, label)
        click(f.label(label))
    }
    private fun assertPolicy(f: Fixture, label: Int, assertion: String) {
        revealPolicy(f, label) // Reveal only: clicking here would conceal a persistence regression.
        assertTrue(assertion, selected(f.label(label)))
        captureTree(assertion)
    }
    private fun selected(label: String): Boolean {
        var node = findText(label)
        while (node != null && node.refresh() && !node.isScrollable) {
            // Material FilterChip exposes toggleable state as checked in Android accessibility.
            if (node.isSelected || (node.isCheckable && node.isChecked)) return true
            node = node.parent
        }
        return false
    }
    private fun awaitNext(f: Fixture, title: String, backwards: Boolean = false) {
        scrollTo(f.label(R.string.p1_next_reading_action), forward = !backwards)
        scrollTo(f.label(R.string.inkflow_next_action_open))
        await("exact_next_action_title") {
            val shown = texts()
            val index = shown.indexOf(f.label(R.string.p1_next_reading_action))
            index >= 0 && shown.getOrNull(index + 1) == title &&
                clickable(findText(f.label(R.string.inkflow_next_action_open)))?.isEnabled == true
        }
    }
    private fun passive(f: Fixture) {
        scrollTo(f.label(R.string.p1_continue_reading))
        awaitText(f.label(R.string.p1_continue_reading))
        assertNull("no_candidate_has_no_execution_control", findText(f.label(R.string.inkflow_next_action_open)))
    }
    private fun cardClick(question: String, button: String) {
        scrollTo(question)
        await("exact_card_control_enabled") {
            // The recommendation repeats the question. Inspect every exact matching title and
            // require its own non-scrollable card ancestor to contain the requested control.
            for (title in findAll(root()) { visible(it) && text(it) == question }) {
                var ancestor: AccessibilityNodeInfo? = title
                while (ancestor != null && !ancestor.isScrollable) {
                    val control = find(ancestor) { visible(it) && text(it) == button }
                    clickable(control)?.let { return@await it.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
                    ancestor = ancestor.parent
                }
            }
            scrollStep(forward = true)
            false
        }
    }
    private fun findAll(node: AccessibilityNodeInfo?, predicate: (AccessibilityNodeInfo) -> Boolean): List<AccessibilityNodeInfo> {
        if (node == null || !node.refresh()) return emptyList()
        val result = mutableListOf<AccessibilityNodeInfo>()
        if (predicate(node)) result.add(node)
        for (index in 0 until node.childCount) result.addAll(findAll(node.getChild(index), predicate))
        return result
    }
    private fun root(): AccessibilityNodeInfo? {
        if (Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
        return instrumentation.uiAutomation.rootInActiveWindow
    }
    private fun text(node: AccessibilityNodeInfo) = node.text?.toString() ?: node.contentDescription?.toString()
    private fun bounds(node: AccessibilityNodeInfo) = Rect().also(node::getBoundsInScreen)
    private fun visible(node: AccessibilityNodeInfo) = node.isVisibleToUser && !bounds(node).isEmpty
    private fun find(node: AccessibilityNodeInfo?, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (node == null || !node.refresh()) return null // API31 also needs a freshly validated semantic node.
        if (predicate(node)) return node
        for (index in 0 until node.childCount) find(node.getChild(index), predicate)?.let { return it }
        return null
    }
    private fun findNode(predicate: (AccessibilityNodeInfo) -> Boolean) = find(root()) { visible(it) && predicate(it) }
    private fun findText(label: String) = findNode { text(it) == label }
    private fun clickable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var current = node
        while (current != null && current.refresh()) {
            if (current.isClickable) return current.takeIf { it.isEnabled && visible(it) }
            current = current.parent
        }
        return null
    }
    private fun click(label: String) {
        await("clickable_control_enabled") { clickable(findText(label)) != null }
        assertTrue("actual_ui_click", requireNotNull(clickable(findText(label))).performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }
    private fun awaitText(label: String) { await("expected_text_visible") { findText(label) != null } }
    private fun texts(): List<String> {
        val result = mutableListOf<String>()
        fun visit(node: AccessibilityNodeInfo?) {
            if (node == null || !node.refresh()) return
            if (visible(node)) text(node)?.let(result::add)
            for (index in 0 until node.childCount) visit(node.getChild(index))
        }
        visit(root())
        return result
    }
    private fun scrollTo(label: String, forward: Boolean = true) {
        await("required_ui_label_reachable") {
            if (findText(label) != null) return@await true
            scrollStep(forward)
            false
        }
    }
    private fun scrollStep(forward: Boolean): Boolean {
        val list = findNode { it.isScrollable && bounds(it).height() > 180 } ?: return false
        // Small real swipes keep the banner's title and control in the same viewport. A whole
        // accessibility page can jump past a short item, which is not evidence about its target.
        val rect = bounds(list)
        val distance = minOf(150, rect.height() / 3) * if (forward) -1 else 1
        val started = SystemClock.uptimeMillis()
        for (step in 0..8) {
            val action = when (step) { 0 -> MotionEvent.ACTION_DOWN; 8 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
            val event = MotionEvent.obtain(started, SystemClock.uptimeMillis(), action,
                rect.centerX().toFloat(), rect.centerY() + distance * step / 8f, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            try { check(instrumentation.uiAutomation.injectInputEvent(event, true)) }
            finally { event.recycle() }
            SystemClock.sleep(25)
        }
        return true
    }
    private fun await(category: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(100)
        }
        fail(category) // No user text, file paths, settings or provider payloads in failure output.
    }
    private fun captureTree(stage: String) {
        val nodes = org.json.JSONArray()
        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || !node.refresh()) return
            nodes.put(JSONObject().put("depth", depth).put("text", text(node))
                .put("bounds", bounds(node).toShortString()).put("visible", node.isVisibleToUser)
                .put("selected", node.isSelected).put("checkable", node.isCheckable)
                .put("checked", node.isChecked).put("enabled", node.isEnabled)
                .put("clickable", node.isClickable).put("scrollable", node.isScrollable))
            for (index in 0 until node.childCount) visit(node.getChild(index), depth + 1)
        }
        visit(root(), 0)
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "next-action-ui-evidence").apply { mkdirs() }
        File(directory, "$stage-tree.json").writeText(nodes.toString(2))
    }
    private fun capture(f: Fixture, stage: String) {
        f.noRequests()
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "next-action-ui-evidence").apply { mkdirs() }
        val file = File(directory, "$stage.png")
        val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        try { file.outputStream().use { assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) } }
        finally { bitmap.recycle() }
        instrumentation.sendStatus(0, Bundle().apply {
            putString("nextActionUiEvidence", JSONObject().put("stage", stage).put("applicationRequests", f.canary.requests.get() - 1).toString())
        })
    }
}
