package com.aceinandroid.inkflow

import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aceinandroid.inkflow.ai.NativeAiAttemptJournal
import com.aceinandroid.inkflow.ai.NativeAiStore
import com.aceinandroid.inkflow.ai.NativeReaderPreferenceState
import com.aceinandroid.inkflow.ai.NativeReadingActions
import com.aceinandroid.inkflow.ai.ReadingSql
import com.aceinandroid.inkflow.core.AiProviderConfig
import com.aceinandroid.inkflow.core.AiQuickAction
import com.aceinandroid.inkflow.core.AiReadingPrompts
import com.aceinandroid.inkflow.core.ReaderEngineMode
import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import com.aceinandroid.inkflow.core.ai.ReaderPreferenceVocabulary
import com.aceinandroid.inkflow.core.ai.ReaderProfileCodec
import com.aceinandroid.inkflow.core.ai.ReaderProfileStatus
import com.aceinandroid.inkflow.core.ai.ReadingOutputStructure
import com.aceinandroid.inkflow.ui.ai.AiReadingSheet
import com.aceinandroid.inkflow.ui.reader.ReaderPageTurnAnimation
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

/**
 * M6 UI regression with disposable books, isolated preferences and a successful loopback provider.
 * Send/config/Beta cases mount ReaderScreen and read its actual resumed UUID; no test-created
 * AcceptedAiRequest, observer invocation, profile insert or provider credential is involved.
 * Promotion disposes/reenters the actual ReaderScreen through fixture-host navigation; it does
 * not exercise the full bookshelf navigation path.
 * Only prefill is a component test: a real AiReadingSheet plus NativeReadingSessions.Session,
 * not an end-to-end selection/lookup -> ReaderScreen quick-action test.
 *
 * Parent must build/install serially with other workers, then run:
 * adb shell am instrument -w -r -e exercisePreferenceObservationUi true \
 *   -e class com.aceinandroid.inkflow.NativeReaderPreferenceObservationUiTest \
 *   com.aceinandroid.inkflow.test/com.aceinandroid.inkflow.NativeReaderStabilityRunner
 * Default runner safely skips this suite before touching storage/activity/model configuration.
 */
