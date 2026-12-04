package com.aceinandroid.inkflow.ai

import android.content.Context
import com.aceinandroid.inkflow.BookStore
import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import com.aceinandroid.inkflow.core.ai.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Unified hierarchical local Markdown memory repository:
 * - Per-book memory: stored in SQLite v22 `tb_reading_memory_documents` (synced via existing
 *   ReadingAgentDelta & ZIP backup, mutated via NativeReadingActions with 30-day undo),
 *   plus read-only compatibility aggregation of legacy Wiki, Story Atlas, and user notes.
 * - Global reader memory: stored in `filesDir/reading_memory/global_memory.md` (atomic write,
 *   bounded to 32 KiB UTF-8, merged read-only with confirmed structured reader preferences).
 */
class NativeLocalMemoryStore(
    private val context: Context,
    private val store: BookStore? = null,
) {
    private val globalMemoryFile: File
        get() = File(File(context.applicationContext.filesDir, "reading_memory"), "global_memory.md")

    fun loadGlobalMemory(): GlobalReaderMemory {
        val file = globalMemoryFile
        val markdown = if (file.isFile) {
            runCatching {
                val bytes = file.readBytes()
                if (bytes.size <= GlobalReaderMemory.MAX_BYTES) bytes.toString(Charsets.UTF_8) else ""
            }.getOrDefault("")
        } else ""
        val updatedAt = if (file.isFile) file.lastModified() else 0L
        val confirmedPrefs = runCatching {
            val aiStore = NativeAiStore(context)
            if (aiStore.readingPreferencesEnabled() && store != null) {
                NativeReadingActions(store).readerPreferences.contextProjection().instructions
            } else emptyList()
        }.getOrDefault(emptyList())
        return GlobalReaderMemory(markdown = markdown, updatedAt = updatedAt, confirmedPreferences = confirmedPrefs)
    }

    /** Atomically persist global_memory.md (pure UTF-8 Markdown, never credentials). */
    fun saveGlobalMemory(markdown: String, append: Boolean = false): GlobalReaderMemory {
        val current = if (append) loadGlobalMemory().markdown else ""
        val next = if (append) BookMemoryProjector.mergeAppend(current, markdown) else markdown.trim()
        require(next.length <= GlobalReaderMemory.MAX_CHARS) { "Global memory exceeds ${GlobalReaderMemory.MAX_CHARS} characters" }
        val bytes = next.toByteArray(Charsets.UTF_8)
        require(bytes.size <= GlobalReaderMemory.MAX_BYTES) { "Global memory exceeds 32 KiB" }
        val target = globalMemoryFile
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, "${target.name}.tmp.${System.nanoTime()}")
        try {
            temp.writeBytes(bytes)
            if (target.exists() && !temp.renameTo(target)) {
                target.writeBytes(bytes)
                temp.delete()
            } else if (!target.exists()) {
                check(temp.renameTo(target)) { "Failed to persist global memory" }
            }
        } catch (failure: Exception) {
            temp.delete()
            throw failure
        }
        return loadGlobalMemory()
    }

    /** Load all spoiler-safe book memory documents (native Markdown memory + legacy Wiki/Atlas + user notes). */
    fun loadBookMemory(
        bookId: Long,
        snapshot: ReadingContextSnapshot,
        viewAuthorization: BookViewAuthorization? = null,
        includeLegacyAndNotes: Boolean = true,
    ): List<BookMemoryDocument> {
        val bookStore = store ?: return emptyList()
        require(viewAuthorization == null || (viewAuthorization.bookId == bookId && viewAuthorization.userConfirmed))
        val fullView = viewAuthorization != null
        val freshBook = bookStore.all().firstOrNull { it.id == bookId }
        val safeBoundary = if (fullView) 1.0 else minOf(freshBook?.progress ?: snapshot.readingProgress, snapshot.readingProgress).coerceIn(0.0, 1.0)
        val effectiveSnapshot = if (fullView) snapshot.copy(progressPercent = 100, readingProgress = 1.0, chapterIndex = -1, readOffset = -1)
        else snapshot.copy(readingProgress = safeBoundary, progressPercent = (safeBoundary * 100).toInt().coerceIn(0, 100))

        val nativeDocs = loadNativeMarkdownDocuments(bookStore, bookId)
        val legacyDocs = if (includeLegacyAndNotes) loadLegacyMaterials(bookStore, bookId, safeBoundary, effectiveSnapshot, viewAuthorization) else emptyList()
        val noteDocs = if (includeLegacyAndNotes) loadUserNotes(bookStore, bookId) else emptyList()

        return BookMemoryProjector.visible(nativeDocs + legacyDocs + noteDocs, effectiveSnapshot, fullView)
    }

    fun loadNativeSectionDocument(bookId: Long, section: BookMemorySection): BookMemoryDocument? {
        val bookStore = store ?: return null
        val docId = sectionDocumentId(bookStore, bookId, section)
        return loadNativeMarkdownDocuments(bookStore, bookId).firstOrNull { it.id == docId }
            ?: loadNativeMarkdownDocuments(bookStore, bookId).firstOrNull { it.section == section }
    }

    /** Save or append a per-book Markdown memory section via NativeReadingActions (returns undoable actionId). */
    fun saveBookSection(
        bookId: Long,
        section: BookMemorySection,
        title: String,
        markdown: String,
        snapshot: ReadingContextSnapshot,
        append: Boolean = true,
        sources: List<MemorySourceRef> = emptyList(),
        userAuthorized: Boolean = true,
    ): String {
        val bookStore = requireNotNull(store) { "BookStore is required for book memory persistence" }
        val docId = sectionDocumentId(bookStore, bookId, section)
        val existing = loadNativeMarkdownDocuments(bookStore, bookId).firstOrNull { it.id == docId }
        val mergedMarkdown = if (append && existing != null) {
            BookMemoryProjector.mergeAppend(existing.markdown, markdown)
        } else markdown.trim()
        require(mergedMarkdown.isNotBlank()) { "Memory content cannot be blank" }

        val mergedSources = ((existing?.sources.orEmpty()) + sources)
            .distinctBy { "${it.chapterIndex}:${it.endOffset}:${it.exactQuote.take(80)}" }
            .takeLast(32)
        val maxVisible = maxOf(
            existing?.visibleFromProgress ?: 0.0,
            snapshot.readingProgress.coerceIn(0.0, 1.0),
            mergedSources.maxOfOrNull { it.visibleFromProgress.coerceIn(0.0, 1.0) } ?: 0.0,
        )
        val metaJson = encodeSourceRefsMeta(section, maxVisible, mergedSources)
        val resolvedTitle = title.trim().ifBlank { existing?.title?.ifBlank { defaultSectionTitle(section) } ?: defaultSectionTitle(section) }
        return NativeReadingActions(bookStore).saveMemoryDocument(
            bookId = bookId,
            docId = docId,
            title = resolvedTitle,
            markdown = mergedMarkdown,
            sourceRefsJson = metaJson,
            userAuthorized = userAuthorized,
        )
    }

    /** Apply a confirmed MemoryUpdate proposal card and return optional undoable actionId (null for global file). */
    fun applyProposal(
        bookId: Long,
        proposal: AgentActionProposal.MemoryUpdate,
        snapshot: ReadingContextSnapshot,
        editedMarkdown: String? = null,
    ): String? {
        val finalMarkdown = (editedMarkdown ?: proposal.markdown).trim()
        require(finalMarkdown.isNotBlank()) { "Memory content cannot be blank" }
        return when (proposal.scope) {
            MemoryTargetScope.GLOBAL -> {
                saveGlobalMemory(finalMarkdown, append = proposal.append)
                null
            }
            MemoryTargetScope.BOOK -> {
                val section = proposal.section ?: BookMemorySection.REFLECTIONS
                saveBookSection(
                    bookId = bookId,
                    section = section,
                    title = proposal.title,
                    markdown = finalMarkdown,
                    snapshot = snapshot,
                    append = proposal.append,
                    sources = proposal.sources,
                    userAuthorized = true,
                )
            }
        }
    }

    fun buildMemoryIndex(
        bookId: Long?,
        snapshot: ReadingContextSnapshot,
        viewAuthorization: BookViewAuthorization? = null,
        preferChinese: Boolean = true,
    ): String {
        val global = loadGlobalMemory()
        val bookDocs = if (bookId != null && store != null) {
            loadBookMemory(bookId, snapshot, viewAuthorization, includeLegacyAndNotes = true)
        } else emptyList()
        return MemoryIndexProjector.buildIndex(global, bookDocs, preferChinese)
    }

    private fun sectionDocumentId(bookStore: BookStore, bookId: Long, section: BookMemorySection): String {
        val md5 = runCatching {
            ReadingSql.rows(bookStore.readableDatabase, "tb_books", "id = ?", arrayOf(bookId.toString()))
                .singleOrNull()?.safeString("md5")
        }.getOrNull()
        val key = md5?.takeIf { it.isNotBlank() } ?: "book_$bookId"
        return BookMemoryProjector.stableDocumentId(key, section)
    }

    private fun loadNativeMarkdownDocuments(bookStore: BookStore, bookId: Long): List<BookMemoryDocument> {
        val rows = runCatching {
            ReadingSql.rows(bookStore.readableDatabase, "tb_reading_memory_documents", "book_id = ?", arrayOf(bookId.toString()))
        }.getOrDefault(emptyList())
        return rows.mapNotNull { row ->
            val id = row.safeString("id")
            if (id.isBlank()) return@mapNotNull null
            val title = row.safeString("title").ifBlank { "Memory" }
            val markdown = row.safeString("markdown")
            val updatedAt = row.optLong("updated_at", 0L)
            val parsedMeta = decodeSourceRefsMeta(id, row.safeString("source_refs_json"))
            BookMemoryDocument(
                id = id,
                bookId = bookId,
                section = parsedMeta.section,
                title = title,
                markdown = markdown,
                visibleFromProgress = parsedMeta.visibleFromProgress,
                sources = parsedMeta.sources,
                updatedAt = updatedAt,
                origin = MemoryOrigin.MARKDOWN_MEMORY,
            )
        }
    }

    private fun loadLegacyMaterials(
        bookStore: BookStore,
        bookId: Long,
        boundary: Double,
        snapshot: ReadingContextSnapshot,
        viewAuthorization: BookViewAuthorization?,
    ): List<BookMemoryDocument> = runCatching {
        BookWikiRepository(bookStore).materials(bookId, boundary, snapshot, viewAuthorization).map { material ->
            val section = BookMemorySection.fromLegacyMaterialKind(material.kind)
            val body = buildString {
                if (material.summary.isNotBlank()) appendLine(material.summary.trim())
                if (material.body.isNotBlank() && material.body.trim() != material.summary.trim()) {
                    if (isNotEmpty()) appendLine()
                    append(material.body.trim())
                }
            }.trim()
            BookMemoryDocument(
                id = "legacy:${material.id}",
                bookId = bookId,
                section = section,
                title = material.title,
                markdown = body,
                visibleFromProgress = material.visibleFromProgress.coerceIn(0.0, 1.0),
                sources = material.sources.map { src ->
                    MemorySourceRef(
                        chapterHref = src.chapterHref,
                        chapterTitle = src.chapterTitle,
                        chapterIndex = src.chapterIndex,
                        endOffset = src.endOffset,
                        exactQuote = src.text,
                        visibleFromProgress = src.progress.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)
                            ?: material.visibleFromProgress.coerceIn(0.0, 1.0),
                    )
                },
                updatedAt = 0L,
                origin = MemoryOrigin.LEGACY_MATERIAL,
            )
        }
    }.getOrDefault(emptyList())

    private fun loadUserNotes(bookStore: BookStore, bookId: Long): List<BookMemoryDocument> = runCatching {
        NativeNoteOrganizationRepository(bookStore).notes(bookId).map { note ->
            val body = buildString {
                if (note.body.isNotBlank()) append(note.body.trim())
                if (note.tags.isNotEmpty()) {
                    if (isNotEmpty()) append("\n\n")
                    append(note.tags.joinToString(" ") { "#$it" })
                }
            }.trim()
            BookMemoryDocument(
                id = "note:${note.id}",
                bookId = bookId,
                section = BookMemorySection.REFLECTIONS,
                title = note.title.ifBlank { "Reading Note" },
                markdown = body,
                visibleFromProgress = 0.0,
                sources = emptyList(),
                updatedAt = 0L,
                origin = MemoryOrigin.USER_NOTE,
            )
        }
    }.getOrDefault(emptyList())

    private data class DecodedMeta(
        val section: BookMemorySection,
        val visibleFromProgress: Double,
        val sources: List<MemorySourceRef>,
    )

    private fun encodeSourceRefsMeta(
        section: BookMemorySection,
        visibleFromProgress: Double,
        sources: List<MemorySourceRef>,
    ): String = JSONObject().apply {
        put("version", 1)
        put("section", section.id)
        put("visibleFromProgress", visibleFromProgress.coerceIn(0.0, 1.0))
        put("sources", JSONArray().apply {
            sources.forEach { ref ->
                put(JSONObject().apply {
                    put("chapterHref", ref.chapterHref)
                    put("chapterTitle", ref.chapterTitle)
                    put("chapterIndex", ref.chapterIndex)
                    put("endOffset", ref.endOffset)
                    put("exactQuote", ref.exactQuote.take(500))
                    put("visibleFromProgress", ref.visibleFromProgress.coerceIn(0.0, 1.0))
                })
            }
        })
    }.toString()

    private fun decodeSourceRefsMeta(docId: String, raw: String): DecodedMeta {
        val fallbackSection = BookMemorySection.entries.firstOrNull { docId.endsWith(".${it.id}") }
            ?: BookMemorySection.REFLECTIONS
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed == "[]") return DecodedMeta(fallbackSection, 0.0, emptyList())
        return runCatching {
            if (trimmed.startsWith("{")) {
                val obj = JSONObject(trimmed)
                val section = BookMemorySection.fromId(obj.optString("section")) ?: fallbackSection
                val visible = obj.optDouble("visibleFromProgress", 0.0).takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 0.0
                val array = obj.optJSONArray("sources") ?: JSONArray()
                val sources = parseSourceArray(array, visible)
                DecodedMeta(section, visible, sources)
            } else {
                val array = JSONArray(trimmed)
                val sources = parseSourceArray(array, 0.0)
                val maxVisible = sources.maxOfOrNull { it.visibleFromProgress } ?: 0.0
                DecodedMeta(fallbackSection, maxVisible, sources)
            }
        }.getOrDefault(DecodedMeta(fallbackSection, 0.0, emptyList()))
    }

    private fun parseSourceArray(array: JSONArray, defaultProgress: Double): List<MemorySourceRef> =
        (0 until minOf(array.length(), 64)).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            val progress = item.optDouble("visibleFromProgress", item.optDouble("progress", defaultProgress))
                .takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: defaultProgress
            MemorySourceRef(
                chapterHref = item.optString("chapterHref", item.optString("href")),
                chapterTitle = item.optString("chapterTitle", item.optString("title")),
                chapterIndex = item.optInt("chapterIndex", -1),
                endOffset = item.optInt("endOffset", -1),
                exactQuote = item.optString("exactQuote", item.optString("text")),
                visibleFromProgress = progress,
            )
        }

    private fun defaultSectionTitle(section: BookMemorySection): String = when (section) {
        BookMemorySection.OVERVIEW -> "Overview & Outline"
        BookMemorySection.CHARACTERS -> "Characters & Relationships"
        BookMemorySection.CONCEPTS -> "Concepts & Context"
        BookMemorySection.QUESTIONS -> "Open Questions & Clues"
        BookMemorySection.REFLECTIONS -> "Reflections & Notes"
    }
}
