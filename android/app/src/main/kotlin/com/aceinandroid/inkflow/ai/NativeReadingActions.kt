package com.aceinandroid.inkflow.ai

import android.content.ContentValues
import com.aceinandroid.inkflow.BookStore
import com.aceinandroid.inkflow.NativeIncrementalSyncPackage
import com.aceinandroid.inkflow.ReadingNoteWorkspaceStore
import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import com.aceinandroid.inkflow.core.ai.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class NativeReadingUndoResult { UNDONE, ALREADY_UNDONE, CONFLICT, EXPIRED, MISSING, UNSUPPORTED }
data class GeneratedBookMaterial(val kind: String, val title: String, val summary: String,
                                 val body: String, val evidence: ReadingEvidence, val relationship: BookRelationship? = null, val structure: ReadingStructureUnit? = null,
                                 val localId: String? = null, val mysteryRefs: List<String> = emptyList(),
                                 val existingMysteryRefs: List<StableMysteryReference> = emptyList())
data class ReadingActionRecord(val id: String, val targetId: String, val status: String, val createdAt: Long, val title: String = "", val kind: String = "")

/** The native P1 validated mutation boundary. Every write and its undo journal share a transaction. */
class NativeReadingActions(private val store: BookStore, private val clock: () -> Long = System::currentTimeMillis) {
    private val db get() = store.writableDatabase
    /** Global profile decisions reuse this boundary's snapshots and journal, never a book scope. */
    internal val readerPreferences: NativeReaderPreferenceActions by lazy {
        NativeReaderPreferenceActions(store, clock,
            capture = { key -> snapshot(listOf(Scope("tb_reader_profile_items", "profile_key", key))) },
            record = { key, before, after, kind, now -> journal("profile", key, null, before, after, "profile.$kind", now) })
    }
    internal val selfTests: NativeChapterSelfTestActions by lazy {
        NativeChapterSelfTestActions(store, clock,
            capture = { id -> snapshot(listOf(Scope("tb_reading_quizzes", "id", id))) },
            record = { id, bookId, before, after, now ->
                journal("memory", id, bookId, before, after, "self_test.generate", now)
            })
    }
    private data class Scope(val table: String, val key: String, val value: String, val restore: Boolean = true)
    private val allowed = mapOf(
        "tb_book_wiki_entries" to "id", "tb_book_wiki_entry_sources" to "entry_id",
        "tb_book_wiki_revisions" to "entry_id", "tb_book_wikis" to "book_id",
        "tb_reading_artifacts" to "id", "tb_reading_note_ai_batches" to "id",
        "tb_reading_note_ai_suggestions" to "id", "tb_reading_notes" to "id",
        "tb_reading_note_blocks" to "note_id", "tb_reading_note_sources" to "note_id",
        "tb_reading_note_tags" to "note_id", "tb_reading_note_revisions" to "note_id", "tb_notes" to "id", "tb_reading_tags" to "id", "tb_reading_goals" to "id",
        "tb_reading_checkpoints" to "id", "tb_reading_difficulties" to "id", "tb_reading_quizzes" to "id",
        "tb_reading_knowledge_cards" to "id", "tb_reading_card_reviews" to "card_id",
        "tb_reading_card_sources" to "card_id", "tb_reading_memory_sources" to "id",
        "tb_reading_memory_documents" to "id",
        "tb_reading_sync_tombstones" to "entity_id",
    )
    private fun noteScopes(id: String) = listOf("tb_reading_notes", "tb_reading_note_blocks", "tb_reading_note_sources",
        "tb_reading_note_tags", "tb_reading_note_revisions").map { Scope(it, allowed.getValue(it), id) }
    private fun wikiScopes(id: String) = listOf("tb_book_wiki_entries", "tb_book_wiki_entry_sources",
        "tb_book_wiki_revisions").map { Scope(it, allowed.getValue(it), id) }
    private fun activeBook(bookId: Long): JSONObject = ReadingSql.rows(db, "tb_books",
        "id = ? AND is_deleted = 0", arrayOf(bookId.toString())).singleOrNull() ?: error("Book no longer exists")

    fun saveAiNote(bookId: Long, title: String, content: String, quote: String?,
                   snapshot: ReadingContextSnapshot, userAuthorized: Boolean): String {
        require(userAuthorized) { "Explicit save is required" }
        require(title.isNotBlank() && content.isNotBlank() && title.length <= 500 && content.length <= 100_000)
        require(snapshot.progressPercent in 0..100 && snapshot.readingProgress.isFinite() && snapshot.readingProgress in 0.0..1.0)
        val sourceQuote = quote?.trim().orEmpty()
        require(sourceQuote.isEmpty() || snapshot.selectedText?.contains(sourceQuote) == true ||
            snapshot.precedingContext.contains(sourceQuote)) { "Quote is not in the captured reading context" }
        return ReadingSql.transaction(db) {
            require(activeBook(bookId).optString("title") == snapshot.bookTitle) { "Reading context belongs to another book" }
            val id = ReadingNoteWorkspaceStore(store).createManual(bookId, title, content, emptyList(), "active", false)
            val scopes = noteScopes(id)
            val before = snapshot(scopes, empty = true)
            val now = clock()
            db.update("tb_reading_notes", ContentValues().apply { put("capture_kind", "ai") }, "id = ?", arrayOf(id))
            db.update("tb_reading_note_blocks", ContentValues().apply {
                put("origin", "ai")
                put("metadata", JSONObject().put("nativeReading", true).put("chapter", snapshot.chapterTitle)
                    .put("visibleFromProgress", snapshot.readingProgress).put("chapterIndex", snapshot.chapterIndex).put("readOffset", snapshot.readOffset).toString())
            }, "note_id = ?", arrayOf(id))
            db.insertOrThrow("tb_reading_note_sources", null, ContentValues().apply {
                put("note_id", id); put("source_type", "aiConversation"); put("source_ref", "native:$id")
                put("chapter_title", snapshot.chapterTitle); put("text_snapshot", sourceQuote)
                put("metadata", JSONObject().put("contextSnapshot", JSONObject()
                    .put("bookTitle", snapshot.bookTitle).put("chapterTitle", snapshot.chapterTitle)
                    .put("progressPercent", snapshot.progressPercent).put("readingProgress", snapshot.readingProgress)
                    .put("chapterIndex", snapshot.chapterIndex).put("readOffset", snapshot.readOffset)).toString()); put("created_at", now)
            })
            journal("note", id, bookId, before, snapshot(scopes), "note-save", now)
        }
    }

    /** Persist a per-book Markdown memory document atomically with a 30-day conflict-safe undo journal. */
    fun saveMemoryDocument(
        bookId: Long,
        docId: String,
        title: String,
        markdown: String,
        sourceRefsJson: String,
        userAuthorized: Boolean,
    ): String {
        require(userAuthorized) { "Explicit save is required" }
        require(docId.isNotBlank() && docId.length <= 180) { "Invalid memory document ID" }
        require(title.isNotBlank() && title.length <= 300) { "Invalid memory title" }
        require(markdown.length <= 100_000 && sourceRefsJson.length <= 64_000) { "Memory document exceeds size limit" }
        return ReadingSql.transaction(db) {
            activeBook(bookId)
            val scopes = listOf(Scope("tb_reading_memory_documents", "id", docId))
            val existing = ReadingSql.rows(db, "tb_reading_memory_documents", "id = ?", arrayOf(docId)).singleOrNull()
            if (existing != null) require(existing.getLong("book_id") == bookId) { "Memory document belongs to another book" }
            val before = snapshot(scopes)
            val now = clock()
            val values = ContentValues().apply {
                put("id", docId)
                put("book_id", bookId)
                put("title", title.trim())
                put("markdown", markdown)
                put("source_refs_json", sourceRefsJson)
                put("updated_at", now)
            }
            if (existing == null) {
                values.put("created_at", now)
                db.insertOrThrow("tb_reading_memory_documents", null, values)
            } else {
                check(db.update("tb_reading_memory_documents", values, "id = ? AND book_id = ?", arrayOf(docId, bookId.toString())) == 1)
            }
            journal("memory", docId, bookId, before, snapshot(scopes), "memory.update", now)
        }
    }

