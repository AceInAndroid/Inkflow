package com.aceinandroid.inkflow

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.aceinandroid.inkflow.ui.reader.NativePagedReaderCanvas
import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Device work is opt-in and must be scheduled by the parent. Uses the already-existing isolated
 * NativeReaderStabilityRunner, not the user's default Application/library composition. No manifest
 * or production Activity changes. Invoke with that runner and -e exerciseFragmentRenderer true
 * -e class com.aceinandroid.inkflow.NativeEpubFragmentRendererDeviceTest.
 */
@RunWith(AndroidJUnit4::class)
class NativeEpubFragmentRendererDeviceTest {
    private val html = "<table><tr><th>项目 A</th><th>Value</th></tr><tr><td>甲乙丙</td><td>42</td></tr></table>"
    private fun request(style: NativeEpubFragmentStyle = NativeEpubFragmentStyle(), width: Int = 480,
                        source: String = html) = NativeEpubFragmentRequest("a".repeat(64), "synthetic-table", source, width, style)

    private fun withHost(test: suspend (MainActivity, ViewGroup) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("exerciseFragmentRenderer") == "true")
        check(instrumentation is NativeReaderStabilityRunner) { "isolated_runner_required" }
        val bootstrap = ReaderStabilityMount.bootstrap
        ReaderStabilityMount.mount = { activity -> activity.setContentView(FrameLayout(activity)) }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var activity: MainActivity
                scenario.onActivity { activity = it }
                instrumentation.waitForIdleSync()
                runBlocking(Dispatchers.Default) {
                    val root = withContext(Dispatchers.Main.immediate) { activity.window.decorView as ViewGroup }
                    val count = withContext(Dispatchers.Main.immediate) { root.childCount }
                    try { test(activity, root) } finally {
                        withContext(Dispatchers.Main.immediate) { assertEquals("offscreen_host_leaked", count, root.childCount) }
                    }
                }
            }
        } finally {
            ReaderStabilityMount.mount = null
            // Only this runner's disposable Application data/preferences; never clear global jobs.
            val names = File(bootstrap.root, "preference-names.txt")
            if (names.isFile) names.readLines().distinct().forEach { name ->
                check(name.startsWith(bootstrap.root.name + "-"))
                bootstrap.baseContext.deleteSharedPreferences(name)
            }
            bootstrap.root.deleteRecursively()
        }
    }

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    @Test fun nativePaginationReinsertsTableAndPreservesCanonicalAnchorsThroughReflow() = withHost { activity, root ->
        val parsed = EpubText.fromHtml("<html><body><p>Before the table.</p>$html<p>After the table.</p></body></html>")
        val canonical = parsed.text
        val cfis = (0..canonical.length).map { parsed.cfiAt("epubcfi(/6/2)", it) }
        val appearance = mutableStateOf(ReaderAppearance(fontSize = 16))
        val width = mutableStateOf(320)
        val dialog = java.util.concurrent.atomic.AtomicBoolean()
        val selectionChanges = java.util.concurrent.atomic.AtomicInteger()
        val layout = java.util.concurrent.atomic.AtomicReference<com.aceinandroid.inkflow.core.PaginationSummary?>()
        withContext(Dispatchers.Main.immediate) {
            activity.setContent {
                MaterialTheme {
                    NativePagedReaderCanvas("Synthetic table", 0, 1, canonical, parsed, emptyList(),
                        appearance.value, FontFamily.Default, 0, null,
                        onPaginationReady = { layout.set(it) }, onPageChange = {}, onNextChapter = {},
                        onPreviousChapter = {}, onToggleChrome = {}, onSelectionChange = { if (it != null) selectionChanges.incrementAndGet() },
                        modifier = Modifier.width(width.value.dp).fillMaxHeight(),
                        file = File(activity.cacheDir, "synthetic-table.epub"),
                        chapter = Chapter("chapter.xhtml", "Synthetic table", "epubcfi(/6/2)"),
                        onImageDialogVisibilityChanged = { dialog.set(it) })
                }
            }
        }
        fun find(node: SemanticsNode, predicate: (SemanticsNode) -> Boolean): SemanticsNode? =
            if (predicate(node)) node else node.children.firstNotNullOfOrNull { find(it, predicate) }
        fun visit(view: View, predicate: (SemanticsNode) -> Boolean): SemanticsNode? {
            if (view is ViewRootForTest) find(view.semanticsOwner.unmergedRootSemanticsNode, predicate)?.let { return it }
            if (view is ViewGroup) for (index in 0 until view.childCount) visit(view.getChildAt(index), predicate)?.let { return it }
            return null
        }
        suspend fun awaitTable(expectedWidthDp: Int) {
            kotlinx.coroutines.withTimeout(20_000) {
                while (true) {
                    val ready = withContext(Dispatchers.Main.immediate) {
                        visit(root) { it.config.getOrNull(SemanticsProperties.ContentDescription)
                            ?.contains(activity.getString(R.string.inkflow_table_image)) == true &&
                            kotlin.math.abs(it.boundsInWindow.width - (expectedWidthDp - 40) * activity.resources.displayMetrics.density) <= 2 } != null &&
                            visit(root) { it.config.getOrNull(SemanticsProperties.EditableText)?.text == canonical } != null
                    }
                    if (ready) break
                    kotlinx.coroutines.delay(50)
                }
            }
        }
        awaitTable(320)
        assertEquals(canonical.length, layout.get()!!.totalLength)
        withContext(Dispatchers.Main.immediate) {
            appearance.value = appearance.value.copy(palette = ReaderPalette.DARK)
            width.value = 280
        }
        awaitTable(280)
        // Real long press and selection-mode drag inside the rendered bitmap must not
        // manufacture character coordinates from its single original-range placeholder.
        val target = withContext(Dispatchers.Main.immediate) {
            visit(root) { it.config.getOrNull(SemanticsProperties.ContentDescription)
                ?.contains(activity.getString(R.string.inkflow_table_image)) == true }!!.boundsInWindow
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        fun pointer(action: Int, down: Long, x: Float, y: Float) {
            val event = android.view.MotionEvent.obtain(down, android.os.SystemClock.uptimeMillis(), action, x, y, 0)
            try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
        }
        val x = target.left + target.width * .25f
        val y = target.top + target.height * .25f
        var down = android.os.SystemClock.uptimeMillis()
        pointer(android.view.MotionEvent.ACTION_DOWN, down, x, y)
        kotlinx.coroutines.delay(android.view.ViewConfiguration.getLongPressTimeout().toLong() + 150)
        pointer(android.view.MotionEvent.ACTION_UP, down, x, y)
        kotlinx.coroutines.delay(100)
        assertEquals("table_long_press_created_character_selection", 0, selectionChanges.get())
        if (dialog.get()) {
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            kotlinx.coroutines.withTimeout(5_000) { while (dialog.get()) kotlinx.coroutines.delay(25) }
        }
        awaitTable(280)
        down = android.os.SystemClock.uptimeMillis()
        pointer(android.view.MotionEvent.ACTION_DOWN, down, x, y)
        pointer(android.view.MotionEvent.ACTION_MOVE, down, x + target.width * .3f, y + 8)
        pointer(android.view.MotionEvent.ACTION_UP, down, x + target.width * .3f, y + 8)
        kotlinx.coroutines.delay(100)
        assertEquals("table_drag_created_character_selection", 0, selectionChanges.get())
        assertEquals(canonical, parsed.text)
        assertEquals(cfis, (0..canonical.length).map { parsed.cfiAt("epubcfi(/6/2)", it) })
        withContext(Dispatchers.Main.immediate) {
            val image = visit(root) { it.config.getOrNull(SemanticsProperties.ContentDescription)
                ?.contains(activity.getString(R.string.inkflow_table_image)) == true }!!
            // The Image's parent owns the actual accessibility click; no coordinate-to-cell selection.
            var clickable: SemanticsNode? = image
            while (clickable != null && clickable.config.getOrNull(SemanticsActions.OnClick) == null) clickable = clickable.parent
            assertNotNull("table_zoom_action_missing", clickable)
            assertEquals(true, clickable!!.config[SemanticsActions.OnClick].action!!.invoke())
        }
        assertTrue("table_zoom_not_opened", dialog.get())
    }

    @Test fun actualWebViewPixelsMatchWidthThemeAndPrivatePngCache() = withHost { activity, _ ->
        val renderer = NativeEpubFragmentRenderer()
        val firstResult = renderer.render(activity, request())
        val first = firstResult as? NativeEpubFragmentResult.Success
        val diagnostic = when (firstResult) {
            is NativeEpubFragmentResult.Failed -> firstResult.reason.name
            is NativeEpubFragmentResult.Unsupported -> firstResult.reason.name
            is NativeEpubFragmentResult.Success -> "SUCCESS"
        }
        assertNotNull("first_render_failed:$diagnostic", first)
        first!!
        var second: NativeEpubFragmentResult.Success? = null
        var dark: NativeEpubFragmentResult.Success? = null
        var narrower: NativeEpubFragmentResult.Success? = null
        try {
            assertFalse(first.cacheHit)
            assertEquals(480, first.bitmap.width)
            assertTrue(first.bitmap.height in 2..4_096)
            assertTablePixels(first.bitmap, NativeEpubFragmentStyle())
            second = renderer.render(activity, request()) as? NativeEpubFragmentResult.Success
            assertNotNull("cache_render_failed", second)
            assertTrue(second!!.cacheHit)
            assertEquals(first.key, second.key)
            assertTrue(first.bitmap.sameAs(second.bitmap))
            val darkStyle = NativeEpubFragmentStyle(backgroundArgb = 0xff101010.toInt(), foregroundArgb = 0xffeeeeee.toInt(),
                borderArgb = 0xffaaaaaa.toInt(), font = NativeEpubFragmentFont.SANS_SERIF, fontScale = 1.2f)
            dark = renderer.render(activity, request(darkStyle)) as? NativeEpubFragmentResult.Success
            assertNotNull("dark_render_failed", dark)
            assertNotEquals(first.key, dark!!.key)
            assertTablePixels(dark.bitmap, darkStyle)
            narrower = renderer.render(activity, request(width = 320)) as? NativeEpubFragmentResult.Success
            assertNotNull("width_render_failed", narrower)
            assertEquals(320, narrower!!.bitmap.width)
            assertNotEquals(first.key, narrower.key)
        } finally {
            listOfNotNull(first, second, dark, narrower).forEach { it.bitmap.recycle() }
        }
    }

    @Test fun rejectsResourcesAndMathWithoutMountingAWebView() = withHost { activity, root ->
        val renderer = NativeEpubFragmentRenderer()
        val before = withContext(Dispatchers.Main.immediate) { root.childCount }
        val unsafe = renderer.render(activity, request(source = "<table><tr><td><img src='http://127.0.0.1:1/never'/></td></tr></table>"))
        assertTrue(unsafe is NativeEpubFragmentResult.Unsupported)
        val math = renderer.render(activity, NativeEpubFragmentRequest("a".repeat(64), "math", "<math><mi>x</mi></math>", 480,
            kind = NativeEpubFragmentKind.MATH)) as NativeEpubFragmentResult.Unsupported
        assertEquals(NativeEpubFragmentUnsupported.MATH, math.reason)
        withContext(Dispatchers.Main.immediate) { assertEquals(before, root.childCount) }
    }

    @Test fun cancellationAfterWebViewAttachmentDestroysItsOnlyHost() = withHost { activity, root ->
        kotlinx.coroutines.coroutineScope {
            lateinit var render: Job
            val listener = object : ViewGroup.OnHierarchyChangeListener {
                override fun onChildViewAdded(parent: View?, child: View?) {
                    if (child is ViewGroup && (0 until child.childCount).any { child.getChildAt(it) is WebView }) {
                        render.cancel() // Deterministic cancellation while the renderer owns a real WebView.
                    }
                }
                override fun onChildViewRemoved(parent: View?, child: View?) = Unit
            }
            render = launch(start = CoroutineStart.LAZY) {
                    val result = NativeEpubFragmentRenderer().render(activity, request())
                    if (result is NativeEpubFragmentResult.Success) result.bitmap.recycle()
                fail("external_cancellation_was_swallowed")
            }
            withContext(Dispatchers.Main.immediate) { root.setOnHierarchyChangeListener(listener) }
            try {
                render.start()
                render.join()
                assertTrue("webview_attachment_not_observed", render.isCancelled)
            } finally {
                render.cancelAndJoin()
                withContext(Dispatchers.Main.immediate) { root.setOnHierarchyChangeListener(null) }
            }
        }
    }

    private fun assertTablePixels(bitmap: Bitmap, style: NativeEpubFragmentStyle) {
        val row = IntArray(bitmap.width)
        var backgrounds = 0
        var ink = 0
        val glyphsPerCell = IntArray(4)
        assertNotEquals(style.foregroundArgb, style.borderArgb)
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
            backgrounds += row.count { it == style.backgroundArgb }
            ink += row.count { it != style.backgroundArgb }
            for (x in row.indices) if (row[x] == style.foregroundArgb) {
                // Four text-bearing cell interiors; border-only bitmaps cannot satisfy this.
                glyphsPerCell[(if (y >= bitmap.height / 2) 2 else 0) + (if (x >= bitmap.width / 2) 1 else 0)]++
            }
        }
        assertTrue("missing_background_pixels", backgrounds > 0)
        assertTrue("blank_bitmap", ink > 0)
        glyphsPerCell.forEachIndexed { cell, count -> assertTrue("missing_cell_${cell}_glyph_pixels", count >= 3) }
    }
}
