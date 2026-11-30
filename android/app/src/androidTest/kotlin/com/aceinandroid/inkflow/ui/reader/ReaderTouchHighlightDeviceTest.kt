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
class ReaderTouchHighlightDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val ui get() = instrumentation.uiAutomation
    private val target get() = instrumentation.targetContext
    private val line = "ink lantern sky"
    private val run = UUID.randomUUID().toString()
    private val evidence by lazy { File(target.getExternalFilesDir(null), "reader-touch/$run").apply { mkdirs() } }

    @Test fun longPressDragBothHandlesSaveAndReopenEpubHighlight() {
        val context = ReaderStabilityContext(target, File(target.cacheDir, "gesture-$run"))
        val store = BookStore(context)
        var scenario: ActivityScenario<MainActivity>? = null
        try {
            val book = store.import(Uri.fromFile(fixture(context.cacheDir)))
            val chapter = BookParser.inspect(book.file, book.title).chapters.single()
            val body = BookParser.readEpubText(book.file, chapter)
            assertEquals(line, body.text)
            ReaderControlsStore(context).setReaderEngineMode(ReaderEngineMode.NATIVE_PAGED)
            ReaderAppearanceStore(context).save(ReaderAppearance(font = ReaderFont.MONOSPACE))
            fun open() = ActivityScenario.launch(MainActivity::class.java).also { activity ->
                scenario = activity
                activity.onActivity { host -> host.setContent {
                    CompositionLocalProvider(LocalContext provides context) {
                        InkflowTheme { ReaderScreen(book, store, remember { SnackbarHostState() }, 0, {}) }
                    }
                } }
                await("reader body") { reader() != null }
            }
            open()
            val metrics = context.resources.displayMetrics
            val cell = Paint().apply { typeface = Typeface.MONOSPACE; textSize = 18 * metrics.scaledDensity }.measureText("m")
            fun x(column: Float) = bounds(requireNotNull(reader())).left + cell * column
            fun y(dp: Int) = bounds(requireNotNull(reader())).top + dp * metrics.density
            // With this single monospace line, each insertion boundary maps to a known column.
            // Probe the painted drops below the baseline, where there are no glyphs.
            fun selection(start: Int, end: Int, stage: String) {
                await("$stage painted endpoints [$start,$end)") {
                    val left = x(start.toFloat()).toInt() + 1
                    val right = x(end.toFloat()).toInt()
                    val row = y(29).toInt()
                    val bitmap = requireNotNull(ui.takeScreenshot())
                    try {
                        fun dark(at: Int) = android.graphics.Color.green(bitmap.getPixel(at, row)) < 100
                        dark(left) && dark(right) && !dark((left + right) / 2)
                    } finally { bitmap.recycle() }
                }
                capture(stage)
            }
            capture("01-page")
            touch(x(7f), y(12), holdMs = ViewConfiguration.getLongPressTimeout() + 250L)
            selection(4, 11, "02-long-press")
            touch(x(11f), y(29), toX = x(17f))
            selection(4, 15, "03-end-handle")
            touch(x(4f), y(29), toX = x(0.05f))
            selection(0, 15, "04-start-handle")
            assertTrue(store.annotations(book.id).isEmpty())
            val chip = label(target.getString(R.string.highlight))
            touch(chip.exactCenterX(), chip.exactCenterY())
            await("one persisted highlight") { store.annotations(book.id).size == 1 }
            val saved = store.annotations(book.id).single()
            assertTrue(saved.id > 0)
            assertEquals(line, saved.content)
            assertEquals("highlight", saved.type)
            assertEquals(body.rangeCfiAt(requireNotNull(chapter.baseCfi), 0, line.length), saved.cfi)
            File(evidence, "annotation.txt").writeText(saved.toString())
            capture("05-saved")
            scenario!!.close()
            open()
            touch(x(7f), y(12))
            label(target.getString(R.string.edit_annotation))
            label(line)
            capture("06-reopened")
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

    private fun reader() = node { it.contentDescription?.endsWith("1/1") == true && it.text?.contains(line) == true }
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
            entry("page.xhtml", """<html xmlns="http://www.w3.org/1999/xhtml"><body><p>$line</p></body></html>""")
        }
    }
}