    fun deleteMemoryDocument(bookId: Long, docId: String, userAuthorized: Boolean): String {
        require(userAuthorized) { "Explicit delete is required" }
        require(docId.isNotBlank())
        return ReadingSql.transaction(db) {
            activeBook(bookId)
            val existing = ReadingSql.rows(db, "tb_reading_memory_documents", "id = ? AND book_id = ?", arrayOf(docId, bookId.toString())).singleOrNull()
                ?: error("Memory document not found")
            require(existing.getLong("book_id") == bookId)
            val scopes = listOf(Scope("tb_reading_memory_documents", "id", docId))
            val before = snapshot(scopes)
            check(db.delete("tb_reading_memory_documents", "id = ? AND book_id = ?", arrayOf(docId, bookId.toString())) == 1)
            journal("memory", docId, bookId, before, snapshot(scopes), "memory.delete", clock())
        }
    }

    /** Revalidate against the original chapter immediately before committing any AI result. */
    fun applyGenerated(bookId: Long, chunk: ReadingChunk, chapterText: String,
                       materials: List<GeneratedBookMaterial>, userAuthorized: Boolean,
                       sessionId: String, boundary: Double, generationRequest: AiRequest? = null,
                       existingMysteries: List<BookMaterial> = emptyList()): List<String> {
        require(userAuthorized && sessionId.isNotBlank() && boundary.isFinite() && boundary in 0.0..1.0)
        require(materials.size <= 12 && chunk.endOffset <= chapterText.length)
        GeneratedMysteryReferences.validate(materials, existingMysteries)
        materials.forEach { material ->
            require(material.kind in BookWikiProjector.categories && material.title.isNotBlank() && material.title.length <= 300)
            require(material.kind != "wiki.memory" && material.summary.length <= 3000 && material.body.length <= 12000)
            if (material.kind == "fiction.relationship") {
                val relation = requireNotNull(material.relationship)
                require(relation.from.isNotBlank() && relation.to.isNotBlank() && relation.from != relation.to && relation.relation.isNotBlank())
                require(listOf(relation.from, relation.to, relation.relation).all { it.length <= 200 })
                require(material.evidence.exactText.contains(relation.from) && material.evidence.exactText.contains(relation.to))
            }
            val evidence = material.evidence
            require(evidence.sourceProgress in 0.0..boundary)
            require(ReadingEvidenceResolver().resolve(chapterText, evidence.exactText, chunk,
                evidence.chapterTitle, evidence.sourceProgress, evidence.chapterIndex) == evidence) { "Evidence is stale or invalid" }
        }
        return ReadingSql.transaction(db) {
            activeBook(bookId)
            val stableRefs = materials.flatMap { it.existingMysteryRefs }
            if (stableRefs.isNotEmpty()) {
                val request = requireNotNull(generationRequest) { "Stable references require the original generation task" }
                require(request.bookId == bookId && request.generationAuthorization?.taskId == sessionId &&
                    request.generationAuthorization?.boundary == boundary && request.generationSource?.chunk == chunk)
                val fresh = NativeGenerationMysteryCatalog(store).capture(request)
                stableRefs.forEach { ref ->
                    val original = existingMysteries.singleOrNull { it.id == ref.id }
                    require(original != null && fresh.singleOrNull { it.id == ref.id } == original) {
                        "Referenced mystery changed or is no longer authorized"
                    }
                }
                materials.forEach { material ->
                    StableMysteryReferences.resolve(bookId, material.existingMysteryRefs, fresh, material.structure)
                }
            }
            fun stableId(material: GeneratedBookMaterial): String {
                val legacyIdentity = "$bookId:${chunk.id}:${material.kind}:${material.title}:${material.evidence.startOffset}"
                // Explicit distinct IDs may represent different mysteries with identical titles and quotations.
                val identity = material.localId?.let { "$legacyIdentity:atlas-ref:$it" } ?: legacyIdentity
                return "native:${readingContentHash(identity)}"
            }
            val references = materials.filter { it.localId != null }.associate { it.localId!! to stableId(it) }
            val linkedRoots = materials.flatMap { it.mysteryRefs }.toSet()
            materials.filter { it.localId in linkedRoots }.forEach { root ->
                val rootId = stableId(root)
                require(ReadingSql.rows(db, "tb_reading_sync_tombstones", "entity_id = ?", arrayOf(rootId)).isEmpty())
                ReadingSql.rows(db, "tb_reading_artifacts", "id = ?", arrayOf(rootId)).singleOrNull()?.let { raw ->
                    val payload = JSONObject(raw.getString("payload_json"))
                    require(raw.getLong("book_id") == bookId && raw.getString("artifact_kind") == "fiction.mystery" &&
                        raw.getString("module_id") == "fiction" && raw.getInt("schema_version") == 1 && raw.getString("status") == "active")
                    require(raw.getString("source_text_snapshot") == root.evidence.exactText && raw.getString("chapter_href") == root.evidence.chapterHref &&
                        payload.optJSONObject("nativeSource")?.optInt("chapterIndex", -1) == root.evidence.chapterIndex &&
                        payload.optJSONObject("nativeSource")?.optInt("endOffset", -1) == root.evidence.endOffset &&
                        payload.safeString("workId") == root.structure?.workId.orEmpty() && payload.safeString("arcId") == root.structure?.arcId.orEmpty()) {
                        "Referenced mystery changed source or scope"
                    }
                }
            }
            materials.mapNotNull { material ->
                val id = stableId(material)
                val scopes = when {
                    material.kind == "note.suggestion" -> listOf(Scope("tb_reading_note_ai_batches", "id", id), Scope("tb_reading_note_ai_suggestions", "id", id))
                    material.kind.startsWith("fiction.") -> listOf(Scope("tb_reading_artifacts", "id", id))
                    else -> wikiScopes(id)
                }
                // Stable IDs make crash recovery idempotent and protect user corrections/unknown imported rows.
                if (ReadingSql.rows(db, scopes.lastOrNull { it.table != "tb_book_wiki_revisions" && it.table != "tb_book_wiki_entry_sources" }!!.table,
                        "id = ?", arrayOf(id)).isNotEmpty()) return@mapNotNull null
                val before = snapshot(scopes)
                val now = clock()
                val e = material.evidence
                when {
                    material.kind == "note.suggestion" -> {
                        val source = JSONObject().put("ref", chunk.id).put("href", e.chapterHref)
                            .put("chapter", e.chapterTitle).put("text", e.exactText).put("progress", e.sourceProgress)
                            .put("chapterIndex", e.chapterIndex).put("endOffset", e.endOffset)
                        db.insertOrThrow("tb_reading_note_ai_batches", null, ContentValues().apply {
                            put("id", id); put("book_id", bookId); put("scope", "native.reading.evidence")
                            put("source_snapshot", JSONArray().put(source).toString()); put("status", "pending")
                            put("total_count", 1); put("remaining_count", 1); put("created_at", now); put("updated_at", now)
                        })
                        db.insertOrThrow("tb_reading_note_ai_suggestions", null, ContentValues().apply {
                            put("id", id); put("batch_id", id); put("book_id", bookId); put("source_type", "native.reading.evidence")
                            put("source_ref", chunk.id); put("content_hash", chunk.contentHash)
                            put("suggested_title", material.title); put("suggested_body", material.body.ifBlank { material.summary })
                            put("created_at", now); put("updated_at", now)
                        })
                    }
                    material.kind.startsWith("fiction.") -> db.insertOrThrow("tb_reading_artifacts", null, ContentValues().apply {
                        put("id", id); put("book_id", bookId); put("module_id", "fiction"); put("artifact_kind", material.kind)
                        put("payload_json", JSONObject().put("title", material.title).put("summary", material.summary)
                            .put("contentMarkdown", material.body).apply { material.relationship?.let { relation ->
                                put("from", relation.from); put("to", relation.to); put("relation", relation.relation)
                            } }.apply { material.structure?.let { scope ->
                                put("workId", scope.workId); put("arcId", scope.arcId); put("volumeId", scope.volumeId); put("sceneId", scope.sceneId)
                            } }.apply { if (material.mysteryRefs.isNotEmpty() || material.existingMysteryRefs.isNotEmpty()) {
                                put("mysteryIds", JSONArray((material.mysteryRefs.map { references.getValue(it) } +
                                    material.existingMysteryRefs.map { it.id }).distinct()))
                            } }.put("nativeSource", JSONObject()
                                .put("chapterIndex", e.chapterIndex).put("endOffset", e.endOffset)).toString())
                        put("epistemic_status", "agentInference"); put("source_text_snapshot", e.exactText)
                        put("chapter_href", e.chapterHref); put("chapter_title", e.chapterTitle)
                        put("source_progress", e.sourceProgress); put("visible_from_progress", e.sourceProgress)
                        put("ingested_at", now); put("ingestion_mode", "backfill"); put("session_id", sessionId)
                        put("created_by", "agent"); put("created_at", now); put("updated_at", now)
                    })
                    else -> {
                        db.insertOrThrow("tb_book_wiki_entries", null, ContentValues().apply {
                            put("id", id); put("book_id", bookId); put("kind", material.kind); put("title", material.title)
                            put("summary", material.summary); put("content_markdown", material.body)
                            put("visible_from_progress", e.sourceProgress); put("epistemic_status", "agentInference")
                            put("sort_key", "${e.chapterHref}:${e.startOffset.toString().padStart(10, '0')}")
                            put("created_at", now); put("updated_at", now)
                        })
                        db.insertOrThrow("tb_book_wiki_entry_sources", null, ContentValues().apply {
                            put("id", "$id:source:${e.chapterIndex}:${e.endOffset}"); put("entry_id", id); put("book_id", bookId)
                            put("chapter_href", e.chapterHref); put("chapter_title", e.chapterTitle)
                            put("text_snapshot", e.exactText); put("source_progress", e.sourceProgress); put("created_at", now)
                        })
                    }
                }
                journal(if (material.kind.startsWith("fiction.")) "artifact" else if (material.kind == "note.suggestion") "note" else "wiki",
                    id, bookId, before, snapshot(scopes), sessionId, now)
            }
        }
    }

