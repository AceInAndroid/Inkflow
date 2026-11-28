package com.aceinandroid.inkflow.ui.reader

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aceinandroid.inkflow.*
import com.aceinandroid.inkflow.ai.NativeAiStore
import com.aceinandroid.inkflow.core.AiProviderConfig
import com.aceinandroid.inkflow.core.sync.SyncGate
import com.aceinandroid.inkflow.core.ReaderEngineMode
import com.aceinandroid.inkflow.localization.NativeLocaleContext
import com.aceinandroid.inkflow.ui.theme.InkflowTheme
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReaderMenuDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun allFiveSectionsNativeBookmarkAndMaterialsUseNoModel() {
        val target = instrumentation.targetContext
        val prefix = "reader_menu_${UUID.randomUUID()}_"
        val names = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val context = object : ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
                val isolated = prefix + name
                names += isolated
                return target.getSharedPreferences(isolated, mode)
            }
        }
        val requests = AtomicInteger()
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val listener = thread(isDaemon = true, name = "reader-menu-model-canary") {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use {
                    requests.incrementAndGet()
                    runCatching { it.getOutputStream().write("HTTP/1.1 500 Unexpected model call\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()) }
                }
            }
        }
        val store = BookStore(target)
        val source = File(target.cacheDir, "Menu ${UUID.randomUUID()}.txt")
        var book: StoredBook? = null
        var scenario: ActivityScenario<MainActivity>? = null
        var touchModeBeforeManual: Boolean? = null
        try {
            source.writeText((1..2).joinToString("\n") { chapter ->
                "Chapter $chapter\n" + (1..60).joinToString("\n") { "Menu chapter $chapter line $it contains ordinary reading text." }
            })
            val imported = store.import(Uri.fromFile(source))
            book = imported
            val controls = ReaderControlsStore(context)
            controls.setReaderEngineMode(ReaderEngineMode.NATIVE_PAGED)
            controls.setPageTurnAnimation(ReaderPageTurnAnimation.NONE)
            controls.setAutomaticReadingSpeed(3f)
            NativeAiStore(context).saveConfig(AiProviderConfig(baseUrl = "http://127.0.0.1:${server.localPort}/v1",
                apiKey = "menu-canary-key", model = "menu-canary"))
            val localized = NativeLocaleContext(context)
            val opened = ActivityScenario.launch<MainActivity>(Intent(target, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            })
            scenario = opened
            opened.onActivity { activity ->
                activity.setContent {
                    CompositionLocalProvider(LocalContext provides context, LocalActivity provides activity) {
                        InkflowTheme { ReaderScreen(imported, store, remember { SnackbarHostState() }, 300, {}) }
                    }
                }
            }
            waitUntil("native text layout") { findText { it.contains("Menu chapter") } != null }
            ReaderMenuSection.entries.forEach { section -> assertNotNull(waitFor(localized.getString(section.label))) }
            click(localized.getString(R.string.add_bookmark))
            waitUntil("native bookmark saved") { store.bookmarks(imported.id).size == 1 }
            val anchor = store.bookmarks(imported.id).single().cfi
            assertNotNull(nativeBookmarkTarget(anchor, "txt", 2))
            click(localized.getString(R.string.delete_bookmark))
            waitUntil("native bookmark removed") { store.bookmarks(imported.id).isEmpty() }
            click(localized.getString(R.string.add_bookmark))
            waitUntil("native bookmark readded") { store.bookmarks(imported.id).size == 1 }
            assertEquals(anchor, store.bookmarks(imported.id).single().cfi)

            click(localized.getString(R.string.inkflow_menu_contents))
            assertNotNull(waitFor(localized.getString(R.string.search_in_book)))
            click(localized.getString(R.string.close))
            click(localized.getString(R.string.inkflow_menu_progress))
            assertNotNull(waitFor(localized.getString(R.string.inkflow_menu_chapter_position)))
            click(localized.getString(R.string.close))
            click(localized.getString(R.string.inkflow_menu_display))
            click(localized.getString(R.string.inkflow_skin_sepia))
            click(localized.getString(R.string.close))
            click(localized.getString(R.string.inkflow_menu_typesetting))
            click(localized.getString(R.string.inkflow_turn_cover))
            assertEquals(ReaderPageTurnAnimation.COVER, ReaderControlsStore(context).pageTurnAnimation())
            val settings = NativeSettingsBackup.capture(context)
            controls.setPageTurnAnimation(ReaderPageTurnAnimation.NONE)
            NativeSettingsBackup.apply(context, settings)
            assertEquals(ReaderPageTurnAnimation.COVER, controls.pageTurnAnimation())
            click(localized.getString(R.string.close))
            click(localized.getString(R.string.inkflow_menu_notes))
            click(localized.getString(R.string.inkflow_menu_materials))
            assertNotNull(waitFor(localized.getString(R.string.ai_book_hub)))
            click(localized.getString(R.string.localization_ai_label))
            assertNotNull(waitFor(localized.getString(R.string.inkflow_questions_suggested)))
            assertEquals("Opening/changing menus, bookmarks, skins and AI suggestions must not invoke a provider", 0, requests.get())
            assertEquals("Navigation must preserve the saved bookmark anchor", anchor, store.bookmarks(imported.id).single().cfi)

            instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            click(localized.getString(R.string.inkflow_menu_typesetting))
            val beforeAutomatic = store.textOffset(imported.id, 0)
            click(localized.getString(R.string.inkflow_auto_start))
            waitUntil("automatic reading advances a real sentence") { store.textOffset(imported.id, 0) > beforeAutomatic }
            opened.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
            instrumentation.waitForIdleSync()
            waitUntil("background position flush") {
                NativeSyncIntegration.gate.state().activity != SyncGate.Activity.ACTIVE_READING
            }
            assertOffsetStable(store, imported.id, "background pause")
            opened.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            val beforeResume = store.textOffset(imported.id, 0)
            waitUntil("foreground resumes automatic reading") { store.textOffset(imported.id, 0) > beforeResume }
            click(localized.getString(R.string.inkflow_quick_ai))
            assertNotNull(waitFor(localized.getString(R.string.inkflow_questions_suggested)))
            assertOffsetStable(store, imported.id, "AI pause")
            instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            val beforeAiClose = store.textOffset(imported.id, 0)
            waitUntil("closing AI releases its pause") { store.textOffset(imported.id, 0) > beforeAiClose }
            // Verify input focus after AI dismissal as well as the automatic timer write.
            waitUntil("reader window ready for manual input") {
                var ready = false
                opened.onActivity { activity ->
                    ready = activity.lifecycle.currentState == androidx.lifecycle.Lifecycle.State.RESUMED &&
                        activity.window.decorView.hasWindowFocus() && activity.readerKeyHandler != null
                }
                ready
            }
            // Observe the real Window -> MainActivity route without replacing the Compose handler.
            val keyResults = java.util.concurrent.CopyOnWriteArrayList<PageKeyDispatch>()
            opened.onActivity { activity ->
                val callback = activity.window.callback
                val handler = requireNotNull(activity.readerKeyHandler) { "Reader hardware handler is missing" }
                val decor = activity.window.decorView
                touchModeBeforeManual = decor.isInTouchMode
                fun focusState() = "touchMode=${decor.isInTouchMode} viewFocus=${decor.findFocus()?.javaClass?.name}"
                println("Menu input before DOWN: ${focusState()}")
                decor.viewTreeObserver.addOnTouchModeChangeListener { inTouchMode ->
                    println("Menu input touch-mode transition=$inTouchMode ${focusState()}")
                }
                decor.viewTreeObserver.addOnGlobalFocusChangeListener { old, new ->
                    println("Menu input view-focus transition=${old?.javaClass?.name}->${new?.javaClass?.name} ${focusState()}")
                }
                println("Menu before manual input: focused=${activity.window.decorView.hasWindowFocus()} " +
                    "lifecycle=${activity.lifecycle.currentState} consumed=${consumedPageKeys(activity)}")
                assertFalse("PAGE_DOWN remains consumed before a new physical press",
                    android.view.KeyEvent.KEYCODE_PAGE_DOWN in consumedPageKeys(activity))
                activity.window.callback = object : android.view.Window.Callback by callback {
                    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
                        val before = consumedPageKeys(activity)
                        val handled = callback.dispatchKeyEvent(event)
                        if (event.keyCode == android.view.KeyEvent.KEYCODE_PAGE_DOWN) {
                            val result = PageKeyDispatch(event.action, event.repeatCount, handled, before,
                                consumedPageKeys(activity), activity.readerKeyHandler === handler)
                            keyResults += result
                            println("Menu Window dispatch: $result focused=${activity.window.decorView.hasWindowFocus()} ${focusState()}")
                        }
                        return handled
                    }
                }
            }
            val beforeKeyboardSetup = store.textOffset(imported.id, 0)
            // Establish keyboard mode with one real non-paging TAB. On API31 the
            // Instrumentation touch-mode setter alone does not update this ViewRoot
            // until an input arrives. TAB must not turn a page or stop the timer.
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_TAB)
            waitUntil("keyboard input mode and Window focus before physical press") {
                var ready = false
                opened.onActivity { activity ->
                    val decor = activity.window.decorView
                    ready = !decor.isInTouchMode && decor.hasWindowFocus()
                }
                ready
            }
            waitUntil("non-paging TAB leaves automatic reading active") {
                store.textOffset(imported.id, 0) > beforeKeyboardSetup
            }
            assertTrue("TAB setup must not be mistaken for a page press", keyResults.isEmpty())
            val beforeManualTurn = store.textOffset(imported.id, 0)
            captureEvidence("before-input", "touchModeBeforeManual=$touchModeBeforeManual keyboardModeReady=true nonPagingTab=true")
            val downTime = SystemClock.uptimeMillis()
            assertTrue("Inject physical PAGE_DOWN down", instrumentation.uiAutomation.injectInputEvent(
                android.view.KeyEvent(downTime, downTime, android.view.KeyEvent.ACTION_DOWN,
                    android.view.KeyEvent.KEYCODE_PAGE_DOWN, 0, 0,
                    android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0,
                    android.view.KeyEvent.FLAG_FROM_SYSTEM, android.view.InputDevice.SOURCE_KEYBOARD), true))
            assertTrue("Inject physical PAGE_DOWN up", instrumentation.uiAutomation.injectInputEvent(
                android.view.KeyEvent(downTime, SystemClock.uptimeMillis(), android.view.KeyEvent.ACTION_UP,
                    android.view.KeyEvent.KEYCODE_PAGE_DOWN, 0, 0,
                    android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0,
                    android.view.KeyEvent.FLAG_FROM_SYSTEM, android.view.InputDevice.SOURCE_KEYBOARD), true))
            println("Menu manual turn after injection: keyResults=$keyResults")
            captureEvidence("after-input", "touchModeBeforeManual=$touchModeBeforeManual keyResults=$keyResults")
            waitUntil("manual PAGE_DOWN delivered through Window and handled by reader") {
                keyResults.any { it.action == android.view.KeyEvent.ACTION_DOWN && it.repeat == 0 &&
                    it.handled && it.handlerUnchanged && android.view.KeyEvent.KEYCODE_PAGE_DOWN !in it.before &&
                    android.view.KeyEvent.KEYCODE_PAGE_DOWN in it.after } &&
                    keyResults.any { it.action == android.view.KeyEvent.ACTION_UP && it.handled &&
                        it.handlerUnchanged && android.view.KeyEvent.KEYCODE_PAGE_DOWN !in it.after }
            }
            waitUntil("manual page saved") { store.textOffset(imported.id, 0) != beforeManualTurn }
            waitUntil("manual page turn stops automatic reading") {
                findText { it == localized.getString(R.string.inkflow_auto_stop) } == null
            }
            instrumentation.waitForIdleSync()
            assertOffsetStable(store, imported.id, "manual page turn stopped timer")
            captureEvidence("manual-stopped", "keyResults=$keyResults before=$beforeManualTurn after=${store.textOffset(imported.id, 0)}")
            assertEquals("Automatic sentence reading and all interruptions are local", 0, requests.get())
        } finally {
            try { scenario?.close() }
            finally { touchModeBeforeManual?.let(instrumentation::setInTouchMode) }
            instrumentation.waitForIdleSync()
            waitUntil("reader lifecycle position flush completed") {
                NativeSyncIntegration.gate.state().activity != SyncGate.Activity.ACTIVE_READING
            }
            book?.let { store.removeBook(it.id) }
            store.close()
            source.delete()
            server.close()
            listener.join(1000)
            names.forEach { target.deleteSharedPreferences(it) }
        }
    }

    @Test fun originalPreviewMenuReturnsToExactNativeAnchorWithoutModelRequest() {
        val target = instrumentation.targetContext
        val prefix = "reader_original_${UUID.randomUUID()}_"
        val names = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val context = object : ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
                val isolated = prefix + name
                names += isolated
                return target.getSharedPreferences(isolated, mode)
            }
        }
        val requests = AtomicInteger()
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val listener = thread(isDaemon = true, name = "original-menu-model-canary") {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use {
                    requests.incrementAndGet()
                    runCatching { it.getOutputStream().write("HTTP/1.1 500 Unexpected request\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()) }
                }
            }
        }
        val source = File(target.cacheDir, "Original ${UUID.randomUUID()}.epub")
        val store = BookStore(target)
        var book: StoredBook? = null
        var scenario: ActivityScenario<MainActivity>? = null
        try {
            java.util.zip.ZipOutputStream(source.outputStream()).use { zip ->
                fun entry(path: String, text: String) {
                    zip.putNextEntry(java.util.zip.ZipEntry(path))
                    zip.write(text.toByteArray(Charsets.UTF_8)); zip.closeEntry()
                }
                entry("META-INF/container.xml", "<container><rootfiles><rootfile full-path=\"OPS/book.opf\"/></rootfiles></container>")
                entry("OPS/book.opf", """<package><metadata><title>Original menu fixture</title></metadata>
                    <manifest><item id="c" href="c.xhtml" media-type="application/xhtml+xml"/></manifest>
                    <spine><itemref idref="c"/></spine></package>""")
                entry("OPS/c.xhtml", """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Original</title></head>
                    <body><p>Original menu source anchor remains stable.</p>
                    <table><tr><td>Original preview local cell</td><td>42</td></tr></table>
                    ${(1..40).joinToString("") { "<p>Native source paragraph $it stays in the same chapter.</p>" }}
                    </body></html>""")
            }
            val imported = store.import(Uri.fromFile(source))
            book = imported
            val controls = ReaderControlsStore(context)
            controls.setReaderEngineMode(ReaderEngineMode.NATIVE_PAGED)
            controls.setPageTurnAnimation(ReaderPageTurnAnimation.NONE)
            NativeAiStore(context).saveConfig(AiProviderConfig(baseUrl = "http://127.0.0.1:${server.localPort}/v1",
                apiKey = "original-menu-canary-key", model = "original-menu-canary"))
            val localized = NativeLocaleContext(context)
            val opened = ActivityScenario.launch<MainActivity>(Intent(target, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            })
            scenario = opened
            opened.onActivity { activity ->
                activity.setContent {
                    CompositionLocalProvider(LocalContext provides context, LocalActivity provides activity) {
                        InkflowTheme { ReaderScreen(imported, store, remember { SnackbarHostState() }, 300, {}) }
                    }
                }
            }
            waitUntil("original fixture native source") { findText { it.contains("Original menu source anchor") } != null }
            val savedBefore = store.all().single { it.id == imported.id }
            val offset = store.textOffset(imported.id, 0)
            click(localized.getString(R.string.inkflow_menu_contents))
            click(localized.getString(R.string.inkflow_original_content))
            assertNotNull(waitFor(localized.getString(R.string.inkflow_original_table, 1)))
            click(localized.getString(R.string.inkflow_original_table, 1))
            waitUntil("actual local WebView table") { findText { it.contains("Original preview local cell") } != null }
            assertNull("Preview must not report a renderer failure", findText { it == localized.getString(R.string.inkflow_original_failed) })
            assertEquals(ReaderEngineMode.NATIVE_PAGED, controls.readerEngineMode())
            assertEquals(offset, store.textOffset(imported.id, 0))
            click(localized.getString(R.string.back))
            assertNotNull(waitFor(localized.getString(R.string.inkflow_original_table, 1)))
            click(localized.getString(R.string.close))
            waitUntil("native source restored after original preview") { findText { it.contains("Original menu source anchor") } != null }
            assertNull(findText { it == localized.getString(R.string.inkflow_original_limitations) })
            val savedAfter = store.all().single { it.id == imported.id }
            assertEquals("Preview must keep the exact CFI", savedBefore.cfi, savedAfter.cfi)
            assertEquals(offset, store.textOffset(imported.id, 0))
            assertEquals(ReaderEngineMode.NATIVE_PAGED, controls.readerEngineMode())
            assertEquals("Opening/closing original content is entirely local", 0, requests.get())
        } finally {
            scenario?.close()
            instrumentation.waitForIdleSync()
            waitUntil("original preview reader lifecycle flush") {
                NativeSyncIntegration.gate.state().activity != SyncGate.Activity.ACTIVE_READING
            }
            book?.let { store.removeBook(it.id) }
            store.close(); source.delete(); server.close(); listener.join(1000)
            names.forEach { target.deleteSharedPreferences(it) }
        }
    }

    private data class PageKeyDispatch(
        val action: Int,
        val repeat: Int,
        val handled: Boolean,
        val before: Set<Int>,
        val after: Set<Int>,
        val handlerUnchanged: Boolean,
    )

    // Read only: expose swallowed down/up evidence without resetting production input state.
    private fun consumedPageKeys(activity: MainActivity): Set<Int> {
        val field = MainActivity::class.java.getDeclaredField("consumedPageKeys").apply { isAccessible = true }
        return (field.get(activity) as Set<*>).filterIsInstance<Int>().toSet()
    }

    private fun assertOffsetStable(store: BookStore, bookId: Long, label: String) {
        // Exceeds two sentence periods at 3x for this fixture; observe every interval.
        val offset = store.textOffset(bookId, 0)
        val end = SystemClock.uptimeMillis() + 2600
        while (SystemClock.uptimeMillis() < end) {
            assertEquals(label, offset, store.textOffset(bookId, 0))
            SystemClock.sleep(100)
        }
    }

    private fun click(label: String) {
        waitUntil("click $label") {
            var node = findText { it == label }
            while (node != null && !node.isClickable) node = node.parent
            if (node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) true
            else {
                // The typography sheet is intentionally scrollable on compact screens.
                scrollForward(instrumentation.uiAutomation.rootInActiveWindow)
                false
            }
        }
        runCatching { instrumentation.uiAutomation.waitForIdle(150, 1500) }
    }
    private fun scrollForward(node: AccessibilityNodeInfo?): Boolean {
        if (node == null || !node.refresh()) return false
        for (index in 0 until node.childCount) if (scrollForward(node.getChild(index))) return true
        return node.isScrollable && node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
    }

    private fun waitFor(label: String): AccessibilityNodeInfo? {
        var node: AccessibilityNodeInfo? = null
        waitUntil(label) { node = findText { it == label }; node != null }
        return node
    }
    private fun findText(match: (String) -> Boolean): AccessibilityNodeInfo? {
        fun find(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null || !node.refresh()) return null
            if (match(node.text?.toString().orEmpty()) || match(node.contentDescription?.toString().orEmpty())) return node
            for (index in 0 until node.childCount) find(node.getChild(index))?.let { return it }
            return null
        }
        val automation = instrumentation.uiAutomation
        if (android.os.Build.VERSION.SDK_INT >= 34) automation.clearCache()
        return find(automation.rootInActiveWindow)
    }
    private fun captureEvidence(stage: String, details: String) {
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "reader-input-evidence").apply { mkdirs() }
        instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
            File(directory, "menu-$stage.png").outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
            bitmap.recycle()
        }
        File(directory, "menu-$stage.txt").writeText(buildString {
            appendLine(details)
            fun appendNode(node: AccessibilityNodeInfo?, depth: Int) {
                if (node == null) return
                append("  ".repeat(depth)).append(node.className).append(" text=").append(node.text)
                    .append(" desc=").append(node.contentDescription)
                    .append(" bounds=").append(android.graphics.Rect().also(node::getBoundsInScreen)).appendLine()
                for (index in 0 until node.childCount) appendNode(node.getChild(index), depth + 1)
            }
            appendNode(instrumentation.uiAutomation.rootInActiveWindow, 0)
        })
    }
    private fun waitUntil(label: String, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 15000
        while (SystemClock.uptimeMillis() < end) {
            if (condition()) return
            SystemClock.sleep(100)
        }
        instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
            java.io.File(instrumentation.targetContext.cacheDir, "reader-menu-failure.png").outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
            bitmap.recycle()
        }
        fun dump(node: AccessibilityNodeInfo?, depth: Int = 0) {
            if (node == null || depth > 12) return
            val bounds = android.graphics.Rect().also(node::getBoundsInScreen)
            println("Menu diagnostic depth=$depth text=${node.text?.take(120)} desc=${node.contentDescription?.take(100)} scroll=${node.isScrollable} bounds=$bounds actions=${node.actionList.map { it.id }}")
            for (i in 0 until node.childCount) dump(node.getChild(i), depth + 1)
        }
        dump(instrumentation.uiAutomation.rootInActiveWindow)
        error("Timed out: $label")
    }
}
