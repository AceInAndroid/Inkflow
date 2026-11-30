package com.aceinandroid.inkflow

import android.content.ContentValues
import android.content.res.Configuration
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aceinandroid.inkflow.ai.BookWikiRepository
import com.aceinandroid.inkflow.ai.NativeAiStore
import com.aceinandroid.inkflow.ai.NativeBookSourceResolver
import com.aceinandroid.inkflow.ai.ReadingSql
import com.aceinandroid.inkflow.core.AiProviderConfig
import com.aceinandroid.inkflow.core.ReaderEngineMode
import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import com.aceinandroid.inkflow.core.ai.BookMaterialSource
import com.aceinandroid.inkflow.core.ai.BookViewAuthorization
import com.aceinandroid.inkflow.ui.reader.ReaderPageTurnAnimation
import com.aceinandroid.inkflow.ui.reader.ReaderScreen
import com.aceinandroid.inkflow.ui.theme.InkflowTheme
import org.json.JSONArray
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
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

/**
 * C1 real reader route; no direct AiReadingSheet/BookHubContent mount or navigation callbacks.
 * Requires NativeReaderStabilityRunner and -e exerciseReadingOutlineReader true.
 * Disposable EPUB2, source-verified Wiki and calibrated loopback provider only. The runner
 * isolates MainActivity startup as well as reader storage. No real book/provider is opened.
 * Recreation, retained list geometry and TTS belong to their separate acceptance suites.
 *
 * Parent builds/installs; expected device command after installing the matching test APK:
 * adb shell am instrument -w -r -e exerciseReadingOutlineReader true \
 *   -e class com.aceinandroid.inkflow.NativeReadingOutlineReaderDeviceTest \
 *   com.aceinandroid.inkflow.test/com.aceinandroid.inkflow.NativeReaderStabilityRunner
 */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalComposeUiApi::class)
class NativeReadingOutlineReaderDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val safeId = "native:0000000000000031"
    private val conceptId = "native:0000000000000032"
    private val unreadId = "native:0000000000000033"
    private val unreadConceptId = "native:0000000000000034"
    private val unreadSameChapterId = "native:0000000000000035"
    private val safeTitle = "C1 safe chapter"
    private val conceptTitle = "C1 safe concept"
    private val safeQuote = "Exact C1 safe chapter evidence."
    private val conceptQuote = "Exact C1 safe concept evidence."
    private val unreadQuote = "Exact C1 unread chapter evidence."
    private val unreadConceptQuote = "Exact C1 unread concept evidence."
    private val unreadSameChapterQuote = "Exact C1 unread current chapter evidence."
    private val unreadTitles = listOf("C1 unread chapter", "C1 unread concept", "C1 unread current concept")

    private class Canary : Closeable {
        private val running = AtomicBoolean(true)
        private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
        val requests = AtomicInteger()
        val errors = AtomicInteger()
        val origin = "http://127.0.0.1:${server.localPort}/v1"
        private val worker = thread(name = "outline-reader-canary", isDaemon = true) {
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
                } catch (_: SocketTimeoutException) { /* Bounded local listener; never retain payloads. */ }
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
        val db get() = store.writableDatabase
        val ai = NativeAiStore(context).apply {
            saveConfig(AiProviderConfig(baseUrl = canary.origin, apiKey = "outline-reader-local-fixture",
                model = "outline-reader-local-fixture"))
        }
        private val aiPrefs = context.getSharedPreferences("native_ai_workspace", 0)
        private val imported = store.import(Uri.fromFile(createEpub(context)))
        val document = BookParser.inspect(imported.file, imported.title)
        val originalChapter = 1
        val originalText = BookParser.readChapter(imported.file, document.chapters[originalChapter])
        // An interior text-node character avoids CFI ambiguity at normalized paragraph separators.
        val originalOffset = originalText.indexOf("Outline chapter 1 paragraph 24.") + 9
        val originalCfi = pointCfi(originalChapter, originalOffset)
        val originalProgress = (originalChapter + originalOffset.toDouble() / originalText.length) / document.chapters.size
        val snapshot = ReadingContextSnapshot(imported.title, imported.author, document.chapters[originalChapter].title,
            precedingContext = originalText.substring(originalOffset - 80, originalOffset),
            progressPercent = (originalProgress * 100).toInt(), readingProgress = originalProgress,
            chapterIndex = originalChapter, readOffset = originalOffset)
        val book: StoredBook
        val source: BookMaterialSource
        private val aiTablesBefore: Map<String, String>
        private val usageBefore = ai.usageSummary()
        private val preferencesBefore: Map<String, *>

        init {
            assertEquals("three_real_epub_spine_chapters", 3, document.chapters.size)
            assertEquals("actual_v22_schema", 22, db.version)
            check(imported.file.canonicalPath.startsWith(context.root.canonicalPath + File.separator))
            check(originalOffset > 100 && originalOffset + 100 < originalText.indexOf(unreadSameChapterQuote))
            ReaderControlsStore(context).apply {
                setReaderEngineMode(ReaderEngineMode.NATIVE_PAGED)
                setPageTurnAnimation(ReaderPageTurnAnimation.NONE)
            }
            store.savePosition(imported.id, originalChapter, originalCfi, originalProgress)
            book = store.all().single { it.id == imported.id }
            source = seed(safeId, "wiki.chapter", safeTitle, 0, safeQuote)
            seed(conceptId, "wiki.concept", conceptTitle, 0, conceptQuote)
            seed(unreadId, "wiki.chapter", unreadTitles[0], 2, unreadQuote)
            seed(unreadConceptId, "wiki.concept", unreadTitles[1], 2, unreadConceptQuote)
            seed(unreadSameChapterId, "wiki.concept", unreadTitles[2], 1, unreadSameChapterQuote)
            val repository = BookWikiRepository(store)
            assertEquals("fixture_safe_projection", setOf(safeId, conceptId),
                repository.materials(book.id, originalProgress, snapshot).map { it.id }.toSet())
            assertEquals("unread_fixtures_exist_but_require_explicit_view_grant", 5,
                repository.materials(book.id, originalProgress, snapshot, BookViewAuthorization(book.id, true)).size)
            assertEquals("fixture_evidence_resolves_without_view_grant", source,
                NativeBookSourceResolver(store).resolve(book.id, source, snapshot))
            assertNull("fabricated_evidence_rejected", NativeBookSourceResolver(store).resolve(book.id,
                source.copy(text = "A fabricated C1 quote absent from this book."), snapshot))
            assertEquals("original_cfi_exact_character", originalOffset,
                requireNotNull(BookParser.readEpubText(book.file, document.chapters[originalChapter]).offsetForCfi(originalCfi)))
            aiTablesBefore = aiTables()
            preferencesBefore = aiPrefs.all.toMap()
        }
        fun pointCfi(chapterIndex: Int, offset: Int): String {
            val chapter = document.chapters[chapterIndex]
            return requireNotNull(BookParser.readEpubText(imported.file, chapter).cfiAt(requireNotNull(chapter.baseCfi), offset))
        }
        private fun seed(id: String, kind: String, title: String, chapterIndex: Int, quote: String): BookMaterialSource {
            val chapter = document.chapters[chapterIndex]
            val body = BookParser.readEpubText(imported.file, chapter)
            val text = BookParser.readChapter(imported.file, chapter)
            assertEquals("epub_parser_and_cfi_use_same_text", text, body.text)
            val start = text.indexOf(quote)
            check(start >= 0 && text.indexOf(quote, start + 1) == -1)
            val end = start + quote.length
            val source = BookMaterialSource(chapter.path, chapter.title,
                requireNotNull(body.rangeCfiAt(requireNotNull(chapter.baseCfi), start, end)), quote,
                (chapterIndex + end.toDouble() / text.length) / document.chapters.size, chapterIndex, end)
            assertEquals("exact_source_range_cfi", start until end, body.offsetsForRange(source.cfi))
            assertEquals("source_verified_against_actual_epub", source,
                NativeBookSourceResolver(store).resolve(imported.id, source, snapshot, BookViewAuthorization(imported.id, true)))
            if (id in listOf(unreadId, unreadConceptId, unreadSameChapterId)) {
                assertNull("unread_source_rejected_by_safe_boundary",
                    NativeBookSourceResolver(store).resolve(imported.id, source, snapshot))
            }
            val now = System.currentTimeMillis()
            ReadingSql.transaction(db) {
                db.insertOrThrow("tb_book_wiki_entries", null, ContentValues().apply {
                    put("id", id); put("book_id", imported.id); put("kind", kind); put("title", title)
                    put("summary", "$title summary"); put("content_markdown", "$title body")
                    put("visible_from_progress", source.progress); put("epistemic_status", "textFact")
                    put("status", "active"); put("version", 1); put("user_corrected", 0)
                    put("sort_key", start.toString()); put("created_at", now); put("updated_at", now)
                })
                db.insertOrThrow("tb_book_wiki_entry_sources", null, ContentValues().apply {
                    put("id", "$id:source:$chapterIndex:$end"); put("entry_id", id); put("book_id", imported.id)
                    put("chapter_href", source.chapterHref); put("chapter_title", source.chapterTitle)
                    put("cfi", source.cfi); put("text_snapshot", quote); put("source_progress", source.progress)
                    put("created_at", now)
                })
            }
            return source
        }
        private fun aiTables(): Map<String, String> {
            val tables = db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table' AND name LIKE 'tb_%'", null).use {
                buildList { while (it.moveToNext()) add(it.getString(0)) }
            }.filter { table ->
                // The real ReaderScreen records elapsed reading time on close. It is
                // ordinary reader telemetry, not an AI mutation or a model request.
                table != "tb_reading_time" &&
                    listOf("tb_ai_", "tb_reading_", "tb_agent_", "tb_book_wiki").any(table::startsWith)
            }
            return tables.associateWith { ReadingSql.canonical(ReadingSql.array(ReadingSql.rows(db, it, "1 = 1", emptyArray()))) }
        }
        fun assertPassive() {
            assertEquals("zero_application_transport_requests_after_one_calibration", 1, canary.requests.get())
            assertEquals("canary_listener_errors", 0, canary.errors.get())
            assertEquals("ai_and_wiki_tables_unchanged", aiTablesBefore, aiTables())
            assertEquals("ai_preferences_and_attempt_journal_unchanged", preferencesBefore, aiPrefs.all)
            assertEquals("model_usage_unchanged", usageBefore, ai.usageSummary())
            listOf("tb_ai_sessions", "tb_reading_tasks", "tb_agent_actions").forEach { table ->
                assertTrue("no_new_session_task_or_action_$table", ReadingSql.rows(db, table, "1 = 1", emptyArray()).isEmpty())
            }
        }
        fun label(id: Int) = context.getString(id)
    }

    @Test fun contentsOutlineVerifiedSourceAndQueryBackRestoreExactEpubCursorWithoutModel() = withFixture { f ->
        assertReaderAnchor(f, f.originalChapter, f.originalOffset, f.originalCfi, f.originalText)
        clickText(f.label(R.string.inkflow_menu_contents))
        // This click is the production ReaderMenuSheet MenuAction, not the outline mode chip.
        reach { findText(f.label(R.string.inkflow_ai_outline)) != null }
        clickText(f.label(R.string.inkflow_ai_outline))
        await("production_ai_sheet_open") { findText(f.label(R.string.ai_assistant)) != null }
        reach(false) { findText(f.label(R.string.inkflow_ai_outline)) != null }
        assertTrue("contents_action_selected_outline_without_an_extra_chip_click", selectedText(f.label(R.string.inkflow_ai_outline)))
        reach { findText(safeTitle) != null }
        reach { findText(conceptTitle) != null }
        scanSafeOutline(f)
        f.assertPassive()

        clickMaterialSource(safeTitle, f.label(R.string.p1_sources))
        await("source_modal_contains_verified_quote") {
            findText(f.label(R.string.p1_source_title)) != null && findText(safeQuote) != null
        }
        // The modal owns the active accessibility window; inspect the saved cursor underneath it.
        val underModal = f.store.all().single { it.id == f.book.id }
        assertEquals("source_preview_does_not_navigate_chapter", f.originalChapter, underModal.position)
        assertEquals("source_preview_does_not_navigate_cfi", f.originalCfi, underModal.cfi)
        assertNull("showing_source_modal_does_not_start_queryback", findText(f.label(R.string.inkflow_query_back_reading)))
        f.assertPassive()
        clickText(f.label(R.string.p1_open_source))
        val sourceStart = f.source.endOffset - f.source.text.length
        val sourceText = BookParser.readChapter(f.book.file, f.document.chapters[f.source.chapterIndex])
        assertReaderAnchor(f, f.source.chapterIndex, sourceStart, f.pointCfi(f.source.chapterIndex, sourceStart), sourceText)
        await("queryback_available_after_real_source_navigation") { findText(f.label(R.string.inkflow_query_back_ai)) != null }
        f.assertPassive()

        clickText(f.label(R.string.inkflow_query_back_ai))
        await("returned_to_same_book_workspace") { findText(f.label(R.string.ai_assistant)) != null }
        // Materials follow the saved reader boundary, while QueryBack preserves the
        // conversation snapshot. At the quote's start its endpoint is not read yet;
        // retaining outline mode must not retain rows beyond that current boundary.
        reach(false) { findText(f.label(R.string.inkflow_ai_outline)) != null }
        assertTrue("return_to_ai_retains_outline_mode", selectedText(f.label(R.string.inkflow_ai_outline)))
        val rewound = f.store.all().single { it.id == f.book.id }
        assertTrue("earlier_saved_cursor_filters_both_material_endpoints",
            BookWikiRepository(f.store).materials(f.book.id, rewound.progress,
                f.snapshot.copy(chapterIndex = f.source.chapterIndex, readOffset = sourceStart,
                    readingProgress = rewound.progress)).isEmpty())
        scanSafeOutline(f, listOf(safeTitle, conceptTitle))
        f.assertPassive()
        clickText(f.label(R.string.close))
        clickText(f.label(R.string.inkflow_query_back_reading))
        assertReaderAnchor(f, f.originalChapter, f.originalOffset, f.originalCfi, f.originalText)
        assertEquals("exact_original_progress_restored", f.originalProgress,
            f.store.all().single { it.id == f.book.id }.progress, 0.0)
        await("queryback_excursion_cleared") {
            findText(f.label(R.string.inkflow_query_back_reading)) == null && findText(f.label(R.string.inkflow_query_back_ai)) == null
        }
        clickText(f.label(R.string.inkflow_quick_ai))
        await("same_workspace_reopens_after_exact_reading_return") { findText(f.label(R.string.ai_assistant)) != null }
        reach(false) { findText(f.label(R.string.inkflow_ai_outline)) != null }
        assertTrue("restored_reader_keeps_outline_mode", selectedText(f.label(R.string.inkflow_ai_outline)))
        reach { findText(safeTitle) != null }
        reach { findText(conceptTitle) != null }
        assertNoUnread(f)
        f.assertPassive()
        instrumentation.sendStatus(0, Bundle().apply {
            putString("readingOutlineReaderEvidence", JSONObject().put("route", "contents-outline-source-queryback")
                .put("exactCfiRestored", true).put("exactOffsetRestored", true)
                .put("applicationRequests", f.canary.requests.get() - 1).toString())
        })
    }

    private fun withFixture(test: (Fixture) -> Unit) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("exerciseReadingOutlineReader") == "true")
        check(instrumentation is NativeReaderStabilityRunner) { "isolated_runner_required" }
        val bootstrap = ReaderStabilityMount.bootstrap
        val context = ReaderStabilityContext(bootstrap.baseContext.createConfigurationContext(
            Configuration(bootstrap.baseContext.resources.configuration).apply { setLocale(Locale.ENGLISH) }),
            File(bootstrap.cacheDir, "reading-outline-reader-${UUID.randomUUID()}"))
        val canary = Canary()
        val store = BookStore(context)
        try {
            canary.calibrate()
            val fixture = Fixture(context, store, canary)
            ReaderStabilityMount.mount = { activity ->
                activity.setContent {
                    CompositionLocalProvider(LocalContext provides context, LocalActivity provides activity,
                        LocalConfiguration provides context.resources.configuration, LocalResources provides context.resources) {
                        InkflowTheme {
                            Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
                                ReaderScreen(fixture.book, store, remember { SnackbarHostState() }, fixture.originalOffset, {})
                            }
                        }
                    }
                }
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                instrumentation.waitForIdleSync()
                try { test(fixture) }
                catch (failure: Throwable) {
                    // Only disposable synthetic labels, never files, credentials, or provider payloads.
                    runCatching { instrumentation.sendStatus(0, Bundle().apply {
                        putString("readingOutlineReaderFailureUi", JSONArray().apply {
                            nodes().take(100).forEach { node -> put(JSONObject().put("text", text(node)?.take(200))
                                .put("tag", node.viewIdResourceName).put("bounds", bounds(node).toShortString())) }
                        }.toString())
                    }) }
                    throw failure
                }
            }
            // Activity teardown may flush reading progress; it must never register AI work.
            val until = SystemClock.uptimeMillis() + 600
            while (SystemClock.uptimeMillis() < until) { fixture.assertPassive(); SystemClock.sleep(100) }
        } finally {
            ReaderStabilityMount.mount = null
            try { canary.close() } finally {
                try { store.close() } finally {
                    listOf(context, bootstrap).forEach { scoped ->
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
    }

    private fun createEpub(context: ReaderStabilityContext): File = File(context.root, "C1 synthetic.epub").apply {
        ZipOutputStream(outputStream()).use { zip ->
            fun entry(path: String, value: String) {
                zip.putNextEntry(ZipEntry(path)); zip.write(value.toByteArray(Charsets.UTF_8)); zip.closeEntry()
            }
            val mime = "application/epub+zip".toByteArray(Charsets.US_ASCII)
            zip.putNextEntry(ZipEntry("mimetype").apply {
                method = ZipEntry.STORED; size = mime.size.toLong(); compressedSize = mime.size.toLong()
                crc = CRC32().apply { update(mime) }.value
            })
            zip.write(mime); zip.closeEntry()
            entry("META-INF/container.xml", """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OPS/book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
            entry("OPS/book.opf", """<package version="2.0" unique-identifier="book-id" xmlns="http://www.idpf.org/2007/opf"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="book-id">c1-disposable-fixture</dc:identifier><dc:title>C1 synthetic EPUB</dc:title><dc:creator>Local device fixture</dc:creator><dc:language>en</dc:language></metadata><manifest><item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>""" +
                (0..2).joinToString("") { "<item id=\"c$it\" href=\"c$it.xhtml\" media-type=\"application/xhtml+xml\"/>" } +
                "</manifest><spine toc=\"ncx\">" + (0..2).joinToString("") { "<itemref idref=\"c$it\"/>" } + "</spine></package>")
            entry("OPS/toc.ncx", """<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1"><head><meta name="dtb:uid" content="c1-disposable-fixture"/></head><docTitle><text>C1 synthetic EPUB</text></docTitle><navMap>""" +
                (0..2).joinToString("") { "<navPoint id=\"nav$it\" playOrder=\"${it + 1}\"><navLabel><text>Outline chapter $it</text></navLabel><content src=\"c$it.xhtml\"/></navPoint>" } + "</navMap></ncx>")
            (0..2).forEach { chapter ->
                entry("OPS/c$chapter.xhtml", """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Outline chapter $chapter</title></head><body><h1>Outline chapter $chapter</h1>""" +
                    (0 until 80).joinToString("") { paragraph ->
                        val quote = when (chapter to paragraph) {
                            0 to 1 -> safeQuote
                            0 to 8 -> conceptQuote
                            1 to 55 -> unreadSameChapterQuote
                            2 to 1 -> unreadQuote
                            2 to 8 -> unreadConceptQuote
                            else -> "Only disposable local prose appears in this chapter."
                        }
                        "<p>Outline chapter $chapter paragraph $paragraph. $quote The reader follows this exact sentence through the quiet library.</p>"
                    } + "</body></html>")
            }
        }
    }

    private fun assertReaderAnchor(f: Fixture, chapter: Int, offset: Int, cfi: String, chapterText: String) {
        await("exact_persisted_epub_cursor_and_actual_reader_text") {
            val current = f.store.all().single { it.id == f.book.id }
            current.position == chapter && current.cfi == cfi &&
                nodes().any { !it.isEditable && it.text?.contains(chapterText.substring(offset, offset + 30)) == true }
        }
        val current = f.store.all().single { it.id == f.book.id }
        assertEquals("exact_epub_chapter", chapter, current.position)
        assertEquals("exact_epub_cfi", cfi, current.cfi)
        assertEquals("exact_epub_character_offset", offset,
            requireNotNull(BookParser.readEpubText(f.book.file, f.document.chapters[chapter]).offsetForCfi(current.cfi)))
    }
    private fun assertNoUnread(f: Fixture) {
        val shown = nodes().mapNotNull(::text)
        (unreadTitles.flatMap { listOf(it, "$it summary", "$it body") } +
            listOf(unreadQuote, unreadConceptQuote, unreadSameChapterQuote)).forEach { forbidden ->
            assertFalse("unread_outline_text_hidden", shown.any { it.contains(forbidden) })
        }
        assertNull("no_implicit_view_all_grant", findText(f.label(R.string.inkflow_all_content_active)))
    }
    private fun scanSafeOutline(f: Fixture, additionallyHidden: List<String> = emptyList()) {
        var previous: List<String>? = null
        repeat(45) {
            assertNoUnread(f)
            additionallyHidden.forEach { assertNull("rewound_material_not_visible", findText(it)) }
            val shown = nodes().map { "${it.viewIdResourceName}:${text(it)}:${bounds(it)}" }
            if (shown == previous) return
            previous = shown
            if (!scrollStep(true)) return
            SystemClock.sleep(100)
        }
        fail("safe_outline_scan_did_not_finish")
    }
    private fun root(): AccessibilityNodeInfo? {
        if (Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
        return instrumentation.uiAutomation.rootInActiveWindow
    }
    private fun bounds(node: AccessibilityNodeInfo) = Rect().also(node::getBoundsInScreen)
    private fun text(node: AccessibilityNodeInfo) = node.text?.toString() ?: node.contentDescription?.toString()
    private fun nodes(node: AccessibilityNodeInfo? = root()): List<AccessibilityNodeInfo> {
        if (node == null || !node.refresh()) return emptyList()
        return buildList {
            if (node.isVisibleToUser && !bounds(node).isEmpty) add(node)
            for (index in 0 until node.childCount) addAll(nodes(node.getChild(index)))
        }
    }
    private fun findText(label: String) = nodes().firstOrNull { text(it) == label }
    private fun selectedText(label: String) = clickable(findText(label))?.let { it.isSelected || it.isChecked } == true
    private fun clickable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var current = node
        while (current != null && current.refresh()) {
            if (current.isClickable) return current.takeIf { it.isEnabled && it.isVisibleToUser && !bounds(it).isEmpty }
            current = current.parent
        }
        return null
    }
    private fun clickText(label: String) = await("accessible_localized_control_click") {
        nodes().filter { text(it) == label }.firstNotNullOfOrNull(::clickable)
            ?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }
    // ModalBottomSheet owns a separate semantic window, so the outer fixture's
    // testTagsAsResourceId does not propagate. Use actual text/selection semantics.
    private fun clickMaterialSource(title: String, control: String) {
        reach(false) { findText(title) != null }
        await("source_control_for_exact_material") {
            for (node in nodes().filter { text(it) == title }) {
                val titleBottom = bounds(node).bottom
                var ancestor: AccessibilityNodeInfo? = node
                while (ancestor != null && !ancestor.isScrollable) {
                    val button = nodes(ancestor).firstOrNull {
                        text(it) == control && bounds(it).top >= titleBottom
                    }?.let(::clickable)
                    if (button != null) return@await button.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    ancestor = ancestor.parent
                }
            }
            scrollStep(true)
            false
        }
    }
    private fun reach(forward: Boolean = true, found: () -> Boolean) = await("outline_control_reachable") {
        if (found()) true else { scrollStep(forward); false }
    }
    private fun scrollStep(forward: Boolean): Boolean {
        val list = nodes().firstOrNull { it.isScrollable && bounds(it).height() > 120 &&
            it.className?.toString() != "android.widget.HorizontalScrollView" } ?: return false
        val rect = bounds(list)
        val distance = minOf(480, rect.height() / 3) * if (forward) -1 else 1
        val started = SystemClock.uptimeMillis()
        for (step in 0..10) {
            val action = when (step) { 0 -> MotionEvent.ACTION_DOWN; 10 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
            val event = MotionEvent.obtain(started, SystemClock.uptimeMillis(), action,
                rect.centerX().toFloat(), rect.centerY() + distance * minOf(step, 8) / 8f, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            try { check(instrumentation.uiAutomation.injectInputEvent(event, true)) }
            finally { event.recycle() }
            SystemClock.sleep(if (step >= 8) 60 else 25)
        }
        return true
    }
    private fun await(category: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(100)
        }
        fail(category)
    }
}