    private fun mysteryScopes(id: String) = listOf(Scope("tb_reading_artifacts", "id", id),
        Scope("tb_reading_sync_tombstones", "entity_id", id, restore = false))

    /** Explicit local reader judgment; uses the persisted cursor and exact Evidence, never a model request. */
    fun setMysteryResolution(bookId: Long, expected: BookMaterial, context: ReadingContextSnapshot,
        resolution: MysteryResolution, userAuthorized: Boolean): String {
        require(userAuthorized && expected.bookId == bookId && expected.kind == "fiction.mystery")
        return ReadingSql.transaction(db) {
            require(activeBook(bookId).getString("title") == context.bookTitle)
            val resolver = NativeBookSourceResolver(store)
            val grant = requireNotNull(resolver.captureNavigationAuthorization(bookId, context))
            val bounded = context.copy(readingProgress = grant.progress, chapterIndex = grant.chapterIndex, readOffset = grant.readOffset)
            val current = BookWikiRepository(store).materials(bookId, bounded.readingProgress, bounded).singleOrNull { it.id == expected.id }
            require(current == expected) { "Mystery changed, disappeared or is unread" }
            require(expected.sources.all { resolver.resolve(bookId, it, context, navigationAuthorization = grant) != null }) {
                "Mystery source changed or is unread"
            }
            val scopes = mysteryScopes(expected.id)
            val raw = ReadingSql.rows(db, "tb_reading_artifacts", "id = ? AND book_id = ?",
                arrayOf(expected.id, bookId.toString())).single()
            require(raw.getInt("schema_version") == 1 && raw.getString("module_id") == "fiction") { "Unsupported mystery schema" }
            require(ReadingSql.rows(db, "tb_reading_sync_tombstones", "entity_id = ?", arrayOf(expected.id)).isEmpty()) { "Mystery has been deleted" }
            val payload = JSONObject(raw.getString("payload_json"))
            // Future or malformed decisions remain intact and cannot be overwritten by this version.
            require(!payload.has("readerDecision") || NativeMysteryDecisionCodec.decode(payload.get("readerDecision")) != null)
            val visible = MysteryDecisionPolicy.visible(expected.story?.readerDecision, bounded.readingProgress,
                bounded.chapterIndex, bounded.readOffset)?.resolution ?: MysteryResolution.OPEN
            require(visible != resolution) { "Mystery already has this reader state" }
            val before = snapshot(scopes)
            val now = coachTimestamp(scopes)
            payload.put("readerDecision", NativeMysteryDecisionCodec.encode(MysteryReaderDecision(resolution,
                bounded.readingProgress, bounded.chapterIndex, bounded.readOffset, now)))
            check(db.update("tb_reading_artifacts", ContentValues().apply {
                put("payload_json", payload.toString()); put("updated_at", now)
            }, "id = ? AND book_id = ?", arrayOf(expected.id, bookId.toString())) == 1)
            val kind = if (resolution == MysteryResolution.RESOLVED) "resolve" else "reopen"
            val metadata = JSONObject().put("version", 1).put("kind", kind)
            before.put("mysteryAction", metadata)
            journal("artifact", expected.id, bookId, before, snapshot(scopes).put("mysteryAction", metadata), "mystery.$kind", now)
        }
    }

    fun correctWiki(bookId: Long, entryId: String, expectedVersion: Int, correction: String,
                    userAuthorized: Boolean): String {
        require(userAuthorized && correction.isNotBlank() && correction.length <= 12000)
        return editWiki(bookId, entryId, expectedVersion, "correction", correction)
    }
    fun hideWiki(bookId: Long, entryId: String, expectedVersion: Int, userAuthorized: Boolean): String {
        require(userAuthorized)
        return editWiki(bookId, entryId, expectedVersion, "hide", null)
    }
    private fun editWiki(bookId: Long, id: String, version: Int, kind: String, correction: String?): String = ReadingSql.transaction(db) {
        activeBook(bookId)
        val entry = ReadingSql.rows(db, "tb_book_wiki_entries", "id = ? AND book_id = ?", arrayOf(id, bookId.toString())).single()
        require(entry.getString("kind") in BookWikiProjector.categories && entry.getInt("version") == version && entry.getString("status") == "active")
        val scopes = wikiScopes(id)
        val before = snapshot(scopes)
        val now = clock()
        db.update("tb_book_wiki_entries", ContentValues().apply {
            put("version", version + 1); put("updated_at", now)
            if (correction == null) put("status", "hidden") else { put("content_markdown", correction); put("summary", correction.take(300)); put("user_corrected", 1) }
        }, "id = ?", arrayOf(id))
        db.insertOrThrow("tb_book_wiki_revisions", null, ContentValues().apply {
            put("id", UUID.randomUUID().toString()); put("entry_id", id); put("book_id", bookId); put("base_version", version)
            put("revision_kind", kind); put("correction", correction.orEmpty()); put("before_snapshot", entry.toString())
            put("after_snapshot", ReadingSql.rows(db, "tb_book_wiki_entries", "id = ?", arrayOf(id)).single().toString())
            put("device_id", "native"); put("created_at", now)
        })
        journal("wiki", id, bookId, before, snapshot(scopes), "wiki-edit", now)
    }

