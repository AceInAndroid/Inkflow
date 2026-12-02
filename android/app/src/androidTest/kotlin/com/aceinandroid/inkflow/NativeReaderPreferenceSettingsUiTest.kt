package com.aceinandroid.inkflow

import android.content.ContentValues
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.aceinandroid.inkflow.localization.LocalizedApp
import com.aceinandroid.inkflow.localization.NativeLocaleController
import com.aceinandroid.inkflow.core.localization.AppLanguage
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aceinandroid.inkflow.ai.NativeAiStore
import com.aceinandroid.inkflow.ai.NativeReadingActions
import com.aceinandroid.inkflow.ai.NativeReaderPreferencePresentation
import com.aceinandroid.inkflow.ai.ReadingSql
import com.aceinandroid.inkflow.core.AiProviderConfig
import com.aceinandroid.inkflow.core.ai.ReaderProfileStatus
import com.aceinandroid.inkflow.ui.ai.AiSettingsScreen
import com.aceinandroid.inkflow.ui.theme.InkflowTheme
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * The default AndroidJUnitRunner skips this suite. Run explicitly with the existing
 * NativeReaderStabilityRunner. Its activity-mount hook isolates
 * MainActivity startup/recovery as well as this suite's database and preferences.
 * Uses no user books and no real provider. The calibrated loopback canary observes
 * transport independently of usage recording; only owned fixture files are removed.
 */
