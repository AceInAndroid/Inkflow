package com.aceinandroid.inkflow.ui.reader

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.net.Uri
import android.os.SystemClock
import android.util.TypedValue
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextRange
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aceinandroid.inkflow.BookParser
import com.aceinandroid.inkflow.BookStore
import com.aceinandroid.inkflow.MainActivity
import com.aceinandroid.inkflow.R
import com.aceinandroid.inkflow.ReaderAppearance
import com.aceinandroid.inkflow.ReaderAppearanceStore
import com.aceinandroid.inkflow.ReaderControlsStore
import com.aceinandroid.inkflow.ReaderFont
import com.aceinandroid.inkflow.ReaderStabilityContext
import com.aceinandroid.inkflow.ai.NativeAiCostRepository
import com.aceinandroid.inkflow.ai.NativeAiStore
import com.aceinandroid.inkflow.core.AiProviderConfig
import com.aceinandroid.inkflow.core.ReaderEngineMode
import com.aceinandroid.inkflow.ui.theme.InkflowTheme
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the explicit controls on the actual E-INK reader; edge dwell is disabled by policy. */
@RunWith(AndroidJUnit4::class)
class ReaderEinkCrossPageSelectionDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val ui get() = instrumentation.uiAutomation
    private val target get() = instrumentation.targetContext
    private val run = UUID.randomUUID().toString()
    private val evidence by lazy {
        File(target.getExternalFilesDir(null), "reader-eink-extend/$run").apply { mkdirs() }
    }

    @Test fun einkExplicitExtendRetractAndReextendPersistsExactHighlightWithoutModel() {
        val context = ReaderStabilityContext(target, File(target.cacheDir, "eink-selection-$run"))
        var store = BookStore(context)
        var scenario: ActivityScenario<MainActivity>? = null
        val requests = AtomicInteger()
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val listener = thread(isDaemon = true, name = "eink-selection-model-canary") {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use {
                    requests.incrementAndGet()
                    runCatching {
                        it.getOutputStream().write(
                            "HTTP/1.1 500 Unexpected model call\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    }
                }
            }
        }
        try {
            val controls = ReaderControlsStore(context)
            controls.setReaderEngineMode(ReaderEngineMode.NATIVE_PAGED)
            controls.setEInkEnabled(true)
            val eInk = controls.eInkConfig()
            assertTrue(eInk.enabled && eInk.highContrast && eInk.disableAnimations && eInk.largeTouchTargets)
            assertFalse("Explicit selection must work with optional edge dwell off", controls.edgeSelectionEnabled())
            ReaderAppearanceStore(context).save(ReaderAppearance(font = ReaderFont.MONOSPACE))
            NativeAiStore(context).saveConfig(AiProviderConfig(
                baseUrl = "http://127.0.0.1:${server.localPort}/v1",
                apiKey = "eink-selection-canary-key", model = "eink-selection-canary"))
            assertEquals("eink-selection-canary", NativeAiStore(context).loadConfig().model)
            fun assertNoModel(stage: String) {
                assertEquals("$stage must make zero HTTP model calls", 0, requests.get())
                val costs = NativeAiCostRepository(context).read()
                assertEquals("$stage must record zero gateway transport attempts", 0, costs.attemptHealth.observed)
                assertFalse("Attempt journal must be readable", costs.attemptHealth.unreadable)
                assertFalse("Attempt accounting must not fail", costs.attemptHealth.writeFailed)
                assertTrue("$stage must not record model usage", costs.records.isEmpty())
            }
            assertNoModel("Before opening")
            val book = store.import(Uri.fromFile(fixture(context.cacheDir)))
            val chapter = BookParser.inspect(book.file, book.title).chapters.single()
            val body = BookParser.readEpubText(book.file, chapter)
            assertTrue(body.text.startsWith("ink lantern sky"))
            val baseCfi = requireNotNull(chapter.baseCfi)
            fun open() {
                val opened = ActivityScenario.launch(MainActivity::class.java)
                scenario = opened
                opened.onActivity { host ->
                    host.setContent {
                        CompositionLocalProvider(LocalContext provides context) {
                            InkflowTheme(eInkConfig = controls.eInkConfig()) {
                                ReaderScreen(book, store, remember { SnackbarHostState() }, 0, {})
                            }
                        }
                    }
                }
                await("reader page one") { page(1) != null }
            }
            open()
            val metrics = context.resources.displayMetrics
            val cell = Paint().apply {
                typeface = Typeface.MONOSPACE
                textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 18f, metrics)
            }.measureText("m")
            fun wordTouch(holdMs: Long = 50) {
                val rect = bounds(requireNotNull(page(1)))
                touch(rect.left + cell * 7, rect.top + 12 * metrics.density, holdMs)
            }
            wordTouch(ViewConfiguration.getLongPressTimeout() + 250L)
            assertSelection(requireNotNull(scenario), 1, 4, 11)
            // The control row scrolls independently of the body and the primary action capsule.
            val row = label(target.getString(R.string.migration_selection_start))
            val viewport = bounds(requireNotNull(page(1)))
            repeat(3) {
                touch(viewport.right * .93f, row.exactCenterY(), toX = viewport.left * 1.2f)
            }
            capture("01-eink-word-controls")
            tap(R.string.migration_selection_extend)
            await("page two after explicit extend") { page(2) != null }
            fun cursorAfter(previous: Int): Int {
                var offset = -1
                await("persisted navigation cursor beyond $previous") {
                    offset = body.offsetForCfi(store.all().single { it.id == book.id }.cfi) ?: -1
                    offset > previous
                }
                return offset
            }
            val secondStart = cursorAfter(11)
            tap(R.string.migration_selection_extend)
            await("page three after second explicit extend") { page(3) != null }
            // The separately persisted page-three cursor is the exclusive end of page two.
            val secondEnd = cursorAfter(secondStart)
            assertTrue("Fixture must extend beyond page two", secondEnd < body.text.length)
            capture("02-eink-extended")
            tap(R.string.migration_selection_retract)
            assertSelection(requireNotNull(scenario), 2, 4, secondEnd)
            tap(R.string.migration_selection_retract)
            assertSelection(requireNotNull(scenario), 1, 4, 11)
            capture("03-eink-retracted")
            assertTrue("Expansion and retraction alone must not save annotations", store.annotations(book.id).isEmpty())
            tap(R.string.migration_selection_extend)
            assertSelection(requireNotNull(scenario), 2, 4, secondEnd)
            assertNoModel("Selection expansion and retraction")
            tap(R.string.highlight)
            await("one persisted cross-page highlight") { store.annotations(book.id).size == 1 }
            val saved = store.annotations(book.id).single()
            val quote = body.text.substring(4, secondEnd)
            assertTrue(saved.id > 0)
            assertEquals("highlight", saved.type)
            assertEquals(quote, saved.content)
            assertEquals(body.rangeCfiAt(baseCfi, 4, secondEnd), saved.cfi)
            File(evidence, "annotation.txt").writeText("pageTwo=[$secondStart,$secondEnd)\n$saved")
            capture("04-eink-saved")
            scenario!!.close()
            scenario = null
            store.close()
            store = BookStore(context)
            assertEquals("Highlight must survive reopening the database", saved, store.annotations(book.id).single())
            open()
            wordTouch()
            label(target.getString(R.string.edit_annotation))
            label(quote)
            capture("05-eink-reopened")
            scenario!!.close()
            scenario = null
            instrumentation.waitForIdleSync()
            assertNoModel("Highlight persistence and reader reopening")
        } catch (failure: Throwable) {
            runCatching { capture("failure") }.exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
        } finally {
            scenario?.close()
            server.close()
            listener.join(1000)
            store.close()
            val names = File(context.root, "preference-names.txt")
            if (names.isFile) names.readLines().distinct().forEach { name ->
                check(name.startsWith(context.root.name + "-"))
                target.deleteSharedPreferences(name)
            }
            context.root.deleteRecursively()
        }
    }

    private fun page(number: Int) = node {
        it.contentDescription?.toString()?.matches(Regex("Chapter 1, $number/[0-9]+")) == true
    }

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    private fun assertSelection(scenario: ActivityScenario<MainActivity>, pageNumber: Int, start: Int, end: Int) {
        // Android accessibility omits ranges on this non-editable canvas. Read the same public
        // Compose semantics used by the reader performance tests, on the activity's main thread.
        fun find(node: SemanticsNode): TextRange? {
            if (node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any {
                    it.matches(Regex("Chapter 1, $pageNumber/[0-9]+"))
                }) return node.config.getOrNull(SemanticsProperties.TextSelectionRange)
            return node.children.firstNotNullOfOrNull(::find)
        }
        fun visit(view: View): TextRange? {
            if (view is ViewRootForTest && view.isShown && !view.hasPendingMeasureOrLayout) {
                find(view.semanticsOwner.unmergedRootSemanticsNode)?.let { return it }
            }
            if (view is ViewGroup) for (index in 0 until view.childCount) {
                visit(view.getChildAt(index))?.let { return it }
            }
            return null
        }
        await("page $pageNumber with exact selection [$start,$end)") {
            var actual: TextRange? = null
            scenario.onActivity { actual = visit(it.window.decorView) }
            actual == TextRange(start, end)
        }
    }

    private fun tap(id: Int) {
        val rect = label(target.getString(id))
        touch(rect.exactCenterX(), rect.exactCenterY())
    }

    private fun bounds(node: AccessibilityNodeInfo) = Rect().also(node::getBoundsInScreen)

    private fun label(text: String): Rect {
        var result: Rect? = null
        await("visible $text") {
            result = node { it.text?.toString() == text }?.let(::bounds)
            result != null
        }
        return requireNotNull(result)
    }

    private fun node(matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        fun visit(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (n == null || !n.refresh()) return null
            if (n.isVisibleToUser && matches(n)) return n
            for (i in 0 until n.childCount) visit(n.getChild(i))?.let { return it }
            return null
        }
        return visit(ui.rootInActiveWindow)
    }

    private fun await(label: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15000
        while (!condition()) {
            check(SystemClock.uptimeMillis() < deadline) { "Timed out waiting for $label" }
            SystemClock.sleep(80)
        }
    }

    private fun touch(x: Float, y: Float, holdMs: Long = 50, toX: Float = x) {
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, at: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, at, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { assertTrue(ui.injectInputEvent(event, true)) } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, x)
        SystemClock.sleep(holdMs)
        if (toX != x) for (i in 1..12) {
            send(MotionEvent.ACTION_MOVE, x + (toX - x) * i / 12)
            SystemClock.sleep(16)
        }
        send(MotionEvent.ACTION_UP, toX)
    }

    private fun capture(stage: String) {
        val bitmap = requireNotNull(ui.takeScreenshot())
        try {
            File(evidence, "$stage.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally { bitmap.recycle() }
        File(evidence, "$stage.txt").bufferedWriter().use { out ->
            node {
                out.appendLine("${it.text} | ${it.contentDescription} | ${bounds(it)} | ${it.textSelectionStart},${it.textSelectionEnd}")
                false
            }
        }
    }

    private fun fixture(dir: File) = File(dir, "EinkSelection.epub").apply {
        ZipOutputStream(outputStream()).use { zip ->
            fun entry(path: String, value: String) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(value.toByteArray())
                zip.closeEntry()
            }
            entry("META-INF/container.xml", """<container><rootfiles><rootfile full-path="book.opf"/></rootfiles></container>""")
            entry("book.opf", """<package xmlns="http://www.idpf.org/2007/opf" version="2.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Eink Selection</dc:title></metadata><manifest><item id="page" href="page.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="page"/></spine></package>""")
            entry("page.xhtml", """<html xmlns="http://www.w3.org/1999/xhtml"><body><p>ink lantern sky</p>${(1..80).joinToString("") { "<p>Row $it by the water.</p>" }}</body></html>""")
        }
    }
}
