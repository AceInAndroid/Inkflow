package com.aceinandroid.inkflow.ai

import com.aceinandroid.inkflow.BookParser
import com.aceinandroid.inkflow.BookStore
import com.aceinandroid.inkflow.EpubCfi
import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import com.aceinandroid.inkflow.core.ai.*
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** A displayed proposal and its exact raw before-image; neither grants permission to write. */
data class NativeBookCompletionPreview(
    val preview: BookCompletionPreview,
    val current: BookCompletionArchive?,
    internal val expectedRowHash: String?,
)

/** Local reads and the existing v22 Artifact only. All mutations belong to NativeReadingActions. */
class NativeBookCompletionRepository(private val store: BookStore, private val clock: () -> Long = System::currentTimeMillis) {
    fun prepare(bookId: Long, snapshot: ReadingContextSnapshot, policyId: String,
                userSummary: String = ""): NativeBookCompletionPreview {
        val input = input(bookId, snapshot, policyId)
        val row = raw(input.binding)
        val current = row?.let { decode(it, input.binding) }
        return NativeBookCompletionPreview(BookCompletionPolicy.preview(input, userSummary, clock()),
            current, row?.let(ReadingSql::hash))
    }

    /** Unsupported, changed or unread archives remain stored but are never exposed or overwritten. */
    fun load(bookId: Long, snapshot: ReadingContextSnapshot): BookCompletionArchive? = runCatching {
        val binding = binding(bookId, snapshot)
        val archive = raw(binding)?.let { decode(it, binding) } ?: return null
        archive.takeIf { BookCompletionPolicy.visible(it, binding) != null }
    }.getOrNull()

    internal fun input(bookId: Long, snapshot: ReadingContextSnapshot, policyId: String): BookCompletionInput {
        val binding = binding(bookId, snapshot)
        val outcomes = NativeReadingOutcomeRepository(store).archive(bookId, snapshot).mapNotNull { item ->
            val source = item.source
            if (source == null) item else runCatching { item.copy(source = anchoredSource(bookId, source, snapshot)) }.getOrNull()
        }
        val materials = BookWikiRepository(store).materials(bookId, snapshot.readingProgress, snapshot).mapNotNull { item ->
            runCatching { item.copy(sources = item.sources.map { anchoredSource(bookId, it, snapshot) }) }.getOrNull()
        }
        val input = BookCompletionInput(binding, policyId, outcomes, materials)
        // Resolve the projected sources again against the actual file, not just progress numbers.
        val safe = BookCompletionPolicy.preview(input, now = 0).draft
        (safe.outcomes.mapNotNull { it.source } + safe.materials.flatMap { it.sources }).distinct().forEach {
            verifySource(bookId, it, snapshot)
        }
        return input
    }