    fun reviewSuggestion(bookId: Long, id: String, accept: Boolean, userAuthorized: Boolean): String {
        require(userAuthorized)
        return ReadingSql.transaction(db) {
            activeBook(bookId)
            val row = ReadingSql.rows(db, "tb_reading_note_ai_suggestions",
                "id = ? AND book_id = ? AND source_type = ? AND status = 'pending'",
                arrayOf(id, bookId.toString(), "native.reading.evidence")).single()
            val visible = BookWikiRepository(store).materials(bookId, activeBook(bookId).getDouble("reading_percentage"))
                .firstOrNull { it.id == id } ?: error("Suggestion is beyond the current reading boundary")
            val suggestionScopes = listOf(Scope("tb_reading_note_ai_suggestions", "id", id), Scope("tb_reading_note_ai_batches", "id", row.getString("batch_id")))
            val before = snapshot(suggestionScopes)
            val now = clock()
            var scopes = suggestionScopes
            if (accept) {
                val note = ReadingNoteWorkspaceStore(store).createManual(bookId, row.getString("suggested_title"),
                    row.getString("suggested_body"), emptyList(), "active", false)
                val noteScopes = noteScopes(note)
                val emptyNote = snapshot(noteScopes, empty = true).getJSONArray("scopes")
                for (i in 0 until emptyNote.length()) before.getJSONArray("scopes").put(emptyNote.get(i))
                scopes = suggestionScopes + noteScopes
                db.update("tb_reading_notes", ContentValues().apply { put("capture_kind", "ai") }, "id = ?", arrayOf(note))
                db.update("tb_reading_note_blocks", ContentValues().apply { put("origin", "ai") }, "note_id = ?", arrayOf(note))
                val source = visible.sources.single()
                db.insertOrThrow("tb_reading_note_sources", null, ContentValues().apply {
                    put("note_id", note); put("source_type", "aiSuggestion"); put("source_ref", id)
                    put("chapter_href", source.chapterHref); put("chapter_title", source.chapterTitle)
                    put("text_snapshot", source.text); put("metadata", JSONObject().put("sourceProgress", source.progress).toString()); put("created_at", now)
                })
            }
            db.update("tb_reading_note_ai_suggestions", ContentValues().apply { put("status", if (accept) "applied" else "rejected"); put("updated_at", now) }, "id = ?", arrayOf(id))
            db.update("tb_reading_note_ai_batches", ContentValues().apply { put("status", "completed"); put("remaining_count", 0); put("updated_at", now) }, "id = ?", arrayOf(row.getString("batch_id")))
            journal("note", id, bookId, before, snapshot(scopes), "suggestion-review", now)
        }
    }

    fun recordWikiCoverage(bookId: Long, coverageEnd: Double, boundary: Double, sessionId: String, userAuthorized: Boolean, scope: GenerationScope = GenerationScope.READ_BOUNDARY, safeBoundary: Double = boundary): String? {
        require(userAuthorized && coverageEnd.isFinite() && boundary.isFinite() && coverageEnd in 0.0..boundary && boundary <= 1.0)
        require(safeBoundary.isFinite() && safeBoundary in 0.0..boundary)
        return ReadingSql.transaction(db) {
            activeBook(bookId)
            val scopes = listOf(Scope("tb_book_wikis", "book_id", bookId.toString()))
            val old = ReadingSql.rows(db, "tb_book_wikis", "book_id = ?", arrayOf(bookId.toString())).singleOrNull()
            if (old != null && (old.optString("generation_scope") !in setOf("read_boundary", "selected_chapters", "whole_book") ||
                    old.optString("status") !in setOf("empty", "partial", "ready", "failed"))) return@transaction null
            if (old != null && old.getDouble("coverage_end") >= coverageEnd) return@transaction null
            val before = snapshot(scopes)
            val now = clock()
            val values = ContentValues().apply {
                put("book_id", bookId); put("version", (old?.optInt("version") ?: 0) + 1)
                put("generation_scope", scope.name.lowercase()); put("safe_knowledge_boundary", safeBoundary)
                put("coverage_start", 0.0); put("coverage_end", coverageEnd)
                put("status", if (coverageEnd == 1.0) "ready" else "partial")
                put("last_generated_at", now); put("updated_at", now)
            }
            if (old == null) db.insertOrThrow("tb_book_wikis", null, values)
            else db.update("tb_book_wikis", values, "book_id = ?", arrayOf(bookId.toString()))
            journal("wiki", bookId.toString(), bookId, before, snapshot(scopes), sessionId, now)
        }
    }

    /** Freeze selected workspace IDs only after explicit confirmation; this never edits user notes. */
    fun beginNoteOrganization(bookId: Long, noteIds: List<String>, userAuthorized: Boolean): StoredReadingTask {
        require(userAuthorized && noteIds.isNotEmpty() && noteIds.size <= 100 && noteIds.distinct().size == noteIds.size)
        return ReadingSql.transaction(db) {
            val book = activeBook(bookId)
            val repository = NativeNoteOrganizationRepository(store)
            val notes = noteIds.map { repository.freeze(bookId, it) ?: error("Note is no longer editable") }
            require(notes.all { it.source.length <= 32_000 }) { "Select notes with at most 32,000 source characters each" }
            val batch = UUID.randomUUID().toString()
            val frozenSources = JSONArray().apply { notes.forEach { put(JSONObject(it.source)) } }
            val task = ReadingTaskRepository(store).create(bookId, NativeNoteOrganizationRepository.TASK_TYPE,
                JSONObject().put("nativeNoteVersion", 1).put("batchId", batch)
                    .put("sourceHash", ReadingSql.hash(frozenSources))
                    .put("notes", JSONArray().apply { notes.forEach { put(JSONObject().put("id", it.id).put("version", it.version)) } })
                    .put("bookTitle", book.getString("title")).put("bookAuthor", book.safeString("author")), true)
            db.insertOrThrow("tb_reading_note_ai_batches", null, ContentValues().apply {
                put("id", batch); put("book_id", bookId); put("scope", "native.existingNotes")
                put("source_snapshot", frozenSources.toString())
                put("status", "pending"); put("total_count", notes.size); put("remaining_count", notes.size)
                put("created_at", clock()); put("updated_at", clock())
            })
            task
        }
    }

    /** Returns the journal action ID for undo; its targetId identifies the pending suggestion to review. */
    fun storeNoteOrganizationProposal(bookId: Long, batchId: String, source: OrganizationNote,
        proposed: ReviewedNoteChange, result: AiRequestResult, userAuthorized: Boolean, sessionId: String): String {
        require(userAuthorized && source.bookId == bookId)
        val change = proposed.validate(source.id, source.version)
        return ReadingSql.transaction(db) {
            activeBook(bookId)
            val repository = NativeNoteOrganizationRepository(store)
            val task = ReadingTaskRepository(store).get(bookId, sessionId) ?: error("Organization task is missing")
            require(task.state.type == NativeNoteOrganizationRepository.TASK_TYPE && task.state.status == "running")
            val taskPayload = JSONObject(task.payload)
            require(taskPayload.getString("batchId") == batchId)
            val batchSources = repository.sources(bookId, batchId)
            require(ReadingSql.hash(JSONArray().apply { batchSources.forEach { put(JSONObject(it.source)) } }) == taskPayload.getString("sourceHash")) { "Frozen task sources changed" }
            val frozen = batchSources.single { it.id == source.id }
            require(ReadingSql.hash(JSONObject(frozen.source)) == ReadingSql.hash(JSONObject(source.source)) && repository.freeze(bookId, source.id)?.version == source.version) { "Source note changed" }
            require(ReadingSql.rows(db, "tb_reading_note_ai_suggestions", "batch_id = ? AND source_ref = ?",
                arrayOf(batchId, source.id)).isEmpty()) { "Proposal already saved" }
            val id = UUID.randomUUID().toString()
            val scopes = listOf(Scope("tb_reading_note_ai_batches", "id", batchId), Scope("tb_reading_note_ai_suggestions", "id", id))
            val before = snapshot(scopes)
            val now = clock()
            db.insertOrThrow("tb_reading_note_ai_suggestions", null, ContentValues().apply {
                put("id", id); put("batch_id", batchId); put("book_id", bookId)
                put("source_type", NativeNoteOrganizationRepository.SOURCE_TYPE); put("source_ref", source.id)
                put("content_hash", source.version); put("before_snapshot", source.source)
                put("suggested_title", change.title); put("suggested_body", change.body); put("suggested_tags", JSONArray(change.tags).toString())
                put("selected_fields", "[\"title\",\"body\",\"tags\"]"); put("status", "pending"); put("created_at", now); put("updated_at", now)
            })
            db.update("tb_reading_note_ai_batches", ContentValues().apply {
                put("provider_id", result.providerId); put("model", result.model); put("used_fallback", if (result.attempts > 1) 1 else 0)
                put("updated_at", now)
            }, "id = ?", arrayOf(batchId))
            journal("note", id, bookId, before, snapshot(scopes), sessionId, now)
        }
    }

