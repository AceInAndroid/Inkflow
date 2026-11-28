package com.aceinandroid.inkflow.ui.reader

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aceinandroid.inkflow.BookParser
import com.aceinandroid.inkflow.BookStore
import com.aceinandroid.inkflow.MainActivity
import com.aceinandroid.inkflow.NativeSyncIntegration
import com.aceinandroid.inkflow.R
import com.aceinandroid.inkflow.ReaderControlsStore
import com.aceinandroid.inkflow.core.AutomaticReading
import com.aceinandroid.inkflow.core.ReaderEngineMode
import com.aceinandroid.inkflow.core.sync.SyncGate
import com.aceinandroid.inkflow.localization.NativeLocaleContext
import com.aceinandroid.inkflow.ui.theme.InkflowTheme
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Real reader and EPUB image, with isolated storage and no production timer hooks. */
@RunWith(AndroidJUnit4::class)
class AutomaticReadingDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target get() = instrumentation.targetContext
    private val imageAlt = "Automatic reading pause fixture image"
    private val sentence = "Keep reading here."

    @Test fun accessibilityImageDialogPausesAutomaticReadingAndDismissalResumesIt() {
        val root = File(target.cacheDir, "automatic-reading-${UUID.randomUUID()}").apply { mkdirs() }
        val context = FixtureContext(root)
        val store = BookStore(context)
        var scenario: ActivityScenario<MainActivity>? = null
        try {
            val imported = store.import(Uri.fromFile(createBook(context)))
            val chapter = BookParser.inspect(imported.file, imported.title).chapters.single()
            val body = BookParser.readEpubText(imported.file, chapter)
            assertTrue("Fixture must contain a real inline image", body.text.contains('\uFFFC'))
            assertEquals("Fixture has the minimum 600ms sentence period", 600L,
                AutomaticReading.dwellMillis(sentence, 3f))
            ReaderControlsStore(context).apply {
                setReaderEngineMode(ReaderEngineMode.NATIVE_PAGED)
                setPageTurnAnimation(ReaderPageTurnAnimation.NONE)
                setAutomaticReadingSpeed(3f)
            }
            val localized = NativeLocaleContext(context)
            val opened = ActivityScenario.launch<MainActivity>(Intent(target, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            })
            scenario = opened
            opened.onActivity { activity ->
                activity.setContent {
                    CompositionLocalProvider(LocalContext provides context, LocalActivity provides activity) {
                        InkflowTheme { ReaderScreen(imported, store, remember { SnackbarHostState() }, null, {}) }
                    }
                }
            }
            waitUntil("inline image loaded") { findNode(imageAlt) != null }
            click(localized.getString(R.string.inkflow_menu_typesetting))
            val beforeStart = savedPosition(store, imported.id)
            click(localized.getString(R.string.inkflow_auto_start))
            waitUntil("automatic reading has actually advanced") {
                val current = savedPosition(store, imported.id)
                current.cfi != beforeStart.cfi &&
                    (body.offsetForCfi(current.cfi) ?: -1) > (body.offsetForCfi(beforeStart.cfi) ?: 0)
            }

            // ACTION_CLICK exercises image semantics, not a coordinate or a test-only hook.
            click(imageAlt)
            val resetZoom = localized.getString(R.string.migration_reset_zoom)
            waitUntil("real image viewer opened") { findNode(resetZoom) != null }
            instrumentation.waitForIdleSync()
            assertEquals("Dialog pauses without backgrounding the activity", Lifecycle.State.RESUMED, opened.state)
            capture("image-open")
            val paused = savedPosition(store, imported.id)
            val pausedOffset = requireNotNull(body.offsetForCfi(paused.cfi))
            assertTrue("Position remains inside the fixture chapter", pausedOffset in 1 until body.text.length)
            val deadline = SystemClock.uptimeMillis() + 2600L // More than four unpaused sentence periods.
            while (SystemClock.uptimeMillis() < deadline) {
                assertNotNull("Viewer remains open throughout the pause", findNode(resetZoom))
                assertEquals("Viewer must not move chapter, CFI or progress", paused, savedPosition(store, imported.id))
                SystemClock.sleep(100)
            }
            capture("image-paused")
            click(localized.getString(R.string.close))
            waitUntil("viewer dismissed") { findNode(resetZoom) == null }
            // No Start action here: dismissal releases only the image's temporary pause.
            waitUntil("automatic reading resumes after image dismissal") {
                val current = savedPosition(store, imported.id)
                current.chapter == paused.chapter && (body.offsetForCfi(current.cfi) ?: -1) > pausedOffset
            }
            capture("image-dismissed-resumed")
            println("AutomaticReading image pause PASS: paused=$paused resumed=${savedPosition(store, imported.id)}")
        } catch (failure: Throwable) {
            capture("failure")
            throw failure
        } finally {
            scenario?.close()
            instrumentation.waitForIdleSync()
            waitUntil("reader position flush finished") {
                NativeSyncIntegration.gate.state().activity != SyncGate.Activity.ACTIVE_READING
            }
            store.close()
            context.preferences.forEach { target.deleteSharedPreferences(it) }
            root.deleteRecursively()
        }
    }

    private data class SavedPosition(val chapter: Int, val cfi: String, val progress: Double)
    private fun savedPosition(store: BookStore, bookId: Long): SavedPosition =
        store.all().single { it.id == bookId }.let { SavedPosition(it.position, it.cfi, it.progress) }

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

    private fun createBook(context: Context): File = File(context.cacheDir, "Automatic reading image.epub").apply {
        val bitmap = Bitmap.createBitmap(120, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val image = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        bitmap.recycle()
        ZipOutputStream(outputStream()).use { zip ->
            fun entry(path: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(path)); zip.write(bytes); zip.closeEntry()
            }
            fun text(path: String, value: String) = entry(path, value.toByteArray(Charsets.UTF_8))
            text("META-INF/container.xml", "<container><rootfiles><rootfile full-path=\"OPS/book.opf\"/></rootfiles></container>")
            text("OPS/book.opf", "<package><metadata><title>Automatic reading image</title><creator>Device fixture</creator></metadata>" +
                "<manifest><item id=\"c0\" href=\"c0.xhtml\" media-type=\"application/xhtml+xml\"/>" +
                "<item id=\"image\" href=\"image.png\" media-type=\"image/png\"/></manifest><spine><itemref idref=\"c0\"/></spine></package>")
            text("OPS/c0.xhtml", "<html><body><img src=\"image.png\" alt=\"$imageAlt\" width=\"120\" height=\"64\"/>" +
                "<p>" + List(200) { sentence }.joinToString(" ") + "</p></body></html>")
            entry("OPS/image.png", image)
        }
    }

    private fun click(label: String) {
        waitUntil("click $label") {
            var node = findNode(label)
            while (node != null && !node.isClickable) node = node.parent
            node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }
        runCatching { instrumentation.uiAutomation.waitForIdle(100, 1000) }
    }

    private fun findNode(label: String): AccessibilityNodeInfo? {
        fun find(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null || !node.refresh()) return null
            if (node.text?.toString() == label || node.contentDescription?.toString() == label) return node
            for (index in 0 until node.childCount) find(node.getChild(index))?.let { return it }
            return null
        }
        return find(instrumentation.uiAutomation.rootInActiveWindow)
    }

    private fun waitUntil(label: String, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 15000L
        while (SystemClock.uptimeMillis() < end) {
            if (condition()) return
            SystemClock.sleep(100)
        }
        error("Timed out: $label")
    }

    private fun capture(name: String) {
        val evidence = File(target.getExternalFilesDir(null), "automatic-reading-device").apply { mkdirs() }
        instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
            File(evidence, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }
}
