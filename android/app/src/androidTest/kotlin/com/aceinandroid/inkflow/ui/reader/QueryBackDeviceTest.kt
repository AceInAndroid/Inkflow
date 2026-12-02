package com.aceinandroid.inkflow.ui.reader

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aceinandroid.inkflow.*
import com.aceinandroid.inkflow.ai.AiSessionRepository
import com.aceinandroid.inkflow.ai.NativeAiStore
import com.aceinandroid.inkflow.ai.NativeBookSourceResolver
import com.aceinandroid.inkflow.core.AiChatMessage
import com.aceinandroid.inkflow.core.AiProviderConfig
import com.aceinandroid.inkflow.core.AiRole
import com.aceinandroid.inkflow.core.ReaderEngineMode
import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import com.aceinandroid.inkflow.core.ai.AiCitation
import com.aceinandroid.inkflow.core.ai.BookMaterialSource
import com.aceinandroid.inkflow.core.sync.SyncGate
import com.aceinandroid.inkflow.localization.NativeLocaleContext
import com.aceinandroid.inkflow.ui.theme.InkflowTheme
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Actual ReaderScreen, persisted sessions and resolver-verified book text; no live-model opt-in. */
@RunWith(AndroidJUnit4::class)
class QueryBackDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target get() = instrumentation.targetContext
    private val evidenceDir get() = File(target.getExternalFilesDir(null), "queryback-device").apply { mkdirs() }

    @Test fun phoneSameChapterSourceRestoresDraftScrollAndExactTextOffsetWithoutModel() = exercise("txt")

    @Test fun phoneCrossChapterSourceRestoresDraftScrollAndExactEpubCfiWithoutModel() = exercise("epub")

    @Test fun freshSendAfterQueryBackUsesCurrentBoundaryWithoutNavigationAuthorization() = exercise("txt", freshSend = true)

    private fun exercise(format: String, freshSend: Boolean = false) {
        val evidencePrefix = if (freshSend) "$format-fresh-send" else format
        val root = File(target.cacheDir, "queryback-${UUID.randomUUID()}").apply { mkdirs() }
        val context = FixtureContext(root)
        val store = BookStore(context)
        val requests = AtomicInteger()
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val listener = thread(isDaemon = true, name = "queryback-model-canary") {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use {
                    requests.incrementAndGet()
                    runCatching { it.getOutputStream().write("HTTP/1.1 500 Unexpected model call\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()) }
                }
            }
        }
        var scenario: ActivityScenario<MainActivity>? = null
        try {
            val sourceFile = createBook(context, format)
            val imported = store.import(Uri.fromFile(sourceFile))
            val document = BookParser.inspect(imported.file, imported.title)
            assertEquals(if (format == "epub") 3 else 1, document.chapters.size)
            val originalChapter = if (format == "epub") 2 else 0
            val originalText = BookParser.readChapter(imported.file, document.chapters[originalChapter])
            val originalOffset = 2400
            assertTrue(originalText.length > originalOffset + 1000)
            val originalCfi = if (format == "epub") {
                val body = BookParser.readEpubText(imported.file, document.chapters[originalChapter])
                requireNotNull(body.cfiAt(requireNotNull(document.chapters[originalChapter].baseCfi), originalOffset))
            } else ""
            val progress = (originalChapter + originalOffset.toDouble() / originalText.length) / document.chapters.size
            if (format == "epub") store.savePosition(imported.id, originalChapter, originalCfi, progress)
            else store.saveTextPosition(imported.id, originalChapter, originalOffset, progress)
            val book = store.all().single { it.id == imported.id }
            val snapshot = ReadingContextSnapshot(book.title, book.author, document.chapters[originalChapter].title,
                progressPercent = (progress * 100).toInt(), readingProgress = progress,
                chapterIndex = originalChapter, readOffset = originalOffset)
            val sourceChapter = document.chapters.first()
            val sourceText = BookParser.readChapter(book.file, sourceChapter)
            // Early then later: the second source needs the original validated QueryBack boundary.
            val sources = listOf(100, 1000).map { start ->
                val end = start + 48
                val cfi = if (format == "epub") {
                    val body = BookParser.readEpubText(book.file, sourceChapter)
                    requireNotNull(body.rangeCfiAt(requireNotNull(sourceChapter.baseCfi), start, end))
                } else ""
                BookMaterialSource(sourceChapter.path, sourceChapter.title, cfi, sourceText.substring(start, end),
                    end.toDouble() / sourceText.length / document.chapters.size, 0, end)
            }
            val resolver = NativeBookSourceResolver(store)
            sources.forEach { assertEquals("Fixture Evidence must resolve against actual book bytes", it,
                resolver.resolve(book.id, it, snapshot)) }
            assertNull("A fabricated quote must not resolve", resolver.resolve(book.id,
                sources.first().copy(text = "This quote is not in the imported fixture"), snapshot))
            val repository = AiSessionRepository(store)
            val session = repository.create(book.id, "QueryBack persisted conversation", snapshot)
            val messages = (0 until 18).map { index ->
                AiChatMessage("qb-answer-$index", AiRole.ASSISTANT, "QB_ANSWER_${index.toString().padStart(2, '0')}\nSaved answer from the verified reading passage.",
                    quote = sources.last().text, timestampMs = index.toLong(),
                    visibleFromProgress = (sources.last().progress * 100).toInt(),
                    chapterIndex = 0, readOffset = sources.last().endOffset,
                    sourceChapterTitle = sourceChapter.title, sourceProgress = sources.last().progress,
                    citations = if (index == 6) sources.mapIndexed { number, source ->
                        AiCitation("qb-source-$number", book.id, source)
                    } else emptyList())
            }
            repository.save(book.id, session.id, messages, "reading.general", snapshot, "fixture", "saved-answer")
            assertEquals(messages, AiSessionRepository(store).loadMessages(book.id, session.id))
            val aiStore = NativeAiStore(context)
            aiStore.setActiveSession(book.id, session.id)
            aiStore.saveConfig(AiProviderConfig(baseUrl = "http://127.0.0.1:${server.localPort}/v1",
                apiKey = "queryback-canary", model = "queryback-canary"))
            val usageBefore = aiStore.usageSummary()
            val controls = ReaderControlsStore(context)
            controls.setReaderEngineMode(ReaderEngineMode.NATIVE_PAGED)
            controls.setPageTurnAnimation(ReaderPageTurnAnimation.NONE)
            val localized = NativeLocaleContext(context)
            val opened = ActivityScenario.launch<MainActivity>(Intent(target, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            })
            scenario = opened
            opened.onActivity { activity ->
                activity.setContent {
                    CompositionLocalProvider(LocalContext provides context) {
                        InkflowTheme { ReaderScreen(book, store, remember { SnackbarHostState() }, originalOffset, {}) }
                    }
                }
            }
            waitUntil("original book text laid out") {
                findNode { !it.isEditable && it.text?.contains(originalText.substring(originalOffset, originalOffset + 30)) == true } != null
            }
            assertReaderAnchor(store, book.id, format, originalChapter, originalOffset, originalCfi, "initial reader anchor")
            capture("$evidencePrefix-01-original")
            click(localized.getString(R.string.inkflow_quick_ai))
            waitUntil("AI composer opened") { findNode { it.isEditable } != null }
            assertNull("No source return before a citation is opened", findLabel(localized.getString(R.string.inkflow_query_back_reading)))
            val draft = "Unsent QueryBack draft $format"
            setDraft(draft)
            val firstCitation = "[1] ${sourceChapter.title}"
            scrollUntilLabel(firstCitation, backwards = false)
            val beforeBounds = bounds(requireNotNull(findLabel(firstCitation)))
            assertNotNull("Use a non-tail message in a genuinely scrollable conversation", findMessageList())
            assertNull("The conversation must not still be at its newest answer", findNode {
                !it.isEditable && it.text?.contains("QB_ANSWER_17") == true
            })
            assertDraft(draft)
            capture("$evidencePrefix-02-before-source")
            click(firstCitation)
            waitUntil("phone source navigation collapses AI") {
                findLabel(localized.getString(R.string.inkflow_query_back_reading)) != null && findNode { it.isEditable } == null
            }
            assertReaderAnchor(store, book.id, format, 0, 100,
                if (format == "epub") requireNotNull(BookParser.readEpubText(book.file, sourceChapter).cfiAt(requireNotNull(sourceChapter.baseCfi), 100)) else "",
                "first source exact anchor")
            waitUntil("source quote visible in actual reader") { findNode { it.text?.contains(sources.first().text) == true } != null }
            capture("$evidencePrefix-03-source-collapsed")
            click(localized.getString(R.string.inkflow_query_back_ai))
            waitUntil("AI restored its draft") { findNode { it.isEditable && it.text?.toString() == draft } != null }
            waitUntil("AI restored the exact citation pixel position") {
                findLabel(firstCitation)?.let { bounds(it) == beforeBounds } == true
            }
            assertEquals(session.id, aiStore.activeSession(book.id))
            assertEquals("Restoring must not modify persisted messages", messages, repository.loadMessages(book.id, session.id))
            capture("$evidencePrefix-04-ai-restored")
            // A second real UI citation must not replace the first reading return anchor.
            val secondCitation = "[2] ${sourceChapter.title}"
            scrollUntilLabel(secondCitation, backwards = false)
            click(secondCitation)
            waitUntil("second source collapses the same workspace") {
                findLabel(localized.getString(R.string.inkflow_query_back_reading)) != null && findNode { it.isEditable } == null
            }
            assertReaderAnchor(store, book.id, format, 0, 1000,
                if (format == "epub") requireNotNull(BookParser.readEpubText(book.file, sourceChapter).cfiAt(requireNotNull(sourceChapter.baseCfi), 1000)) else "",
                "second source exact anchor")
            if (freshSend) {
                assertEquals("Navigation and restore before explicit send must make zero model calls", 0, requests.get())
                assertEquals(usageBefore, aiStore.usageSummary())
                click(localized.getString(R.string.inkflow_query_back_ai))
                waitUntil("second AI return restores draft") { findNode { it.isEditable && it.text?.toString() == draft } != null }
                val prompt = "Fresh request at the current reading boundary"
                setDraft(prompt)
                click(localized.getString(R.string.ai_send))
                waitUntil("fresh request saved at current boundary") {
                    repository.loadMessages(book.id, session.id).any { it.role == AiRole.USER && it.content == prompt }
                }
                val user = repository.loadMessages(book.id, session.id).single { it.role == AiRole.USER && it.content == prompt }
                assertEquals(0, user.chapterIndex)
                assertTrue("Fresh send must use the lower current page, not the original return boundary: $user",
                    user.readOffset in sources.last().endOffset until originalOffset)
                assertEquals(user.readOffset.toDouble() / sourceText.length, user.sourceProgress, 0.000000001)
                assertTrue(user.sourceProgress < snapshot.readingProgress)
                waitUntil("explicit send reaches the local canary") { requests.get() > 0 }
                capture("$evidencePrefix-06-current-request")
                report("PASS fresh send: current=${user.chapterIndex}:${user.readOffset} progress=${user.sourceProgress}; original=${snapshot.chapterIndex}:${snapshot.readOffset} progress=${snapshot.readingProgress}; navigationRequests=0")
                return
            }
            click(localized.getString(R.string.inkflow_query_back_reading))
            assertReaderAnchor(store, book.id, format, originalChapter, originalOffset, originalCfi,
                "return must retain the original anchor across two sources")
            waitUntil("original body restored and QueryBack dismissed") {
                findLabel(localized.getString(R.string.inkflow_query_back_reading)) == null &&
                    findNode { !it.isEditable && it.text?.contains(originalText.substring(originalOffset, originalOffset + 30)) == true } != null
            }
            capture("$evidencePrefix-05-original-restored")
            assertEquals("Source navigation and both return actions must make zero model calls", 0, requests.get())
            assertEquals("Source/return must not add model usage", usageBefore, aiStore.usageSummary())
            assertEquals(messages, repository.loadMessages(book.id, session.id))
            report("PASS $format: two verified sources, draft=$draft, citationBounds=$beforeBounds, original=$originalChapter:$originalOffset $originalCfi, modelRequests=${requests.get()}")
        } catch (failure: Throwable) {
            capture("$evidencePrefix-failure")
            throw failure
        } finally {
            scenario?.close()
            instrumentation.waitForIdleSync()
            waitUntil("reader lifecycle position writes finished") {
                NativeSyncIntegration.gate.state().activity != SyncGate.Activity.ACTIVE_READING
            }
            store.close()
            server.close()
            listener.join(1000)
            context.preferences.forEach { target.deleteSharedPreferences(it) }
            root.deleteRecursively()
        }
    }

    private inner class FixtureContext(private val root: File) : ContextWrapper(target) {
        val preferences = ConcurrentHashMap.newKeySet<String>()
        override fun getApplicationContext(): Context = this
        override fun getFilesDir() = File(root, "files").apply { mkdirs() }
        override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
        override fun getDatabasePath(name: String) = File(root, "databases/$name").apply { parentFile!!.mkdirs() }
        override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?): SQLiteDatabase =
            SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
        override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?): SQLiteDatabase =
            SQLiteDatabase.openDatabase(getDatabasePath(name).path, factory, SQLiteDatabase.CREATE_IF_NECESSARY, errorHandler)
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val isolated = "${root.name}-$name"
            preferences += isolated
            return target.getSharedPreferences(isolated, mode)
        }
    }

    private fun createBook(context: Context, format: String): File {
        fun paragraphs(chapter: Int) = (0 until 100).map { line ->
            "QueryBack chapter $chapter paragraph $line. The reader follows this exact sentence through the quiet library."
        }
        return File(context.cacheDir, "QueryBack fixture.$format").apply {
            if (format == "txt") writeText(paragraphs(0).joinToString("\n\n"))
            else ZipOutputStream(outputStream()).use { zip ->
                fun entry(path: String, text: String) {
                    zip.putNextEntry(ZipEntry(path)); zip.write(text.toByteArray(Charsets.UTF_8)); zip.closeEntry()
                }
                entry("META-INF/container.xml", "<container><rootfiles><rootfile full-path=\"OPS/book.opf\"/></rootfiles></container>")
                entry("OPS/book.opf", "<package><metadata><title>QueryBack EPUB</title><creator>Device fixture</creator></metadata><manifest>" +
                    (0..2).joinToString("") { "<item id=\"c$it\" href=\"c$it.xhtml\" media-type=\"application/xhtml+xml\"/>" } +
                    "</manifest><spine>" + (0..2).joinToString("") { "<itemref idref=\"c$it\"/>" } + "</spine></package>")
                (0..2).forEach { chapter -> entry("OPS/c$chapter.xhtml", "<html><body><h1>Chapter $chapter</h1>" +
                    paragraphs(chapter).joinToString("") { "<p>$it</p>" } + "</body></html>") }
            }
        }
    }

    private fun assertReaderAnchor(store: BookStore, bookId: Long, format: String, chapter: Int, offset: Int, cfi: String, label: String) {
        try {
            waitUntil(label) {
                val current = store.all().single { it.id == bookId }
                current.position == chapter && if (format == "epub") current.cfi == cfi else store.textOffset(bookId, chapter) == offset
            }
        } catch (failure: IllegalStateException) {
            val actual = store.all().single { it.id == bookId }
            // All callers use generated fixtures. Include exact anchors, never arbitrary book text.
            throw AssertionError("$label: expected=$chapter:$offset:$cfi actualChapter=${actual.position} " +
                "actualCfi=${actual.cfi} actualTextOffset=${store.textOffset(bookId, actual.position)} " +
                "progress=${actual.progress}", failure)
        }
        val current = store.all().single { it.id == bookId }
        assertEquals(label, chapter, current.position)
        if (format == "epub") assertEquals(label, cfi, current.cfi)
        else assertEquals(label, offset, store.textOffset(bookId, chapter))
        report("$label: chapter=$chapter offset=$offset cfi=${current.cfi}")
    }

    private fun setDraft(text: String) {
        val editable = requireNotNull(findNode { it.isEditable })
        assertTrue(editable.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }))
        waitUntil("draft entered") { findNode { it.isEditable && it.text?.toString() == text } != null }
    }
    private fun assertDraft(text: String) = assertEquals(text, findNode { it.isEditable }?.text?.toString())
    private fun bounds(node: AccessibilityNodeInfo) = Rect().also(node::getBoundsInScreen)
    private fun findMessageList(): AccessibilityNodeInfo? = findNode { node ->
        node.isScrollable && node.className?.toString() != "android.widget.HorizontalScrollView"
    }
    private fun scrollUntilLabel(label: String, backwards: Boolean) {
        repeat(40) {
            val list = requireNotNull(findMessageList()) { "No message list while finding $label" }
            val viewport = bounds(list)
            val labelBounds = findLabel(label)?.let(::bounds)
            if (labelBounds != null) {
                if (labelBounds.top > viewport.top + 80 && labelBounds.bottom < viewport.bottom - 80) return
                // Accessibility can expose a clipped citation. A fixed swipe overshoots on
                // compact screens, alternating between the two clipped edges of the list.
                val distance = viewport.centerY() - labelBounds.centerY()
                report("align[$it] label=$label viewport=$viewport bounds=$labelBounds distance=$distance")
                swipeList(viewport, distance)
            } else {
                val scrolled = list.performAction(if (backwards) AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                report("scroll[$it] label=$label viewport=$viewport success=$scrolled firstAnswer=" +
                    findNode { node -> node.text?.startsWith("QB_ANSWER_") == true }?.text)
                assertTrue("Cannot scroll to $label", scrolled)
            }
            SystemClock.sleep(450)
            settle()
        }
        error("Citation never became visible: $label")
    }
    private fun swipeList(rect: Rect, distance: Int) {
        val now = SystemClock.uptimeMillis()
        val x = rect.centerX().toFloat()
        val y = rect.centerY().toFloat()
        // Keep the whole gesture inside this list, including its compact 360x640dp layout.
        val maxDistance = (rect.height() / 2 - 1).coerceAtLeast(1)
        val boundedDistance = distance.coerceIn(-maxDistance, maxDistance)
        for (step in 0..15) {
            val action = when (step) { 0 -> MotionEvent.ACTION_DOWN; 15 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
            // Hold still before releasing so alignment does not become a fling.
            val event = MotionEvent.obtain(now, now + step * 30L, action, x, y + boundedDistance * minOf(step, 10) / 10, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
            SystemClock.sleep(30)
        }
    }
    private fun click(label: String) {
        var labelNode: AccessibilityNodeInfo? = null
        waitUntil("visible $label") { findLabel(label)?.also { labelNode = it } != null }
        val node = requireNotNull(labelNode)
        var clickable: AccessibilityNodeInfo? = node
        while (clickable != null && !clickable.isClickable) clickable = clickable.parent
        assertTrue("Disabled control: $label", clickable?.isEnabled ?: node.isEnabled)
        if (clickable?.performAction(AccessibilityNodeInfo.ACTION_CLICK) != true) {
            val rect = bounds(node)
            assertFalse("Empty bounds: $label", rect.isEmpty)
            val now = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, rect.centerX().toFloat(), rect.centerY().toFloat(), 0)
            val up = MotionEvent.obtain(now, now + 80, MotionEvent.ACTION_UP, rect.centerX().toFloat(), rect.centerY().toFloat(), 0)
            down.source = InputDevice.SOURCE_TOUCHSCREEN
            up.source = InputDevice.SOURCE_TOUCHSCREEN
            try {
                assertTrue(instrumentation.uiAutomation.injectInputEvent(down, true))
                assertTrue(instrumentation.uiAutomation.injectInputEvent(up, true))
            } finally { down.recycle(); up.recycle() }
        }
        settle()
    }
    private fun findLabel(label: String): AccessibilityNodeInfo? = findNode {
        !it.isEditable && (it.text?.toString()?.lineSequence()?.any { line -> line == label } == true || it.contentDescription?.toString() == label)
    }
    private fun findNode(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (android.os.Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
        fun find(node: AccessibilityNodeInfo?, refresh: Boolean): AccessibilityNodeInfo? {
            if (node == null || (refresh && !node.refresh())) return null
            if (node.isVisibleToUser && predicate(node)) return node
            for (index in 0 until node.childCount) find(node.getChild(index), refresh)?.let { return it }
            return null
        }
        val cached = find(instrumentation.uiAutomation.rootInActiveWindow, refresh = false)
        val cachedDescription = cached?.let { "${it.text?.toString()?.take(120)} ${bounds(it)}" }
        // API 31 has no UiAutomation.clearCache(). Refresh each node before reading its
        // children as well as its text/bounds; refreshing only the root retains stale children.
        val fresh = find(instrumentation.uiAutomation.rootInActiveWindow, refresh = true)
        val freshDescription = fresh?.let { "${it.text?.toString()?.take(120)} ${bounds(it)}" }
        if (cachedDescription != freshDescription) report("fresh tree: cached=$cachedDescription fresh=$freshDescription")
        return fresh
    }
    private fun settle() { runCatching { instrumentation.uiAutomation.waitForIdle(150, 1500) } }
    private fun waitUntil(label: String, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 15000
        while (SystemClock.uptimeMillis() < end) {
            if (condition()) return
            SystemClock.sleep(100)
        }
        error("Timed out: $label")
    }
    private fun capture(name: String) {
        instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
            File(evidenceDir, "$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
        val tree = StringBuilder()
        fun append(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null) return
            tree.append("  ".repeat(depth)).append(node.className).append(" text=").append(node.text)
                .append(" desc=").append(node.contentDescription).append(" bounds=").append(bounds(node))
                .append(" clickable=").append(node.isClickable).append(" actions=").append(node.actionList)
                .append(" scroll=").append(node.isScrollable).append(" editable=").append(node.isEditable).append('\n')
            for (index in 0 until node.childCount) append(node.getChild(index), depth + 1)
        }
        append(instrumentation.uiAutomation.rootInActiveWindow, 0)
        File(evidenceDir, "$name.txt").writeText(tree.toString())
        if (name.endsWith("failure")) {
            val fresh = StringBuilder()
            fun appendFresh(node: AccessibilityNodeInfo?, depth: Int) {
                if (node == null || !node.refresh()) return
                fresh.append("  ".repeat(depth)).append(node.className).append(" text=").append(node.text)
                    .append(" bounds=").append(bounds(node)).append(" scroll=").append(node.isScrollable).append('\n')
                for (index in 0 until node.childCount) appendFresh(node.getChild(index), depth + 1)
            }
            appendFresh(instrumentation.uiAutomation.rootInActiveWindow, 0)
            File(evidenceDir, "$name-refreshed.txt").writeText(fresh.toString())
        }
    }
    private fun report(text: String) {
        instrumentation.sendStatus(0, Bundle().apply { putString("stream", "QueryBackDeviceTest: $text\n") })
    }
}