    internal fun binding(bookId: Long, snapshot: ReadingContextSnapshot): BookCompletionBinding {
        val book = store.all().single { it.id == bookId }
        require(book.title == snapshot.bookTitle && book.author == snapshot.bookAuthor)
        require(snapshot.readingProgress.isFinite() && snapshot.readingProgress in 0.0..book.progress)
        val document = BookParser.inspect(book.file, book.title)
        require(snapshot.chapterIndex in document.chapters.indices && snapshot.chapterIndex <= book.position)
        val chapter = document.chapters[snapshot.chapterIndex]
        require(snapshot.chapterTitle == chapter.title)
        val epub = if (book.format == "epub") BookParser.readEpubText(book.file, chapter) else null
        val text = epub?.text ?: BookParser.readChapter(book.file, chapter)
        require(snapshot.readOffset in 0..text.length) { "Invalid reading offset" }
        if (book.position == snapshot.chapterIndex) {
            val persisted = if (epub != null) {
                require(EpubCfi.chapterIndex(book.cfi, document.chapters) == book.position)
                requireNotNull(epub.offsetForCfi(book.cfi))
            } else store.textOffset(bookId, book.position)
            require(snapshot.readOffset <= persisted) { "Reading position changed" }
        }
        var anchorIndex = snapshot.chapterIndex
        var anchorText = text
        var end = snapshot.readOffset
        // A chapter-start cursor can still archive safely read earlier chapters.
        while (end == 0 && anchorIndex > 0) {
            anchorIndex--
            anchorText = BookParser.readChapter(book.file, document.chapters[anchorIndex])
            end = anchorText.length
        }
        require(end > 0) { "Read some text before completing this book" }
        val anchorChapter = document.chapters[anchorIndex]
        val start = (end - 160).coerceAtLeast(0)
        val quote = anchorText.substring(start, end)
        require(quote.isNotBlank()) { "Completion requires a readable source anchor" }
        val cfi = if (book.format == "epub") BookParser.readEpubText(book.file, anchorChapter)
            .rangeCfiAt(requireNotNull(anchorChapter.baseCfi), start, end) ?: error("Cannot locate completion source")
            else "native:chapter:$anchorIndex:$start"
        val progress = (anchorIndex + end.toDouble() / anchorText.length.coerceAtLeast(1)) / document.chapters.size
        val anchor = BookMaterialSource(anchorChapter.path, anchorChapter.title, cfi, quote, progress, anchorIndex, end)
        verifySource(bookId, anchor, snapshot)
        val row = ReadingSql.rows(store.readableDatabase, "tb_books", "id = ? AND is_deleted = 0", arrayOf(bookId.toString())).single()
        val digest = MessageDigest.getInstance("SHA-256")
        book.file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) { val size = input.read(buffer); if (size < 0) break; digest.update(buffer, 0, size) }
        }
        return BookCompletionBinding.capture(bookId, row.getString("file_md5"),
            digest.digest().joinToString("") { "%02x".format(it) }, snapshot.copy(selectedText = null, precedingContext = ""), anchor)
    }

    internal fun persistedBinding(bookId: Long): BookCompletionBinding {
        val book = store.all().single { it.id == bookId }
        val document = BookParser.inspect(book.file, book.title)
        val chapter = document.chapters[book.position]
        val offset = if (book.format == "epub") {
            require(EpubCfi.chapterIndex(book.cfi, document.chapters) == book.position)
            requireNotNull(BookParser.readEpubText(book.file, chapter).offsetForCfi(book.cfi))
        } else store.textOffset(bookId, book.position)
        return binding(bookId, ReadingContextSnapshot(book.title, book.author, chapter.title,
            progressPercent = (book.progress * 100).toInt(), readingProgress = book.progress,
            chapterIndex = book.position, readOffset = offset))
    }

    internal fun raw(binding: BookCompletionBinding): JSONObject? = ReadingSql.rows(store.readableDatabase,
        "tb_reading_artifacts", "id = ?", arrayOf(BookCompletionPolicy.archiveId(binding.bookKey))).singleOrNull()

    internal fun decode(row: JSONObject, binding: BookCompletionBinding): BookCompletionArchive {
        require(row.getLong("book_id") == binding.bookId && row.getString("id") == BookCompletionPolicy.archiveId(binding.bookKey))
        require(row.getString("module_id") == BookCompletionPolicy.MODULE_ID &&
            row.getString("artifact_kind") == BookCompletionPolicy.KIND && row.getInt("schema_version") == 1 &&
            row.getString("status") == "active" && row.getString("epistemic_status") == "userReflection" &&
            row.getString("created_by") == "user") { "Unsupported completion record" }
        val archive = BookCompletionCodec.decode(row.getString("payload_json"), binding.bookId)
        require(archive.draft.binding.bookKey == binding.bookKey && archive.draft.binding.sourceHash == binding.sourceHash)
        val source = archive.draft.binding.anchor
        require(row.getString("chapter_href") == source.chapterHref && row.getString("chapter_title") == source.chapterTitle &&
            row.getString("source_start_cfi") == source.cfi && row.getString("source_end_cfi") == source.cfi && row.getString("source_text_snapshot") == source.text &&
            row.getDouble("source_progress") == source.progress && row.getLong("updated_at") == archive.updatedAt)
        val visibility = row.getDouble("visible_from_progress")
        require(visibility.isFinite() && visibility >= archive.draft.binding.snapshot.readingProgress &&
            visibility >= source.progress && visibility <= binding.snapshot.readingProgress) { "Archive beyond current visibility" }
        requireNotNull(BookCompletionPolicy.visible(archive, binding)) { "Completion no longer visible" }
        verifySource(binding.bookId, source, binding.snapshot)
        (archive.draft.outcomes.mapNotNull { it.source } + archive.draft.materials.flatMap { it.sources }).distinct().forEach {
            verifySource(binding.bookId, it, binding.snapshot)
        }
        return archive
    }

    private fun anchoredSource(bookId: Long, source: BookMaterialSource, snapshot: ReadingContextSnapshot): BookMaterialSource {
        requireNotNull(NativeBookSourceResolver(store).resolve(bookId, source, snapshot))
        val book = store.all().single { it.id == bookId }
        val chapter = BookParser.inspect(book.file, book.title).chapters[source.chapterIndex]
        val start = source.endOffset - source.text.length
        val cfi = source.cfi.ifBlank {
            if (book.format == "epub") BookParser.readEpubText(book.file, chapter)
                .rangeCfiAt(requireNotNull(chapter.baseCfi), start, source.endOffset) ?: error("Invalid source range")
            else "native:chapter:${source.chapterIndex}:$start"
        }
        return source.copy(cfi = cfi).also { verifySource(bookId, it, snapshot) }
    }

    private fun verifySource(bookId: Long, source: BookMaterialSource, snapshot: ReadingContextSnapshot) {
        requireNotNull(NativeBookSourceResolver(store).resolve(bookId, source, snapshot)) { "Invalid completion source" }
        val book = store.all().single { it.id == bookId }
        val document = BookParser.inspect(book.file, book.title)
        val chapter = document.chapters[source.chapterIndex]
        val start = source.endOffset - source.text.length
        if (book.format == "epub") {
            val text = BookParser.readEpubText(book.file, chapter)
            require(EpubCfi.chapterIndex(source.cfi, document.chapters) == source.chapterIndex)
            val range = text.offsetsForRange(source.cfi)
            require((range?.first ?: text.offsetForCfi(source.cfi)) == start)
            if (range != null) require(range.last + 1 == source.endOffset)
        } else require(source.cfi == "native:chapter:${source.chapterIndex}:$start")
        require(source.chapterTitle == chapter.title)
    }
}