    /** Accept edits the same workspace ID via its revision API; reject touches only review metadata. */
    fun reviewNoteOrganization(bookId: Long, suggestionId: String, accept: Boolean, userAuthorized: Boolean): String {
        require(userAuthorized)
        return ReadingSql.transaction(db) {
            activeBook(bookId)
            val row = ReadingSql.rows(db, "tb_reading_note_ai_suggestions",
                "id = ? AND book_id = ? AND source_type = ? AND status = 'pending'",
                arrayOf(suggestionId, bookId.toString(), NativeNoteOrganizationRepository.SOURCE_TYPE)).single()
            val repository = NativeNoteOrganizationRepository(store)
            val original = repository.decode(JSONObject(row.getString("before_snapshot")))
            require(original.bookId == bookId && original.id == row.getString("source_ref") && original.version == row.getString("content_hash"))
            val batchId = row.getString("batch_id")
            require(repository.sources(bookId, batchId).single { it.id == original.id }.version == original.version)
            val scopes = mutableListOf(Scope("tb_reading_note_ai_suggestions", "id", suggestionId), Scope("tb_reading_note_ai_batches", "id", batchId))
            if (accept) {
                require(repository.freeze(bookId, original.id)?.version == original.version) { "Source note changed; generate a fresh proposal" }
                scopes += noteScopes(original.id)
                // Workspace.save also updates a linked legacy annotation. Journal it with the document.
                val annotations = ReadingSql.rows(db, "tb_reading_note_sources", "note_id = ? AND source_type = 'annotation'", arrayOf(original.id))
                    .mapNotNull { it.safeString("source_ref").toLongOrNull() }.distinct().map { Scope("tb_notes", "id", it.toString()) }
                annotations.forEach { scope -> require(ReadingSql.rows(db, "tb_notes", "id = ? AND book_id = ?",
                    arrayOf(scope.value, bookId.toString())).size == 1) { "Linked annotation belongs to another book" } }
                scopes += annotations
            }
            val before = snapshot(scopes)
            if (accept) {
                val change = ReviewedNoteChange(original.id, original.version, row.getString("suggested_title"), row.getString("suggested_body"),
                    repository.strings(JSONArray(row.getString("suggested_tags")))).validate(original.id, original.version)
                val note = ReadingSql.rows(db, "tb_reading_notes", "id = ? AND book_id = ?", arrayOf(original.id, bookId.toString())).single()
                ReadingNoteWorkspaceStore(store).save(original.id, change.title, change.body, change.tags, note.getString("status"), note.getInt("is_favorite") != 0)
            }
            if (accept) {
                // Tag definitions are shared. Guard their contents, but undo restores only this note's memberships.
                val oldTags = before.getJSONArray("scopes")
                val oldTagIds = mutableSetOf<String>()
                for (i in 0 until oldTags.length()) {
                    val item = oldTags.getJSONObject(i)
                    if (item.getString("table") == "tb_reading_note_tags") {
                        val rows = item.getJSONArray("rows")
                        for (j in 0 until rows.length()) oldTagIds += rows.getJSONObject(j).getString("tag_id")
                    }
                }
                val tagIds = oldTagIds + ReadingSql.rows(db, "tb_reading_note_tags", "note_id = ?", arrayOf(original.id)).map { it.getString("tag_id") }
                val guards = tagIds.sorted().map { Scope("tb_reading_tags", "id", it, restore = false) }
                val guardRows = snapshot(guards).getJSONArray("scopes")
                for (i in 0 until guardRows.length()) before.getJSONArray("scopes").put(guardRows.get(i))
                scopes += guards
            }
            val now = clock()
            db.update("tb_reading_note_ai_suggestions", ContentValues().apply {
                put("status", if (accept) "applied" else "rejected"); put("updated_at", now)
                if (accept) put("applied_hash", repository.freeze(bookId, original.id)!!.version)
            }, "id = ?", arrayOf(suggestionId))
            val batch = ReadingSql.rows(db, "tb_reading_note_ai_batches", "id = ? AND book_id = ?", arrayOf(batchId, bookId.toString())).single()
            val remaining = (batch.getInt("remaining_count") - 1).coerceAtLeast(0)
            db.update("tb_reading_note_ai_batches", ContentValues().apply {
                put("remaining_count", remaining); put("status", if (remaining == 0) "completed" else "pending"); put("updated_at", now)
            }, "id = ?", arrayOf(batchId))
            journal("note", original.id, bookId, before, snapshot(scopes), "note-organization-review", now)
        }
    }

    /** New goals replace the active goal atomically; an explicit revision must match the loaded row. */
    fun saveGoal(bookId: Long, draft: CoachGoalDraft, expected: CoachGoal? = null,
                 userAuthorized: Boolean, deviceId: String): String {
        require(userAuthorized && NativeIncrementalSyncPackage.validDevice(deviceId))
        draft.validate()
        val range = JSONObject(draft.rangeJson)
        val criteria = JSONArray(draft.criteriaJson)
        require(criteria.length() <= 3)
        for (i in 0 until criteria.length()) require(criteria.get(i) is JSONObject)
        return ReadingSql.transaction(db) {
            activeBook(bookId)
            val goals = NativeReadingOutcomeRepository(store).goals(bookId)
            val current = expected?.let { old ->
                require(old.bookId == bookId && old.status == "active")
                requireNotNull(goals.singleOrNull { it.id == old.id }).also { require(it == old) { "Goal changed; reload before saving" } }
            }
            val id = current?.id ?: UUID.randomUUID().toString()
            val replaced = goals.filter { it.status == "active" && it.id != id }
            val ids = (replaced.map { it.id } + id).distinct()
            val scopes = ids.map { Scope("tb_reading_goals", "id", it) } +
                Scope("tb_reading_goals", "book_id", bookId.toString(), restore = false) +
                ids.map { Scope("tb_reading_sync_tombstones", "entity_id", it, restore = false) }
            val before = snapshot(scopes)
            val now = coachTimestamp(scopes)
            replaced.forEach { old -> db.update("tb_reading_goals", ContentValues().apply {
                put("status", "abandoned"); put("updated_at", now)
            }, "id = ?", arrayOf(old.id)) }
            val values = ContentValues().apply {
                put("title", draft.title.trim()); put("range_json", range.toString()); put("criteria_json", criteria.toString())
                if (draft.timeBudgetMinutes == null) putNull("time_budget_minutes") else put("time_budget_minutes", draft.timeBudgetMinutes)
                put("status", "active"); put("updated_at", now)
            }
            if (current == null) db.insertOrThrow("tb_reading_goals", null, values.apply {
                put("id", id); put("book_id", bookId); put("progress", 0.0); put("created_at", now)
            }) else check(db.update("tb_reading_goals", values, "id = ? AND book_id = ?", arrayOf(id, bookId.toString())) == 1)
            coachJournal(CoachActionTypes.SAVE_GOAL, "goal", id, bookId, before, snapshot(scopes), deviceId)
        }
    }