@RunWith(AndroidJUnit4::class)
class NativeReaderPreferenceSettingsUiTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val key = "explanationDepth"

    private class Canary : Closeable {
        private val running = AtomicBoolean(true)
        private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
        val requests = AtomicInteger()
        val errors = AtomicInteger()
        val origin = "http://127.0.0.1:${server.localPort}/v1"
        private val worker = thread(name = "preference-ui-canary", isDaemon = true) {
            while (running.get()) {
                try {
                    server.accept().use { socket ->
                        requests.incrementAndGet()
                        socket.soTimeout = 2_000
                        val input = socket.getInputStream()
                        var tail = ""
                        var count = 0
                        while (count++ < 16_384 && !tail.endsWith("\r\n\r\n")) {
                            val byte = input.read()
                            if (byte < 0) break
                            tail = (tail + byte.toChar()).takeLast(4)
                        }
                        socket.getOutputStream().write(
                            "HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    }
                } catch (_: SocketTimeoutException) { /* Bounded accept; no request contents retained. */ }
                catch (_: Exception) { if (running.get()) errors.incrementAndGet() }
            }
        }
        fun calibrate() {
            Socket(InetAddress.getByName("127.0.0.1"), server.localPort).use { socket ->
                socket.soTimeout = 2_000
                socket.getOutputStream().write(
                    "GET /calibration HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n".toByteArray())
                check(socket.getInputStream().read() == 'H'.code)
            }
            check(requests.get() == 1 && errors.get() == 0)
        }
        override fun close() {
            running.set(false)
            server.close()
            worker.join(3_000)
            check(!worker.isAlive)
        }
    }

    private inner class Fixture(val context: ReaderStabilityContext, val store: BookStore, val canary: Canary) {
        // Dialog descendants use the real Activity application context. The runner
        // isolates that application too; observe its store, not a second local store.
        val ai = NativeAiStore(ReaderStabilityMount.bootstrap)
        val actions = NativeReadingActions(store).readerPreferences
        val db get() = store.writableDatabase
        lateinit var scenario: ActivityScenario<MainActivity>
        private val workspace = ReaderStabilityMount.bootstrap.getSharedPreferences("native_ai_workspace", 0)
        private val usageBefore: List<String>
        private val preferencesBefore: Map<String, *>
        init {
            assertTrue(File(db.path).canonicalPath.startsWith(context.root.canonicalPath + File.separator))
            ai.saveConfig(AiProviderConfig(baseUrl = canary.origin, apiKey = "preference-ui-fixture", model = "fixture"))
            usageBefore = ai.usageSummary()
            preferencesBefore = workspace.all.filterKeys { it != "reading_preferences_enabled" }
        }
        fun label(id: Int, vararg args: Any) = context.getString(id, *args)
        fun current(): NativeReaderPreferencePresentation = actions.presentation(key)
        fun chooseDirectly(choice: String) = actions.confirm(actions.expectation(key), choice,
            NativeProgressIdentity.getOrCreate(context), userAuthorized = true)
        fun rows(table: String) = ReadingSql.rows(db, table, "1 = 1", emptyArray())
        fun profileBytes() = ReadingSql.canonical(ReadingSql.array(rows("tb_reader_profile_items")))
        fun journalBytes() = ReadingSql.canonical(ReadingSql.array(rows("tb_agent_actions")))
        fun assertNoModel() {
            instrumentation.waitForIdleSync()
            assertEquals("No model transport beyond the calibration connection", 1, canary.requests.get())
            assertEquals("Loopback canary must remain healthy", 0, canary.errors.get())
            assertEquals(usageBefore, ai.usageSummary())
            assertEquals("No usage, attempt, or session settings changes", preferencesBefore,
                workspace.all.filterKeys { it != "reading_preferences_enabled" })
            listOf("tb_ai_sessions", "tb_reading_tasks").forEach { assertTrue(rows(it).isEmpty()) }
        }
        @Composable fun Content(activity: MainActivity) {
            // Keep the Activity's actual localized context through Dialog boundaries. A
            // CompositionLocal-only fake context is replaced by Android's Dialog owner.
            CompositionLocalProvider(LocalActivity provides activity,
                LocalActivityResultRegistryOwner provides activity,
                LocalDensity provides Density(context.resources.displayMetrics.density,
                    context.resources.configuration.fontScale)) {
                LocalizedApp { InkflowTheme { AiSettingsScreen(onDismiss = {}, bookStore = store) } }
            }
        }
        fun waitGate(checked: Boolean) {
            reach(label(R.string.reader_preferences_beta), forward = false)
            await("gate state") {
                gate(label(R.string.reader_preferences_beta))?.let { it.isEnabled && it.isChecked == checked } == true
            }
            assertEquals(checked, ai.readingPreferencesEnabled())
        }
        fun toggle(checked: Boolean) {
            reach(label(R.string.reader_preferences_beta), forward = false)
            click(label(R.string.reader_preferences_beta))
            waitGate(checked)
        }
        fun choose(choice: Int) {
            reach(label(choice))
            click(label(choice))
            awaitText(label(R.string.reader_preferences_confirm_title))
        }
        fun approve() = click(label(R.string.reader_preferences_confirm))
        fun restartActivity() {
            // Android preserves an attached window for recreate(). The isolation runner
            // intentionally rejects that path before the default app can compose.
            scenario.close()
            scenario = ActivityScenario.launch(MainActivity::class.java)
            instrumentation.waitForIdleSync()
        }
        fun confirmed(choice: String, resource: Int) {
            val summary = label(R.string.reader_preferences_confirmed, label(resource))
            reach(summary, forward = false)
            await("confirmed state") { current().status == ReaderProfileStatus.CONFIRMED && current().choice == choice }
        }
    }

    private fun fixture(locale: String = "en", fontScale: Float = 1f,
                        seed: (Fixture) -> Unit = {}, test: (Fixture) -> Unit) {
        assumeTrue("Use NativeReaderStabilityRunner to isolate MainActivity startup and recovery",
            instrumentation is NativeReaderStabilityRunner)
        check(ReaderStabilityMount.mount == null) { "Another fixture owns the activity mount" }
        val bootstrap = ReaderStabilityMount.bootstrap
        check(bootstrap.root.isDirectory || bootstrap.root.mkdirs())
        val configuration = Configuration(bootstrap.baseContext.resources.configuration).apply {
            setLocale(Locale.forLanguageTag(locale)); this.fontScale = fontScale
        }
        val context = ReaderStabilityContext(bootstrap.baseContext.createConfigurationContext(configuration),
            File(bootstrap.cacheDir, "preference-ui-${UUID.randomUUID()}"))
        val originalLanguage = NativeLocaleController.choice
        val canary = Canary()
        var books: BookStore? = null
        try {
            canary.calibrate()
            instrumentation.runOnMainSync { NativeLocaleController.select(AppLanguage.entries.first { it.tag == locale || it.tag.startsWith("$locale-") }) }
            val store = BookStore(context)
            books = store
            val f = Fixture(context, store, canary)
            seed(f)
            ReaderStabilityMount.mount = { activity -> activity.setContent { f.Content(activity) } }
            f.scenario = ActivityScenario.launch(MainActivity::class.java)
            try {
                instrumentation.waitForIdleSync()
                reach(f.label(R.string.reader_preferences_beta), forward = false)
                test(f)
                f.assertNoModel()
            } finally { f.scenario.close() }
        } finally {
            ReaderStabilityMount.mount = null
            instrumentation.runOnMainSync { NativeLocaleController.select(AppLanguage.entries.firstOrNull { it.tag == originalLanguage }) }
            try { canary.close() } finally {
                books?.close()
                listOf(context, bootstrap).forEach { scoped ->
                    scoped.flushPreferences()
                    val ledger = File(scoped.root, "preference-names.txt")
                    if (ledger.isFile) ledger.readLines().distinct().forEach { name ->
                        check(name.startsWith(scoped.root.name + "-"))
                        scoped.baseContext.deleteSharedPreferences(name)
                    }
                    check(scoped.root.deleteRecursively())
                }
            }
        }
    }

    @Test fun betaDefaultsOffAndPersistsAcrossActivityReplacement() = fixture { f ->
        f.waitGate(false)
        assertNull(f.current().choice)
        assertTrue(f.actions.history().isEmpty())
        reach(f.label(R.string.reader_preferences_default))
        f.toggle(true)
        f.restartActivity()
        f.waitGate(true)
        f.toggle(false)
        f.restartActivity()
        f.waitGate(false)
        assertTrue(f.rows("tb_reader_profile_items").isEmpty())
        assertTrue(f.actions.history().isEmpty())
    }

    @Test fun choicesRequireExplicitConfirmationAndDisablingPreservesThem() = fixture { f ->
        f.waitGate(false)
        f.toggle(true)
        f.choose(R.string.reader_preferences_detailed)
        assertNull(f.current().choice)
        assertTrue(f.actions.history().isEmpty())
        click(f.label(R.string.cancel))
        assertNull(f.current().choice)
        f.choose(R.string.reader_preferences_detailed)
        f.approve()
        f.confirmed("detailed", R.string.reader_preferences_detailed)
        val action = f.actions.history().single()
        assertEquals(key, action.targetId)
        assertEquals("profile.confirm", action.kind)
        val state = f.profileBytes()
        val journal = f.journalBytes()
        f.toggle(false)
        f.restartActivity()
        f.waitGate(false)
        assertEquals(state, f.profileBytes())
        assertEquals(journal, f.journalBytes())
        f.toggle(true)
        f.confirmed("detailed", R.string.reader_preferences_detailed)
        assertEquals(state, f.profileBytes())
        assertEquals(journal, f.journalBytes())
    }

    @Test fun resetNeedsConfirmationAndHistoryUndoRestoresTheConfirmedChoiceAndOriginalTime() = fixture { f ->
        f.waitGate(false)
        f.toggle(true)
        f.choose(R.string.reader_preferences_balanced)
        f.approve()
        f.confirmed("balanced", R.string.reader_preferences_balanced)
        reach(f.label(R.string.reader_preferences_reset))
        click(f.label(R.string.reader_preferences_reset))
        awaitText(f.label(R.string.reader_preferences_reset_confirm))
        assertEquals("balanced", f.current().choice)
        click(f.label(R.string.cancel))
        assertEquals(1, f.actions.history().size)
        click(f.label(R.string.reader_preferences_reset))
        f.approve()
        reach(f.label(R.string.reader_preferences_default), forward = false)
        assertNull(f.current().choice)
        assertNull(f.current().status)
        assertTrue(f.ai.readingPreferencesEnabled())
        val reset = f.actions.history().first { it.kind == "profile.reset" }
        reach(f.label(R.string.reader_preferences_history))
        click(f.label(R.string.reader_preferences_history))
        reach(f.label(R.string.reader_preferences_action_reset))
        val date = Date(reset.createdAt)
        val timestamp = f.label(R.string.reader_preferences_timestamp,
            DateFormat.getDateInstance(DateFormat.MEDIUM, f.context.resources.configuration.locales[0]).format(date),
            android.text.format.DateFormat.getTimeFormat(f.context).format(date))
        reach(timestamp)
        reach(f.label(R.string.undo))
        click(f.label(R.string.undo))
        awaitText(f.label(R.string.reader_preferences_undo_confirm,
            f.label(R.string.reader_preferences_action_reset), timestamp))
        assertNull(f.current().choice)
        f.approve()
        f.confirmed("balanced", R.string.reader_preferences_balanced)
        val undone = f.actions.history().single { it.id == reset.id }
        assertEquals("undone", undone.status)
        assertEquals(reset.createdAt, undone.createdAt)
    }

    @Test fun staleConfirmationAndUndoCannotOverwriteAConcurrentPreferenceChange() = fixture { f ->
        f.waitGate(false)
        f.toggle(true)
        f.choose(R.string.reader_preferences_brief)
        f.chooseDirectly("balanced")
        val concurrent = f.journalBytes()
        f.approve()
        reach(f.label(R.string.reader_preferences_changed))
        assertEquals(concurrent, f.journalBytes())
        f.confirmed("balanced", R.string.reader_preferences_balanced)
        reach(f.label(R.string.reader_preferences_history))
        click(f.label(R.string.reader_preferences_history))
        reach(f.label(R.string.undo))
        click(f.label(R.string.undo))
        f.chooseDirectly("detailed")
        val later = f.journalBytes()
        f.approve()
        reach(f.label(R.string.reader_preferences_undo_conflict))
        f.confirmed("detailed", R.string.reader_preferences_detailed)
        assertEquals(later, f.journalBytes())
    }

    @Test fun rejectedPreferenceShowsDefaultBehaviorAndCanBeExplicitlyReplaced() = fixture(seed = { f ->
        f.actions.reject(f.actions.expectation(key), "brief", NativeProgressIdentity.getOrCreate(f.context), true)
    }) { f ->
        f.waitGate(false)
        reach(f.label(R.string.reader_preferences_rejected, f.label(R.string.reader_preferences_brief)))
        f.toggle(true)
        f.choose(R.string.reader_preferences_detailed)
        assertEquals(ReaderProfileStatus.REJECTED, f.current().status)
        f.approve()
        f.confirmed("detailed", R.string.reader_preferences_detailed)
    }

    @Test fun opaquePreferenceStillAllowsDisablingBetaAndPreservesAllBytes() = fixture(seed = { f ->
        f.ai.setReadingPreferencesEnabled(true)
        f.chooseDirectly("brief")
        val row = f.rows("tb_reader_profile_items").single()
        val opaque = JSONObject(row.getString("value_json")).put("schemaVersion", 999)
            .put("futureField", "preserve this payload exactly").toString()
        assertEquals(1, f.db.update("tb_reader_profile_items", ContentValues().apply {
            put("value_json", opaque)
        }, "profile_key = ?", arrayOf(key)))
    }) { f ->
        val state = f.profileBytes()
        val journal = f.journalBytes()
        f.waitGate(true)
        reach(f.label(R.string.reader_preferences_failed))
        assertNull(find(f.label(R.string.reader_preferences_default)))
        f.toggle(false)
        f.restartActivity()
        f.waitGate(false)
        reach(f.label(R.string.reader_preferences_retry))
        click(f.label(R.string.reader_preferences_retry))
        reach(f.label(R.string.reader_preferences_failed))
        assertEquals(state, f.profileBytes())
        assertEquals(journal, f.journalBytes())
    }

    @Test fun allFourLanguagesKeepConfirmationAndResetReachableAtLargeFontSize() {
        listOf("en", "zh", "ja", "ko").forEach { locale ->
            fixture(locale, fontScale = 1.8f) { f ->
                f.waitGate(false)
                f.toggle(true)
                f.choose(R.string.reader_preferences_brief)
                reach(f.label(R.string.reader_preferences_confirm_body, f.label(R.string.reader_preferences_brief)))
                saveScreenshot("confirmation-$locale-large-font.png")
                f.approve()
                f.confirmed("brief", R.string.reader_preferences_brief)
                saveScreenshot("confirmed-$locale-large-font.png")
                reach(f.label(R.string.reader_preferences_reset))
                click(f.label(R.string.reader_preferences_reset))
                reach(f.label(R.string.reader_preferences_reset_confirm))
                f.approve()
                reach(f.label(R.string.reader_preferences_default), forward = false)
                assertNull(f.current().choice)
            }
        }
    }

    private fun saveScreenshot(name: String) {
        instrumentation.waitForIdleSync()
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null),
            "reader-preference-ui-evidence").apply { check(isDirectory || mkdirs()) }
        checkNotNull(instrumentation.uiAutomation.takeScreenshot()).let { bitmap ->
            try {
                File(directory, name).outputStream().use {
                    check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { bitmap.recycle() }
        }
    }

    private fun await(description: String, timeout: Long = 10_000, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeout
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(75)
        }
        if (!condition()) {
            val labels = nodes().mapNotNull { it.text?.toString() ?: it.contentDescription?.toString() }.take(60)
            val directory = File(instrumentation.targetContext.getExternalFilesDir(null),
                "reader-preference-ui-evidence").apply { check(isDirectory || mkdirs()) }
            instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
                try { File(directory, "failure-${SystemClock.uptimeMillis()}.png").outputStream().use {
                    check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                } } finally { bitmap.recycle() }
            }
            fail("$description; visible fixture labels=$labels")
        }
    }
    private fun root(): AccessibilityNodeInfo? {
        if (Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
        return instrumentation.uiAutomation.rootInActiveWindow
    }
    private fun visible(node: AccessibilityNodeInfo) = node.isVisibleToUser && !Rect().also(node::getBoundsInScreen).isEmpty
    private fun nodes(node: AccessibilityNodeInfo? = root()): List<AccessibilityNodeInfo> {
        if (node == null || !node.refresh()) return emptyList()
        return buildList {
            if (visible(node)) add(node)
            for (index in 0 until node.childCount) addAll(nodes(node.getChild(index)))
        }
    }
    private fun find(label: String) = nodes().firstOrNull {
        it.text?.toString() == label || it.contentDescription?.toString() == label
    }
    private fun gate(label: String): AccessibilityNodeInfo? {
        var node = find(label)
        while (node != null && node.refresh()) {
            if (node.isCheckable) return node
            node = node.parent
        }
        return null
    }
    private fun click(label: String) = await("Enabled control: $label") {
        var node = find(label)
        var clicked = false
        while (node != null && node.refresh()) {
            if (node.isClickable && node.isEnabled && visible(node)) {
                clicked = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                break
            }
            node = node.parent
        }
        clicked
    }
    private fun awaitText(label: String) = await("Expected localized text") { find(label) != null }
    private fun reach(label: String, forward: Boolean = true) {
        var direction = forward
        var previous: List<String>? = null
        var stationary = 0
        await("Reach localized text: $label") {
            if (find(label) != null) true else {
                val current = nodes()
                val labels = current.map { "${it.text}|${Rect().also(it::getBoundsInScreen)}" }
                stationary = if (labels == previous) stationary + 1 else 0
                previous = labels
                val scroll = current.firstOrNull { it.isScrollable }
                if (scroll != null) {
                    if (stationary >= 3) { direction = !direction; stationary = 0 }
                    val moved = scroll.performAction(if (direction) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
                    if (!moved) { direction = !direction; stationary = 0 }
                }
                false
            }
        }
    }
}
