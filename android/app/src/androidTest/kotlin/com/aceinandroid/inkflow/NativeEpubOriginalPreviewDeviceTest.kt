package com.aceinandroid.inkflow

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Synthetic only. Explicitly scheduled isolated runner; no real books, settings, model or network. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 26)
class NativeEpubOriginalPreviewDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private data class Fixture(val file: File, val chapter: Chapter, val fragment: EpubRenderFragment)

    private fun withHost(test: suspend (MainActivity, FrameLayout, File) -> Unit) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("exerciseOriginalPreview") == "true")
        check(instrumentation is NativeReaderStabilityRunner) { "isolated_runner_required" }
        check(Build.VERSION.SDK_INT >= 26)
        val bootstrap = ReaderStabilityMount.bootstrap
        val own = File(bootstrap.cacheDir, "original-preview-device-${UUID.randomUUID()}").apply { check(mkdirs()) }
        var host: FrameLayout? = null
        ReaderStabilityMount.mount = { activity ->
            host = FrameLayout(activity)
            activity.setContentView(host)
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var activity: MainActivity
                scenario.onActivity { activity = it }
                instrumentation.waitForIdleSync()
                runBlocking(Dispatchers.Default) { test(activity, requireNotNull(host), own) }
            }
        } finally {
            ReaderStabilityMount.mount = null
            own.deleteRecursively()
            val names = File(bootstrap.root, "preference-names.txt")
            if (names.isFile) names.readLines().distinct().forEach {
                check(it.startsWith(bootstrap.root.name + "-"))
                bootstrap.baseContext.deleteSharedPreferences(it)
            }
            bootstrap.root.deleteRecursively()
        }
    }

    private fun fixture(root: File, remote: String): Fixture {
        val source = """<html><head><link rel="stylesheet" href="../styles/main.css"/>
            <link rel="stylesheet" href="$remote/forbidden.css"/>
            <script src="$remote/forbidden.js">forbidden()</script></head><body>
            <div class="spacer">Before target</div>
            <table class="preview-target"><tr><td><img src="../images/local.png" width="64" height="64"/>Local table</td></tr></table>
            <img src="$remote/forbidden.png"/><div class="spacer">After target</div></body></html>"""
        val stylesheet = """@import 'local.css'; @import '$remote/forbidden-import.css';
            html,body{margin:0;padding:0;background:#ffffff} .spacer{height:3200px}
            .preview-target{border-collapse:collapse;width:240px;height:140px;background:rgb(17,187,51)}
            td{border:3px solid black;color:black;vertical-align:top} img{display:block}"""
        val red = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val png = try {
            red.eraseColor(0xffdd1122.toInt())
            ByteArrayOutputStream().also { assertTrue(red.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { red.recycle() }
        val file = File(root, "synthetic.epub")
        ZipOutputStream(file.outputStream()).use { zip ->
            mapOf("mimetype" to "application/epub+zip".toByteArray(),
                "OPS/text/ch.xhtml" to source.toByteArray(), "OPS/styles/main.css" to stylesheet.toByteArray(),
                "OPS/styles/local.css" to ".preview-target{font-family:serif}".toByteArray(),
                "OPS/images/local.png" to png).forEach { (path, bytes) ->
                zip.putNextEntry(ZipEntry(path)); zip.write(bytes); zip.closeEntry()
            }
        }
        return Fixture(file, Chapter("OPS/text/ch.xhtml", "Synthetic"), EpubText.fromHtml(source).renderFragments.single())
    }

    private suspend fun create(activity: MainActivity, fixture: Fixture): NativeEpubOriginalPreviewController =
        when (val result = createNativeEpubOriginalPreview(activity, fixture.file, fixture.chapter, fixture.fragment)) {
            is NativeEpubOriginalPreviewResult.Created -> result.controller
            is NativeEpubOriginalPreviewResult.Failed -> error("preview_prepare_${result.reason.name}")
        }

    private suspend fun attach(host: FrameLayout, controller: NativeEpubOriginalPreviewController): WebView =
        withContext(Dispatchers.Main.immediate) {
            val web = controller.view as WebView
            val width = minOf(800, host.width)
            check(width > 100)
            host.addView(web, FrameLayout.LayoutParams(width, minOf(800, host.height)))
            assertFalse(web.settings.javaScriptEnabled)
            assertFalse(web.settings.domStorageEnabled)
            assertFalse(web.settings.allowFileAccess)
            assertFalse(web.settings.allowContentAccess)
            assertTrue(web.settings.blockNetworkLoads)
            web
        }

    private suspend fun screenshot(activity: MainActivity, web: WebView): Bitmap = withContext(Dispatchers.Main.immediate) {
        check(web.isShown && web.width > 0 && web.height > 0)
        val location = IntArray(2).also(web::getLocationInWindow)
        val bitmap = Bitmap.createBitmap(web.width, web.height, Bitmap.Config.ARGB_8888)
        suspendCancellableCoroutine { continuation ->
            PixelCopy.request(activity.window, Rect(location[0], location[1], location[0] + web.width, location[1] + web.height),
                bitmap, { result ->
                    if (!continuation.isActive) bitmap.recycle()
                    else if (result == PixelCopy.SUCCESS) continuation.resume(bitmap)
                    else { bitmap.recycle(); continuation.resumeWithException(IllegalStateException("pixel_copy_failed")) }
                }, Handler(Looper.getMainLooper()))
        }
    }

    private fun evidence(values: JSONObject) {
        instrumentation.sendStatus(0, android.os.Bundle().apply { putString("previewEvidence", values.toString()) })
    }

    @Test fun localResourcesPaintAtNativeFragmentTargetAndRemoteRequestsStayBlocked() = withHost { activity, host, root ->
        Canary().use { canary ->
            canary.calibrate()
            val fixture = withContext(Dispatchers.IO) { fixture(root, canary.origin) }
            val before = fixture.file.readBytes()
            val controller = create(activity, fixture)
            val web = attach(host, controller)
            var redCount = 0
            var greenCount = 0
            var firstGreenY = Int.MAX_VALUE
            var scrollY = 0
            try {
                withTimeout(25_000) {
                    while (true) {
                        check(controller.state.value.phase != NativeEpubOriginalPreviewPhase.FAILED) { "preview_load_failed" }
                        if (controller.state.value.phase == NativeEpubOriginalPreviewPhase.VISUAL_READY) {
                            scrollY = withContext(Dispatchers.Main.immediate) { web.scrollY }
                            if (scrollY > 1000) {
                                val bitmap = screenshot(activity, web)
                                try {
                                    redCount = 0; greenCount = 0; firstGreenY = Int.MAX_VALUE
                                    val pixels = IntArray(bitmap.width * bitmap.height)
                                    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                                    pixels.forEachIndexed { index, color ->
                                        val r = color ushr 16 and 255; val g = color ushr 8 and 255; val b = color and 255
                                        if (r in 205..235 && g < 45 && b in 15..65) redCount++
                                        if (r < 40 && g in 165..205 && b in 30..75) { greenCount++; firstGreenY = minOf(firstGreenY, index / bitmap.width) }
                                    }
                                } finally { bitmap.recycle() }
                                if (redCount > 100 && greenCount > 100 && firstGreenY < web.height / 2) break
                            }
                        }
                        delay(100)
                    }
                }
                delay(300) // Short observation window; not counted as reading or rendering evidence.
                assertEquals("remote_request_escaped", 0, canary.requests)
                val stats = controller.state.value.statistics
                assertTrue("local_resources_not_loaded", stats.resourceCount >= 4)
                assertTrue("blocked_resource_not_observable", NativeEpubOriginalPreviewIssue.BLOCKED_URL in stats.issues)
                assertArrayEquals(before, fixture.file.readBytes())
                evidence(JSONObject().put("case", "local_resources_target_pixels").put("scrollY", scrollY)
                    .put("redPixels", redCount).put("greenPixels", greenCount).put("firstGreenY", firstGreenY)
                    .put("resources", stats.resourceCount).put("requests", stats.requestCount).put("remoteRequests", canary.requests))
            } finally { controller.close() }
            controller.close()
            withContext(Dispatchers.Main.immediate) {
                assertNull(web.parent)
                assertEquals(0, host.childCount)
            }
            assertEquals(NativeEpubOriginalPreviewPhase.CLOSED, controller.state.value.phase)
            assertEquals(0L, controller.state.value.statistics.cacheBytes)
        }
    }

    @Test fun cancellingPreviewOwnerClosesAttachedLoadingViewAndOwnedCache() = withHost { activity, host, root ->
        val fixture = withContext(Dispatchers.IO) { fixture(root, "http://127.0.0.1:1") }
        coroutineScope {
            val attached = CompletableDeferred<Pair<NativeEpubOriginalPreviewController, WebView>>()
            val owner = launch {
                val controller = create(activity, fixture)
                try {
                    withContext(Dispatchers.Main.immediate) {
                        val web = attach(host, controller)
                        assertEquals(NativeEpubOriginalPreviewPhase.LOADING, controller.state.value.phase)
                        attached.complete(controller to web)
                    }
                    awaitCancellation()
                } finally { withContext(NonCancellable) { controller.close() } }
            }
            try {
                val (controller, web) = withTimeout(15_000) { attached.await() }
                owner.cancelAndJoin()
                assertTrue(owner.isCancelled)
                withContext(Dispatchers.Main.immediate) { assertNull(web.parent); assertEquals(0, host.childCount) }
                assertEquals(NativeEpubOriginalPreviewPhase.CLOSED, controller.state.value.phase)
                assertEquals(0L, controller.state.value.statistics.cacheBytes)
                controller.dispose(); controller.close()
                evidence(JSONObject().put("case", "owner_cancellation_cleanup").put("attachedLoadingObserved", true)
                    .put("closed", true).put("remainingViews", 0).put("cacheBytes", 0))
            } finally { owner.cancelAndJoin() }
        }
    }

    private class Canary : AutoCloseable {
        private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 100 }
        private val count = AtomicInteger()
        @Volatile private var running = true
        private var calibrated = false
        val origin get() = "http://127.0.0.1:${server.localPort}"
        val requests get() = count.get() - if (calibrated) 1 else 0
        private val listener = thread(isDaemon = true, name = "preview-network-canary") {
            while (running) try { server.accept().use { count.incrementAndGet() } }
            catch (_: SocketTimeoutException) { } catch (_: java.io.IOException) { check(!running) }
        }
        suspend fun calibrate() {
            withContext(Dispatchers.IO) { Socket("127.0.0.1", server.localPort).close() }
            withTimeout(3000) { while (count.get() == 0) delay(10) }
            check(count.get() == 1); calibrated = true
        }
        override fun close() { running = false; server.close(); listener.join(1000); check(!listener.isAlive) }
    }
}
