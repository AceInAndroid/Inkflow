package com.aceinandroid.inkflow.ui.reader

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.Color as AndroidColor
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.Window
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontFamily
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aceinandroid.inkflow.MainActivity
import com.aceinandroid.inkflow.ReaderAppearance
import com.aceinandroid.inkflow.core.EInkDisplayConfig
import com.aceinandroid.inkflow.core.PaginationSummary
import com.aceinandroid.inkflow.core.TextSelectionRange
import com.aceinandroid.inkflow.ui.theme.LocalEInkConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/** Drives the actual canvas, pagination and gesture session with a deterministic frame clock. */
@RunWith(AndroidJUnit4::class)
class ReaderPageTransitionDeviceTest {
    @Test fun slideAndCoverRenderTheRealOldAndNewPagesInBothDirections() {
        for (mode in listOf(ReaderPageTurnAnimation.SLIDE, ReaderPageTurnAnimation.COVER)) {
            Host(mode).use { host ->
                val first = host.capture()
                host.update { host.page.intValue = 1 } // External navigation: must remain static.
                val second = host.capture()
                assertDifferentText(first, second)
                host.update { host.page.intValue = 0 }
                assertPixels(first, host.capture())

                host.hardwareTurn(1)
                host.advance(100)
                assertPixels(combine(first, second, mode, forward = true), host.capture())
                host.assertOnlyCurrentPageIsAccessible()
                host.advance(100)
                assertPixels(second, host.capture())
                assertEquals("Rendering cannot write reading progress", emptyList<Int>(), host.touchTurns)

                host.hardwareTurn(0)
                host.advance(100)
                assertPixels(combine(second, first, mode, forward = false), host.capture())
                host.advance(100)
                assertPixels(first, host.capture())
                first.recycle()
                second.recycle()
            }
        }
    }

    @Test fun noneEInkAndReducedMotionRenderTheDestinationImmediately() {
        for ((mode, eInk, scale) in listOf(
            Triple(ReaderPageTurnAnimation.NONE, false, 1f),
            Triple(ReaderPageTurnAnimation.COVER, true, 1f),
            Triple(ReaderPageTurnAnimation.SLIDE, false, 0f),
        )) {
            Host(mode, eInk, scale).use { host ->
                host.update { host.page.intValue = 1 }
                val destination = host.capture()
                host.update { host.page.intValue = 0 }
                host.hardwareTurn(1)
                assertPixels(destination, host.capture())
                host.advance(100)
                assertPixels(destination, host.capture())
                destination.recycle()
            }
        }
    }

    @Test fun rapidTouchTurnsCancelObsoleteContentAndSelectionCancelsMotion() {
        Host(ReaderPageTurnAnimation.SLIDE).use { host ->
            host.update { host.page.intValue = 2 }
            val third = host.capture()
            host.update { host.page.intValue = 0 }
            host.tap(forward = true)
            host.advance(50)
            host.tap(forward = true)
            host.advance(200)
            assertEquals(listOf(1, 2), host.touchTurns)
            assertEquals(2, host.page.intValue)
            assertPixels(third, host.capture())
            host.assertOnlyCurrentPageIsAccessible()

            host.hardwareTurn(1)
            host.advance(50)
            host.update { host.selection.value = TextSelectionRange(0, 1) }
            val selected = host.capture()
            host.advance(100)
            assertPixels(selected, host.capture())
            assertEquals(1, host.page.intValue)

            host.update { host.selection.value = null; host.page.intValue = 0 }
            host.tap(forward = true)
            host.advance(50)
            host.update { host.page.intValue = 0 }
            host.tap(forward = true)
            host.advance(200)
            assertEquals("Returning to the source must discard the obsolete touch target",
                listOf(1, 2, 1, 1), host.touchTurns)
            assertEquals(1, host.page.intValue)
            third.recycle()
            selected.recycle()
        }
    }

    @Test fun externalJumpAndFontReflowCancelAnActiveTurnWithoutReplayingItsToken() {
        Host(ReaderPageTurnAnimation.COVER).use { host ->
            host.update { host.page.intValue = 1 }
            val second = host.capture()
            host.hardwareTurn(2)
            host.advance(50)
            host.update { host.page.intValue = 1 }
            assertPixels(second, host.capture())
            host.advance(100)
            assertPixels(second, host.capture())

            host.hardwareTurn(2)
            host.advance(50)
            val delivery = host.paginationDeliveries
            host.update { host.appearance.value = host.appearance.value.copy(fontSize = 25) }
            host.awaitLayoutAfter(delivery)
            val reflowed = host.capture()
            host.advance(100)
            assertPixels(reflowed, host.capture())
            assertEquals(emptyList<Int>(), host.touchTurns)
            second.recycle()
            reflowed.recycle()
        }
    }

