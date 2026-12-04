package com.aceinandroid.inkflow.ai

import android.content.Context
import com.aceinandroid.inkflow.BookDocument
import com.aceinandroid.inkflow.BookParser
import com.aceinandroid.inkflow.BookSearcher
import com.aceinandroid.inkflow.BookStore
import com.aceinandroid.inkflow.StoredBook
import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import com.aceinandroid.inkflow.core.ai.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Sandboxed Android executor for the 9 canonical reading tools.
 *
 * Security & spoiler invariants:
 * 1. Every read tool strictly enforces the captured `snapshot` reading boundary unless an explicit
 *    per-book viewing authorization (`viewAuthorization`) was granted by the user.
 * 2. Every write-capable tool (`propose_memory_update`, `propose_note_save`, `generate_chapter_quiz`,
 *    `propose_batch_organization`) only returns an interactive proposal card and NEVER mutates SQLite
 *    or files silently.
 */
class NativeReadingToolExecutor(
    private val context: Context,
    private val store: BookStore?,
    private val bookId: Long?,
    private val snapshot: ReadingContextSnapshot,
    private val viewAuthorization: BookViewAuthorization? = null,
    private val preferChinese: Boolean = true,
) : AgentToolExecutor {

    private val memoryStore by lazy { NativeLocalMemoryStore(context, store) }
    private var cachedBook: StoredBook? = null
    private var cachedDocument: BookDocument? = null

    private val fullView: Boolean
        get() = viewAuthorization != null && bookId != null && viewAuthorization.bookId == bookId && viewAuthorization.userConfirmed

    override suspend fun execute(call: AgentToolCall): AgentToolResult = withContext(Dispatchers.IO) {
        val args = runCatching { JSONObject(call.argumentsJson.ifBlank { "{}" }) }.getOrDefault(JSONObject())
        when (call.toolName) {
            ReadingAgentToolCatalog.TOOL_GET_CONTEXT -> executeGetContext(call)
            ReadingAgentToolCatalog.TOOL_READ_CHAPTER -> executeReadChapter(call, args)
            ReadingAgentToolCatalog.TOOL_SEARCH_BOOK -> executeSearchBook(call, args)
            ReadingAgentToolCatalog.TOOL_READ_MEMORY -> executeReadMemory(call, args)
            ReadingAgentToolCatalog.TOOL_SEARCH_NOTES -> executeSearchNotes(call, args)
            ReadingAgentToolCatalog.TOOL_PROPOSE_MEMORY -> executeProposeMemory(call, args)
            ReadingAgentToolCatalog.TOOL_PROPOSE_NOTE -> executeProposeNote(call, args)
            ReadingAgentToolCatalog.TOOL_GENERATE_QUIZ -> executeGenerateQuiz(call, args)
            ReadingAgentToolCatalog.TOOL_PROPOSE_ORGANIZE -> executeProposeOrganize(call, args)
            else -> AgentToolResult(
                callId = call.callId,
                toolName = call.toolName,
                content = "Unknown tool: ${call.toolName}",
                isError = true,
                displaySummary = if (preferChinese) "未知工具" else "Unknown tool",
            )
        }
    }

    private fun loadBookAndDocument(): Pair<StoredBook, BookDocument>? {
        val id = bookId ?: return null
        val bookStore = store ?: return null
        val book = cachedBook ?: bookStore.all().firstOrNull { it.id == id }?.also { cachedBook = it } ?: return null
        if (book.title != snapshot.bookTitle) return null
        val doc = cachedDocument ?: runCatching { BookParser.inspect(book.file, book.title) }.getOrNull()?.also { cachedDocument = it } ?: return null
        return book to doc
    }

    private fun safeChapterLimit(book: StoredBook, doc: BookDocument): Int {
        if (fullView) return doc.chapters.lastIndex
        val fromSnapshot = snapshot.chapterIndex.takeIf { it in doc.chapters.indices }
        val fromStore = book.position.takeIf { it in doc.chapters.indices }
        return when {
            fromSnapshot != null && fromStore != null -> minOf(fromSnapshot, fromStore)
            fromSnapshot != null -> fromSnapshot
            fromStore != null -> fromStore
            else -> (snapshot.readingProgress.coerceIn(0.0, 1.0) * doc.chapters.size).toInt().coerceIn(0, doc.chapters.lastIndex.coerceAtLeast(0))
        }
    }

    private fun executeGetContext(call: AgentToolCall): AgentToolResult {
        val pair = loadBookAndDocument()
        val totalChapters = pair?.second?.chapters?.size ?: 0
        val payload = JSONObject().apply {
            put("bookTitle", snapshot.bookTitle)
            put("bookAuthor", snapshot.bookAuthor)
            put("chapterTitle", snapshot.chapterTitle)
            put("chapterIndex", snapshot.chapterIndex)
            put("totalChapters", totalChapters)
            put("progressPercent", snapshot.progressPercent)
            put("readOffset", snapshot.readOffset)
            put("fullViewAuthorized", fullView)
            snapshot.selectedText?.takeIf { it.isNotBlank() }?.let { put("selectedText", it.take(1200)) }
            if (snapshot.precedingContext.isNotBlank()) put("precedingContext", snapshot.precedingContext.takeLast(1400))
        }
        return AgentToolResult(
            callId = call.callId,
            toolName = call.toolName,
            content = payload.toString(),
            displaySummary = if (preferChinese) "已读取第 ${snapshot.chapterIndex + 1} 章现场（${snapshot.progressPercent}%）"
            else "Loaded Ch.${snapshot.chapterIndex + 1} context (${snapshot.progressPercent}%)",
        )
    }

    private fun executeReadChapter(call: AgentToolCall, args: JSONObject): AgentToolResult {
        val (book, doc) = loadBookAndDocument() ?: return AgentToolResult(
            call.callId, call.toolName, "Current book file is unavailable.", isError = true,
            displaySummary = if (preferChinese) "书籍文件不可用" else "Book unavailable",
        )
        val maxChapter = safeChapterLimit(book, doc)
        val requestedChapter = if (args.has("chapterIndex") && !args.isNull("chapterIndex")) args.optInt("chapterIndex", snapshot.chapterIndex) else snapshot.chapterIndex
        if (requestedChapter !in doc.chapters.indices) {
            return AgentToolResult(call.callId, call.toolName, "Chapter index $requestedChapter is out of range (0..${doc.chapters.lastIndex}).", isError = true)
        }
        if (!fullView && requestedChapter > maxChapter) {
            return AgentToolResult(
                call.callId,
                call.toolName,
                "Blocked by spoiler boundary: chapter $requestedChapter is beyond the reader's current chapter ($maxChapter).",
                isError = true,
                displaySummary = if (preferChinese) "已拦截未读章节读取" else "Blocked unread chapter",
            )
        }
        val chapter = doc.chapters[requestedChapter]
        val fullText = BookParser.readChapter(book.file, chapter)
        val allowedEnd = if (!fullView && requestedChapter == maxChapter && snapshot.readOffset >= 0) {
            snapshot.readOffset.coerceIn(0, fullText.length)
        } else fullText.length
        val startOffset = args.optInt("startOffset", 0).coerceIn(0, allowedEnd)
        val maxChars = args.optInt("maxChars", 3000).coerceIn(200, 4000)
        val endOffset = (startOffset + maxChars).coerceAtMost(allowedEnd)
        val slice = fullText.substring(startOffset, endOffset)
        val sourceId = "ch${requestedChapter}_$endOffset"
        val progress = ((requestedChapter + if (fullText.isEmpty()) 1.0 else endOffset.toDouble() / fullText.length) / doc.chapters.size.coerceAtLeast(1)).coerceIn(0.0, 1.0)
        val citation = AiCitation(
            id = sourceId,
            bookId = book.id,
            source = BookMaterialSource(
                chapterHref = chapter.path,
                chapterTitle = chapter.title,
                cfi = "",
                text = slice.take(220).trim(),
                progress = progress,
                chapterIndex = requestedChapter,
                endOffset = endOffset,
            ),
        )
        val resultText = buildString {
            appendLine("Chapter ${requestedChapter + 1}: ${chapter.title} (chars $startOffset..$endOffset / safeLimit=$allowedEnd)")
            appendLine("Citation ID: [[source:$sourceId]]")
            appendLine()
            append(slice)
        }
        return AgentToolResult(
            callId = call.callId,
            toolName = call.toolName,
            content = resultText,
            displaySummary = if (preferChinese) "读取「${chapter.title}」（${slice.length} 字）" else "Read \"${chapter.title}\" (${slice.length} chars)",
            citations = listOf(citation),
        )
    }

    private fun executeSearchBook(call: AgentToolCall, args: JSONObject): AgentToolResult {
        val query = args.optString("query").trim()
        if (query.isBlank()) {
            return AgentToolResult(call.callId, call.toolName, "Query must not be empty.", isError = true)
        }
        val (book, doc) = loadBookAndDocument() ?: return AgentToolResult(
            call.callId, call.toolName, "Current book is unavailable for search.", isError = true,
        )
        val limit = args.optInt("limit", 5).coerceIn(1, 8)
        val maxChapter = safeChapterLimit(book, doc)
        val rawHits = BookSearcher.search(book.file, doc, query, limit = 40)
        val safeHits = rawHits.filter { hit ->
            if (fullView) true
            else when {
                hit.chapterIndex < maxChapter -> true
                hit.chapterIndex == maxChapter -> snapshot.readOffset < 0 || hit.offset + query.length <= snapshot.readOffset
                else -> false
            }
        }.take(limit)

        if (safeHits.isEmpty()) {
            return AgentToolResult(
                callId = call.callId,
                toolName = call.toolName,
                content = "No matches found for \"$query\" within the already-read chapters.",
                displaySummary = if (preferChinese) "搜索「$query」无已读命中" else "0 read matches for \"$query\"",
            )
        }

        val citations = mutableListOf<AiCitation>()
        val formatted = buildString {
            appendLine("Search matches for \"$query\" (within read boundary):")
            safeHits.forEachIndexed { idx, hit ->
                val chapter = doc.chapters.getOrNull(hit.chapterIndex)
                val chapterTitle = hit.chapterTitle.ifBlank { chapter?.title ?: "Chapter ${hit.chapterIndex + 1}" }
                val endOffset = (hit.offset + query.length).coerceAtLeast(hit.offset)
                val sourceId = "search_${hit.chapterIndex}_${endOffset}_$idx"
                val progress = ((hit.chapterIndex + 0.5) / doc.chapters.size.coerceAtLeast(1)).coerceIn(0.0, 1.0)
                val citation = AiCitation(
                    id = sourceId,
                    bookId = book.id,
                    source = BookMaterialSource(
                        chapterHref = chapter?.path.orEmpty(),
                        chapterTitle = chapterTitle,
                        cfi = hit.cfi,
                        text = hit.excerpt.take(240),
                        progress = if (fullView) progress else minOf(progress, snapshot.readingProgress),
                        chapterIndex = hit.chapterIndex,
                        endOffset = endOffset,
                    ),
                )
                citations += citation
                appendLine("${idx + 1}. [$chapterTitle] (chapterIndex=${hit.chapterIndex}, offset=${hit.offset}) [[source:$sourceId]]")
                appendLine("   \"${hit.excerpt}\"")
            }
        }
        return AgentToolResult(
            callId = call.callId,
            toolName = call.toolName,
            content = formatted,
            displaySummary = if (preferChinese) "检索「$query」命中 ${safeHits.size} 处" else "Found ${safeHits.size} matches for \"$query\"",
            citations = citations,
        )
    }

    private fun executeReadMemory(call: AgentToolCall, args: JSONObject): AgentToolResult {
        val scope = MemoryTargetScope.fromId(args.optString("scope")) ?: MemoryTargetScope.BOOK
        val query = args.optString("query").trim()
        if (scope == MemoryTargetScope.GLOBAL) {
            val global = memoryStore.loadGlobalMemory()
            val body = buildString {
                if (global.confirmedPreferences.isNotEmpty()) {
                    appendLine("Confirmed reader preferences:")
                    global.confirmedPreferences.forEach { appendLine("- $it") }
                    appendLine()
                }
                if (global.markdown.isNotBlank()) append(global.markdown) else append("(Global reader memory is currently empty.)")
            }
            return AgentToolResult(
                callId = call.callId,
                toolName = call.toolName,
                content = body.take(5000),
                displaySummary = if (preferChinese) "已读取全局读者记忆" else "Loaded global reader memory",
            )
        }
        val id = bookId ?: return AgentToolResult(call.callId, call.toolName, "No active book for book memory.", isError = true)
        val sectionFilter = BookMemorySection.fromId(args.optString("section"))
        val docs = memoryStore.loadBookMemory(id, snapshot, viewAuthorization, includeLegacyAndNotes = true)
            .filter { sectionFilter == null || it.section == sectionFilter }
            .filter { query.isBlank() || "${it.title}\n${it.markdown}".contains(query, ignoreCase = true) }

        if (docs.isEmpty()) {
            return AgentToolResult(
                callId = call.callId,
                toolName = call.toolName,
                content = "No matching local memory found for this book within the safe reading boundary.",
                displaySummary = if (preferChinese) "本地暂无相关本书记忆" else "No matching book memory",
            )
        }

        val citations = mutableListOf<AiCitation>()
        val content = buildString {
            docs.take(12).forEachIndexed { idx, doc ->
                appendLine("### [${doc.section.id}] ${doc.title}")
                appendLine(doc.markdown.take(1200))
                val primarySource = doc.sources.firstOrNull { it.exactQuote.isNotBlank() }
                if (primarySource != null) {
                    val sourceId = "mem_${doc.section.id}_$idx"
                    citations += AiCitation(sourceId, id, primarySource.toBookMaterialSource())
                    appendLine("Source: ${primarySource.chapterTitle} [[source:$sourceId]]")
                }
                appendLine()
            }
        }
        val sectionLabel = sectionFilter?.id ?: "all"
        return AgentToolResult(
            callId = call.callId,
            toolName = call.toolName,
            content = content.take(5500),
            displaySummary = if (preferChinese) "读取本书记忆（$sectionLabel · ${docs.size} 条）" else "Loaded book memory ($sectionLabel · ${docs.size})",
            citations = citations,
        )
    }

    private fun executeSearchNotes(call: AgentToolCall, args: JSONObject): AgentToolResult {
        val id = bookId ?: return AgentToolResult(call.callId, call.toolName, "No active book.", isError = true)
        val bookStore = store ?: return AgentToolResult(call.callId, call.toolName, "Notes store unavailable.", isError = true)
        val query = args.optString("query").trim()
        val limit = args.optInt("limit", 6).coerceIn(1, 10)
        val notes = NativeNoteOrganizationRepository(bookStore).notes(id)
            .filter { query.isBlank() || "${it.title}\n${it.body}\n${it.tags.joinToString(" ")}".contains(query, ignoreCase = true) }
            .take(limit)

        if (notes.isEmpty()) {
            return AgentToolResult(
                callId = call.callId,
                toolName = call.toolName,
                content = "No notes found for this book.",
                displaySummary = if (preferChinese) "未找到相关笔记" else "No matching notes",
            )
        }
        val formatted = buildString {
            appendLine("Reader notes (${notes.size}):")
            notes.forEachIndexed { idx, note ->
                appendLine("${idx + 1}. ${note.title.ifBlank { "(Untitled)" }}")
                if (note.body.isNotBlank()) appendLine("   ${note.body.take(500)}")
                if (note.tags.isNotEmpty()) appendLine("   Tags: ${note.tags.joinToString(", ")}")
            }
        }
        return AgentToolResult(
            callId = call.callId,
            toolName = call.toolName,
            content = formatted,
            displaySummary = if (preferChinese) "检索到 ${notes.size} 条本书笔记" else "Found ${notes.size} book notes",
        )
    }

    private fun executeProposeMemory(call: AgentToolCall, args: JSONObject): AgentToolResult {
        val scope = MemoryTargetScope.fromId(args.optString("scope")) ?: MemoryTargetScope.BOOK
        val section = if (scope == MemoryTargetScope.BOOK) {
            BookMemorySection.fromId(args.optString("section")) ?: BookMemorySection.REFLECTIONS
        } else null
        val title = args.optString("title").trim().take(200).ifBlank {
            if (scope == MemoryTargetScope.GLOBAL) "Reader Memory" else (section?.id ?: "Memory")
        }
        val summary = args.optString("summary").trim().take(300)
        val markdown = args.optString("markdown").trim().take(12_000)
        if (markdown.isBlank()) {
            return AgentToolResult(call.callId, call.toolName, "Proposal markdown cannot be blank.", isError = true)
        }
        val append = args.optBoolean("append", true)
        val quote = args.optString("quote").trim().take(400)
        val sources = if (scope == MemoryTargetScope.BOOK) {
            listOf(
                MemorySourceRef(
                    chapterHref = loadBookAndDocument()?.second?.chapters?.getOrNull(snapshot.chapterIndex)?.path.orEmpty(),
                    chapterTitle = snapshot.chapterTitle,
                    chapterIndex = snapshot.chapterIndex,
                    endOffset = snapshot.readOffset,
                    exactQuote = quote.ifBlank { snapshot.selectedText?.trim()?.take(300).orEmpty() },
                    visibleFromProgress = snapshot.readingProgress.coerceIn(0.0, 1.0),
                ),
            )
        } else emptyList()

        val proposal = AgentActionProposal.MemoryUpdate(
            id = "mem_${UUID.randomUUID().toString().take(8)}",
            scope = scope,
            section = section,
            title = title,
            summary = summary,
            markdown = markdown,
            append = append,
            sources = sources,
        )
        return AgentToolResult(
            callId = call.callId,
            toolName = call.toolName,
            content = "Memory update proposal '$title' is ready and displayed to the reader for one-tap confirmation.",
            displaySummary = if (preferChinese) "已生成记忆提议「$title」" else "Drafted memory proposal \"$title\"",
            proposal = proposal,
        )
    }

    private fun executeProposeNote(call: AgentToolCall, args: JSONObject): AgentToolResult {
        val title = args.optString("title").trim().take(200).ifBlank { snapshot.chapterTitle.ifBlank { snapshot.bookTitle } }
        val content = args.optString("content").trim().take(20_000)
        if (content.isBlank()) {
            return AgentToolResult(call.callId, call.toolName, "Note content cannot be blank.", isError = true)
        }
        val quote = args.optString("quote").trim().take(400).ifBlank { snapshot.selectedText?.trim()?.take(400) }
        val proposal = AgentActionProposal.NoteSave(
            id = "note_${UUID.randomUUID().toString().take(8)}",
            title = title,
            content = content,
            quote = quote,
            chapterTitle = snapshot.chapterTitle,
        )
        return AgentToolResult(
            callId = call.callId,
            toolName = call.toolName,
            content = "Note proposal '$title' is ready for reader confirmation.",
            displaySummary = if (preferChinese) "已生成笔记保存提议「$title」" else "Drafted note proposal \"$title\"",
            proposal = proposal,
        )
    }

    private fun executeGenerateQuiz(call: AgentToolCall, args: JSONObject): AgentToolResult {
        val rawQuestions = args.optString("questionsJson").trim()
        val array = runCatching { JSONArray(rawQuestions) }.getOrNull()
            ?: return AgentToolResult(call.callId, call.toolName, "questionsJson must be a valid JSON array of 3 questions.", isError = true)
        val items = (0 until minOf(array.length(), 5)).mapNotNull { idx ->
            runCatching {
                val obj = array.getJSONObject(idx)
                val prompt = obj.getString("prompt").trim()
                val optsArray = obj.getJSONArray("options")
                val options = (0 until optsArray.length()).map { optsArray.getString(it).trim() }.filter { it.isNotBlank() }
                val correctIndex = obj.optInt("correctIndex", 0)
                require(prompt.isNotBlank() && options.size in 2..5 && correctIndex in options.indices)
                ChapterQuizItem(
                    id = "q_${idx + 1}",
                    purpose = obj.optString("purpose", "recall"),
                    prompt = prompt,
                    options = options,
                    correctIndex = correctIndex,
                    explanation = obj.optString("explanation").trim(),
                    evidenceQuote = obj.optString("evidenceQuote").trim().take(300),
                    chapterTitle = snapshot.chapterTitle,
                    chapterHref = loadBookAndDocument()?.second?.chapters?.getOrNull(snapshot.chapterIndex)?.path.orEmpty(),
                    chapterIndex = snapshot.chapterIndex,
                    endOffset = snapshot.readOffset,
                    sourceProgress = snapshot.readingProgress.coerceIn(0.0, 1.0),
                )
            }.getOrNull()
        }
        if (items.isEmpty()) {
            return AgentToolResult(call.callId, call.toolName, "Could not parse valid quiz questions.", isError = true)
        }
        val proposal = AgentActionProposal.ChapterQuiz(
            id = "quiz_${UUID.randomUUID().toString().take(8)}",
            chapterTitle = snapshot.chapterTitle,
            chapterHref = loadBookAndDocument()?.second?.chapters?.getOrNull(snapshot.chapterIndex)?.path.orEmpty(),
            questions = items,
        )
        return AgentToolResult(
            callId = call.callId,
            toolName = call.toolName,
            content = "Interactive chapter quiz (${items.size} questions) rendered in the conversation.",
            displaySummary = if (preferChinese) "已生成 ${items.size} 道交互自测题" else "Generated ${items.size} quiz questions",
            proposal = proposal,
        )
    }

    private fun executeProposeOrganize(call: AgentToolCall, args: JSONObject): AgentToolResult {
        val targetKind = args.optString("targetKind", "wiki").lowercase().takeIf { it in setOf("wiki", "atlas", "notes") } ?: "wiki"
        val scope = runCatching { GenerationScope.valueOf(args.optString("scope", "READ_BOUNDARY")) }
            .getOrDefault(GenerationScope.READ_BOUNDARY)
        val reason = args.optString("reason").trim().take(300)
        val proposal = AgentActionProposal.BatchOrganize(
            id = "org_${UUID.randomUUID().toString().take(8)}",
            targetKind = targetKind,
            suggestedScope = scope,
            reason = reason,
        )
        return AgentToolResult(
            callId = call.callId,
            toolName = call.toolName,
            content = "Organization scope proposal ($targetKind / $scope) presented for explicit confirmation.",
            displaySummary = if (preferChinese) "已生成批量整理确认卡" else "Prepared batch organization card",
            proposal = proposal,
        )
    }
}
