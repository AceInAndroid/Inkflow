package com.aceinandroid.inkflow

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.Intent
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aceinandroid.inkflow.ai.NativeAiStore
import com.aceinandroid.inkflow.core.AiProviderConfig
import com.aceinandroid.inkflow.core.AiProviderType
import com.aceinandroid.inkflow.core.ReaderEngineMode
import com.aceinandroid.inkflow.core.ai.AiProviderRegistry
import com.aceinandroid.inkflow.core.ai.RegisteredAiProvider
import com.aceinandroid.inkflow.ui.reader.ReaderScreen
import com.aceinandroid.inkflow.ui.theme.InkflowTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Requires NativeReaderStabilityRunner. Host owns real force-stop/new-process boundaries and cleanup. */
@RunWith(AndroidJUnit4::class)
class NativeReaderStabilityAcceptanceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val args get() = InstrumentationRegistry.getArguments()
    private fun enabled() {
        assumeTrue("Requires exerciseReaderStability=true", args.getString("exerciseReaderStability") == "true")
        check(instrumentation is NativeReaderStabilityRunner)
    }
    private fun runId(): String = requireNotNull(args.getString("stabilityRunId")).also {
        require(UUID.fromString(it).toString() == it)
    }
    private fun target(): Context = ReaderStabilityMount.bootstrap.baseContext
    private fun manifestFile(id: String) = File(target().cacheDir, "reader-stability-fixture-$id/manifest.json")
    private fun reportFile(id: String, stage: Int) = File(target().cacheDir, "reader-stability-$id-stage-$stage.json")
    private fun atomic(file: File, data: JSONObject) {
        val temporary = File(file.parentFile, file.name + ".tmp")
        temporary.writeText(data.toString())
        check(temporary.renameTo(file))
    }
    private fun digest(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        .joinToString("") { "%02x".format(it) }
    private fun fileHash(file: File): String {
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) { val n = input.read(buffer); if (n < 0) break; hash.update(buffer, 0, n) }
        }
        return hash.digest().joinToString("") { "%02x".format(it) }
    }
    private fun processTicks() = File("/proc/self/stat").readText().substringAfterLast(") ").split(' ')[19].toLong()

    private data class Page(val chapter: Int, val page: Int, val total: Int, val start: Int, val end: Int,
                            val offset: Int, val cfi: String) {
        fun anchorDigest(hash: (String) -> String) = hash("$chapter|$offset|$cfi")
        fun numbers(hash: (String) -> String) = JSONObject().put("chapter", chapter).put("page", page)
            .put("total", total).put("start", start).put("end", end).put("offset", offset)
            .put("cfiDigest", hash(cfi)).put("anchorDigest", anchorDigest(hash))
    }

    @Test fun readStage() {
        enabled()
        val id = runId()
        val stage = requireNotNull(args.getString("stageIndex")).toInt().also { require(it >= 0) }
        val duration = requireNotNull(args.getString("stageSeconds")).toLong().also { require(it in 1..86400) } * 1000
        val cadence = (args.getString("turnIntervalMs") ?: "1000").toLong().also { require(it in 250..2000) }
        val backgroundEvery = (args.getString("backgroundEverySeconds") ?: "60").toLong().also { require(it in 1..300) } * 1000
        val probeSessions = args.getString("probeReaderSessions") == "true"
        val stopAtCheckpoint = args.getString("stopAtActiveCheckpoint") == "true"
        require(!stopAtCheckpoint || probeSessions && stage == 0)
        val synthetic = args.getString("syntheticSource") == "true"
        val root = File(target().cacheDir, "reader-stability-fixture-$id")
        val manifestPath = manifestFile(id)
        val report = JSONObject().put("version", 1).put("stageIndex", stage).put("status", "running")
            .put("pid", Process.myPid()).put("processStartTicks", processTicks())
            .put("startedEpochMs", System.currentTimeMillis()).put("startUptimeMs", SystemClock.uptimeMillis())
            .put("startElapsedMs", SystemClock.elapsedRealtime()).put("targetActiveMs", duration)
            .put("bootstrap", ReaderStabilityMount.bootstrap.root.name)
            .put("activeReadingMs", 0).put("turnCount", 0).put("requestCount", 0)
            .put("forwardChapterCrossings", 0).put("backwardChapterCrossings", 0)
            .put("backgroundRestores", 0).put("processRestoreMatched", false).put("canaryCalibrated", false)
        var store: BookStore? = null
        var scenario: ActivityScenario<MainActivity>? = null
        var canary: Canary? = null
        var phase = "setup"
        var problem: Throwable? = null
        // Constant-space diagnostics: one wait, eight observations, four semantic candidates per
        // observation, and setup/first/latest keys with at most four events each. Never serialize source.
        val diagnostics = JSONObject().put("version", 1)
        report.put("diagnostics", diagnostics)
        var lastObservation = JSONObject().put("reason", "not_observed")
        var keyProbe: ReaderStabilityKeyProbe? = null
        fun snapshotDiagnostics() {
            diagnostics.put("lastObservation", lastObservation)
                .put("keyDispatch", keyProbe?.snapshot() ?: JSONObject().put("firstKey", JSONObject.NULL).put("lastKey", JSONObject.NULL))
        }
        val samples = JSONArray()
        var activeMs = 0L
        var turns = 0
        var crossDown = 0
        var crossUp = 0
        var backgrounds = 0
        try {
            check(stage != 0 || !root.exists())
            val fixture = ReaderStabilityContext(target(), root)
            val db = BookStore(fixture)
            store = db
            val source = if (synthetic) File(root, "process-recovery-source.epub").also {
                if (stage == 0) syntheticSource(it)
            } else File(target().cacheDir, "validation-book.epub")
            report.put("syntheticSource", synthetic)
            check(source.isFile)
            val sourceHash = fileHash(source)
            val book: StoredBook
            val manifest: JSONObject
            if (stage == 0) {
                book = db.import(android.net.Uri.fromFile(source))
                val document = BookParser.inspect(book.file, book.title)
                val index = (0 until document.chapters.size - 1).first { i ->
                    BookParser.readChapter(book.file, document.chapters[i]).length >= 1000 &&
                        BookParser.readChapter(book.file, document.chapters[i + 1]).length >= 200
                }
                val chapter = document.chapters[index]
                val text = BookParser.readEpubText(book.file, chapter)
                // Cycle a contiguous real-source region; blank/image-only spine pages cannot prove
                // character semantics. Report the region's size instead of claiming whole-book traversal.
                var last = index + 1
                while (last + 1 < document.chapters.size &&
                    BookParser.readChapter(book.file, document.chapters[last + 1]).length >= 200) last++
                val offset = text.text.length - 32
                val cfi = requireNotNull(text.cfiAt(requireNotNull(chapter.baseCfi), offset))
                db.savePosition(book.id, index, cfi, (index + offset.toDouble() / text.text.length) / document.chapters.size)
                manifest = JSONObject().put("version", 1).put("owner", id).put("bookId", book.id)
                    .put("sourceHash", sourceHash).put("firstChapter", index).put("lastChapter", last)
                    .put("nextStage", 0).put("stages", JSONArray())
            } else {
                manifest = JSONObject(manifestPath.readText())
                check(manifest.getString("owner") == id && manifest.getInt("nextStage") == stage)
                check(manifest.getString("sourceHash") == sourceHash)
                val previous = manifest.getJSONObject("checkpoint")
                check(previous.getInt("pid") != Process.myPid() || previous.getLong("processStartTicks") != processTicks())
                book = db.all().single()
                check(book.id == manifest.getLong("bookId") && book.cfi == previous.getString("cfi") && book.position == previous.getInt("chapter"))
                report.put("expectedAnchorDigest", previous.getString("anchorDigest"))
            }
            check(fileHash(book.file) == sourceHash)
            if (probeSessions) {
                if (stage == 0) NativeAiStore(fixture).setReadingPreferencesEnabled(true)
                check(NativeAiStore(fixture).readingPreferencesEnabled())
                checkNoProfileCollection(db)
                check(fixture.getSharedPreferences("native_ai_workspace", Context.MODE_PRIVATE)
                    .getString(com.aceinandroid.inkflow.ai.NativeAiAttemptJournal.KEY, null) == null)
                report.put("preferencesEnabled", true).put("passiveProfileUnchanged", true)
            }
            val firstChapter = manifest.getInt("firstChapter")
            val lastChapter = manifest.getInt("lastChapter")
            report.put("sourceRegionChapters", lastChapter - firstChapter + 1)
            val currentBook = db.all().single()
            val initialCfi = currentBook.cfi
            val initialChapter = currentBook.position
            val doc = BookParser.inspect(book.file, book.title)
            val sourceCache = object : LinkedHashMap<Int, EpubText>(4, .75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, EpubText>?) = size > 3
            }
            fun textAt(index: Int) = sourceCache.getOrPut(index) { BookParser.readEpubText(book.file, doc.chapters[index]) }
            val initialOffset = requireNotNull(textAt(initialChapter).offsetForCfi(initialCfi))
            val controls = ReaderControlsStore(fixture)
            controls.setReaderEngineMode(ReaderEngineMode.NATIVE_PAGED)
            controls.setTwoPageLayout(false)
            // Sync is disabled ONLY in the fixture. No job cancellation, global preference writes or real keys.
            check(!NativeProgressSync(fixture).automaticEnabled() && !NativeIncrementalSync(fixture).automaticEnabled())
            canary = Canary()
            canary.calibrate()
            report.put("canaryCalibrated", true)
            NativeAiStore(fixture).saveRegistry(AiProviderRegistry(listOf(RegisteredAiProvider("soak-canary", "Canary",
                AiProviderConfig(AiProviderType.OPENAI_COMPATIBLE, canary.url, UUID.randomUUID().toString(), "canary")))))
            val usageBefore = usage(fixture)
            val bootstrapUsageBefore = usage(ReaderStabilityMount.bootstrap)
            // Application-level accidental calls also go to this calibrated private-only canary.
            NativeAiStore(ReaderStabilityMount.bootstrap).saveRegistry(NativeAiStore(fixture).loadRegistry())
            manifest.put("runningPid", Process.myPid()).put("runningStartTicks", processTicks())
                .put("runningStartedEpochMs", report.getLong("startedEpochMs"))
            atomic(manifestPath, manifest)
            phase = "open"
            ReaderStabilityMount.mount = { activity ->
                activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                activity.setContent {
                    CompositionLocalProvider(LocalContext provides fixture, LocalActivity provides activity) {
                        InkflowTheme {
                            ReaderScreen(book = currentBook, store = db, snackbar = remember { SnackbarHostState() },
                                initialOffset = null, onBack = {})
                        }
                    }
                }
            }
            val launched = ActivityScenario.launch<MainActivity>(Intent(target(), MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            })
            scenario = launched
            keyProbe = requireNotNull(ReaderStabilityMount.keyProbe)
            fun readPage(): Page? {
                val observed = JSONObject().put("reason", "probe_incomplete")
                lastObservation = observed
                val saved = db.all().single()
                val index = saved.position
                observed.put("savedChapter", index).put("cfiDigest", digest(saved.cfi))
                    .put("anchorDigest", digest("$index|${saved.cfi}"))
                if (index !in doc.chapters.indices) {
                    observed.put("reason", "saved_chapter_out_of_range"); return null
                }
                val cfiChapter = EpubCfi.chapterIndex(saved.cfi, doc.chapters)
                observed.put("cfiChapter", cfiChapter ?: JSONObject.NULL)
                if (cfiChapter != index) {
                    observed.put("reason", "saved_cfi_chapter_mismatch"); return null
                }
                val text = textAt(index)
                val offset = text.offsetForCfi(saved.cfi)
                observed.put("offset", offset ?: JSONObject.NULL)
                if (offset == null) {
                    observed.put("reason", "saved_cfi_offset_unresolved"); return null
                }
                observed.put("anchorDigest", digest("$index|$offset|${saved.cfi}"))
                var page: Page? = null
                launched.onActivity { activity ->
                    val focus = activity.hasWindowFocus()
                    val handler = activity.readerKeyHandler != null
                    observed.put("windowFocus", focus).put("handlerInstalled", handler)
                    if (focus && handler) {
                        observed.put("reason", "no_matching_source_semantics").put("roots", 0)
                            .put("pendingRoots", 0).put("shownRoots", 0).put("candidatesSeen", 0)
                            .put("candidates", JSONArray())
                        page = sourcePage(activity.window.decorView, doc.chapters[index].title, text.text, index, offset, saved.cfi, observed)
                    } else observed.put("reason", if (!focus) "window_not_focused" else "reader_handler_missing")
                }
                page?.let { observed.put("reason", "source_page_matched").put("page", it.numbers(::digest)) }
                return page
            }
            fun anchorNumbers(chapter: Int, offset: Int, cfi: String) = JSONObject()
                .put("chapter", chapter).put("offset", offset).put("cfiDigest", digest(cfi))
                .put("anchorDigest", digest("$chapter|$offset|$cfi"))
            fun awaitPage(kind: String, expected: JSONObject, accept: (Page) -> Boolean = { true }): Page {
                val started = SystemClock.elapsedRealtime()
                val until = started + 30000
                val observations = JSONArray()
                val wait = JSONObject().put("kind", kind).put("expected", expected).put("startedElapsedMs", started)
                    .put("elapsedMs", 0).put("polls", 0).put("droppedObservations", 0)
                    .put("timedOut", false).put("completed", false).put("observations", observations)
                diagnostics.put("pageWait", wait)
                var lastSignature: String? = null
                var candidate: Page? = null
                var since = 0L
                while (SystemClock.elapsedRealtime() < until) {
                    val page = readPage()
                    val accepted = page != null && accept(page)
                    val now = SystemClock.elapsedRealtime()
                    wait.put("polls", wait.getInt("polls") + 1).put("elapsedMs", now - started)
                    val item = JSONObject().put("observed", lastObservation).put("accepted", accepted)
                        .put("reason", if (page == null) lastObservation.getString("reason")
                            else if (!accepted) "unexpected_" + kind else "stabilizing")
                    val signature = item.toString()
                    if (signature == lastSignature) {
                        observations.getJSONObject(observations.length() - 1).let {
                            it.put("polls", it.getInt("polls") + 1).put("lastElapsedMs", now - started)
                        }
                    } else {
                        if (observations.length() == 8) {
                            observations.remove(0)
                            wait.put("droppedObservations", wait.getInt("droppedObservations") + 1)
                        }
                        observations.put(item.put("polls", 1).put("firstElapsedMs", now - started).put("lastElapsedMs", now - started))
                        lastSignature = signature
                    }
                    if (accepted) {
                        if (candidate != page) { candidate = page; since = SystemClock.elapsedRealtime() }
                        if (SystemClock.elapsedRealtime() - since >= 150) {
                            wait.put("completed", true)
                            return requireNotNull(page)
                        }
                    } else candidate = null
                    SystemClock.sleep(40) // Poll real source semantics and persistence, never credit this alone.
                }
                wait.put("timedOut", true).put("elapsedMs", SystemClock.elapsedRealtime() - started)
                snapshotDiagnostics()
                error("source_page_timeout")
            }
            var page = awaitPage("initial_anchor", anchorNumbers(initialChapter, initialOffset, initialCfi)) {
                it.chapter == initialChapter && it.offset == initialOffset && it.cfi == initialCfi
            }
            if (stage > 0) {
                check(page.anchorDigest(::digest) == manifest.getJSONObject("checkpoint").getString("anchorDigest"))
                report.put("processRestoreMatched", true)
            }
            report.put("restoredAnchorDigest", page.anchorDigest(::digest))
            val readerId = if (probeSessions) {
                val active = requireNotNull(NativeReadingSessions.activeFor(book.id))
                check(UUID.fromString(active.id).toString() == active.id)
                if (stage > 0) check(active.id != manifest.getJSONObject("checkpoint").getString("readerSessionId"))
                report.put("readerSessionId", active.id).put("newColdOpenIdentity", stage > 0)
                active.id
            } else null
            fun checkReader() {
                if (probeSessions) {
                    check(NativeReadingSessions.activeFor(book.id)?.id == readerId)
                    check(NativeAiStore(fixture).readingPreferencesEnabled())
                    checkNoProfileCollection(db)
                }
            }
            checkReader()
            phase = "keyboard_setup"
            val initialPage = page
            val keyboardSetup = JSONObject().put("keyCode", KeyEvent.KEYCODE_TAB).put("anchorUnchanged", false)
            diagnostics.put("keyboardSetup", keyboardSetup)
            launched.onActivity { activity ->
                keyboardSetup.put("beforeTouchMode", activity.window.decorView.isInTouchMode)
                    .put("beforeWindowFocus", activity.window.decorView.hasWindowFocus())
                requireNotNull(keyProbe).begin(0, KeyEvent.KEYCODE_TAB)
            }
            // A navigation DOWN may be consumed by ViewRoot when leaving touch mode. Establish
            // keyboard mode once with real non-paging input, never retry a missing paging press.
            var setupReturned = false
            try {
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_TAB)
                setupReturned = true
            } finally { requireNotNull(keyProbe).injectionFinished(setupReturned) }
            page = awaitPage("keyboard_setup", initialPage.numbers(::digest)) { candidate ->
                var ready = false
                launched.onActivity { activity ->
                    val decor = activity.window.decorView
                    keyboardSetup.put("afterTouchMode", decor.isInTouchMode).put("afterWindowFocus", decor.hasWindowFocus())
                    ready = !decor.isInTouchMode && decor.hasWindowFocus()
                }
                candidate == initialPage && ready
            }
            keyboardSetup.put("anchorUnchanged", page == initialPage)
            check(canary.requests == 0 && usage(fixture) == usageBefore && usage(ReaderStabilityMount.bootstrap) == bootstrapUsageBefore)
            snapshotDiagnostics()
            val seen = mutableSetOf(page.chapter)
            var direction = if (page.page * 2 >= page.total || page.chapter == firstChapter) 1 else -1
            var lastVerified = SystemClock.elapsedRealtime()
            var nextBackground = minOf(backgroundEvery, maxOf(1000L, duration / 3))
            var nextSample = 0L
            val wallDeadline = lastVerified + maxOf(180000L, duration * 3)
            phase = "reading"
            while (activeMs < duration || crossDown == 0 || crossUp == 0 || backgrounds == 0) {
                checkReader()
                check(SystemClock.elapsedRealtime() < wallDeadline)
                check(canary.requests == 0 && usage(fixture) == usageBefore && usage(ReaderStabilityMount.bootstrap) == bootstrapUsageBefore)
                if (page.chapter == firstChapter && page.page == 1) direction = 1
                if (page.chapter == lastChapter && page.page == page.total) direction = -1
                val previous = page
                // Verify the still-visible exact source while pacing hardware events; no idle time is
                // accepted without a subsequent successful key, matching CFI and changed source page.
                while (SystemClock.elapsedRealtime() - lastVerified < cadence) {
                    check(readPage() == previous)
                    SystemClock.sleep(80)
                }
                val keyCode = if (direction > 0) KeyEvent.KEYCODE_PAGE_DOWN else KeyEvent.KEYCODE_PAGE_UP
                launched.onActivity { requireNotNull(keyProbe).begin(turns + 1, keyCode) }
                var injectionReturned = false
                try {
                    instrumentation.sendKeyDownUpSync(keyCode) // Exactly one injection; never retry a missing turn.
                    injectionReturned = true
                } finally {
                    requireNotNull(keyProbe).injectionFinished(injectionReturned)
                }
                page = awaitPage(if (direction > 0) "forward_page" else "backward_page", previous.numbers(::digest)) { next ->
                    if (direction > 0) next.chapter == previous.chapter && next.page == previous.page + 1 && next.start > previous.start ||
                        next.chapter == previous.chapter + 1 && next.page == 1
                    else next.chapter == previous.chapter && next.page == previous.page - 1 && next.start < previous.start ||
                        next.chapter == previous.chapter - 1 && next.page == next.total
                }
                // Synthetic paragraph separators have no DOM text-node CFI. Compare the
                // exact canonical CFI produced for the requested page start, then require its
                // resolved source character to be on this real visible page (sourcePage above).
                report.put("lastTurn", JSONObject().put("chapter", page.chapter).put("previousChapter", previous.chapter)
                    .put("page", page.page).put("start", page.start).put("end", page.end).put("offset", page.offset))
                val pageText = textAt(page.chapter)
                val expectedCfi = requireNotNull(pageText.cfiAt(requireNotNull(doc.chapters[page.chapter].baseCfi), page.start))
                check(page.cfi == expectedCfi && page.offset == pageText.offsetForCfi(expectedCfi))
                turns++
                seen += page.chapter
                if (page.chapter > previous.chapter) { crossDown++; if (crossUp == 0) direction = -1 }
                if (page.chapter < previous.chapter) { crossUp++; if (crossDown == 0) direction = 1 }
                val now = SystemClock.elapsedRealtime()
                val interval = now - lastVerified
                if (interval <= 5000) activeMs += interval // Exclude hangs, stalls and background time.
                lastVerified = now
                if (activeMs >= nextBackground || backgrounds == 0 && activeMs >= duration) {
                    phase = "background_restore"
                    val exact = db.all().single()
                    instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
                    val backgroundDeadline = SystemClock.elapsedRealtime() + 10000
                    var stopped = false
                    while (SystemClock.elapsedRealtime() < backgroundDeadline && !stopped) {
                        launched.onActivity { stopped = !it.hasWindowFocus() && !it.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) }
                        if (!stopped) SystemClock.sleep(40)
                    }
                    check(stopped)
                    if (probeSessions) check(NativeReadingSessions.activeFor(book.id) == null)
                    check(db.all().single().let { it.cfi == exact.cfi && it.position == exact.position })
                    instrumentation.runOnMainSync {
                        target().startActivity(Intent(target(), MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                    }
                    page = awaitPage("restored_anchor", anchorNumbers(exact.position,
                        requireNotNull(textAt(exact.position).offsetForCfi(exact.cfi)), exact.cfi)) {
                        it.cfi == exact.cfi && it.chapter == exact.position && it.offset == requireNotNull(textAt(exact.position).offsetForCfi(exact.cfi))
                    }
                    checkReader()
                    backgrounds++
                    check(page.cfi == exact.cfi)
                    lastVerified = SystemClock.elapsedRealtime()
                    nextBackground = activeMs + backgroundEvery
                    phase = "reading"
                }
                report.put("activeReadingMs", activeMs).put("turnCount", turns).put("distinctChapters", seen.size)
                    .put("forwardChapterCrossings", crossDown).put("backwardChapterCrossings", crossUp)
                    .put("backgroundRestores", backgrounds).put("requestCount", canary.requests)
                if (activeMs >= nextSample) {
                    samples.put(memory(turns, activeMs, canary.requests))
                    report.put("samples", samples)
                    snapshotDiagnostics()
                    atomic(reportFile(id, stage), report)
                    nextSample = activeMs + 30000
                }
            }
            phase = "checkpoint"
            val checkpointPage = page
            val exact = db.all().single()
            checkReader()
            if (!stopAtCheckpoint) {
                launched.close()
                scenario = null
                if (probeSessions) check(NativeReadingSessions.activeFor(book.id) == null)
            }
            instrumentation.waitForIdleSync()
            check(db.all().single().let { it.cfi == exact.cfi && it.position == exact.position })
            check(canary.requests == 0 && usage(fixture) == usageBefore && usage(ReaderStabilityMount.bootstrap) == bootstrapUsageBefore)
            fixture.flushPreferences()
            ReaderStabilityMount.bootstrap.flushPreferences()
            val anchorDigest = checkpointPage.anchorDigest(::digest)
            report.put("checkpointAnchorDigest", anchorDigest).put("requestCount", canary.requests)
                .put("usageUnchanged", true).put("status", "passed").put("distinctChapters", seen.size)
            manifest.put("checkpoint", JSONObject().put("cfi", exact.cfi).put("chapter", exact.position)
                .put("offset", checkpointPage.offset).put("anchorDigest", anchorDigest)
                .put("pid", Process.myPid()).put("processStartTicks", processTicks())
                .apply { if (readerId != null) put("readerSessionId", readerId) })
            manifest.getJSONArray("stages").put(reportFile(id, stage).name)
            manifest.put("nextStage", stage + 1)
            atomic(manifestPath, manifest)
            if (stopAtCheckpoint) {
                // The external host must terminate this still-resumed process. Never call
                // finish/recreate or synthesize SavedState here; this is a cold-open test.
                report.put("status", "ready_for_active_process_stop").put("readerActiveAtCheckpoint", true)
                    .put("activeReadingMs", activeMs).put("turnCount", turns)
                val stopDeadline = SystemClock.elapsedRealtime() + 30000
                var heartbeat = 0
                while (SystemClock.elapsedRealtime() < stopDeadline) {
                    checkReader()
                    check(canary.requests == 0 && usage(fixture) == usageBefore)
                    launched.onActivity {
                        check(it.hasWindowFocus() && it.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
                    }
                    report.put("checkpointHeartbeat", ++heartbeat)
                        .put("activeProcessCheckElapsedMs", SystemClock.elapsedRealtime())
                    atomic(reportFile(id, stage), report)
                    SystemClock.sleep(100)
                }
                error("Host did not terminate active process within checkpoint deadline")
            }
        } catch (caught: Throwable) {
            problem = caught
            report.put("status", "failed").put("exceptionCategory", caught.javaClass.simpleName).put("phase", phase)
            report.put("failureLine", caught.stackTrace.firstOrNull {
                it.className.startsWith(NativeReaderStabilityAcceptanceTest::class.java.name)
            }?.lineNumber ?: -1)
            // In the active-stop probe the host must see failure before Activity cleanup starts.
            if (stopAtCheckpoint) runCatching { atomic(reportFile(id, stage), report) }
        } finally {
            fun close(action: () -> Unit) {
                try { action() } catch (caught: Throwable) {
                    if (problem == null) { problem = caught; report.put("status", "failed").put("phase", "cleanup").put("exceptionCategory", caught.javaClass.simpleName) }
                }
            }
            close { snapshotDiagnostics() }
            close { scenario?.close() }
            ReaderStabilityMount.mount = null
            ReaderStabilityMount.keyProbe = null
            close { store?.close() }
            report.put("activeReadingMs", activeMs).put("turnCount", turns).put("forwardChapterCrossings", crossDown)
                .put("backwardChapterCrossings", crossUp).put("backgroundRestores", backgrounds)
                .put("requestCount", canary?.requests ?: -1).put("finishedEpochMs", System.currentTimeMillis())
                .put("endUptimeMs", SystemClock.uptimeMillis()).put("endElapsedMs", SystemClock.elapsedRealtime())
            samples.put(memory(turns, activeMs, canary?.requests ?: -1))
            report.put("samples", samples)
            close { canary?.close() }
            if (canary?.requests != 0 && problem == null) {
                problem = AssertionError()
                report.put("status", "failed").put("phase", "canary_shutdown").put("exceptionCategory", "AssertionError")
            }
            close { atomic(reportFile(id, stage), report) }
            // Fixture/manifest intentionally survive host force-stop. Host deletes only owned paths.
        }
        if (problem != null) throw AssertionError("phase=${report.optString("phase")} exceptionCategory=${report.optString("exceptionCategory")}")
    }

    private fun checkNoProfileCollection(store: BookStore) {
        for (table in listOf("tb_reader_profile_items", "tb_agent_actions"))
            store.readableDatabase.rawQuery("SELECT COUNT(*) FROM $table", null).use {
                check(it.moveToFirst() && it.getLong(0) == 0L)
            }
    }

    private fun syntheticSource(file: File) {
        ZipOutputStream(file.outputStream()).use { zip ->
            fun entry(path: String, text: String) {
                zip.putNextEntry(ZipEntry(path)); zip.write(text.toByteArray(Charsets.UTF_8)); zip.closeEntry()
            }
            entry("META-INF/container.xml", """<container><rootfiles><rootfile full-path="OPS/book.opf"/></rootfiles></container>""")
            val items = (1..3).joinToString("") { """<item id="c$it" href="c$it.xhtml" media-type="application/xhtml+xml"/>""" }
            val spine = (1..3).joinToString("") { """<itemref idref="c$it"/>""" }
            entry("OPS/book.opf", """<package><metadata><title>Process recovery fixture</title></metadata><manifest>$items</manifest><spine>$spine</spine></package>""")
            for (chapter in 1..3) {
                val body = (1..24).joinToString("") { line ->
                    "<p>Chapter $chapter paragraph $line: The quiet library window faces a tree. Each page has a stable source anchor for recovery.</p>"
                }
                entry("OPS/c$chapter.xhtml", "<html><body><h1>Chapter $chapter</h1>$body</body></html>")
            }
        }
    }

    private fun usage(context: Context): String {
        val all = context.getSharedPreferences("native_ai_workspace", Context.MODE_PRIVATE).all
        return listOf("token_usage", "usage_journal_v2", "legacy_usage_snapshot", "usage_accounting_incomplete",
            com.aceinandroid.inkflow.ai.NativeAiAttemptJournal.KEY)
            .joinToString("|") { "$it=${all[it]}" }
    }
    private fun memory(turns: Int, active: Long, requests: Int): JSONObject {
        val info = Debug.MemoryInfo().also(Debug::getMemoryInfo)
        return JSONObject().put("uptimeMs", SystemClock.uptimeMillis()).put("elapsedMs", SystemClock.elapsedRealtime())
            .put("totalPssKiB", info.totalPss).put("nativeHeapBytes", Debug.getNativeHeapAllocatedSize())
            .put("turnCount", turns).put("activeReadingMs", active).put("requestCount", requests)
    }

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    private fun sourcePage(view: View, title: String, body: String, chapter: Int, offset: Int, cfi: String,
                           observed: JSONObject): Page? {
        fun increment(name: String) { observed.put(name, observed.optInt(name) + 1) }
        if (view is ViewRootForTest) {
            increment("roots")
            if (view.isShown) increment("shownRoots")
            if (view.hasPendingMeasureOrLayout) increment("pendingRoots")
        }
        if (view is ViewRootForTest && view.isShown && !view.hasPendingMeasureOrLayout) {
            fun visit(node: SemanticsNode): Page? {
                val descriptions = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                val description = descriptions.firstOrNull { it.startsWith("$title, ") }
                val excerpt = node.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text
                // An unrelated chapter's numeric page can explain stale saved-vs-visible state.
                // No description, excerpt, title or DOM/source text enters the diagnostic object.
                val numericDescription = description ?: descriptions.firstOrNull {
                    it.substringAfterLast(", ", "").let { suffix ->
                        val parts = suffix.split('/')
                        parts.size == 2 && parts.all { part -> part.toIntOrNull() != null }
                    }
                }
                // Acceptance uses the entire known chapter title, exactly as before diagnostics.
                // The last-comma suffix is for observing unrelated candidates only.
                val numbers = if (description != null) description.removePrefix("$title, ").split('/')
                    else numericDescription?.substringAfterLast(", ", "")?.split('/')
                val page = numbers?.getOrNull(0)?.toIntOrNull()
                val total = numbers?.getOrNull(1)?.toIntOrNull()
                val positiveBounds = node.boundsInWindow.width > 0 && node.boundsInWindow.height > 0
                var candidate: JSONObject? = null
                if (numericDescription != null) {
                    increment("candidatesSeen")
                    if (observed.getJSONArray("candidates").length() < 4) {
                        candidate = JSONObject().put("page", page ?: JSONObject.NULL).put("total", total ?: JSONObject.NULL)
                            .put("titleMatches", description != null).put("textLength", excerpt?.length ?: -1)
                            .put("positiveBounds", positiveBounds)
                        observed.getJSONArray("candidates").put(candidate)
                    }
                }
                if (description != null) {
                    val reason = when {
                        excerpt.isNullOrBlank() -> "empty_or_non_single_text"
                        !positiveBounds -> "nonpositive_semantic_bounds"
                        page == null || total == null || page !in 1..total -> "invalid_semantic_page_numbers"
                        else -> {
                            val start = body.lastIndexOf(excerpt, offset)
                            candidate?.put("start", start)
                            when {
                                start < 0 -> "excerpt_not_at_saved_offset"
                                offset >= start + excerpt.length -> "saved_offset_outside_excerpt"
                                start != 0 && body.lastIndexOf(excerpt, start - 1).let { it >= 0 && offset < it + excerpt.length } -> "ambiguous_repeated_excerpt"
                                !excerpt.any { !it.isWhitespace() && it != '\uFFFC' } -> "non_source_excerpt"
                                else -> return Page(chapter, page, total, start, start + excerpt.length, offset, cfi)
                            }
                        }
                    }
                    candidate?.put("reason", reason)
                    observed.put("reason", reason)
                } else if (numericDescription != null && observed.getString("reason") == "no_matching_source_semantics") {
                    observed.put("reason", "chapter_description_mismatch")
                }
                return node.children.firstNotNullOfOrNull(::visit)
            }
            visit(view.semanticsOwner.unmergedRootSemanticsNode)?.let { return it }
        }
        if (view is ViewGroup) for (index in 0 until view.childCount)
            sourcePage(view.getChildAt(index), title, body, chapter, offset, cfi, observed)?.let { return it }
        return null
    }

    @Test fun reportProcessExits() {
        enabled()
        val id = runId()
        val manifest = JSONObject(manifestFile(id).readText())
        check(manifest.getString("owner") == id)
        val stages = manifest.getJSONArray("stages")
        val pids = (0 until stages.length()).map { JSONObject(File(target().cacheDir, stages.getString(it)).readText()).getInt("pid") }.toMutableSet()
        pids += manifest.getInt("runningPid")
        val since = requireNotNull(args.getString("sinceEpochMs")).toLong()
        val manager = target().getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val history = manager.getHistoricalProcessExitReasons(target().packageName, 0, 128)
        val historyComplete = history.size < 128 || history.minOf { it.timestamp } <= since
        val exits = history.filter { it.pid in pids && it.timestamp >= since }
        val safe = JSONArray()
        exits.forEach { safe.put(JSONObject().put("pid", it.pid).put("reason", it.reason).put("timestamp", it.timestamp)) }
        atomic(File(target().cacheDir, "reader-stability-$id-exits.json"), JSONObject().put("exits", safe)
            .put("crashCount", exits.count { it.reason == ApplicationExitInfo.REASON_CRASH || it.reason == ApplicationExitInfo.REASON_CRASH_NATIVE })
            .put("anrCount", exits.count { it.reason == ApplicationExitInfo.REASON_ANR })
            .put("exitHistoryComplete", historyComplete).put("bootstrap", ReaderStabilityMount.bootstrap.root.name))
    }

    private class Canary : AutoCloseable {
        private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 250 }
        private val connections = AtomicInteger()
        @Volatile private var calibrated = false
        @Volatile private var running = true
        val url get() = "http://127.0.0.1:${server.localPort}/v1"
        val requests get() = connections.get() - if (calibrated) 1 else 0
        private val listener = thread(isDaemon = true, name = "reading-canary") {
            while (running) try { server.accept().use { connections.incrementAndGet() } }
            catch (_: SocketTimeoutException) { } catch (_: java.io.IOException) { if (running) connections.incrementAndGet() }
        }
        fun calibrate() {
            Socket("127.0.0.1", server.localPort).close()
            val until = SystemClock.elapsedRealtime() + 3000
            while (connections.get() == 0 && SystemClock.elapsedRealtime() < until) SystemClock.sleep(10)
            check(connections.get() == 1)
            calibrated = true
        }
        override fun close() { running = false; server.close(); listener.join(1000); check(!listener.isAlive) }
    }
}