    /** Only a currently read, exact selection can create a difficulty; duplicate locations never overwrite a later edit. */
    fun saveDifficulty(bookId: Long, source: BookMaterialSource, evidence: ReadingEvidence,
                       context: ReadingContextSnapshot, type: String = "later", note: String = "",
                       userAuthorized: Boolean, deviceId: String): String {
        require(userAuthorized && NativeIncrementalSyncPackage.validDevice(deviceId))
        val kind = CoachDifficultyType.fromId(type)
        require(note.length <= 10_000)
        return ReadingSql.transaction(db) {
            activeBook(bookId)
            require(NativeReadingOutcomeRepository(store).difficultyEvidence(bookId, source, context) == evidence) {
                "Selection source is invalid, changed or unread"
            }
            val duplicate = ReadingSql.rows(db, "tb_reading_difficulties", "book_id = ? AND cfi = ? AND selected_text = ?",
                arrayOf(bookId.toString(), source.cfi, evidence.exactText))
            require(duplicate.isEmpty()) { "This selection is already saved as a difficulty" }
            val id = UUID.randomUUID().toString()
            val scopes = listOf(Scope("tb_reading_difficulties", "id", id),
                Scope("tb_reading_sync_tombstones", "entity_id", id, restore = false))
            val before = snapshot(scopes)
            val now = coachTimestamp(scopes)
            db.insertOrThrow("tb_reading_difficulties", null, ContentValues().apply {
                put("id", id); put("book_id", bookId); put("cfi", source.cfi); put("selected_text", evidence.exactText)
                put("chapter_href", evidence.chapterHref); put("chapter_title", evidence.chapterTitle)
                put("context", evidence.exactText); put("difficulty_type", kind.id)
                put("status", "unresolved"); put("note", note); put("created_at", now); put("updated_at", now)
            })
            coachJournal(CoachActionTypes.SAVE_DIFFICULTY, "difficulty", id, bookId, before, snapshot(scopes), deviceId)
        }
    }

    fun reviewCard(bookId: Long, expected: CoachCard, rating: String,
                   context: ReadingContextSnapshot, userAuthorized: Boolean): String {
        require(userAuthorized && expected.bookId == bookId)
        val grade = CoachCardRating.fromId(rating)
        return ReadingSql.transaction(db) {
            activeBook(bookId)
            val current = requireNotNull(NativeReadingOutcomeRepository(store).cards(bookId, context).singleOrNull { it.id == expected.id }) { "Card source is no longer visible" }
            require(current == expected) { "Card or source changed; reload before rating" }
            val refs = ReadingSql.rows(db, "tb_reading_card_sources", "card_id = ?", arrayOf(current.id))
            val scopes = listOf(Scope("tb_reading_knowledge_cards", "id", current.id),
                Scope("tb_reading_card_reviews", "card_id", current.id),
                Scope("tb_reading_card_sources", "card_id", current.id, restore = false)) +
                refs.map { Scope("tb_reading_memory_sources", "id", it.getString("source_id"), restore = false) }
            val before = snapshot(scopes)
            val now = coachTimestamp(scopes)
            val schedule = CoachCardScheduler.schedule(current.reviewStage, grade, now)
            val countKey = when (grade) { CoachCardRating.HARD -> "hard_count"; CoachCardRating.REMEMBERED -> "remembered_count"; CoachCardRating.MASTERED -> "mastered_count" }
            val previousCount = when (grade) { CoachCardRating.HARD -> current.hardCount; CoachCardRating.REMEMBERED -> current.rememberedCount; CoachCardRating.MASTERED -> current.masteredCount }
            require(previousCount < Int.MAX_VALUE)
            check(db.update("tb_reading_knowledge_cards", ContentValues().apply {
                put("review_stage", schedule.stage); put("next_review_at", schedule.nextReviewAt)
                put(countKey, previousCount + 1); put("updated_at", now)
            }, "id = ? AND book_id = ?", arrayOf(current.id, bookId.toString())) == 1)
            db.insertOrThrow("tb_reading_card_reviews", null, ContentValues().apply {
                put("id", UUID.randomUUID().toString()); put("card_id", current.id); put("book_id", bookId)
                put("rating", grade.id); put("previous_stage", current.reviewStage); put("next_stage", schedule.stage)
                put("previous_review_at", current.nextReviewAt); put("next_review_at", schedule.nextReviewAt); put("reviewed_at", now)
            })
            coachJournal(CoachActionTypes.REVIEW_CARD, "memory", current.id, bookId, before, snapshot(scopes), null)
        }
    }

    private fun coachTimestamp(scopes: List<Scope>): Long {
        val rows = snapshot(scopes).getJSONArray("scopes")
        var latest = -1L
        for (i in 0 until rows.length()) {
            val records = rows.getJSONObject(i).getJSONArray("rows")
            for (j in 0 until records.length()) {
                val row = records.getJSONObject(j)
                latest = maxOf(latest, row.optLong("updated_at", -1), row.optLong("deleted_at", -1), row.optLong("reviewed_at", -1))
            }
        }
        require(latest < Long.MAX_VALUE && clock() >= 0)
        return maxOf(clock(), latest + 1)
    }

    private fun coachJournal(kind: String, type: String, target: String, bookId: Long,
                             before: JSONObject, after: JSONObject, device: String?): String {
        CoachActionTypes.requireKnown(kind)
        val metadata = JSONObject().put("version", 1).put("kind", kind).apply { if (device != null) put("deviceId", device) }
        before.put("coachAction", metadata); after.put("coachAction", metadata)
        return journal(type, target, bookId, before, after, "coach.$kind", clock())
    }

    fun completeOutcome(bookId: Long, expected: ReadingOutcome, context: ReadingContextSnapshot, userAuthorized: Boolean): String {
        require(userAuthorized && expected.bookId == bookId && expected.kind != ReadingOutcomeKind.CARD)
        return ReadingSql.transaction(db) {
            activeBook(bookId)
            require(NativeReadingOutcomeRepository(store).load(bookId, context).any { it == expected }) { "Outcome changed or source is no longer visible" }
            val table = when (expected.kind) {
                ReadingOutcomeKind.GOAL -> "tb_reading_goals"
                ReadingOutcomeKind.CHECKPOINT -> "tb_reading_checkpoints"
                ReadingOutcomeKind.DIFFICULTY -> "tb_reading_difficulties"
                ReadingOutcomeKind.CARD -> error("Card review requires a review rating")
            }
            require(expected.status == when (expected.kind) {
                ReadingOutcomeKind.GOAL -> "active"
                ReadingOutcomeKind.CHECKPOINT -> "pending"
                else -> "unresolved"
            })
            val scopes = listOf(Scope(table, "id", expected.id))
            val before = snapshot(scopes)
            val now = maxOf(clock(), expected.version + 1)
            check(db.update(table, ContentValues().apply {
                put("status", if (expected.kind == ReadingOutcomeKind.DIFFICULTY) "resolved" else "completed")
                put("updated_at", now)
                if (expected.kind == ReadingOutcomeKind.GOAL) put("progress", 1.0)
            }, "id = ? AND book_id = ? AND updated_at = ?", arrayOf(expected.id, bookId.toString(), expected.version.toString())) == 1)
            journal(if (expected.kind == ReadingOutcomeKind.GOAL) "goal" else if (expected.kind == ReadingOutcomeKind.DIFFICULTY) "difficulty" else "memory", expected.id, bookId, before, snapshot(scopes), "outcome-complete", clock())
        }
    }

    /** Freeze only the confirmed local preview. Live outcomes and reading progress stay untouched. */
    fun completeBook(displayed: NativeBookCompletionPreview, userAuthorized: Boolean, deviceId: String): String {
        require(userAuthorized && NativeIncrementalSyncPackage.validDevice(deviceId))
        return ReadingSql.transaction(db) {
            val repository = NativeBookCompletionRepository(store)
            val draft = displayed.preview.draft
            activeBook(draft.binding.bookId)
            val fresh = repository.input(draft.binding.bookId, draft.binding.snapshot, draft.policyId)
            val row = repository.raw(fresh.binding)
            require(row?.let(ReadingSql::hash) == displayed.expectedRowHash) { "Completion record changed" }
            val current = row?.let { repository.decode(it, fresh.binding) }
            val id = BookCompletionPolicy.archiveId(fresh.binding.bookKey)
            val scopes = completionScopes(id)
            val wallTime = clock()
            val mutationTime = coachTimestamp(scopes)
            val change = BookCompletionPolicy.complete(displayed.preview, fresh, displayed.current, current, true, wallTime, mutationTime)
            persistCompletion(change, scopes, deviceId, "complete", wallTime)
        }
    }

