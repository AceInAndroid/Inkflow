package com.aceinandroid.inkflow.ui.reader

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.net.Uri
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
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
import com.aceinandroid.inkflow.core.ReaderEngineMode
import com.aceinandroid.inkflow.ui.theme.InkflowTheme
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReaderCrossPageSelectionDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val ui get() = instrumentation.uiAutomation
    private val target get() = instrumentation.targetContext
    private val line = "ink lantern sky"
    private val run = UUID.randomUUID().toString()
    private val evidence by lazy { File(target.getExternalFilesDir(null), "reader-extend/$run").apply { mkdirs() } }

    @Test fun extendRetractAndReextendPersistsExactCrossPageHighlight() {
        val context = ReaderStabilityContext(target, File(target.cacheDir, "gesture-$run"))
        val store = BookStore(context)
        var scenario: ActivityScenario<MainActivity>? = null
        try {
            val book = store.import(Uri.fromFile(fixture(context.cacheDir)))
            val chapter = BookParser.inspect(book.file, book.title).chapters.single()
            val body = BookParser.readEpubText(book.file, chapter)
            assertTrue(body.text.startsWith(line))
            ReaderControlsStore(context).setReaderEngineMode(ReaderEngineMode.NATIVE_PAGED)
            ReaderAppearanceStore(context).save(ReaderAppearance(font = ReaderFont.MONOSPACE))
            fun open() = ActivityScenario.launch(MainActivity::class.java).also { activity ->
                scenario = activity
                activity.onActivity { host -> host.setContent {
                    CompositionLocalProvider(LocalContext provides context) {
                        InkflowTheme { ReaderScreen(book, store, remember { SnackbarHostState() }, 0, {}) }
                    }
                } }
                await("reader body") { page(1) != null }
            }
            open()
            val metrics = context.resources.displayMetrics
            val cell = Paint().apply { typeface = Typeface.MONOSPACE; textSize = 18 * metrics.scaledDensity }.measureText("m")
            fun wordTouch(hold: Long = 50) {
                val rect = bounds(requireNotNull(page(1)))
                touch(rect.left + cell * 7, rect.top + 12 * metrics.density, hold)
            }
            wordTouch(ViewConfiguration.getLongPressTimeout() + 250L)
            val controls = label(target.getString(R.string.migration_selection_start))
            val viewport = bounds(requireNotNull(page(1)))
            val y = controls.exactCenterY()
            repeat(3) { touch(viewport.right * .93f, y, toX = viewport.left * 1.2f) }
            val extend = R.string.migration_selection_extend
            val retract = R.string.migration_selection_retract
            capture("01-word-controls")
            tap(extend)
            await("page two after extend") { page(2) != null }
            // Read the independent navigation cursor. Page three starts exactly where page two ends.
            fun cursorAfter(previous: Int): Int {
                var offset = -1
                await("persisted page cursor beyond $previous") {
                    offset = body.offsetForCfi(store.all().single { it.id == book.id }.cfi) ?: -1
                    offset > previous
                }
                return offset
            }
            val secondStart = cursorAfter(11)
            capture("02-extended")
            tap(extend)
            await("page three after second extend") { page(3) != null }
            val end = cursorAfter(secondStart)
            assertTrue(end < body.text.length)
            tap(retract)
            await("page two after first retract") { page(2) != null }
            tap(retract)
            await("page one after retract") { page(1) != null }
            // Both drops must be back around the original word, including its original end.
            val rect = bounds(requireNotNull(page(1)))
            await("restored handles around lantern") {
                val bitmap = requireNotNull(ui.takeScreenshot())
                try {
                    fun dark(col: Int) = android.graphics.Color.green(bitmap.getPixel((rect.left + col * cell).toInt(),
                        (rect.top + 29 * metrics.density).toInt())) < 100
                    dark(4) && !dark(7) && dark(11)
                } finally { bitmap.recycle() }
            }
            capture("03-retracted")
            tap(extend)
            await("page two after re-extension") { page(2) != null }
            assertTrue(store.annotations(book.id).isEmpty())
            tap(R.string.highlight)
            await("one persisted highlight") { store.annotations(book.id).size == 1 }
            val saved = store.annotations(book.id).single()
            val quote = body.text.substring(4, end)
            assertTrue(saved.id > 0)
            assertEquals(quote, saved.content)
            assertEquals("highlight", saved.type)
            assertEquals(body.rangeCfiAt(requireNotNull(chapter.baseCfi), 4, end), saved.cfi)
            File(evidence, "annotation.txt").writeText("pageTwo=[$secondStart,$end)\n$saved")
            capture("04-saved")
            scenario!!.close()
            open()
            wordTouch()
            label(target.getString(R.string.edit_annotation))
            label(quote)
            capture("05-reopened")
        } catch (failure: Throwable) {
            runCatching { capture("failure") }.exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
        } finally {
            scenario?.close()
            store.close()
            val preferences = File(context.root, "preference-names.txt")
            if (preferences.isFile) preferences.readLines().distinct().forEach { name ->
                check(name.startsWith(context.root.name + "-"))
                target.deleteSharedPreferences(name)
            }
            context.root.deleteRecursively()
        }
    }

    private fun page(number: Int) = node { it.contentDescription?.toString()?.matches(Regex("Chapter 1, $number/[0-9]+")) == true }
    private fun tap(id: Int) {
        val rect = label(target.getString(id))
        touch(rect.exactCenterX(), rect.exactCenterY())
    }
    private fun bounds(node: AccessibilityNodeInfo) = Rect().also(node::getBoundsInScreen)
    private fun label(text: String): Rect {
        var result: Rect? = null
        await("visible $text") { result = node { it.text?.toString() == text }?.let(::bounds); result != null }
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
        try { File(evidence, "$stage.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        finally { bitmap.recycle() }
        File(evidence, "$stage.txt").bufferedWriter().use { out ->
            node { out.appendLine("${it.text} | ${it.contentDescription} | ${bounds(it)} | ${it.textSelectionStart},${it.textSelectionEnd}"); false }
        }
    }
    private fun fixture(dir: File) = File(dir, "Gesture.epub").apply {
        ZipOutputStream(outputStream()).use { zip ->
            fun entry(path: String, value: String) {
                zip.putNextEntry(ZipEntry(path)); zip.write(value.toByteArray()); zip.closeEntry()
            }
            entry("META-INF/container.xml", """<container><rootfiles><rootfile full-path="book.opf"/></rootfiles></container>""")
            entry("book.opf", """<package xmlns="http://www.idpf.org/2007/opf" version="2.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Gesture</dc:title></metadata><manifest><item id="page" href="page.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="page"/></spine></package>""")
            entry("page.xhtml", """<html xmlns="http://www.w3.org/1999/xhtml"><body><p>$line</p>${(1..80).joinToString("") { "<p>Row $it by the water.</p>" }}</body></html>""")
        }
    }
}
