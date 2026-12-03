package com.aceinandroid.inkflow.core.ai

import com.aceinandroid.inkflow.core.ReadingContextSnapshot

/** Trusted reader/task input, never deserialized from model output. Offsets are original UTF-16.
 * The caller freezes this source before generation and recaptures it before accepting/writing results.
 * chapterContentHash fingerprints the whole chapter; chunk is a supplied ReadingChunker result.
 * sourceProgress is the verified book progress at the chunk's END, not a model estimate.
 */
data class ChapterSelfTestSource(
    val bookId: Long,
    val attemptId: String,
    val chapterIndex: Int,
    val chapterTitle: String,
    val chapterText: String,
    val chapterContentHash: String,
    val chunk: ReadingChunk,
    val snapshot: ReadingContextSnapshot,
    val sourceProgress: Double,
)

/** Validated generation candidates, never a mastery judgment, storage row or write authorization. */
class ChapterSelfTest internal constructor(
    val bookId: Long,
    val attemptId: String,
    val chapterHref: String,
    val chapterContentHash: String,
    val chunkId: String,
    val questions: List<ChapterSelfTestQuestion>,
)

class ChapterSelfTestQuestion internal constructor(
    val id: String,
    val localId: String,
    val kind: String,
    val purpose: String,
    val question: String,
    val options: List<ChapterSelfTestOption>,
    val correctOptionIds: List<String>,
    val evidence: ReadingEvidence,
) {
    val multiple: Boolean get() = kind == "multiple_choice"
}

class ChapterSelfTestOption internal constructor(
    val id: String,
    val localId: String,
    val text: String,
    val kind: String,
)

/** All-or-nothing, side-effect-free model-output gate. Unknown fields/kinds/versions fail closed.
 * No JSON repair, coercion, provider calls, persistence or grading belongs here.
 */
object ChapterSelfTestContract {
    const val SCHEMA_VERSION = 1
    const val KIND = "chapter_self_test"
    const val MAX_OUTPUT_BYTES = 32 * 1024
    const val MAX_CHUNK_CHARS = 6000
    const val MAX_QUESTION_CHARS = 240
    const val MAX_OPTION_CHARS = 120
    const val MAX_QUOTE_CHARS = 600
    private val identifier = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
    private val rootFields = setOf("schemaVersion", "kind", "bookId", "attemptId", "chapterHref",
        "chapterContentHash", "chunkId", "questions")
    private val questionFields = setOf("id", "kind", "purpose", "question", "options", "correct", "evidence")
    private val purposes = setOf("recall", "structure", "reflection")
    private val optionFields = setOf("id", "kind", "text")

    fun parse(output: String, source: ChapterSelfTestSource): ChapterSelfTest {
        validateSource(source)
        val root = fields(ChapterSelfTestJson.parse(output), rootFields)
        require(root["schemaVersion"] == SCHEMA_VERSION.toLong() && root["kind"] == KIND) {
            "Unsupported chapter self-test schema or kind"
        }
        require(root["bookId"] == source.bookId && root["attemptId"] == source.attemptId &&
            root["chapterHref"] == source.chunk.chapterHref && root["chunkId"] == source.chunk.id &&
            root["chapterContentHash"] == source.chapterContentHash) { "Chapter self-test source changed" }
        val rows = root["questions"] as? List<*> ?: invalid("Expected questions array")
        require(rows.size == 3) { "Expected exactly three questions" }
        val resolver = ReadingEvidenceResolver()
        val questions = rows.map { raw ->
            val row = fields(raw, questionFields)
            val localId = id(row["id"])
            // Identity survives array reordering and is isolated across books, attempts and sources.
            val questionId = "chapter-self-test:${source.bookId}:${source.attemptId}:" +
                "${source.chapterContentHash}:${source.chunk.id}:$localId"
            val kind = row["kind"] as? String ?: invalid("Expected question kind")
            require(kind in setOf("single_choice", "multiple_choice")) { "Unknown question kind" }
            val purpose = row["purpose"] as? String ?: invalid("Expected question purpose")
            require(purpose in purposes) { "Unknown question purpose" }
            val question = shortText(row["question"], MAX_QUESTION_CHARS)
            val optionRows = row["options"] as? List<*> ?: invalid("Expected options array")
            require(optionRows.size in 4..6) { "Expected three to five answers plus one unsure exit" }
            val options = optionRows.map { optionRaw ->
                val option = fields(optionRaw, optionFields)
                val optionId = id(option["id"])
                val optionKind = option["kind"] as? String ?: invalid("Expected option kind")
                require(optionKind in setOf("answer", "unsure")) { "Unknown option kind" }
                ChapterSelfTestOption("$questionId:$optionId", optionId,
                    shortText(option["text"], MAX_OPTION_CHARS), optionKind)
            }
            require(options.map { it.localId }.distinct().size == options.size) { "Duplicate option IDs" }
            require(options.map { displayKey(it.text) }.distinct().size == options.size) { "Duplicate options" }
            require(options.count { it.kind == "answer" } in 3..5) { "Expected three to five answer options" }
            require(options.count { it.kind == "unsure" } == 1) { "Expected one explicit unsure exit" }
            val correctRows = row["correct"] as? List<*> ?: invalid("Expected correct option IDs")
            require(correctRows.isNotEmpty() && correctRows.size <= options.size - 1 &&
                (kind != "single_choice" || correctRows.size == 1)) { "Invalid correct option count" }
            val correct = correctRows.map { id(it) }
            require(correct.distinct().size == correct.size && correct.all { selected ->
                options.any { it.localId == selected && it.kind == "answer" }
            }) { "Unknown, duplicate or unsure correct option" }
            val quote = shortText(row["evidence"], MAX_QUOTE_CHARS, multiline = true)
            val evidence = resolver.resolve(source.chapterText, quote, source.chunk,
                source.chapterTitle, source.sourceProgress, source.chapterIndex)
                ?: invalid("Unresolvable chapter self-test evidence")
            ChapterSelfTestQuestion(questionId, localId, kind, purpose, question, options,
                correct.map { "$questionId:$it" }, evidence)
        }
        require(questions.map { it.localId }.distinct().size == questions.size) { "Duplicate question IDs" }
        require(questions.map { it.purpose }.toSet() == purposes) { "Expected one question per purpose" }
        require(questions.map { displayKey(it.question) }.distinct().size == questions.size) { "Duplicate questions" }
        return ChapterSelfTest(source.bookId, source.attemptId, source.chunk.chapterHref,
            source.chapterContentHash, source.chunk.id, questions)
    }