    /** Reopen is a separate confirmed state change, never a reset of goals, cards or progress. */
    fun reopenBook(bookId: Long, displayed: BookCompletionArchive, snapshot: ReadingContextSnapshot,
                   userAuthorized: Boolean, deviceId: String): String {
        require(userAuthorized && NativeIncrementalSyncPackage.validDevice(deviceId))
        return ReadingSql.transaction(db) {
            activeBook(bookId)
            val repository = NativeBookCompletionRepository(store)
            val binding = repository.binding(bookId, snapshot)
            val row = requireNotNull(repository.raw(binding))
            val current = repository.decode(row, binding)
            val scopes = completionScopes(current.id)
            val now = coachTimestamp(scopes)
            val change = BookCompletionPolicy.reopen(displayed, current, binding, true, now)
            persistCompletion(change, scopes, deviceId, "reopen", clock())
        }
    }

    private fun completionScopes(id: String) = listOf(Scope("tb_reading_artifacts", "id", id),
        Scope("tb_reading_sync_tombstones", "entity_id", id, restore = false))

    private fun completionValues(archive: BookCompletionArchive) = ContentValues().apply {
        val binding = archive.draft.binding
        val source = binding.anchor
        put("id", archive.id); put("book_id", binding.bookId); put("module_id", BookCompletionPolicy.MODULE_ID)
        put("artifact_kind", BookCompletionPolicy.KIND); put("schema_version", BookCompletionPolicy.SCHEMA_VERSION)
        put("payload_json", BookCompletionCodec.encode(archive)); put("epistemic_status", "userReflection"); put("status", "active")
        put("source_start_cfi", source.cfi); put("source_end_cfi", source.cfi); put("source_text_snapshot", source.text)
        put("chapter_href", source.chapterHref); put("chapter_title", source.chapterTitle)
        put("source_progress", source.progress); put("visible_from_progress", binding.snapshot.readingProgress)
        put("discovered_at_cfi", source.cfi)
        put("created_by", "user"); put("updated_at", archive.updatedAt)
        put("ingested_at", archive.completedAt); put("ingestion_mode", "live")
    }

    private fun persistCompletion(change: BookCompletionChange, scopes: List<Scope>, device: String, kind: String, now: Long): String {
        val value = requireNotNull(change.after)
        val before = snapshot(scopes)
        val values = completionValues(value)
        val previousRows = before.getJSONArray("scopes").getJSONObject(0).getJSONArray("rows")
        if (previousRows.length() > 0) values.put("visible_from_progress", maxOf(
            previousRows.getJSONObject(0).getDouble("visible_from_progress"), value.draft.binding.snapshot.readingProgress))
        if (change.before == null) db.insertOrThrow("tb_reading_artifacts", null, values.apply { put("created_at", now) })
        else check(db.update("tb_reading_artifacts", values, "id = ? AND book_id = ?",
            arrayOf(value.id, value.draft.binding.bookId.toString())) == 1)
        val metadata = JSONObject().put("version", 1).put("kind", kind).put("deviceId", device)
        before.put("completionAction", metadata)
        val after = snapshot(scopes).put("completionAction", metadata)
        return journal("artifact", value.id, value.draft.binding.bookId, before, after, "completion.$kind", now)
    }

    private fun undoBookCompletion(action: JSONObject, before: JSONObject, after: JSONObject): NativeReadingUndoResult {
        val metadata = after.optJSONObject("completionAction") ?: return NativeReadingUndoResult.UNSUPPORTED
        val kind = metadata.optString("kind")
        if (metadata.optInt("version") != 1 || kind !in setOf("complete", "reopen") ||
            action.getString("session_id") != "native.reading:completion.$kind" ||
            !NativeIncrementalSyncPackage.validDevice(metadata.optString("deviceId"))) return NativeReadingUndoResult.UNSUPPORTED
        val scopes = decodeScopes(after)
        if (scopes != completionScopes(action.getString("target_id")) || decodeScopes(before) != scopes)
            return NativeReadingUndoResult.UNSUPPORTED
        val actual = snapshot(scopes).put("completionAction", metadata)
        if (action.getString("status") != "applied" || ReadingSql.hash(actual) != action.getString("after_hash")) {
            db.update("tb_agent_actions", ContentValues().apply { put("status", "conflict") }, "id = ?", arrayOf(action.getString("id")))
            return NativeReadingUndoResult.CONFLICT
        }
        val repository = NativeBookCompletionRepository(store)
        val afterRow = after.getJSONArray("scopes").getJSONObject(0).getJSONArray("rows").getJSONObject(0)
        val untrusted = runCatching { BookCompletionCodec.decode(afterRow.getString("payload_json"), action.getLong("book_id")) }
            .getOrNull() ?: return NativeReadingUndoResult.UNSUPPORTED
        val checked = runCatching {
            val binding = repository.persistedBinding(action.getLong("book_id"))
            val current = repository.decode(requireNotNull(repository.raw(binding)), binding)
            val rows = before.getJSONArray("scopes").getJSONObject(0).getJSONArray("rows")
            val previous = if (rows.length() == 0) null else repository.decode(rows.getJSONObject(0), binding)
            val now = coachTimestamp(scopes)
            BookCompletionPolicy.undo(BookCompletionChange(previous, untrusted), current, binding, true, now) to now
        }.getOrNull() ?: return NativeReadingUndoResult.CONFLICT
        val restored = checked.first.after
        if (restored == null) {
            check(db.delete("tb_reading_artifacts", "id = ? AND book_id = ?", arrayOf(untrusted.id, action.getLong("book_id").toString())) == 1)
            db.insertWithOnConflict("tb_reading_sync_tombstones", null, ContentValues().apply {
                put("entity_type", "artifact"); put("entity_id", untrusted.id); put("book_id", action.getLong("book_id"))
                put("device_id", metadata.getString("deviceId")); put("deleted_at", checked.second)
            }, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE).also { check(it != -1L) }
        } else check(db.update("tb_reading_artifacts", completionValues(restored).apply {
            put("visible_from_progress", maxOf(afterRow.getDouble("visible_from_progress"), restored.draft.binding.snapshot.readingProgress))
        }, "id = ? AND book_id = ?", arrayOf(restored.id, action.getLong("book_id").toString())) == 1)
        db.update("tb_agent_actions", ContentValues().apply { put("status", "undone"); put("undone_at", clock()) },
            "id = ?", arrayOf(action.getString("id")))
        return NativeReadingUndoResult.UNDONE
    }

    fun history(bookId: Long): List<ReadingActionRecord> = ReadingSql.rows(db, "tb_agent_actions",
        "book_id = ? AND session_id LIKE 'native.reading:%' AND expires_at >= ?", arrayOf(bookId.toString(), clock().toString()))
        .map { ReadingActionRecord(it.getString("id"), it.getString("target_id"), it.getString("status"), it.getLong("created_at"), actionTitle(it.safeString("after_snapshot")), it.safeString("session_id").removePrefix("native.reading:")) }
        .sortedByDescending { it.createdAt }

