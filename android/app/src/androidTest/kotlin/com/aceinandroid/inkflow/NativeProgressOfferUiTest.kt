package com.aceinandroid.inkflow

import android.content.ContentValues
import android.content.Intent
import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aceinandroid.inkflow.localization.NativeLocaleContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class NativeProgressOfferUiTest {
    private var lastStep = "initialize_fixture"
    private val expectedLabels = linkedMapOf<String, String>()
    private val actionHistory = mutableListOf<JSONObject>()
    private var failureReported = false

    @get:Rule val failureDiagnostics: TestWatcher = object : TestWatcher() {
        override fun failed(error: Throwable, description: Description) {
            // Also cover fixture/setup and cleanup failures, without serializing the exception.
            reportFailure()
        }
    }

    @Test fun readerOffersRemotePositionWithoutMovingUntilConfirmed() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = instrumentation.uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        val context = instrumentation.targetContext
        val localized = NativeLocaleContext(context)
        val source = File(context.cacheDir, "${UUID.randomUUID()}.epub")
        val title = "Progress offer ${UUID.randomUUID()}"
        expectedLabels.putAll(linkedMapOf(
            "library" to localized.getString(R.string.library),
            "search_books" to localized.getString(R.string.search_books),
            "fixture_book" to title,
            "remote_progress_title" to localized.getString(R.string.remote_progress_title),
            "remote_progress_message" to localized.getString(R.string.remote_progress_message, 80),
            "remote_progress_chapter" to localized.getString(R.string.remote_progress_chapter, "Second chapter"),
            "continue_here" to localized.getString(R.string.continue_here),
            "jump_to_remote" to localized.getString(R.string.jump_to_remote),
        ))
        ZipOutputStream(source.outputStream()).use { zip ->
            fun entry(path: String, value: String) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(value.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            entry("META-INF/container.xml",
                "<container><rootfiles><rootfile full-path=\"OPS/book.opf\"/></rootfiles></container>")
            entry("OPS/book.opf", """
                <package><metadata><title>$title</title></metadata><manifest>
                <item id="one" href="one.xhtml" media-type="application/xhtml+xml"/>
                <item id="two" href="two.xhtml" media-type="application/xhtml+xml"/>
                </manifest><spine><itemref idref="one"/><itemref idref="two"/></spine></package>
            """.trimIndent())
            entry("OPS/one.xhtml", "<html><body><p>First chapter text.</p></body></html>")
            entry("OPS/two.xhtml", "<html><body><p>Second chapter target.</p></body></html>")
        }
        lastStep = "import_fixture_and_seed_positions"
        val store = BookStore(context)
        val book = store.import(Uri.fromFile(source))
        val remoteCfi = "epubcfi(/6/4!/4/2:0)"
        assertEquals(1, EpubCfi.chapterIndex(remoteCfi, BookParser.inspect(book.file, title).chapters))
        store.savePosition(book.id, 0, "epubcfi(/6/2!/4/2:0)", 0.1)
        store.writableDatabase.insertOrThrow("tb_book_device_positions", null, ContentValues().apply {
            put("book_id", book.id)
            put("device_id", "ui-test-remote")
            put("cfi", remoteCfi)
            put("progress", 0.8)
            put("chapter_title", "Second chapter")
            put("updated_at", System.currentTimeMillis())
        })
        assertNotNull(store.farthestOtherPosition(book.id))
        var activity: android.app.Activity? = null
        try {
            lastStep = "launch_main_activity"
            recordAction("launch_main_activity", "attempt")
            activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            })
            recordAction("launch_main_activity", "returned")
            lastStep = "open_library"
            click(localized.getString(R.string.library))
            lastStep = "await_library_search"
            assertNotNull(waitFor(localized.getString(R.string.search_books)))
            lastStep = "open_fixture_book"
            click(title)
            lastStep = "verify_remote_position_after_open"
            assertNotNull("Remote position disappeared after opening; local=${bookPosition(store, book.id)}",
                store.farthestOtherPosition(book.id))
            lastStep = "await_initial_offer_title"
            assertNotNull(waitFor(localized.getString(R.string.remote_progress_title)))
            lastStep = "await_initial_offer_message"
            assertNotNull(waitFor(localized.getString(R.string.remote_progress_message, 80)))
            lastStep = "await_initial_offer_chapter"
            assertNotNull(waitFor(localized.getString(R.string.remote_progress_chapter, "Second chapter")))
            lastStep = "read_local_position_before_continue"
            val localBefore = bookPosition(store, book.id)
            lastStep = "continue_here"
            click(localized.getString(R.string.continue_here))
            lastStep = "verify_continue_keeps_position"
            assertEquals(localBefore, bookPosition(store, book.id))
            lastStep = "await_offer_dismissal"
            waitUntil { findOnScreen(localized.getString(R.string.remote_progress_title)) == null }
            lastStep = "navigate_back_to_library"
            recordAction("back", "attempt")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            recordAction("back", "returned")
            lastStep = "await_library_search_after_back"
            assertNotNull(waitFor(localized.getString(R.string.search_books)))
            lastStep = "reopen_fixture_book"
            click(title)
            lastStep = "await_reopened_offer_title"
            assertNotNull(waitFor(localized.getString(R.string.remote_progress_title)))
            lastStep = "jump_to_remote"
            click(localized.getString(R.string.jump_to_remote))
            lastStep = "await_remote_position_saved"
            waitUntil { bookPosition(store, book.id).contains("/6/4!") }
        } catch (failure: Throwable) {
            // Capture the failure UI before the existing finally block removes the fixture.
            reportFailure()
            throw failure
        } finally {
            lastStep = "finish_activity"
            activity?.finish()
            lastStep = "delete_fixture_remote_positions"
            store.writableDatabase.delete("tb_book_device_positions", "book_id = ?", arrayOf(book.id.toString()))
            lastStep = "remove_fixture_book"
            store.removeBook(book.id)
            lastStep = "delete_fixture_book_row"
            store.writableDatabase.delete("tb_books", "id = ?", arrayOf(book.id.toString()))
            lastStep = "close_store"
            store.close()
            lastStep = "delete_fixture_source"
            source.delete()
        }
    }

    private fun bookPosition(store: BookStore, bookId: Long): String = store.readableDatabase.rawQuery(
        "SELECT last_read_position FROM tb_books WHERE id = ?", arrayOf(bookId.toString())).use {
        assertTrue(it.moveToFirst())
        it.getString(0)
    }

    private fun click(label: String) {
        recordAction("click", "attempt", label)
        val found = waitFor(label)!!
        recordAction("click_target", "found", label, found)
        var clickable: AccessibilityNodeInfo? = found
        while (clickable != null && !clickable.isClickable) clickable = clickable.parent
        recordAction("accessibility_click", if (clickable == null) "no_clickable_ancestor" else "attempt", label, clickable)
        if (clickable != null && clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK).also {
                recordAction("accessibility_click", if (it) "returned_true" else "returned_false", label)
            }) return
        val bounds = Rect().also(found::getBoundsInScreen)
        recordAction("coordinate_click", "fallback", label, found)
        assertTrue("No visible bounds for $label", !bounds.isEmpty)
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val time = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN,
            bounds.centerX().toFloat(), bounds.centerY().toFloat(), 0)
        val up = MotionEvent.obtain(time, time + 80, MotionEvent.ACTION_UP,
            bounds.centerX().toFloat(), bounds.centerY().toFloat(), 0)
        down.source = InputDevice.SOURCE_TOUCHSCREEN
        up.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            recordAction("touch_down", "attempt", label)
            assertTrue(automation.injectInputEvent(down, true).also {
                recordAction("touch_down", if (it) "returned_true" else "returned_false", label)
            })
            recordAction("touch_up", "attempt", label)
            assertTrue(automation.injectInputEvent(up, true).also {
                recordAction("touch_up", if (it) "returned_true" else "returned_false", label)
            })
        } finally {
            down.recycle()
            up.recycle()
        }
    }

    private fun waitFor(label: String): AccessibilityNodeInfo? {
        var result: AccessibilityNodeInfo? = null
        repeat(100) {
            result = findOnScreen(label)
            if (result != null) return result
            SystemClock.sleep(100)
        }
        // Only report the expected resource/fixture label; other windows can contain private data.
        throw AssertionError("Missing expected test label: $label")
    }

    private fun findOnScreen(label: String): AccessibilityNodeInfo? {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        find(automation.rootInActiveWindow, label)?.let { return it }
        for (window in automation.windows) find(window.root, label)?.let { return it }
        return null
    }

    private fun find(node: AccessibilityNodeInfo?, label: String): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.text?.toString() == label || node.contentDescription?.toString() == label) return node
        for (index in 0 until node.childCount) find(node.getChild(index), label)?.let { return it }
        return null
    }

    private fun waitUntil(condition: () -> Boolean) {
        repeat(100) {
            if (condition()) return
            SystemClock.sleep(100)
        }
        throw AssertionError("Timed out waiting for reader UI")
    }

    // Diagnostics never refresh nodes, clear caches, retry actions, or feed back into queries.
    // Only fixed aliases leave this class; matched text/descriptions and exceptions never do.
    private fun nodeMetadata(node: AccessibilityNodeInfo): JSONObject = JSONObject()
        .put("clickable", node.isClickable)
        .put("visible", node.isVisibleToUser)
        .put("windowId", node.windowId)
        .put("bounds", Rect().also(node::getBoundsInScreen).toShortString())

    private fun recordAction(action: String, result: String, label: String? = null,
        node: AccessibilityNodeInfo? = null) {
        runCatching {
            val event = JSONObject().put("step", lastStep).put("action", action).put("result", result)
            if (label != null) event.put("label", expectedLabels.entries.firstOrNull { it.value == label }?.key ?: "unrecognized")
            if (node != null) event.put("node", runCatching { nodeMetadata(node) }.getOrElse {
                JSONObject().put("unavailable", true)
            })
            if (actionHistory.size == 32) actionHistory.removeAt(0)
            actionHistory.add(event)
        }
    }

    private fun reportFailure() {
        if (failureReported) return
        failureReported = true
        // Best effort: diagnostic failures cannot replace the original test failure.
        runCatching {
            val report = JSONObject().put("lastStep", lastStep).put("actions", JSONArray(actionHistory))
            report.put("labels", runCatching { recognizedLabelSnapshot() }.getOrElse {
                JSONObject().put("unavailable", true)
            })
            InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
                putString("progressOfferUiDiagnostics", report.toString())
            })
        }
    }

    private fun recognizedLabelSnapshot(): JSONObject {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val deadline = SystemClock.uptimeMillis() + 750
        val seen = mutableSetOf<String>()
        val matches = JSONArray()
        var visited = 0
        var truncated = false
        var matchesTruncated = false
        fun exhausted(depth: Int): Boolean {
            if (visited >= 192 || depth > 16 || SystemClock.uptimeMillis() >= deadline) {
                truncated = true
                return true
            }
            return false
        }
        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || exhausted(depth)) return
            visited++
            // Inspect only for exact allowlist matches; never retain arbitrary UI strings.
            val aliases = expectedLabels.filterValues {
                node.text?.toString() == it || node.contentDescription?.toString() == it
            }.keys
            for (alias in aliases) {
                seen.add(alias)
                if (matches.length() < 24) matches.put(nodeMetadata(node).put("label", alias))
                else matchesTruncated = true
            }
            for (index in 0 until node.childCount) {
                if (exhausted(depth + 1)) break
                visit(node.getChild(index), depth + 1)
            }
        }
        visit(automation.rootInActiveWindow, 0)
        val windows = automation.windows
        if (windows.size > 8) truncated = true
        for (window in windows.take(8)) {
            if (exhausted(0)) break
            visit(window.root, 0)
        }
        val presence = JSONObject()
        // false means not observed in this bounded sample, not proof the label is absent.
        expectedLabels.keys.forEach { presence.put(it, it in seen) }
        return JSONObject().put("presence", presence).put("matches", matches)
            .put("visited", visited).put("truncated", truncated).put("matchesTruncated", matchesTruncated)
    }
}
