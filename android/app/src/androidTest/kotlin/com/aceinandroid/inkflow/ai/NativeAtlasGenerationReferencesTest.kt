package com.aceinandroid.inkflow.ai

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.ContentValues
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aceinandroid.inkflow.BookParser
import com.aceinandroid.inkflow.BookStore
import com.aceinandroid.inkflow.StoredBook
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

    private fun stableFixture(): Pair<StoredBook, ReadingContextSnapshot> {
        val source = File(context.root, "stable-${UUID.randomUUID()}.epub")
        ZipOutputStream(source.outputStream()).use { zip ->
            fun entry(path: String, text: String) {
                zip.putNextEntry(ZipEntry(path)); zip.write(text.toByteArray()); zip.closeEntry()
            }
            entry("META-INF/container.xml", "<container><rootfiles><rootfile full-path=\"OPS/book.opf\"/></rootfiles></container>")
            entry("OPS/book.opf", """<package><metadata><title>${source.name}</title></metadata><manifest>
                <item id="c0" href="c0.xhtml" media-type="application/xhtml+xml"/><item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/>
                <item id="c2" href="c2.xhtml" media-type="application/xhtml+xml"/>
                </manifest><spine><itemref idref="c0"/><itemref idref="c1"/><itemref idref="c2"/></spine></package>""")
            for (i in 0..2) entry("OPS/c$i.xhtml", "<html><body><h1>Chapter ${i + 1}</h1><p>${if (i == 2) "UNREAD_SECRET must stay outside this task." else chapter}</p></body></html>")
        }
        val book = store.import(Uri.fromFile(source))
        store.savePosition(book.id, 2, progress = 2.0 / 3)
        val document = BookParser.inspect(book.file, book.title)
        return store.all().first { it.id == book.id } to ReadingContextSnapshot(book.title, book.author, document.chapters[2].title,
            progressPercent = 66, readingProgress = 2.0 / 3, chapterIndex = 2, readOffset = 0)
    }

    private fun seedMystery(book: StoredBook, index: Int = 0): String {
        val document = BookParser.inspect(book.file, book.title)
        val source = document.chapters[index]
        val text = BookParser.readChapter(book.file, source)
        val slice = ReadingChunker().chunk(source.path, text).single()
        val evidence = requireNotNull(ReadingEvidenceResolver().resolve(text,
            if (index == 2) "UNREAD_SECRET must stay outside this task." else quote, slice, source.title, (index + 1).toDouble() / 3, index))
        NativeReadingActions(store).applyGenerated(book.id, slice, text,
            listOf(GeneratedBookMaterial("fiction.mystery", "The envelope", "Supported question", "", evidence,
                structure = generationStructure(document)[index])), true, "fixture-seed", 1.0)
        return ReadingSql.rows(store.readableDatabase, "tb_reading_artifacts", "book_id = ? AND chapter_href = ?",
            arrayOf(book.id.toString(), source.path)).single().getString("id")
    }

    private fun stableRequest(book: StoredBook, snapshot: ReadingContextSnapshot,
                              scope: GenerationScope = GenerationScope.READ_BOUNDARY): AiRequest {
        val document = BookParser.inspect(book.file, book.title)
        val plan = service.plan(book, snapshot, NativeBookGenerationKind.ATLAS, scope,
            if (scope == GenerationScope.SELECTED_CHAPTERS) listOf(document.chapters[1].path) else emptyList())
        val tasks = ReadingTaskRepository(store)
        tasks.list(book.id).filter { it.state.status == "running" }.forEach { tasks.transition(it, ReadingTaskEvent.CANCEL) }
        val task = service.create(plan, true, scopeAuthorized = true)
        val running = ReadingTaskRepository(store).transition(task, ReadingTaskEvent.START, true)
        val index = if (scope == GenerationScope.WHOLE_BOOK) 2 else 1
        val source = document.chapters[index]
        val slice = ReadingChunker().chunk(source.path, BookParser.readChapter(book.file, source)).single()
        return AiRequest("${task.id}:${slice.id}", "reading.atlas", snapshot.copy(chapterTitle = source.title), slice.content,
            userAuthorized = true, bookId = book.id,
            generationAuthorization = GenerationAuthorization(book.id, task.id, scope, plan.boundary, plan.chapterHrefs, plan.contentHash, true),
            generationSource = GenerationRequestSource(running.updatedAt, index, slice))
    }

    private fun stableRef(id: String) = JSONObject().put("id", id).put("version", 1)
    private fun stableRow(id: String, kind: String = "fiction.clue") = row(kind)
        .put("existingMysteryRefs", JSONArray().put(stableRef(id)))
    private fun failsClosed(block: () -> Unit) {
        try { block(); fail("Expected fail-closed reference validation") } catch (_: IllegalArgumentException) { }
    }

    @Test fun stableReferenceSchemaIsSeparateStrictAndAtlasOnly() {
        val unit = ReadingStructureParser().parse(listOf(ReadingStructureChapter(chunk.chapterHref, "Chapter 1"))).single()
        val candidate = BookMaterial("original:imported-id", 1, "fiction.mystery", "The envelope", "", "", .5, "textFact",
            listOf(BookMaterialSource(chunk.chapterHref, "Chapter 1", "", quote, .5, 0, 80)), story = StoryAtlasMetadata())
        fun parseStable(item: JSONObject) = service.parse(JSONArray().put(item).toString(), NativeBookGenerationKind.ATLAS,
            chapter, chunk, "Chapter 1", .5, 0, listOf(candidate), unit)
        assertEquals(listOf(StableMysteryReference(candidate.id)), parseStable(stableRow(candidate.id)).single().existingMysteryRefs)
        for (value in listOf(2, "1", true, JSONObject.NULL, JSONObject(), JSONArray())) {
            failsClosed { parseStable(stableRow(candidate.id).put("existingMysteryRefs", JSONArray().put(stableRef(candidate.id).put("version", value)))) }
        }
        for (value in listOf(JSONObject.NULL, "id", 1, true, JSONObject(), JSONArray().put("id"))) {
            failsClosed { parseStable(row().put("existingMysteryRefs", value)) }
        }
        failsClosed { parseStable(stableRow("unknown")) }
        failsClosed { parseStable(stableRow(candidate.id).put("existingMysteryRefs", JSONArray().put(stableRef(candidate.id).put("future", true)))) }
        failsClosed { parseStable(stableRow(candidate.id).put("existingMysteryRefs", JSONArray().put(stableRef(candidate.id)).put(stableRef(candidate.id)))) }
        failsClosed { parseStable(stableRow(candidate.id, "fiction.mystery")) }
        failsClosed {
            service.parse(JSONArray().put(stableRow(candidate.id)).toString().replace("\"version\":1", "\"version\":1.0"),
                NativeBookGenerationKind.ATLAS, chapter, chunk, "Chapter 1", .5, 0, listOf(candidate), unit)
        }
        for ((kind, itemKind) in listOf(NativeBookGenerationKind.WIKI to "wiki.chapter", NativeBookGenerationKind.NOTES to "note.suggestion")) {
            rejects(row(itemKind).put("existingMysteryRefs", JSONArray()), kind = kind)
        }
    }

    @Test fun catalogIntersectsTaskChaptersWithVerifiedReaderVisibilityAndPreservesUnknownRows() {
        val (book, snapshot) = stableFixture()
        val root = seedMystery(book)
        val later = seedMystery(book, 1)
        val unread = seedMystery(book, 2)
        val (otherBook, _) = stableFixture()
        val foreign = seedMystery(otherBook)
        val catalog = NativeGenerationMysteryCatalog(store)
        assertEquals(setOf(root, later), catalog.capture(stableRequest(book, snapshot)).map { it.id }.toSet())
        assertEquals(listOf(later), catalog.capture(stableRequest(book, snapshot, GenerationScope.SELECTED_CHAPTERS)).map { it.id })
        val whole = stableRequest(book, snapshot, GenerationScope.WHOLE_BOOK)
        assertEquals(setOf(root, later), catalog.capture(whole).map { it.id }.toSet())
        val pack = NativeAiRequestValidator(store).context(whole)
        assertFalse(pack.any { it.text.contains(unread) || it.text.contains(foreign) || it.text.contains("UNREAD_SECRET") })
        val db = store.writableDatabase
        db.update("tb_reading_artifacts", ContentValues().apply { put("schema_version", 99) }, "id = ?", arrayOf(root))
        val preserved = ReadingSql.canonical(ReadingSql.rows(db, "tb_reading_artifacts", "id = ?", arrayOf(root)).single())
        assertEquals(listOf(later), catalog.capture(whole).map { it.id })
        assertEquals(preserved, ReadingSql.canonical(ReadingSql.rows(db, "tb_reading_artifacts", "id = ?", arrayOf(root)).single()))
        db.update("tb_reading_artifacts", ContentValues().apply { put("source_text_snapshot", "Forged quotation absent from source") }, "id = ?", arrayOf(later))
        assertTrue(catalog.capture(whole).isEmpty())
    }

    @Test fun crossResponseAndChapterLinksKeepOriginalIdsAndUseGatewayContextActionUndoAndProjection() = runBlocking {
        val (book, snapshot) = stableFixture()
        val requests = mutableListOf<AiRequest>()
        var originalId = ""
        service = NativeBookGenerationService(store, NativeBookRequestExecutor { request, delta ->
            requests += request
            NativeAiRequestValidator(store).validate(request)
            val response = if (requests.size == 1) JSONArray().put(row("fiction.mystery", "response_one")) else {
                val catalog = NativeGenerationMysteryCatalog(store).capture(request)
                originalId = catalog.single().id
                assertEquals(NativeGenerationMysteryCatalog(store).context(catalog), request.bookContext)
                val system = AiContextAssembler().assemble(request).systemPrompt
                assertTrue(system.contains(originalId))
                assertFalse(system.contains("UNREAD_SECRET"))
                JSONArray().put(stableRow(originalId)).put(stableRow(originalId, "fiction.event"))
                    .put(row().put("title", "Unlinked same-title clue"))
            }
            delta(response.toString())
            AiRequestResult("fixture", "fixture-model", AiTokenUsage(1, 1), 1)
        })
        val task = service.create(service.plan(book, snapshot, NativeBookGenerationKind.ATLAS), true)
        service.run(book.id, task.id, true)
        assertEquals(2, requests.size)
        val rows = BookWikiRepository(store).materials(book.id, snapshot.readingProgress, snapshot)
        val root = rows.single { it.kind == "fiction.mystery" }
        assertEquals(originalId, root.id)
        val linked = rows.filter { it.story!!.mysteryIds.isNotEmpty() }
        assertEquals(setOf("fiction.clue", "fiction.event"), linked.map { it.kind }.toSet())
        linked.forEach { assertEquals(listOf(root.id), it.story!!.mysteryIds) }
        val projector = MysteryThreadProjector()
        assertEquals(2, projector.project(book.id, snapshot.readingProgress, rows, 2, 0).getValue(root.id).links.size)
        assertTrue(projector.project(book.id, 1.0 / 3, rows, 1, 0).getValue(root.id).links.isEmpty())
        val beforeRoot = ReadingSql.canonical(ReadingSql.rows(store.readableDatabase, "tb_reading_artifacts", "id = ?", arrayOf(root.id)).single())
        val action = NativeReadingActions(store).history(book.id).single { it.targetId == linked.first().id }
        assertEquals(NativeReadingUndoResult.UNDONE, NativeReadingActions(store).undo(action.id))
        assertEquals(beforeRoot, ReadingSql.canonical(ReadingSql.rows(store.readableDatabase, "tb_reading_artifacts", "id = ?", arrayOf(root.id)).single()))
        assertEquals("completed", ReadingTaskRepository(store).get(book.id, task.id)!!.state.status)
    }

    @Test fun staleUnknownCrossBookAndUnscopedReferencesFailBeforeWritesAndCheckpoint() {
        val (book, snapshot) = stableFixture()
        val rootId = seedMystery(book)
        val (foreignBook, _) = stableFixture()
        val foreignId = seedMystery(foreignBook)
        val request = stableRequest(book, snapshot)
        val catalog = NativeGenerationMysteryCatalog(store)
        val original = catalog.capture(request)
        val document = BookParser.inspect(book.file, book.title)
        val unit = generationStructure(document)[1]
        val source = request.generationSource!!.chunk
        val text = BookParser.readChapter(book.file, document.chapters[1])
        val evidence = requireNotNull(ReadingEvidenceResolver().resolve(text, quote, source, document.chapters[1].title, 2.0 / 3, 1))
        val clue = GeneratedBookMaterial("fiction.clue", "A new clue", "Supported", "", evidence, structure = unit,
            existingMysteryRefs = listOf(StableMysteryReference(rootId)))
        val actions = NativeReadingActions(store)
        val db = store.writableDatabase
        val initial = ReadingSql.rows(db, "tb_reading_artifacts", "id = ?", arrayOf(rootId)).single()
        fun write(material: GeneratedBookMaterial = clue, grant: AiRequest? = request, candidates: List<BookMaterial> = original) =
            actions.applyGenerated(book.id, source, text, listOf(material), true, request.generationAuthorization!!.taskId,
                request.generationAuthorization!!.boundary, grant, candidates)
        failsClosed { write(grant = null) }
        failsClosed { write(candidates = original.map { it.copy(bookId = book.id + 1) }) }
        failsClosed { write(clue.copy(existingMysteryRefs = listOf(StableMysteryReference("unknown")))) }
        failsClosed { write(clue.copy(existingMysteryRefs = listOf(StableMysteryReference(foreignId)))) }
        failsClosed { write(clue.copy(existingMysteryRefs = listOf(StableMysteryReference(rootId, 9)))) }
        failsClosed { write(clue.copy(structure = unit.copy(arcId = "other"))) }
        for (change in listOf(ContentValues().apply { put("schema_version", 99) }, ContentValues().apply { put("status", "retracted") },
            ContentValues().apply { put("source_text_snapshot", "Changed source") }, ContentValues().apply {
                put("payload_json", JSONObject(initial.getString("payload_json")).put("summary", "Concurrent user correction").toString())
            })) {
            db.update("tb_reading_artifacts", change, "id = ?", arrayOf(rootId))
            val preserved = ReadingSql.canonical(ReadingSql.rows(db, "tb_reading_artifacts", "id = ?", arrayOf(rootId)).single())
            failsClosed { write() }
            failsClosed { NativeAiRequestValidator(store).validate(request.copy(bookContext = catalog.context(original))) }
            assertEquals(preserved, ReadingSql.canonical(ReadingSql.rows(db, "tb_reading_artifacts", "id = ?", arrayOf(rootId)).single()))
            db.update("tb_reading_artifacts", ReadingSql.values(initial), "id = ?", arrayOf(rootId))
        }
        assertEquals(1, ReadingSql.rows(db, "tb_reading_artifacts", "book_id = ?", arrayOf(book.id.toString())).size)
        assertEquals(1, actions.history(book.id).size)
        assertEquals("{}", ReadingTaskRepository(store).get(book.id, request.generationAuthorization!!.taskId)!!.checkpoint)
    }

    @Test fun legacyTaskGrantStaysReadBoundedAndUnknownOrPausedTaskFailsClosedWithoutPayloadRewrite() {
        val (book, snapshot) = stableFixture()
        val root = seedMystery(book)
        val request = stableRequest(book, snapshot)
        val taskId = request.generationAuthorization!!.taskId
        val tasks = ReadingTaskRepository(store)
        val task = tasks.get(book.id, taskId)!!
        val legacy = JSONObject(task.payload).apply { remove("version"); remove("scope"); remove("scopeConfirmed") }.toString()
        store.writableDatabase.update("tb_reading_tasks", ContentValues().apply { put("payload_json", legacy) }, "id = ?", arrayOf(taskId))
        val catalog = NativeGenerationMysteryCatalog(store)
        assertEquals(listOf(root), catalog.capture(request).map { it.id })
        assertEquals(legacy, tasks.get(book.id, taskId)!!.payload)
        val unknown = JSONObject(legacy).put("version", 99).toString()
        store.writableDatabase.update("tb_reading_tasks", ContentValues().apply { put("payload_json", unknown) }, "id = ?", arrayOf(taskId))
        failsClosed { catalog.capture(request) }
        assertEquals(unknown, tasks.get(book.id, taskId)!!.payload)
        store.writableDatabase.update("tb_reading_tasks", ContentValues().apply { put("payload_json", legacy) }, "id = ?", arrayOf(taskId))
        tasks.transition(tasks.get(book.id, taskId)!!, ReadingTaskEvent.PAUSE)
        failsClosed { catalog.capture(request) }
        assertEquals(legacy, tasks.get(book.id, taskId)!!.payload)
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