    private fun validateSource(source: ChapterSelfTestSource) {
        val chunk = source.chunk
        val snapshot = source.snapshot
        require(source.bookId > 0 && identifier.matches(source.attemptId)) { "Invalid attempt identity" }
        require(source.chapterContentHash == readingContentHash(source.chapterText)) { "Stale chapter source" }
        require(source.chapterIndex >= 0 && snapshot.chapterIndex >= source.chapterIndex && snapshot.readOffset >= 0) {
            "Unknown or unread exact chapter boundary"
        }
        require(snapshot.progressPercent in 0..100 && snapshot.readingProgress.isFinite() &&
            snapshot.readingProgress in 0.0..1.0 && source.sourceProgress.isFinite() &&
            source.sourceProgress in 0.0..snapshot.readingProgress) { "Unread source progress" }
        require(chunk.chapterHref.isNotBlank() && chunk.id.isNotBlank() && chunk.id.length <= 512 &&
            chunk.pipelineVersion.isNotBlank()) { "Invalid frozen chunk identity" }
        require(chunk.startOffset >= 0 && chunk.endOffset > chunk.startOffset &&
            chunk.endOffset <= source.chapterText.length && chunk.content.length <= MAX_CHUNK_CHARS) { "Invalid chunk range" }
        require(source.chapterIndex < snapshot.chapterIndex ||
            snapshot.readOffset <= source.chapterText.length && chunk.endOffset <= snapshot.readOffset) {
            "Chunk extends beyond the captured read offset"
        }
        require(source.chapterText.substring(chunk.startOffset, chunk.endOffset) == chunk.content &&
            readingContentHash(chunk.content) == chunk.contentHash) { "Corrupt frozen chunk" }
        require(runCatching { chunk.content.encodeToByteArray(throwOnInvalidSequence = true) }.isSuccess) {
            "Invalid source Unicode"
        }
        // A chunk boundary cannot turn a valid supplementary character into half a source character.
        require(chunk.startOffset == 0 || !source.chapterText[chunk.startOffset].isLowSurrogate() ||
            !source.chapterText[chunk.startOffset - 1].isHighSurrogate()) { "Split UTF-16 source start" }
        require(chunk.endOffset == source.chapterText.length || !source.chapterText[chunk.endOffset - 1].isHighSurrogate() ||
            !source.chapterText[chunk.endOffset].isLowSurrogate()) { "Split UTF-16 source end" }
    }

    private fun fields(value: Any?, expected: Set<String>): Map<*, *> {
        val row = value as? Map<*, *> ?: invalid("Expected JSON object")
        require(row.keys == expected) { "Missing or unknown chapter self-test fields" }
        return row
    }

    private fun id(value: Any?): String {
        val text = value as? String ?: invalid("Expected string ID")
        require(identifier.matches(text)) { "Invalid chapter self-test ID" }
        return text
    }

    private fun shortText(value: Any?, limit: Int, multiline: Boolean = false): String {
        val text = value as? String ?: invalid("Expected text")
        require(text.isNotBlank() && text.length <= limit && text.none {
            it.code < 32 && !(multiline && it in "\r\n\t") || it.code in 0x7f..0x9f ||
                (!multiline && it in "\u2028\u2029")
        }) { "Invalid or oversized chapter self-test text" }
        return text.trim()
    }

    // Reject display duplicates after case, spacing and full-width ASCII normalization.
    private fun displayKey(text: String): String = buildString {
        for (char in text) {
            val mapped = when {
                char.isWhitespace() || char == '\u3000' -> ' '
                char.code in 0xFF01..0xFF5E -> (char.code - 0xFEE0).toChar()
                else -> char
            }
            if (mapped != ' ' || lastOrNull() != ' ') append(mapped)
        }
    }.trim().lowercase()

    private fun invalid(message: String): Nothing = throw IllegalArgumentException(message)
}