/** Portable payload: numeric local book IDs are supplied by the existing sync envelope, never stored here. */
internal object BookCompletionCodec {
    private const val MAX_JSON = 2_000_000
    fun encode(value: BookCompletionArchive): String = JSONObject().apply {
        put("schemaVersion", value.schemaVersion); put("state", value.state); put("revision", value.revision)
        put("completedAt", value.completedAt); put("updatedAt", value.updatedAt)
        put("draft", draft(value.draft)); put("nextOutcomeId", value.nextPlan.outcome?.id ?: JSONObject.NULL)
    }.toString().also {
        require(it.length <= MAX_JSON)
        require(decode(it, value.draft.binding.bookId) == value) { "Unsupported completion payload" }
    }

    fun decode(raw: String, bookId: Long): BookCompletionArchive {
        require(raw.length <= MAX_JSON)
        val json = JSONObject(raw)
        json.exactKeys("schemaVersion", "state", "revision", "completedAt", "updatedAt", "draft", "nextOutcomeId")
        require(json.getInt("schemaVersion") == 1 && json.getString("state") in setOf("completed", "reopened"))
        val d = json.getJSONObject("draft").apply { exactKeys("binding", "policyId", "userSummary", "outcomes", "materials") }
        val b = d.getJSONObject("binding").apply { exactKeys("bookKey", "sourceHash", "snapshot", "anchor") }
        val s = b.getJSONObject("snapshot").apply { exactKeys("bookTitle", "bookAuthor", "chapterTitle", "selectedText", "precedingContext",
            "progressPercent", "readingProgress", "chapterIndex", "readOffset", "selectionWithinBoundary") }
        val snapshot = ReadingContextSnapshot(s.getString("bookTitle"), s.getString("bookAuthor"), s.getString("chapterTitle"),
            if (s.isNull("selectedText")) null else s.getString("selectedText"), s.getString("precedingContext"),
            s.getInt("progressPercent"), s.getDouble("readingProgress"), s.getInt("chapterIndex"), s.getInt("readOffset"), s.getBoolean("selectionWithinBoundary"))
        val binding = BookCompletionBinding.capture(bookId, b.getString("bookKey"), b.getString("sourceHash"), snapshot, source(b.getJSONObject("anchor")))
        val outcomes = objects(d.getJSONArray("outcomes")).map { row ->
            row.exactKeys("id", "kind", "title", "status", "version", "source", "dueAt")
            ReadingOutcome(row.getString("id"), bookId, ReadingOutcomeKind.entries.single { it.name == row.getString("kind") },
                row.getString("title"), row.getString("status"), row.getLong("version"), row.optJSONObject("source")?.let(::source),
                if (row.isNull("dueAt")) null else row.getLong("dueAt"))
        }
        val materials = objects(d.getJSONArray("materials")).map { row ->
            row.exactKeys("id", "kind", "title", "summary", "body", "visibleFromProgress", "epistemicStatus", "sources", "version", "status", "userCorrected", "relationship", "story")
            val relation = row.optJSONObject("relationship")?.let { it.exactKeys("from", "to", "relation"); BookRelationship(it.getString("from"), it.getString("to"), it.getString("relation")) }
            val story = row.optJSONObject("story")?.let {
                val keys = arrayOf("participants", "importance", "stage", "track", "workId", "arcId", "mysteryIds")
                it.exactKeys(*if (it.has("readerDecision")) keys + "readerDecision" else keys)
                val decision = if (it.isNull("readerDecision")) null else requireNotNull(NativeMysteryDecisionCodec.decode(it.get("readerDecision")))
                StoryAtlasMetadata(strings(it.getJSONArray("participants")),
                it.getString("importance"), it.getString("stage"), it.getString("track"), it.nullString("workId"), it.nullString("arcId"), strings(it.getJSONArray("mysteryIds")), decision) }
            BookMaterial(row.getString("id"), bookId, row.getString("kind"), row.getString("title"), row.getString("summary"),
                row.getString("body"), row.getDouble("visibleFromProgress"), row.getString("epistemicStatus"),
                objects(row.getJSONArray("sources")).map(::source), row.getInt("version"), row.getString("status"), row.getBoolean("userCorrected"), relation, story)
        }
        val draft = BookCompletionDraft(binding, d.getString("policyId"), d.getString("userSummary"), outcomes, materials)
        val nextId = json.nullString("nextOutcomeId")
        val plan = NextReadingAction(draft.policyId, nextId?.let { id -> outcomes.single { it.id == id } })
        return BookCompletionArchive(draft, plan, json.getLong("completedAt"), json.getLong("updatedAt"), json.getLong("revision"), json.getString("state"), json.getInt("schemaVersion"))
    }