    fun undo(actionId: String): NativeReadingUndoResult = ReadingSql.transaction(db) {
        val action = ReadingSql.rows(db, "tb_agent_actions", "id = ?", arrayOf(actionId)).singleOrNull()
            ?: return@transaction NativeReadingUndoResult.MISSING
        // Global preferences require their own explicit authorization and expectation under the restore gate.
        if (action.optString("action_type") == "profile" || action.optString("session_id").startsWith("native.reading:profile."))
            return@transaction NativeReadingUndoResult.UNSUPPORTED
        if (!action.getString("session_id").startsWith("native.reading:")) return@transaction NativeReadingUndoResult.UNSUPPORTED
        if (action.getString("status") == "undone") return@transaction NativeReadingUndoResult.ALREADY_UNDONE
        if (clock() >= action.getLong("expires_at")) return@transaction NativeReadingUndoResult.EXPIRED
        val before = JSONObject(action.getString("before_snapshot"))
        val after = JSONObject(action.getString("after_snapshot"))
        if (NativeChapterSelfTestActions.owns(action, before, after))
            return@transaction selfTests.undo(action, before, after)
        if (action.getString("session_id").startsWith("native.reading:completion."))
            return@transaction undoBookCompletion(action, before, after)
        val mystery = after.optJSONObject("mysteryAction")
        if (action.getString("session_id").startsWith("native.reading:mystery.") && mystery == null)
            return@transaction NativeReadingUndoResult.UNSUPPORTED
        if (mystery != null && (mystery.optInt("version") != 1 || mystery.optString("kind") !in setOf("resolve", "reopen") ||
                action.getString("session_id") != "native.reading:mystery.${mystery.optString("kind")}" ||
                decodeScopes(after) != mysteryScopes(action.getString("target_id"))))
            return@transaction NativeReadingUndoResult.UNSUPPORTED
        val coach = after.optJSONObject("coachAction")
        if (action.getString("session_id").startsWith("native.reading:coach.") && coach == null)
            return@transaction NativeReadingUndoResult.UNSUPPORTED
        if (coach != null && (coach.optInt("version") != 1 ||
                action.getString("session_id") != "native.reading:coach.${coach.optString("kind")}" ||
                runCatching { CoachActionTypes.requireKnown(coach.getString("kind")) }.isFailure))
            return@transaction NativeReadingUndoResult.UNSUPPORTED
        val scopes = decodeScopes(after)
        val current = snapshot(scopes).apply {
            if (coach != null) put("coachAction", coach)
            if (mystery != null) put("mysteryAction", mystery)
        }
        if (action.getString("status") != "applied" || ReadingSql.hash(current) != action.getString("after_hash")) {
            db.update("tb_agent_actions", ContentValues().apply { put("status", "conflict") }, "id = ?", arrayOf(actionId))
            return@transaction NativeReadingUndoResult.CONFLICT
        }
        require(decodeScopes(before) == scopes)
        val undoTime = if (coach != null || mystery != null) coachTimestamp(scopes) else clock()
        // A coach creation must leave an ordinary sync tombstone, otherwise an old remote row can resurrect it.
        if (coach != null) {
            val records = before.getJSONArray("scopes")
            scopes.forEachIndexed { index, scope ->
                val entity = when (scope.table) { "tb_reading_goals" -> "goal"; "tb_reading_difficulties" -> "difficulty"; else -> null }
                if (scope.restore && entity != null && records.getJSONObject(index).getJSONArray("rows").length() == 0) {
                    val device = coach.getString("deviceId")
                    require(NativeIncrementalSyncPackage.validDevice(device))
                    db.insertOrThrow("tb_reading_sync_tombstones", null, ContentValues().apply {
                        put("entity_type", entity); put("entity_id", scope.value); put("book_id", action.getLong("book_id"))
                        put("device_id", device); put("deleted_at", undoTime)
                    })
                }
            }
        }
        scopes.asReversed().filter { it.restore }.forEach { db.delete(it.table, "${it.key} = ?", arrayOf(it.value)) }
        val rows = before.getJSONArray("scopes")
        for (i in 0 until rows.length()) {
            val scope = scopes[i]
            if (!scope.restore) continue
            val records = rows.getJSONObject(i).getJSONArray("rows")
            for (j in 0 until records.length()) {
                val row = records.getJSONObject(j)
                // Restored portable rows must win over the abandoned/edited state already sent to sync.
                if (coach != null && scope.table in setOf("tb_reading_goals", "tb_reading_difficulties") ||
                    mystery != null && scope.table == "tb_reading_artifacts") row.put("updated_at", undoTime)
                db.insertOrThrow(scope.table, null, ReadingSql.values(row))
            }
        }
        db.update("tb_agent_actions", ContentValues().apply { put("status", "undone"); put("undone_at", clock()) }, "id = ?", arrayOf(actionId))
        NativeReadingUndoResult.UNDONE
    }

    private fun actionTitle(raw: String): String = runCatching {
        val scopes = JSONObject(raw).getJSONArray("scopes")
        for (i in 0 until scopes.length()) {
            val rows = scopes.getJSONObject(i).getJSONArray("rows")
            for (j in 0 until rows.length()) {
                val row = rows.getJSONObject(j)
                val title = row.safeString("title").ifBlank { row.safeString("question") }.ifBlank { row.safeString("suggested_title") }.ifBlank {
                    runCatching { JSONObject(row.safeString("payload_json")).safeString("title") }.getOrDefault("")
                }
                if (title.isNotBlank()) return@runCatching title
            }
        }
        ""
    }.getOrDefault("")

    private fun snapshot(scopes: List<Scope>, empty: Boolean = false) = JSONObject().put("nativeReadingVersion", 1).put("scopes", JSONArray().apply {
        scopes.forEach { scope -> put(JSONObject().put("table", scope.table).put("key", scope.key).put("value", scope.value)
            .apply { if (!scope.restore) put("restore", false) }.put("rows", ReadingSql.array(if (empty) emptyList() else ReadingSql.rows(db, scope.table, "${scope.key} = ?", arrayOf(scope.value))))) }
    })
    private fun decodeScopes(snapshot: JSONObject): List<Scope> {
        require(snapshot.getInt("nativeReadingVersion") == 1)
        val scopes = snapshot.getJSONArray("scopes")
        return (0 until scopes.length()).map { index ->
            val row = scopes.getJSONObject(index)
            val table = row.getString("table"); val key = row.getString("key")
            val restore = row.optBoolean("restore", true)
            require(allowed[table] == key || table == "tb_reading_goals" && key == "book_id" && !restore)
            Scope(table, key, row.getString("value"), restore).also {
                require(it.table !in setOf("tb_reading_tags", "tb_reading_card_sources", "tb_reading_memory_sources", "tb_reading_sync_tombstones") || !it.restore)
            }
        }
    }
    private fun journal(type: String, target: String, bookId: Long?, before: JSONObject,
                        after: JSONObject, session: String, now: Long): String {
        val id = UUID.randomUUID().toString()
        db.insertOrThrow("tb_agent_actions", null, ContentValues().apply {
            put("id", id); put("action_type", type); put("target_id", target); if (bookId == null) putNull("book_id") else put("book_id", bookId)
            put("before_snapshot", before.toString()); put("after_snapshot", after.toString()); put("after_hash", ReadingSql.hash(after))
            put("status", "applied"); put("session_id", "native.reading:$session"); put("created_at", now)
            put("expires_at", now + 30L * 24 * 60 * 60 * 1000)
        })
        if (type == "profile") {
            // Only the gated global writer prunes this domain, in the state/journal transaction.
            // Registers, revision ceilings and reset fences live independently of undo history.
            val localProfiles = """action_type = 'profile' AND book_id IS NULL AND session_id IN (
                'native.reading:profile.confirm', 'native.reading:profile.reject',
                'native.reading:profile.reset', 'native.reading:profile.observe')"""
            db.delete("tb_agent_actions", "$localProfiles AND expires_at < ?", arrayOf(now.toString()))
            db.execSQL("""DELETE FROM tb_agent_actions WHERE id IN (SELECT id FROM tb_agent_actions
                WHERE $localProfiles ORDER BY created_at DESC, rowid DESC LIMIT -1 OFFSET 200)""")
        } else {
            // Keep full undo windows for coach/mystery/self-test actions; book writes never prune global profiles.
            db.delete("tb_agent_actions", "session_id LIKE 'native.reading:%' AND expires_at < ? AND action_type != 'profile'",
                arrayOf(now.toString()))
            db.execSQL("""DELETE FROM tb_agent_actions WHERE id IN (SELECT id FROM tb_agent_actions
                WHERE session_id LIKE 'native.reading:%' AND session_id NOT LIKE 'native.reading:coach.%' AND session_id NOT LIKE 'native.reading:mystery.%' AND session_id NOT LIKE 'native.reading:self_test.%' AND action_type != 'profile'
                ORDER BY created_at DESC, rowid DESC LIMIT -1 OFFSET 200)""")
        }
        return id
    }
}
