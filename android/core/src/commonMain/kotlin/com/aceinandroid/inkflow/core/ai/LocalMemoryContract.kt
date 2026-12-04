package com.aceinandroid.inkflow.core.ai

import com.aceinandroid.inkflow.core.ReadingContextSnapshot

/** Target scope for hierarchical local Markdown memory (Global reader layer vs Per-book layer). */
enum class MemoryTargetScope(val id: String) {
    BOOK("book"),
    GLOBAL("global");

    companion object {
        fun fromId(raw: String?): MemoryTargetScope? = entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) }
    }
}

/**
 * Unified 5-section per-book Markdown memory hierarchy that consolidates outline/wiki,
 * character atlas, concepts, open mysteries/questions, and personal reading reflections.
 */
enum class BookMemorySection(val id: String) {
    OVERVIEW("overview"),
    CHARACTERS("characters"),
    CONCEPTS("concepts"),
    QUESTIONS("questions"),
    REFLECTIONS("reflections");

    companion object {
        fun fromId(raw: String?): BookMemorySection? = entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) }

        fun fromLegacyMaterialKind(kind: String): BookMemorySection = when (kind) {
            "wiki.chapter" -> OVERVIEW
            "wiki.character", "fiction.character", "fiction.relationship" -> CHARACTERS
            "wiki.concept", "wiki.timeline", "fiction.event", "fiction.scene" -> CONCEPTS
            "fiction.clue", "fiction.mystery" -> QUESTIONS
            "wiki.memory", "note.suggestion" -> REFLECTIONS
            else -> CONCEPTS
        }
    }
}

data class MemorySourceRef(
    val chapterHref: String = "",
    val chapterTitle: String = "",
    val chapterIndex: Int = -1,
    val endOffset: Int = -1,
    val exactQuote: String = "",
    val visibleFromProgress: Double = 0.0,
) {
    fun toBookMaterialSource(): BookMaterialSource = BookMaterialSource(
        chapterHref = chapterHref,
        chapterTitle = chapterTitle,
        cfi = "",
        text = exactQuote,
        progress = visibleFromProgress.coerceIn(0.0, 1.0),
        chapterIndex = chapterIndex,
        endOffset = endOffset,
    )
}

enum class MemoryOrigin {
    /** Stored directly in tb_reading_memory_documents or global_memory.md. */
    MARKDOWN_MEMORY,
    /** Read-only legacy projection from tb_book_wiki_entries / tb_reading_artifacts. */
    LEGACY_MATERIAL,
    /** Read-only projection from tb_notes / tb_reading_notes. */
    USER_NOTE,
}

data class BookMemoryDocument(
    val id: String,
    val bookId: Long,
    val section: BookMemorySection,
    val title: String,
    val markdown: String,
    val visibleFromProgress: Double = 0.0,
    val sources: List<MemorySourceRef> = emptyList(),
    val updatedAt: Long = 0L,
    val origin: MemoryOrigin = MemoryOrigin.MARKDOWN_MEMORY,
)

data class GlobalReaderMemory(
    val markdown: String,
    val updatedAt: Long = 0L,
    val confirmedPreferences: List<String> = emptyList(),
) {
    companion object {
        const val MAX_BYTES = 32 * 1024
        const val MAX_CHARS = 16_000
    }
}

/** Pure KMP spoiler-safe filter and compact index projector for lazy-loaded Agent memory. */
object BookMemoryProjector {
    const val DOC_ID_PREFIX = "inkflow.mem.v1."

    fun stableDocumentId(bookKey: String, section: BookMemorySection): String {
        val safeKey = bookKey.trim().lowercase().replace(Regex("[^a-z0-9._-]"), "_").take(64).ifBlank { "local" }
        return "$DOC_ID_PREFIX$safeKey.${section.id}"
    }

    fun isVisible(
        doc: BookMemoryDocument,
        snapshot: ReadingContextSnapshot,
        fullView: Boolean = false,
    ): Boolean {
        if (fullView) return true
        val boundary = snapshot.readingProgress.coerceIn(0.0, 1.0)
        if (!doc.visibleFromProgress.isFinite() || doc.visibleFromProgress > boundary + 1e-8) return false
        if (snapshot.chapterIndex >= 0 && doc.sources.isNotEmpty()) {
            val allWithinCursor = doc.sources.all { source ->
                when {
                    source.chapterIndex < 0 -> source.visibleFromProgress <= boundary + 1e-8
                    source.chapterIndex < snapshot.chapterIndex -> true
                    source.chapterIndex == snapshot.chapterIndex ->
                        snapshot.readOffset < 0 || source.endOffset < 0 || source.endOffset <= snapshot.readOffset
                    else -> false
                }
            }
            if (!allWithinCursor) return false
        }
        return true
    }

    fun visible(
        documents: List<BookMemoryDocument>,
        snapshot: ReadingContextSnapshot,
        fullView: Boolean = false,
    ): List<BookMemoryDocument> = documents
        .filter { isVisible(it, snapshot, fullView) }
        .sortedWith(compareBy<BookMemoryDocument> { it.section.ordinal }.thenByDescending { it.updatedAt }.thenBy { it.id })

    fun mergeAppend(existing: String, incoming: String): String {
        val left = existing.trim()
        val right = incoming.trim()
        if (left.isEmpty()) return right
        if (right.isEmpty()) return left
        if (left.contains(right)) return left
        return "$left\n\n$right"
    }
}

/**
 * Generates a compact <local_memory_index> block (<= 900 chars) injected into the Agent's system prompt.
 * Detailed bodies stay out of the initial prompt and are fetched on-demand via `read_memory`.
 */
object MemoryIndexProjector {
    private const val MAX_INDEX_CHARS = 900

    fun buildIndex(
        globalMemory: GlobalReaderMemory,
        visibleBookDocs: List<BookMemoryDocument>,
        preferChinese: Boolean,
    ): String {
        val hasGlobal = globalMemory.markdown.isNotBlank() || globalMemory.confirmedPreferences.isNotEmpty()
        if (!hasGlobal && visibleBookDocs.isEmpty()) return ""
        return buildString {
            appendLine("<local_memory_index>")
            if (hasGlobal) {
                val preview = globalMemory.markdown.lineSequence()
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .take(4)
                    .joinToString(" / ")
                    .take(220)
                if (preview.isNotBlank()) {
                    appendLine("global_memory: $preview")
                }
                if (globalMemory.confirmedPreferences.isNotEmpty()) {
                    appendLine("reader_preferences: ${globalMemory.confirmedPreferences.joinToString("; ").take(180)}")
                }
            }
            if (visibleBookDocs.isNotEmpty()) {
                val grouped = visibleBookDocs.groupBy { it.section }
                for (section in BookMemorySection.entries) {
                    val items = grouped[section].orEmpty()
                    if (items.isEmpty()) continue
                    val titles = items.map { it.title.trim().take(36) }.filter { it.isNotBlank() }.distinct().take(4)
                    appendLine("book.${section.id} (${items.size}): ${titles.joinToString(", ")}")
                }
            }
            appendLine(
                if (preferChinese) "提示：以上仅为本地记忆目录索引，需要详细内容时请调用 read_memory 工具按需读取。"
                else "Note: This is a compact index only. Call read_memory when you need full details.",
            )
            append("</local_memory_index>")
        }.take(MAX_INDEX_CHARS)
    }
}
