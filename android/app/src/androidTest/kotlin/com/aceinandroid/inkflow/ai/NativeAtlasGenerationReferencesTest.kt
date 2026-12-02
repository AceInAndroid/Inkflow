package com.aceinandroid.inkflow.ai

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aceinandroid.inkflow.BookParser
import com.aceinandroid.inkflow.BookStore
import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import com.aceinandroid.inkflow.core.ai.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class NativeAtlasGenerationReferencesTest {
    private val chapter = "Opening paragraph.\nAlice found a sealed envelope. The envelope's sender remained unknown.\nClosing paragraph."
    private val quote = "Alice found a sealed envelope. The envelope's sender remained unknown."
    private val chunk = ReadingChunker().chunk("OPS/c0.xhtml", chapter).single()
    private lateinit var context: FixtureContext
    private lateinit var store: BookStore
    private lateinit var service: NativeBookGenerationService

    private class FixtureContext(base: Context) : ContextWrapper(base) {
        val root = File(base.cacheDir, "atlas-generation-${UUID.randomUUID()}").apply { mkdirs() }
        private val preferences = mutableSetOf<String>()
        override fun getApplicationContext(): Context = this
        override fun getFilesDir() = File(root, "files").apply { mkdirs() }
        override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
        override fun getDatabasePath(name: String) = File(root, "databases/$name").apply { parentFile!!.mkdirs() }
        override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?) =
            SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
        override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?) =
            SQLiteDatabase.openDatabase(getDatabasePath(name).path, factory, SQLiteDatabase.CREATE_IF_NECESSARY, errorHandler)
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val scoped = "${root.name}-$name"
            preferences += scoped
            return baseContext.getSharedPreferences(scoped, mode)
        }
        fun clean() {
            preferences.forEach(baseContext::deleteSharedPreferences)
            root.deleteRecursively()
        }
    }

    @Before fun setUp() {
        context = FixtureContext(InstrumentationRegistry.getInstrumentation().targetContext)
        store = BookStore(context)
        service = NativeBookGenerationService(store, NativeBookRequestExecutor { _, _ ->
            throw AssertionError("Parsing must not call a model")
        })
    }

    @After fun tearDown() {
        try { store.close() } finally { context.clean() }
    }

    private fun row(kind: String = "fiction.clue", id: String? = null, refs: List<String>? = null): JSONObject =
        JSONObject().put("kind", kind).put("title", "The envelope").put("summary", "Supported summary")
            .put("contentMarkdown", "Supported material").put("evidence", quote).apply {
                if (id != null) put("id", id)
                if (refs != null) put("mysteryIds", JSONArray(refs))
            }

    private fun parse(vararg rows: JSONObject, kind: NativeBookGenerationKind = NativeBookGenerationKind.ATLAS) =
        service.parse(JSONArray(rows.toList()).toString(), kind, chapter, chunk, "Chapter 1", .5, 0)

    private fun rejects(vararg rows: JSONObject, kind: NativeBookGenerationKind = NativeBookGenerationKind.ATLAS) {
        try {
            parse(*rows, kind = kind)
            fail("Accepted malformed generation output: ${rows.toList()}")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun explicitLinksResolveForwardAndBackwardWithoutChangingEvidence() {
        val materials = parse(row(refs = listOf("mystery_1")), row("fiction.mystery", "mystery_1"),
            row("fiction.event", "event-1", listOf("mystery_1")))
        assertEquals(listOf(null, "mystery_1", "event-1"), materials.map { it.localId })
        assertEquals(listOf(listOf("mystery_1"), emptyList(), listOf("mystery_1")), materials.map { it.mysteryRefs })
        val expected = ReadingEvidenceResolver().resolve(chapter, quote, chunk, "Chapter 1", .5, 0)!!
        materials.forEach {
            assertEquals(expected, it.evidence)
            assertEquals(quote, chapter.substring(it.evidence.startOffset, it.evidence.endOffset))
            assertNull(it.structure) // The runner attaches structure after parsing.
        }
    }

    @Test fun legacyAtlasAndUnlinkedRowsNeverGuessReferencesFromTitlesOrEvidence() {
        val materials = parse(row("fiction.mystery"), row(), row("fiction.event", "event_1"))
        assertTrue(materials.all { it.mysteryRefs.isEmpty() })
        assertEquals(listOf(null, null, "event_1"), materials.map { it.localId })
        assertEquals(3, materials.size)
    }

    @Test fun acceptsIdentifierLengthBoundaryAndDistinctExplicitTargets() {
        val id = "M" + "a".repeat(63)
        val materials = parse(row("fiction.mystery", id), row("fiction.mystery", "M2"),
            row(refs = listOf(id, "M2")))
        assertEquals(listOf(id, "M2"), materials.last().mysteryRefs)
    }

    @Test fun duplicateIdsRejectWholeResponseAcrossKinds() {
        rejects(row("fiction.mystery", "same"), row("fiction.event", "same"))
        rejects(row("fiction.mystery", "same"), row("fiction.mystery", "same"))
    }

    @Test fun orphanAndWrongKindTargetsRejectWholeResponse() {
        rejects(row("fiction.mystery", "actual"), row(refs = listOf("missing")))
        rejects(row("fiction.character", "person"), row(refs = listOf("person")))
        rejects(row("fiction.event", "event"), row(refs = listOf("event")))
        rejects(row("fiction.clue", "self", listOf("self")))
    }

    @Test fun referencesOnMysteriesCharactersAndRelationshipsAreRejected() {
        for (kind in listOf("fiction.mystery", "fiction.character", "fiction.relationship")) {
            val invalid = row(kind, "other", listOf("root"))
            if (kind == "fiction.relationship") invalid.put("from", "Alice").put("to", "envelope").put("relation", "found")
            rejects(row("fiction.mystery", "root"), invalid)
        }
    }

    @Test fun invalidIdentifiersAndReferenceIdentifiersAreNotTrimmedOrCoerced() {
        for (id in listOf("", " ", "1root", "root.name", " root", "root ", "mystery/1", "谜", "M" + "a".repeat(64))) {
            rejects(row("fiction.mystery", id))
            rejects(row("fiction.mystery", "root"), row(refs = listOf(id)))
        }
    }

    @Test fun duplicateOrExcessiveReferencesRejectWholeResponse() {
        rejects(row("fiction.mystery", "root"), row(refs = listOf("root", "root")))
        rejects(row("fiction.mystery", "root"), row(refs = (0..12).map { "M$it" }))
    }

    @Test fun optionalFieldsRequireExactJsonTypesIncludingArrayElements() {
        for (value in listOf(JSONObject.NULL, 1, true, JSONArray(), JSONObject())) {
            rejects(row().put("id", value))
        }
        for (value in listOf(JSONObject.NULL, "root", 1, true, JSONObject())) {
            rejects(row().put("mysteryIds", value))
        }
        for (value in listOf(JSONObject.NULL, 1, true, JSONArray(), JSONObject())) {
            rejects(row("fiction.mystery", "root"), row().put("mysteryIds", JSONArray().put(value)))
        }
    }

    @Test fun mysteryFieldsAreAtlasOnlyAndLegacyOtherKindsStillParse() {
        for ((kind, itemKind) in listOf(NativeBookGenerationKind.WIKI to "wiki.chapter", NativeBookGenerationKind.NOTES to "note.suggestion")) {
            assertEquals(1, parse(row(itemKind), kind = kind).size)
            rejects(row(itemKind, "local"), kind = kind)
            rejects(row(itemKind, refs = emptyList()), kind = kind)
        }
    }

    @Test fun unknownKindsOrForgedEvidenceRejectEvenWithValidLinks() {
        rejects(row("fiction.mystery", "root"), row("fiction.future", "future", listOf("root")))
        rejects(row("fiction.mystery", "root"), row(refs = listOf("root")).put("evidence", "A quotation absent from this chapter."))
    }

    private suspend fun runGeneration(repairSucceeds: Boolean) {
        val source = File(context.root, "fixture.epub")
        ZipOutputStream(source.outputStream()).use { zip ->
            fun entry(path: String, text: String) {
                zip.putNextEntry(ZipEntry(path)); zip.write(text.toByteArray()); zip.closeEntry()
            }
            entry("META-INF/container.xml", "<container><rootfiles><rootfile full-path=\"OPS/book.opf\"/></rootfiles></container>")
            entry("OPS/book.opf", """<package><metadata><title>Atlas fixture</title></metadata><manifest>
                <item id="c0" href="c0.xhtml" media-type="application/xhtml+xml"/><item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/>
                </manifest><spine><itemref idref="c0"/><itemref idref="c1"/></spine></package>""")
            entry("OPS/c0.xhtml", "<html><body><h1>Chapter 1</h1><p>$chapter</p></body></html>")
            entry("OPS/c1.xhtml", "<html><body><h1>Chapter 2</h1><p>UNREAD_SECRET must stay outside this task.</p></body></html>")
        }
        val book = store.import(Uri.fromFile(source))
        store.savePosition(book.id, 1, progress = .5)
        val document = BookParser.inspect(book.file, book.title)
        val snapshot = ReadingContextSnapshot(book.title, book.author, document.chapters[1].title,
            progressPercent = 50, readingProgress = .5, chapterIndex = 1, readOffset = 0)
        val requests = mutableListOf<AiRequest>()
        service = NativeBookGenerationService(store, NativeBookRequestExecutor { request, delta ->
            requests += request
            val response = if (requests.size == 2 && repairSucceeds) {
                JSONArray().put(row("fiction.mystery", "root")).put(row(refs = listOf("root")))
            } else JSONArray().put(row(refs = listOf("orphan")))
            delta(response.toString())
            AiRequestResult("fixture", "fixture-model", AiTokenUsage(1, 1), 1)
        })
        val task = service.create(service.plan(store.all().single(), snapshot, NativeBookGenerationKind.ATLAS), true)
        if (repairSucceeds) service.run(book.id, task.id, true)
        else {
            try {
                service.run(book.id, task.id, true)
                fail("Invalid references must fail after one correction")
            } catch (_: IllegalArgumentException) { }
        }
        assertEquals(2, requests.size)
        assertTrue(requests[1].id.endsWith(":repair"))
        assertEquals("fixture", requests[1].requiredProviderId)
        assertEquals(requests[0].generationSource, requests[1].generationSource)
        assertEquals(requests[0].generationAuthorization, requests[1].generationAuthorization)
        assertEquals(requests[0].snapshot, requests[1].snapshot)
        assertTrue(requests[0].prompt.contains("[A-Za-z][A-Za-z0-9_-]{0,63}"))
        assertTrue(requests[0].prompt.contains("Never guess links"))
        assertTrue(requests.none { it.prompt.contains("UNREAD_SECRET") })
        val stored = ReadingTaskRepository(store).get(book.id, task.id)!!
        assertEquals(if (repairSucceeds) "completed" else "failed", stored.state.status)
        assertEquals(if (repairSucceeds) 1 else 0, JSONObject(stored.checkpoint).optJSONArray("chunks")?.length() ?: 0)
        store.readableDatabase.rawQuery("SELECT COUNT(*) FROM tb_reading_artifacts", null).use {
            assertTrue(it.moveToFirst())
            assertEquals(if (repairSucceeds) 2 else 0, it.getInt(0))
        }
        if (!repairSucceeds) store.readableDatabase.rawQuery("SELECT COUNT(*) FROM tb_agent_actions", null).use {
            assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0))
        }
    }

    @Test fun malformedReferencesUseOneSameProviderCorrection() = runBlocking { runGeneration(true) }

    @Test fun failedReferenceCorrectionCannotWriteOrCheckpoint() = runBlocking { runGeneration(false) }
}