    private fun combine(old: Bitmap, next: Bitmap, mode: ReaderPageTurnAnimation, forward: Boolean): Bitmap {
        val result = Bitmap.createBitmap(old.width, old.height, Bitmap.Config.ARGB_8888)
        val half = old.width / 2f
        Canvas(result).apply {
            when (mode) {
                ReaderPageTurnAnimation.SLIDE -> {
                    drawBitmap(old, if (forward) -half else half, 0f, null)
                    drawBitmap(next, if (forward) half else -half, 0f, null)
                }
                ReaderPageTurnAnimation.COVER -> if (forward) {
                    drawBitmap(old, 0f, 0f, null)
                    drawBitmap(next, half, 0f, null)
                } else {
                    drawBitmap(next, 0f, 0f, null)
                    drawBitmap(old, half, 0f, null)
                }
                ReaderPageTurnAnimation.NONE -> drawBitmap(next, 0f, 0f, null)
            }
        }
        return result
    }

    private fun assertDifferentText(a: Bitmap, b: Bitmap) {
        val left = pixels(a)
        val right = pixels(b)
        assertTrue("Fixture must draw distinct real pages", left.indices.count { left[it] != right[it] } > 200)
    }

    private fun assertPixels(expected: Bitmap, actual: Bitmap) {
        assertEquals(expected.width, actual.width)
        assertEquals(expected.height, actual.height)
        val left = pixels(expected)
        val right = pixels(actual)
        var ink = 0
        var different = 0
        for (i in left.indices) {
            // Compare text ink, so a blank/fake page cannot pass on its paper-colored area.
            if (AndroidColor.red(left[i]) < 160 || AndroidColor.red(right[i]) < 160) {
                ink++
                if (abs(AndroidColor.red(left[i]) - AndroidColor.red(right[i])) > 40) different++
            }
        }
        if (ink <= 200 || different >= ink * .12) {
            val directory = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "page-turn-diagnostics").apply { mkdirs() }
            val stamp = System.nanoTime()
            for ((label, bitmap) in listOf("expected" to expected, "actual" to actual)) {
                File(directory, "$stamp-$label.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                Log.e("ReaderPageTransitionTest", "$stamp-$label ${bitmap.width}x${bitmap.height} center=${bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)} config=${bitmap.config} colors=${bitmap.colorSpace}")
            }
        }
        assertTrue("Real glyph pixels must be present", ink > 200)
        assertTrue("Unexpected page content/position: $different of $ink ink pixels", different < ink * .12)
        actual.recycle()
    }

    private fun pixels(bitmap: Bitmap) = IntArray(bitmap.width * bitmap.height).also {
        bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }

    private class Host(mode: ReaderPageTurnAnimation, eInk: Boolean = false, motionScale: Float = 1f) : AutoCloseable {
        val page = mutableIntStateOf(0)
        val selection = mutableStateOf<TextSelectionRange?>(null)
        val touchTurns = mutableListOf<Int>()
        val appearance = mutableStateOf(ReaderAppearance(fontSize = 24, pageMargin = 0,
            paragraphSpacing = 0, showHeader = false, showFooter = false))
        var paginationDeliveries = 0
            private set
        private val source = (0..300).joinToString("\n") { "Line $it: " + "reader glyphs $it ".repeat(7) }
        private val token = mutableIntStateOf(0)
        private val instrumentation = InstrumentationRegistry.getInstrumentation()
        private val clock = BroadcastFrameClock()
        private val scale = object : MotionDurationScale { override val scaleFactor = motionScale }
        private lateinit var view: ComposeView
        private lateinit var window: Window
        private lateinit var scope: CoroutineScope
        private lateinit var recomposer: Recomposer
        private var time = 0L
        private var summary: PaginationSummary? = null
        private val scenario = ActivityScenario.launch(MainActivity::class.java)

        init {
            scenario.onActivity { activity ->
                window = activity.window
                scope = CoroutineScope(AndroidUiDispatcher.CurrentThread + clock + scale + SupervisorJob())
                recomposer = Recomposer(scope.coroutineContext)
                scope.launch { recomposer.runRecomposeAndApplyChanges() }
                view = ComposeView(activity).apply {
                    setParentCompositionContext(recomposer)
                    setContent {
                        CompositionLocalProvider(LocalEInkConfig provides EInkDisplayConfig(enabled = eInk)) {
                            MaterialTheme {
                                Box(Modifier.fillMaxSize().background(appearance.value.background)) {
                                    NativePagedReaderCanvas(
                                        chapterTitle = "R4 real page", chapterIndex = 0, totalChapters = 1,
                                        rawText = source,
                                        epubText = null, annotations = emptyList(), appearance = appearance.value,
                                        fontFamily = FontFamily.Default, currentPage = page.intValue,
                                        selection = selection.value,
                                        onPaginationReady = { summary = it; paginationDeliveries++ },
                                        onLayoutReflow = { target, _ -> page.intValue = target },
                                        onPageChange = { touchTurns += it; page.intValue = it },
                                        onNextChapter = {}, onPreviousChapter = {}, onToggleChrome = {},
                                        onSelectionChange = { selection.value = it }, pageTurnAnimation = mode,
                                        manualPageTurnToken = token.intValue,
                                    )
                                }
                            }
                        }
                    }
                }
                activity.setContentView(view)
            }
            awaitLayoutAfter(0)
            assertTrue("Actual paginator must produce at least three pages", (summary?.pageCount ?: 0) >= 3)
            advance(16)
        }

        fun awaitLayoutAfter(delivery: Int) {
            var attempts = 0
            while (paginationDeliveries <= delivery && attempts++ < 200) {
                advance(0)
                SystemClock.sleep(10)
            }
            assertTrue("Actual layout delivery timed out", paginationDeliveries > delivery)
            advance(0)
        }

        fun update(block: () -> Unit) {
            instrumentation.runOnMainSync(block)
            advance(0)
        }

        fun hardwareTurn(target: Int) {
            update { token.intValue++; page.intValue = target }
            // First animation frame establishes t=0, then flush composition at that time.
            advance(0)
        }

        fun tap(forward: Boolean) {
            instrumentation.runOnMainSync {
                val at = SystemClock.uptimeMillis()
                val x = view.width * if (forward) .9f else .1f
                val y = view.height * .5f
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    MotionEvent.obtain(at, at, action, x, y, 0).also { event ->
                        view.dispatchTouchEvent(event)
                        event.recycle()
                    }
                }
            }
            advance(0)
            advance(0)
        }

        fun advance(milliseconds: Long) {
            time += milliseconds * 1_000_000
            repeat(3) {
                instrumentation.runOnMainSync { clock.sendFrame(time++) }
                instrumentation.waitForIdleSync()
                awaitDraw()
            }
        }

        // Main-thread idle is not a rendering barrier. Keep the animation clock frozen while
        // Android commits the actual display list, then copy that window buffer (not an older
        // SurfaceFlinger screenshot). This also flushes AndroidUiDispatcher's frame callbacks.
        private fun awaitDraw() {
            val committed = CountDownLatch(1)
            instrumentation.runOnMainSync {
                check(view.isHardwareAccelerated)
                view.viewTreeObserver.registerFrameCommitCallback { committed.countDown() }
                view.invalidate()
            }
            assertTrue("Android render frame did not commit", committed.await(5, TimeUnit.SECONDS))
            instrumentation.waitForIdleSync()
        }

        fun capture(): Bitmap {
            awaitDraw()
            val copied = CountDownLatch(1)
            var status = PixelCopy.ERROR_UNKNOWN
            lateinit var bitmap: Bitmap
            instrumentation.runOnMainSync {
                val position = IntArray(2)
                view.getLocationInWindow(position)
                bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                PixelCopy.request(window, Rect(position[0], position[1], position[0] + view.width,
                    position[1] + view.height), bitmap, { result ->
                    status = result
                    copied.countDown()
                }, Handler(Looper.getMainLooper()))
            }
            assertTrue("Window pixel copy timed out", copied.await(5, TimeUnit.SECONDS))
            assertEquals("Window pixel copy failed", PixelCopy.SUCCESS, status)
            return bitmap
        }

        fun assertOnlyCurrentPageIsAccessible() {
            val texts = mutableListOf<String>()
            fun collect(node: android.view.accessibility.AccessibilityNodeInfo) {
                node.contentDescription?.toString()?.takeIf { it.startsWith("R4 real page, ") }?.let(texts::add)
                for (index in 0 until node.childCount) node.getChild(index)?.let(::collect)
            }
            // UIAutomation connects lazily. Its first request can precede the active-window
            // event, even though the GPU frame is committed. Wait for that window, leaving
            // the deterministic animation clock frozen at the midpoint under inspection.
            val automation = instrumentation.uiAutomation
            automation.waitForIdle(100, 5_000)
            val deadline = SystemClock.uptimeMillis() + 5_000
            var root = automation.rootInActiveWindow
            while (root == null && SystemClock.uptimeMillis() < deadline) {
                SystemClock.sleep(20)
                root = automation.rootInActiveWindow
            }
            assertNotNull("Accessibility did not publish the active reader window", root)
            collect(requireNotNull(root))
            assertEquals(listOf("R4 real page, ${page.intValue + 1}/${summary!!.pageCount}"), texts)
        }

        override fun close() {
            instrumentation.runOnMainSync { view.disposeComposition(); recomposer.cancel(); scope.cancel() }
            scenario.close()
        }
    }
}