    private fun draft(d: BookCompletionDraft) = JSONObject().apply {
        put("binding", JSONObject().put("bookKey", d.binding.bookKey).put("sourceHash", d.binding.sourceHash)
            .put("snapshot", with(d.binding.snapshot) { JSONObject().put("bookTitle", bookTitle).put("bookAuthor", bookAuthor)
                .put("chapterTitle", chapterTitle).put("selectedText", selectedText ?: JSONObject.NULL).put("precedingContext", precedingContext)
                .put("progressPercent", progressPercent).put("readingProgress", readingProgress).put("chapterIndex", chapterIndex)
                .put("readOffset", readOffset).put("selectionWithinBoundary", selectionWithinBoundary) }).put("anchor", source(d.binding.anchor)))
        put("policyId", d.policyId); put("userSummary", d.userSummary)
        put("outcomes", JSONArray().apply { d.outcomes.forEach { o -> put(JSONObject().put("id", o.id).put("kind", o.kind.name)
            .put("title", o.title).put("status", o.status).put("version", o.version).put("source", o.source?.let(::source) ?: JSONObject.NULL)
            .put("dueAt", o.dueAt ?: JSONObject.NULL)) } })
        put("materials", JSONArray().apply { d.materials.forEach { m -> put(JSONObject().apply {
            put("id", m.id); put("kind", m.kind); put("title", m.title); put("summary", m.summary); put("body", m.body)
            put("visibleFromProgress", m.visibleFromProgress); put("epistemicStatus", m.epistemicStatus)
            put("sources", JSONArray().apply { m.sources.forEach { put(source(it)) } }); put("version", m.version)
            put("status", m.status); put("userCorrected", m.userCorrected)
            put("relationship", m.relationship?.let { JSONObject().put("from", it.from).put("to", it.to).put("relation", it.relation) } ?: JSONObject.NULL)
            put("story", m.story?.let { JSONObject().put("participants", JSONArray(it.participants)).put("importance", it.importance)
                .put("stage", it.stage).put("track", it.track).put("workId", it.workId ?: JSONObject.NULL)
                .put("arcId", it.arcId ?: JSONObject.NULL).put("mysteryIds", JSONArray(it.mysteryIds))
                .put("readerDecision", it.readerDecision?.let(NativeMysteryDecisionCodec::encode) ?: JSONObject.NULL) } ?: JSONObject.NULL)
        }) } })
    }
    private fun source(s: BookMaterialSource) = JSONObject().put("chapterHref", s.chapterHref).put("chapterTitle", s.chapterTitle)
        .put("cfi", s.cfi).put("text", s.text).put("progress", s.progress).put("chapterIndex", s.chapterIndex).put("endOffset", s.endOffset)
    private fun source(s: JSONObject): BookMaterialSource {
        s.exactKeys("chapterHref", "chapterTitle", "cfi", "text", "progress", "chapterIndex", "endOffset")
        return BookMaterialSource(s.getString("chapterHref"), s.getString("chapterTitle"),
            s.getString("cfi"), s.getString("text"), s.getDouble("progress"), s.getInt("chapterIndex"), s.getInt("endOffset"))
    }
    private fun JSONObject.exactKeys(vararg expected: String) { require(keys().asSequence().toSet() == expected.toSet()) { "Unsupported completion fields" } }
    private fun objects(array: JSONArray): List<JSONObject> {
        require(array.length() <= BookCompletionPolicy.MAX_ITEMS)
        return (0 until array.length()).map(array::getJSONObject)
    }
    private fun strings(array: JSONArray): List<String> { require(array.length() <= BookCompletionPolicy.MAX_ITEMS); return (0 until array.length()).map(array::getString) }
    private fun JSONObject.nullString(key: String): String? = if (isNull(key)) null else getString(key)
}