@RunWith(AndroidJUnit4::class)
class NativeReaderPreferenceObservationUiTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun bulletsAreObservedOnlyAfterExplicitSendFromTheRealReader() =
        acceptedSend(ReadingOutputStructure.BULLETS, beta = true)

    @Test fun proseIsObservedOnlyAfterExplicitSendFromTheRealReader() =
        acceptedSend(ReadingOutputStructure.PROSE, beta = true)

    @Test fun betaOffStillSendsOneOffBulletsWithoutCollecting() =
        acceptedSend(ReadingOutputStructure.BULLETS, beta = false)

    @Test fun betaOffStillSendsOneOffProseWithoutCollecting() =
        acceptedSend(ReadingOutputStructure.PROSE, beta = false)

    private fun acceptedSend(choice: ReadingOutputStructure, beta: Boolean) = fixture(beta = beta) { f ->
        val readerId = f.readerId()
        assertEquals(readerId, UUID.fromString(readerId).toString())
        f.passive()
        f.openSheet()
        f.exerciseChoices(choice)
        setDraft(PROMPT)
        f.passive()
        f.closeAndReopenSheet()
        assertEquals("draft_survives_ordinary_close_open", PROMPT, draft())
        assertTrue("one_off_choice_survives_ordinary_close_open", selected(f.choiceLabel(choice)))
        assertEquals("same_real_reading_session", readerId, f.readerId())
        f.passive()

        click(f.label(R.string.ai_send))
        await("actual_loopback_answer_and_terminal_registered_attempt") {
            findLabel(ANSWER) != null && f.attempts().singleOrNull()?.optString("status") == "SUCCEEDED"
        }
        assertEquals("one_application_transport_request", 1, f.canary.requests.get() - 1)
        assertEquals("loopback_has_no_protocol_errors", 0, f.canary.errors.get())
        val attempt = f.attempts().single()
        assertEquals("reading.chat", attempt.getString("workload"))
        assertEquals("primary", attempt.getString("providerId"))
        assertEquals(f.book.id, attempt.getLong("bookId"))
        assertEquals("one_transport_attempt", 1, attempt.getInt("ordinal"))
        assertEquals("unconfirmed_one_off_is_not_an_adopted_profile_key", 0,
            attempt.getJSONArray("adoptedPreferenceKeys").length())
        val body = f.canary.bodies.single()
        val messages = body.getJSONArray("messages")
        assertEquals(PROMPT, messages.getJSONObject(messages.length() - 1).getString("content"))
        val instruction = requireNotNull(ReaderPreferenceVocabulary.instruction(KEY,
            requireNotNull(ReaderPreferenceVocabulary.value(KEY, choice.choice))))
        assertTrue("real_context_assembler_applied_typed_one_off", messages.getJSONObject(0)
            .getString("content").contains("For this response only: $instruction"))
        assertFalse("successful_send_consumes_bullets", selected(f.choiceLabel(ReadingOutputStructure.BULLETS)))
        assertFalse("successful_send_consumes_prose", selected(f.choiceLabel(ReadingOutputStructure.PROSE)))
        assertTrue("successful_send_clears_draft", draft().isBlank())

        if (beta) {
            val row = f.rows("tb_reader_profile_items").single()
            assertEquals(KEY, row.getString("profile_key"))
            val state = requireNotNull(NativeReaderPreferenceState.parse(KEY, row.getString("value_json")))
            val candidate = requireNotNull(state.candidate)
            assertEquals(ReaderProfileStatus.CANDIDATE, candidate.status)
            assertEquals(listOf(readerId), candidate.evidenceSessionIds)
            assertEquals(ReaderPreferenceVocabulary.value(KEY, choice.choice), ReaderProfileCodec.encode(candidate)["value"])
            assertFalse("one_reading_session_cannot_suggest", candidate.canSuggest)
            assertEquals("observation_does_not_create_a_portable_revision", 0L, state.observedCounter)
            assertNull("observation_is_not_a_confirmed_register", state.register)
            assertNull("one_witness_is_not_presented_as_adopted", f.preferences.presentation(KEY).choice)
            assertTrue(f.preferences.contextProjection().adoptedKeys.isEmpty())
            assertNull("local_candidate_is_not_portable", NativeReaderPreferenceState.portable(state))
            assertEquals("profile.observe", f.preferences.history().single().kind)
            val action = f.rows("tb_agent_actions").single()
            assertEquals("profile", action.getString("action_type"))
            val observation = JSONObject(action.getString("after_snapshot"))
                .getJSONObject("profileAction").getJSONObject("observation")
            assertEquals("accepted_request_matches_registered_transport", attempt.getString("requestId"),
                observation.getString("requestId"))
            assertEquals(f.book.id, observation.getLong("bookId"))
            assertEquals("witness_is_the_readers_real_uuid", readerId, observation.getString("readingSessionId"))
            assertEquals(choice.choice, observation.getString("outputStructure"))
        } else {
            assertEquals("beta_off_never_writes_profile_or_journal", f.profileBefore, f.profileBytes())
            assertTrue(f.preferences.history().isEmpty())
        }
        val after = f.profileBytes()
        f.closeAndReopenSheet()
        assertEquals("opening_and_closing_after_send_cannot_add_observations", after, f.profileBytes())
        f.quiet(expectedRequests = 1)
        assertEquals(after, f.profileBytes())
    }

    @Test fun unconfiguredSendKeepsDraftAndChoiceWithoutTransportOrObservation() =
        fixture(configured = false) { f ->
            val readerId = f.readerId()
            f.openSheet()
            setDraft(PROMPT)
            for (choice in ReadingOutputStructure.entries) {
                click(f.choiceLabel(choice))
                await("selected_one_off_before_unconfigured_send") { selected(f.choiceLabel(choice)) }
                f.passive()
                click(f.label(R.string.ai_send))
                await("missing_config_opens_real_provider_settings") { findLabel(f.label(R.string.ai_settings)) != null }
                f.passive()
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                await("settings_dismissed_to_original_composer") { findLabel(f.label(R.string.reader_output_once)) != null }
                assertEquals("unconfigured_send_preserves_draft", PROMPT, draft())
                assertTrue("unconfigured_send_preserves_choice", selected(f.choiceLabel(choice)))
                assertEquals(readerId, f.readerId())
                f.passive()
            }
            f.closeAndReopenSheet()
            assertEquals(PROMPT, draft())
            f.passive()
        }

    @Test fun quickActionPrefillAndOrdinaryDismissNeverInvokeModelOrCollectAtComponentBoundary() =
        fixture(prefill = true) { f ->
            val expected = AiReadingPrompts.quickActionPrompt(AiQuickAction.EXPLAIN_SELECTION, f.snapshot, false)
            await("real_sheet_quick_action_prefills_without_sending") { draft() == expected }
            f.passive()
            f.exerciseChoices(ReadingOutputStructure.BULLETS)
            assertEquals(expected, draft())
            click(f.label(R.string.close))
            await("component_dismiss_callback") { !f.componentVisible.value }
            f.passive()
            instrumentation.runOnMainSync { f.componentVisible.value = true }
            await("component_reopens_with_unchanged_prefill") { draft() == expected }
            f.passive()
        }

    @Test fun threeRealReaderSessionsRequireSettingsApprovalBeforeFourthChatAdoptsBullets() = fixture { f ->
        val readerIds = linkedSetOf<String>()
        val observedRequests = linkedMapOf<String, String>()
        val instruction = requireNotNull(ReaderPreferenceVocabulary.instruction(KEY,
            requireNotNull(ReaderPreferenceVocabulary.value(KEY, ReadingOutputStructure.BULLETS.choice))))
        f.cumulativeCheckpoint(emptySet(), expectedActions = 0, expectedProfile = f.profileBefore)

        repeat(3) { index ->
            val readerId = f.readerId()
            assertEquals("actual_reader_uuid", readerId, UUID.fromString(readerId).toString())
            assertTrue("each_disposed_reader_opening_has_a_distinct_uuid", readerIds.add(readerId))
            val beforeOpening = f.profileBytes()
            f.openSheet()
            f.cumulativeCheckpoint(observedRequests.keys, index, beforeOpening)
            clickFresh(f.choiceLabel(ReadingOutputStructure.BULLETS))
            await("explicit_bullets_selected_for_this_reader") {
                selected(f.choiceLabel(ReadingOutputStructure.BULLETS))
            }
            setDraft(PROMPT)
            val (requestId, body) = f.completedSend(index + 1, adoptedKeys = emptyList())
            assertNull("send_has_a_new_request_id", observedRequests.put(requestId, readerId))
            assertTrue("each_observation_was_an_explicit_one_off", body.getJSONArray("messages")
                .getJSONObject(0).getString("content").contains("For this response only: $instruction"))
            f.assertCandidateWitnesses(observedRequests)
            f.cumulativeCheckpoint(observedRequests.keys, index + 1, f.profileBytes())
            if (index < 2) f.closeReaderAndReopen()
        }

        val thirdReaderId = f.readerId()
        val candidateSnapshot = f.profileBytes()
        // Enter settings via the actual sheet Settings icon; dialog app preferences were seeded
        // by the existing fixture, including its bootstrap application-context scope.
        clickFresh(f.label(R.string.ai_settings))
        scrollToFresh(f.label(R.string.reader_preferences_structure), actionable = true)
        clickFresh(f.label(R.string.reader_preferences_structure))
        scrollToFresh(f.label(R.string.reader_preferences_unconfirmed))
        scrollToFresh(f.choiceLabel(ReadingOutputStructure.BULLETS), actionable = true)
        f.cumulativeCheckpoint(observedRequests.keys, expectedActions = 3, expectedProfile = candidateSnapshot)
        clickFresh(f.choiceLabel(ReadingOutputStructure.BULLETS))
        await("real_preference_confirmation_dialog") {
            findLabel(f.label(R.string.reader_preferences_confirm_title)) != null &&
                findLabel(f.context.getString(R.string.reader_preferences_confirm_body,
                    f.choiceLabel(ReadingOutputStructure.BULLETS))) != null &&
                clickable(findLabel(f.label(R.string.reader_preferences_confirm))) != null
        }
        f.assertCandidateWitnesses(observedRequests)
        f.cumulativeCheckpoint(observedRequests.keys, expectedActions = 3, expectedProfile = candidateSnapshot)
        clickFresh(f.label(R.string.reader_preferences_confirm))
        await("settings_confirmation_committed_without_a_request_or_observation") {
            f.preferences.presentation(KEY).status == ReaderProfileStatus.CONFIRMED &&
                f.preferences.contextProjection().adoptedKeys == listOf(KEY) &&
                f.rows("tb_agent_actions").size == 4 &&
                findLabel(f.label(R.string.reader_preferences_confirm_title)) == null
        }
        scrollToFresh(f.context.getString(R.string.reader_preferences_confirmed,
            f.choiceLabel(ReadingOutputStructure.BULLETS)), forward = false)
        f.assertConfirmedBullets(instruction)
        f.assertObservationRequests(observedRequests)
        assertEquals("exactly_three_observations_and_one_confirmation",
            mapOf("profile.observe" to 3, "profile.confirm" to 1),
            f.preferences.history().groupingBy { it.kind }.eachCount())
        assertEquals("exact_four_action_rows", 4, f.rows("tb_agent_actions").size)
        val confirmedSnapshot = f.profileBytes()
        f.cumulativeCheckpoint(observedRequests.keys, expectedActions = 4, expectedProfile = confirmedSnapshot)

        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        await("settings_dismissed_to_same_reader_composer") {
            findLabel(f.label(R.string.reader_output_once)) != null &&
                findLabel(f.label(R.string.ai_send)) != null
        }
        assertEquals("settings_did_not_replace_the_third_reader", thirdReaderId, f.readerId())
        f.closeReaderAndReopen()
        val fourthReaderId = f.readerId()
        assertEquals("fourth_actual_uuid", fourthReaderId, UUID.fromString(fourthReaderId).toString())
        assertTrue("fourth_reader_is_a_new_real_lifetime", readerIds.add(fourthReaderId))
        assertEquals(4, readerIds.size)
        f.openSheet()
        f.cumulativeCheckpoint(observedRequests.keys, expectedActions = 4, expectedProfile = confirmedSnapshot)
        assertFalse("fourth_send_has_no_one_off_bullets", selected(f.choiceLabel(ReadingOutputStructure.BULLETS)))
        assertFalse("fourth_send_has_no_one_off_prose", selected(f.choiceLabel(ReadingOutputStructure.PROSE)))
        setDraft(PROMPT)
        val (fourthRequestId, fourthBody) = f.completedSend(4, adoptedKeys = listOf(KEY))
        assertFalse("fourth_request_id_is_new", fourthRequestId in observedRequests)
        val systemPrompt = fourthBody.getJSONArray("messages").getJSONObject(0).getString("content")
        assertTrue("confirmed_typed_bullets_instruction_reaches_loopback", systemPrompt.contains(instruction))
        assertFalse("fourth_prompt_is_not_a_one_off_override", systemPrompt.contains("For this response only:"))
        f.assertConfirmedBullets(instruction)
        f.assertObservationRequests(observedRequests)
        val allRequests = observedRequests.keys + fourthRequestId
        f.cumulativeCheckpoint(allRequests, expectedActions = 4, expectedProfile = confirmedSnapshot)
        f.closeReaderToHost()
        f.cumulativeCheckpoint(allRequests, expectedActions = 4, expectedProfile = confirmedSnapshot)
    }

    private inner class Fixture(val context: ReaderStabilityContext, val store: BookStore,
                                val canary: Loopback, beta: Boolean, configured: Boolean) {
        // Dialog descendants may use the Activity's application context. Both scopes are owned by
        // the isolation runner; seed both with synthetic data and observe both attempt journals.
        private val scopes = listOf(context, ReaderStabilityMount.bootstrap)
        private val aiStores = scopes.map(::NativeAiStore)
        private val workspaces = scopes.map { it.getSharedPreferences("native_ai_workspace", 0) }
        private val usageBefore: List<List<String>>
        val preferences = NativeReadingActions(store).readerPreferences
        val book = store.import(Uri.fromFile(createEpub(context)))
        val snapshot = ReadingContextSnapshot(book.title, book.author, "M6 chapter",
            selectedText = "A reader pauses beside the quiet library window.",
            precedingContext = "A reader pauses beside the quiet library window.",
            chapterIndex = 0, readOffset = 120, readingProgress = .1, progressPercent = 10)
        val componentVisible = mutableStateOf(true)
        val readerVisible = mutableStateOf(true)
        val profileBefore: String
        init {
            assertTrue("owned_database", File(store.writableDatabase.path).canonicalPath
                .startsWith(context.root.canonicalPath + File.separator))
            assertTrue("owned_book", book.file.canonicalPath.startsWith(context.root.canonicalPath + File.separator))
            aiStores.forEach { ai ->
                if (configured) ai.saveConfig(AiProviderConfig(baseUrl = canary.origin,
                    apiKey = "m6-disposable-loopback-key", model = "m6-disposable-model"))
                assertEquals(configured, ai.loadConfig().isConfigured)
                ai.setReadingPreferencesEnabled(beta)
            }
            usageBefore = aiStores.map { it.usageSummary() }
            ReaderControlsStore(context).apply {
                setReaderEngineMode(ReaderEngineMode.NATIVE_PAGED)
                setPageTurnAnimation(ReaderPageTurnAnimation.NONE)
            }
            profileBefore = profileBytes()
            assertTrue(rows("tb_reader_profile_items").isEmpty())
            assertTrue(rows("tb_agent_actions").isEmpty())
        }
        fun label(id: Int) = context.getString(id)
        fun choiceLabel(choice: ReadingOutputStructure) = label(if (choice == ReadingOutputStructure.BULLETS)
            R.string.reader_preferences_bullets else R.string.reader_preferences_prose)
        fun rows(table: String) = ReadingSql.rows(store.writableDatabase, table, "1 = 1", emptyArray())
        fun profileBytes() = ReadingSql.canonical(JSONObject().apply {
            listOf("tb_reader_profile_items", "tb_agent_actions", "tb_reading_sync_tombstones").forEach {
                put(it, ReadingSql.array(rows(it)))
            }
        })
        fun attempts(): List<JSONObject> = workspaces.flatMap { prefs ->
            val text = prefs.getString(NativeAiAttemptJournal.KEY, null) ?: return@flatMap emptyList()
            val rows = JSONObject(text).getJSONArray("attempts")
            (0 until rows.length()).map { rows.getJSONObject(it) }
        }
        fun readerId(): String {
            await("real_resumed_reading_session") { NativeReadingSessions.activeFor(book.id) != null }
            return requireNotNull(NativeReadingSessions.activeFor(book.id)).id
        }
        fun openSheet() {
            click(label(R.string.inkflow_quick_ai))
            await("real_reader_ai_sheet") { findLabel(label(R.string.reader_output_once)) != null }
        }
        fun closeAndReopenSheet() {
            click(label(R.string.close))
            await("returned_to_real_reader") { findLabel(label(R.string.inkflow_quick_ai)) != null }
            openSheet()
        }
        fun exerciseChoices(choice: ReadingOutputStructure) {
            for (option in ReadingOutputStructure.entries) {
                click(choiceLabel(option))
                await("chip_selected") { selected(choiceLabel(option)) }
                passive()
                click(choiceLabel(option))
                await("chip_can_be_cleared") { !selected(choiceLabel(option)) }
                passive()
            }
            click(choiceLabel(choice))
            await("chosen_one_off_selected") { selected(choiceLabel(choice)) }
            passive()
        }
        fun quiet(expectedRequests: Int) {
            instrumentation.waitForIdleSync()
            val until = SystemClock.uptimeMillis() + 600
            do {
                assertEquals("application_transport_count", expectedRequests, canary.requests.get() - 1)
                assertEquals("loopback_protocol_errors", 0, canary.errors.get())
                SystemClock.sleep(50)
            } while (SystemClock.uptimeMillis() < until)
        }
        /** Counts across both journals without assuming their flattened order is chronological. */
        fun cumulativeCheckpoint(requestIds: Set<String>, expectedActions: Int, expectedProfile: String) {
            quiet(expectedRequests = requestIds.size)
            val actual = attempts()
            assertEquals("cumulative_attempt_count", requestIds.size, actual.size)
            assertEquals("cumulative_exact_request_ids", requestIds, actual.map { it.getString("requestId") }.toSet())
            assertTrue("all_cumulative_attempts_succeeded_once", actual.all {
                it.getString("status") == "SUCCEEDED" && it.getInt("ordinal") == 1
            })
            assertEquals("cumulative_loopback_body_count", requestIds.size, canary.bodies.size)
            assertEquals("cumulative_persisted_answers", requestIds.size, persistedAnswerIds().size)
            assertEquals("cumulative_action_count", expectedActions, rows("tb_agent_actions").size)
            assertEquals("passive_navigation_preserves_profile_and_action_snapshots", expectedProfile, profileBytes())
            assertTrue("explicit_chat_never_schedules_a_task", rows("tb_reading_tasks").isEmpty())
        }

        private fun persistedAnswerIds(): Set<String> = rows("tb_ai_sessions").flatMap { session ->
            assertEquals("persisted_chat_belongs_to_fixture_book", book.id, session.getLong("bookId"))
            val messages = org.json.JSONArray(session.getString("messages"))
            (0 until messages.length()).map { messages.getJSONObject(it) }.filter {
                it.getString("role") == "assistant" && it.getString("content") == ANSWER && !it.optBoolean("isError")
            }.map { it.getString("id") }
        }.toSet()

        /** SUCCEEDED precedes the sheet finally block: also wait for its saved answer and idle composer. */
        fun completedSend(expectedRequests: Int, adoptedKeys: List<String>): Pair<String, JSONObject> {
            val beforeRequests = attempts().map { it.getString("requestId") }.toSet()
            val beforeAnswers = persistedAnswerIds()
            val beforeBodies = canary.bodies.size
            assertEquals(expectedRequests - 1, beforeRequests.size)
            assertEquals(expectedRequests - 1, beforeAnswers.size)
            assertEquals(expectedRequests - 1, beforeBodies)
            clickFresh(label(R.string.ai_send))
            await("new_request_succeeded_answer_persisted_send_restored_and_stop_gone") {
                val actual = attempts()
                val added = actual.filter { it.getString("requestId") !in beforeRequests }
                val answers = persistedAnswerIds()
                actual.size == expectedRequests && added.size == 1 &&
                    added.single().getString("status") == "SUCCEEDED" &&
                    answers.containsAll(beforeAnswers) && answers.size == expectedRequests &&
                    (answers - beforeAnswers).size == 1 && canary.bodies.size == expectedRequests &&
                    canary.requests.get() - 1 == expectedRequests &&
                    findLabel(ANSWER) != null && findLabel(label(R.string.ai_send)) != null &&
                    findLabel(label(R.string.ai_stop)) == null && draft().isBlank()
            }
            val attempt = attempts().filter { it.getString("requestId") !in beforeRequests }.single()
            assertEquals("registered_chat_workload", "reading.chat", attempt.getString("workload"))
            assertEquals("registered_primary_provider", "primary", attempt.getString("providerId"))
            assertEquals("registered_fixture_book", book.id, attempt.getLong("bookId"))
            assertEquals("single_real_transport_attempt", 1, attempt.getInt("ordinal"))
            val keys = attempt.getJSONArray("adoptedPreferenceKeys")
            assertEquals("exact_adopted_preference_keys", adoptedKeys,
                (0 until keys.length()).map { keys.getString(it) })
            assertEquals("loopback_protocol_errors", 0, canary.errors.get())
            assertFalse("completed_send_consumes_bullets", selected(choiceLabel(ReadingOutputStructure.BULLETS)))
            assertFalse("completed_send_consumes_prose", selected(choiceLabel(ReadingOutputStructure.PROSE)))
            val body = canary.bodies.drop(beforeBodies).single()
            val messages = body.getJSONArray("messages")
            assertEquals(PROMPT, messages.getJSONObject(messages.length() - 1).getString("content"))
            return attempt.getString("requestId") to body
        }

        fun assertCandidateWitnesses(requestReaders: Map<String, String>) {
            val row = rows("tb_reader_profile_items").single()
            assertEquals(KEY, row.getString("profile_key"))
            val state = requireNotNull(NativeReaderPreferenceState.parse(KEY, row.getString("value_json")))
            val candidate = requireNotNull(state.candidate)
            assertEquals(ReaderProfileStatus.CANDIDATE, candidate.status)
            assertEquals("exact_real_reader_witnesses", requestReaders.values.sorted(), candidate.evidenceSessionIds)
            assertEquals("exact_witness_count", requestReaders.size, row.getInt("evidence_count"))
            assertEquals(ReaderPreferenceVocabulary.value(KEY, ReadingOutputStructure.BULLETS.choice),
                ReaderProfileCodec.encode(candidate)["value"])
            assertEquals("only_three_real_witnesses_can_surface", requestReaders.size == 3, candidate.canSuggest)
            assertEquals("observation_never_creates_a_portable_revision", 0L, state.observedCounter)
            assertNull("even_three_witnesses_cannot_confirm_a_register", state.register)
            assertNull("candidate_is_not_portable", NativeReaderPreferenceState.portable(state))
            assertTrue("candidate_never_enters_context", preferences.contextProjection().adoptedKeys.isEmpty())
            if (requestReaders.size < 3) assertNull("early_candidate_hidden", preferences.presentation(KEY).choice)
            else {
                assertEquals(ReadingOutputStructure.BULLETS.choice, preferences.presentation(KEY).choice)
                assertEquals(ReaderProfileStatus.CANDIDATE, preferences.presentation(KEY).status)
            }
            assertEquals(mapOf("profile.observe" to requestReaders.size),
                preferences.history().groupingBy { it.kind }.eachCount())
            assertObservationRequests(requestReaders)
        }

        /** The acceptance admission snapshot and transport audit must name the same actual request. */
        fun assertObservationRequests(requestReaders: Map<String, String>) {
            val observations = rows("tb_agent_actions").map { action ->
                assertEquals("profile", action.getString("action_type"))
                assertEquals(KEY, action.getString("target_id"))
                assertTrue("profile_actions_are_global", action.isNull("book_id"))
                JSONObject(action.getString("after_snapshot")).getJSONObject("profileAction")
            }.filter { it.getString("kind") == "observe" }.map { it.getJSONObject("observation") }
            assertEquals("exact_admission_observation_count", requestReaders.size, observations.size)
            assertEquals("admission_request_ids_match_sends", requestReaders.keys,
                observations.map { it.getString("requestId") }.toSet())
            observations.forEach { observation ->
                val requestId = observation.getString("requestId")
                val attempt = attempts().single { it.getString("requestId") == requestId }
                assertEquals("admission_matches_transport_book", attempt.getLong("bookId"), observation.getLong("bookId"))
                assertEquals(book.id, observation.getLong("bookId"))
                assertEquals("admission_witness_is_the_observed_real_reader", requestReaders.getValue(requestId),
                    observation.getString("readingSessionId"))
                assertEquals(ReadingOutputStructure.BULLETS.choice, observation.getString("outputStructure"))
                assertEquals("observing_requests_cannot_adopt_unconfirmed_preferences", 0,
                    attempt.getJSONArray("adoptedPreferenceKeys").length())
            }
        }

        fun assertConfirmedBullets(instruction: String) {
            val row = rows("tb_reader_profile_items").single()
            assertEquals(KEY, row.getString("profile_key"))
            val state = requireNotNull(NativeReaderPreferenceState.parse(KEY, row.getString("value_json")))
            assertNull("confirmation_replaces_local_candidate", state.candidate)
            val decision = requireNotNull(requireNotNull(state.register).effective)
            assertEquals(ReaderProfileStatus.CONFIRMED, decision.status)
            assertEquals(ReadingOutputStructure.BULLETS.choice, ReaderPreferenceVocabulary.choice(KEY, decision.value))
            assertEquals(ReaderProfileStatus.CONFIRMED, preferences.presentation(KEY).status)
            assertEquals(ReadingOutputStructure.BULLETS.choice, preferences.presentation(KEY).choice)
            val projection = preferences.contextProjection()
            assertEquals("confirmed_projection_has_only_structure", listOf(KEY), projection.adoptedKeys)
            assertEquals("confirmed_projection_is_the_typed_instruction", listOf(instruction), projection.instructions)
        }

        fun closeReaderToHost() {
            // Caller has waited for completedSend before any sheet/reader disposal.
            clickFresh(label(R.string.close))
            await("sheet_closed_before_reader_exit") { findLabel(label(R.string.inkflow_quick_ai)) != null }
            clickFresh(label(R.string.back))
            await("reader_disposed_before_host_reopen_is_available") {
                !readerVisible.value && findLabel(REOPEN_READER) != null &&
                    findLabel(label(R.string.inkflow_quick_ai)) == null && NativeReadingSessions.activeFor(book.id) == null
            }
            instrumentation.waitForIdleSync()
        }

        fun closeReaderAndReopen() {
            val before = profileBytes()
            val requestIds = attempts().map { it.getString("requestId") }.toSet()
            val actionCount = rows("tb_agent_actions").size
            closeReaderToHost()
            clickFresh(REOPEN_READER)
            await("same_book_reentered_in_fresh_reader_composition") {
                readerVisible.value && findLabel(label(R.string.inkflow_quick_ai)) != null &&
                    NativeReadingSessions.activeFor(book.id) != null
            }
            cumulativeCheckpoint(requestIds, actionCount, before)
        }

        fun passive() {
            quiet(expectedRequests = 0)
            assertEquals("selection_draft_open_close_never_write_profile_or_actions", profileBefore, profileBytes())
            assertTrue("no_implicit_registered_gateway_attempt", attempts().isEmpty())
            assertEquals("no_implicit_usage", usageBefore, aiStores.map { it.usageSummary() })
            assertTrue("no_implicit_chat_session", rows("tb_ai_sessions").isEmpty())
            assertTrue("no_implicit_task", rows("tb_reading_tasks").isEmpty())
        }
    }

    private fun fixture(beta: Boolean = true, configured: Boolean = true, prefill: Boolean = false,
                        test: (Fixture) -> Unit) {
        assumeTrue("explicit_opt_in_required", InstrumentationRegistry.getArguments()
            .getString("exercisePreferenceObservationUi") == "true")
        check(instrumentation is NativeReaderStabilityRunner) { "NativeReaderStabilityRunner_required" }
        val bootstrap = ReaderStabilityMount.bootstrap
        check(ReaderStabilityMount.mount == null) { "another_activity_fixture_is_active" }
        val context = ReaderStabilityContext(bootstrap.baseContext.createConfigurationContext(
            Configuration(bootstrap.baseContext.resources.configuration).apply { setLocale(Locale.ENGLISH) }),
            File(bootstrap.cacheDir, "preference-observation-ui-${UUID.randomUUID()}"))
        val canary = Loopback()
        val store = BookStore(context)
        var componentSession: NativeReadingSessions.Session? = null
        try {
            canary.calibrate()
            val f = Fixture(context, store, canary, beta, configured)
            if (prefill) componentSession = NativeReadingSessions.open(f.book.id, NativeReadingSessions.newId())
                .also { it.resume() }
            ReaderStabilityMount.mount = { activity ->
                activity.setContent {
                    CompositionLocalProvider(LocalContext provides context, LocalActivity provides activity,
                        LocalActivityResultRegistryOwner provides activity,
                        LocalConfiguration provides context.resources.configuration, LocalResources provides context.resources) {
                        InkflowTheme {
                            Surface(Modifier.fillMaxSize()) {
                                if (prefill) AiReadingSheet(bookId = f.book.id, snapshot = f.snapshot,
                                    initialQuickAction = AiQuickAction.EXPLAIN_SELECTION,
                                    onSaveToNotes = { _, _, _, _ -> error("unexpected_note_write") },
                                    onDismiss = { f.componentVisible.value = false }, book = f.book, store = store,
                                    docked = true, visible = f.componentVisible.value,
                                    readingSessionId = requireNotNull(componentSession).id)
                                else if (f.readerVisible.value) ReaderScreen(f.book, store,
                                    remember { SnackbarHostState() }, 120, { f.readerVisible.value = false })
                                else Button(onClick = { f.readerVisible.value = true }) { Text(REOPEN_READER) }
                            }
                        }
                    }
                }
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                instrumentation.waitForIdleSync()
                if (!prefill) {
                    await("reader_ready") { findLabel(f.label(R.string.inkflow_quick_ai)) != null }
                    f.readerId()
                }
                test(f)
            }
        } finally {
            ReaderStabilityMount.mount = null
            componentSession?.close()
            try { canary.close() } finally {
                try { store.close() } finally {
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
    }

    /** Reads complete bounded HTTP requests and returns an actual successful SSE stream. */
    private class Loopback : Closeable {
        private val running = AtomicBoolean(true)
        private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
        val origin = "http://127.0.0.1:${server.localPort}/v1"
        val requests = AtomicInteger()
        val errors = AtomicInteger()
        val bodies = CopyOnWriteArrayList<JSONObject>()
        private val worker = thread(name = "m6-observation-loopback", isDaemon = true) {
            while (running.get()) {
                try {
                    val accepted = try { server.accept() } catch (_: SocketTimeoutException) { continue }
                    accepted.use { socket ->
                        requests.incrementAndGet()
                        socket.soTimeout = 3_000
                        val input = socket.getInputStream()
                        val header = StringBuilder()
                        while (!header.endsWith("\r\n\r\n")) {
                            check(header.length < 16_384)
                            val byte = input.read()
                            check(byte >= 0)
                            header.append(byte.toChar())
                        }
                        val lines = header.toString().split("\r\n")
                        val calibration = lines.first() == "GET /calibration HTTP/1.1"
                        val response: ByteArray
                        if (calibration) response = "OK".toByteArray(Charsets.UTF_8)
                        else {
                            check(lines.first() == "POST /v1/chat/completions HTTP/1.1")
                            val length = lines.first { it.startsWith("Content-Length:", ignoreCase = true) }
                                .substringAfter(':').trim().toInt()
                            check(length in 1..524_288)
                            val body = ByteArray(length)
                            var offset = 0
                            while (offset < length) {
                                val count = input.read(body, offset, length - offset)
                                check(count > 0)
                                offset += count
                            }
                            bodies += JSONObject(String(body, Charsets.UTF_8))
                            val delta = JSONObject().put("choices", org.json.JSONArray().put(JSONObject()
                                .put("delta", JSONObject().put("content", ANSWER))))
                                .put("usage", JSONObject().put("prompt_tokens", 4).put("completion_tokens", 3))
                            response = "data: $delta\n\ndata: [DONE]\n\n".toByteArray(Charsets.UTF_8)
                        }
                        val type = if (calibration) "text/plain" else "text/event-stream"
                        socket.getOutputStream().apply {
                            write(("HTTP/1.1 200 OK\r\nContent-Type: $type\r\nContent-Length: ${response.size}" +
                                "\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                            write(response)
                            flush()
                        }
                    }
                } catch (_: Exception) { if (running.get()) errors.incrementAndGet() }
            }
        }
        fun calibrate() {
            Socket(InetAddress.getByName("127.0.0.1"), server.localPort).use { socket ->
                socket.soTimeout = 3_000
                socket.getOutputStream().write(("GET /calibration HTTP/1.1\r\nHost: 127.0.0.1" +
                    "\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                check(socket.getInputStream().readBytes().toString(Charsets.UTF_8).endsWith("OK"))
            }
            check(requests.get() == 1 && errors.get() == 0 && bodies.isEmpty())
        }
        override fun close() {
            running.set(false)
            server.close()
            worker.join(4_000)
            check(!worker.isAlive)
        }
    }

    private fun createEpub(context: ReaderStabilityContext) = File(context.root, "M6 disposable.epub").apply {
        ZipOutputStream(outputStream()).use { zip ->
            fun entry(path: String, value: String) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(value.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            val mime = "application/epub+zip".toByteArray(Charsets.US_ASCII)
            zip.putNextEntry(ZipEntry("mimetype").apply {
                method = ZipEntry.STORED; size = mime.size.toLong(); compressedSize = mime.size.toLong()
                crc = CRC32().apply { update(mime) }.value
            })
            zip.write(mime)
            zip.closeEntry()
            entry("META-INF/container.xml", """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OPS/book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
            entry("OPS/book.opf", """<package version="2.0" unique-identifier="id" xmlns="http://www.idpf.org/2007/opf"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">m6-disposable</dc:identifier><dc:title>M6 disposable reader</dc:title><dc:creator>Local fixture</dc:creator><dc:language>en</dc:language></metadata><manifest><item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/><item id="c0" href="c0.xhtml" media-type="application/xhtml+xml"/></manifest><spine toc="ncx"><itemref idref="c0"/></spine></package>""")
            entry("OPS/toc.ncx", """<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1"><head><meta name="dtb:uid" content="m6-disposable"/></head><docTitle><text>M6 disposable reader</text></docTitle><navMap><navPoint id="nav0" playOrder="1"><navLabel><text>M6 chapter</text></navLabel><content src="c0.xhtml"/></navPoint></navMap></ncx>""")
            entry("OPS/c0.xhtml", """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>M6 chapter</title></head><body><h1>M6 chapter</h1>""" +
                (0 until 40).joinToString("") { "<p>Paragraph $it. A reader pauses beside the quiet library window. This is disposable local book text.</p>" } +
                "</body></html>")
        }
    }

    private fun nodes(): List<AccessibilityNodeInfo> {
        val ui = instrumentation.uiAutomation
        if (Build.VERSION.SDK_INT >= 34) ui.clearCache()
        fun collect(node: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> {
            if (node == null || !node.refresh()) return emptyList()
            return buildList {
                if (node.isVisibleToUser) add(node)
                for (index in 0 until node.childCount) addAll(collect(node.getChild(index)))
            }
        }
        // A settings Dialog/ModalBottomSheet owns the active window. Do not select underlying
        // reader controls while it is open; text searches only inspect this active root.
        return collect(ui.rootInActiveWindow)
    }
    private fun findLabel(label: String) = nodes().firstOrNull {
        !it.isEditable && (it.text?.toString() == label || it.contentDescription?.toString() == label)
    }
    private fun clickable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var current = node
        while (current != null && current.refresh() && !current.isClickable) current = current.parent
        return current?.takeIf { it.refresh() && it.isEnabled && it.isVisibleToUser }
    }
    private fun selected(label: String) = clickable(findLabel(label))?.let { it.isSelected || it.isChecked } == true
    private fun click(label: String) {
        var control: AccessibilityNodeInfo? = null
        await("enabled_control") { clickable(findLabel(label))?.also { control = it } != null }
        assertTrue("accessible_click", requireNotNull(control).performAction(AccessibilityNodeInfo.ACTION_CLICK))
        instrumentation.waitForIdleSync()
    }
    private fun draft() = nodes().singleOrNull { it.isEditable }?.text?.toString().orEmpty()
    private fun setDraft(text: String) {
        var field: AccessibilityNodeInfo? = null
        await("composer") { nodes().singleOrNull { it.isEditable }?.also { field = it } != null }
        assertTrue("set_real_composer_text", requireNotNull(field).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }))
        await("updated_composer") { draft() == text }
    }
    /** Reacquire the active-window node on every poll; never retain a node across a UI transition. */
    private fun clickFresh(label: String) {
        await("fresh_enabled_control_click") {
            clickable(findLabel(label))?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }
        instrumentation.waitForIdleSync()
    }

    private fun scrollToFresh(label: String, actionable: Boolean = false, forward: Boolean = true) {
        var direction = forward
        var previous: List<String>? = null
        var stationary = 0
        await("bounded_settings_scroll_to_control:$label") {
            val current = nodes()
            val matches = current.filter {
                !it.isEditable && (it.text?.toString() == label || it.contentDescription?.toString() == label)
            }
            if (matches.any { !actionable || clickable(it) != null }) true
            else {
                // Tab loading can shrink the page and clamp its scroll offset. Search both ways
                // inside the original deadline, as the existing settings UI suite does.
                if (matches.isEmpty()) {
                    val labels = current.map { "${it.text}|${android.graphics.Rect().also(it::getBoundsInScreen)}" }
                    stationary = if (labels == previous) stationary + 1 else 0
                    previous = labels
                    current.firstOrNull { it.isScrollable && it.isEnabled && it.isVisibleToUser }?.let {
                        if (stationary >= 3) { direction = !direction; stationary = 0 }
                        val moved = it.performAction(if (direction) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                            else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
                        if (!moved) { direction = !direction; stationary = 0 }
                        instrumentation.waitForIdleSync()
                    }
                }
                false
            }
        }
    }

    private fun await(description: String, condition: () -> Boolean) {
        val until = SystemClock.uptimeMillis() + 15_000
        do {
            if (condition()) return
            SystemClock.sleep(100)
        } while (SystemClock.uptimeMillis() < until)
        // Never dump configuration, request contents, accessibility trees or user data on failure.
        throw AssertionError("Timed out waiting for $description")
    }
    private companion object {
        const val REOPEN_READER = "Reopen disposable reader"
        const val KEY = "outputStructure"
        const val PROMPT = "Explain the sentence about the quiet library window."
        const val ANSWER = "M6 local observation answer."
    }
}
