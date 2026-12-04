package com.aceinandroid.inkflow.ai

import com.aceinandroid.inkflow.core.ai.ChapterSelfTest
import com.aceinandroid.inkflow.core.ai.ChapterSelfTestContract
import com.aceinandroid.inkflow.core.ai.ChapterSelfTestQuestion
import com.aceinandroid.inkflow.core.ai.ChapterSelfTestSource
import com.aceinandroid.inkflow.core.ai.ReadingEvidence

/** Pure v22 column adapter. Verified means source-validated content, never write authority or mastery. */
internal object NativeChapterSelfTestCodec {
    const val METADATA_KEY = "inkflow.chapterSelfTest"
    const val VERSION = 1
    const val MAX_QUESTIONS_BYTES = 64 * 1024
    const val MAX_ANSWERS_BYTES = 16 * 1024

    /** Raw columns survive every opaque result, including malformed, null and oversized JSON. */
    data class Row(
        val id: String,
        val bookId: Long,
        val chapterHref: String,
        val chapterTitle: String?,
        val questions: String?,
        val answers: String?,
        val mastery: String? = null,
        val completed: Boolean = false,
        val updatedAt: Long = 0,
    )

    sealed interface Decoded { val raw: Row }
    class Verified internal constructor(
        override val raw: Row,
        val quiz: ChapterSelfTest,
        val answersByOptionId: Map<String, List<String>>,
    ) : Decoded
    enum class Classification { LEGACY, FUTURE, MALFORMED, SOURCE_UNAVAILABLE, INVALID }
    data class Opaque(override val raw: Row, val classification: Classification) : Decoded

    /** Accepts only a core candidate; reparse and compare all derived identities/Evidence before encoding. */
    fun encode(
        quiz: ChapterSelfTest,
        source: ChapterSelfTestSource,
        answersByOptionId: Map<String, List<String>> = emptyMap(),
        updatedAt: Long = 0,
    ): Row {
        val checked = ChapterSelfTestContract.parse(Json.write(wire(quiz)), source)
        require(sameQuiz(quiz, checked)) { "Candidate no longer matches trusted source" }
        val answers = mapAnswers(checked, answersByOptionId, toText = true)
        val rows = checked.questions.map { question ->
            linkedMapOf<String, Any?>(
                "id" to question.id, "question" to question.question,
                "options" to question.options.map { it.text },
                "correct" to question.correctOptionIds.map { id -> question.options.single { it.id == id }.text },
                "multiple" to question.multiple,
                "sourceProgress" to question.evidence.sourceProgress,
                "visibleFromProgress" to question.evidence.sourceProgress,
                "sourceChapterRef" to checked.chapterHref,
                METADATA_KEY to metadata(checked, question, source),
            )
        }
        val row = Row(rowId(checked.bookId, checked.attemptId), checked.bookId, checked.chapterHref,
            source.chapterTitle, Json.write(rows), Json.write(answers), updatedAt = updatedAt)
        // The same bounded storage gate applies to writes and reloads.
        require(decode(row, source) is Verified) { "Candidate cannot be losslessly stored" }
        return row
    }

    fun decode(row: Row, recapturedSource: ChapterSelfTestSource?): Decoded {
        val questions: List<*>
        val answers: Map<String, Any?>
        try {
            questions = Json.read(row.questions, MAX_QUESTIONS_BYTES) as? List<*> ?: error("Expected question list")
            answers = obj(Json.read(row.answers, MAX_ANSWERS_BYTES))
            questions.forEach { obj(it) }
        } catch (_: IllegalArgumentException) {
            return Opaque(row, Classification.MALFORMED)
        } catch (_: IllegalStateException) {
            return Opaque(row, Classification.MALFORMED)
        }
        val rows = questions.map { obj(it) }
        if (rows.none { METADATA_KEY in it }) return Opaque(row, Classification.LEGACY)
        if (rows.any { (it[METADATA_KEY] as? Map<*, *>)?.get("version").let { v -> v is Long && v > VERSION } })
            return Opaque(row, Classification.FUTURE)
        if (rows.size != 3 || rows.any { (it[METADATA_KEY] as? Map<*, *>)?.get("version") != VERSION.toLong() })
            return Opaque(row, Classification.MALFORMED)
        if (recapturedSource == null) return Opaque(row, Classification.SOURCE_UNAVAILABLE)
        return try {
            val first = obj(rows.first()[METADATA_KEY])
            // Reconstruct the core schema, not a second candidate validator. The core owns all
            // question kinds, purpose/option uniqueness, answer keys, source and Evidence gates.
            val coreRows = rows.map { legacy ->
                val meta = obj(legacy[METADATA_KEY])
                val texts = strings(legacy["options"])
                val options = list(meta["options"]).map { obj(it) }
                require(texts.size == options.size)
                val correct = strings(legacy["correct"])
                require(correct.distinct().size == correct.size)
                linkedMapOf<String, Any?>(
                    "id" to meta["localId"], "kind" to meta["questionKind"], "purpose" to meta["purpose"],
                    "question" to legacy["question"],
                    "options" to options.mapIndexed { index, option ->
                        mapOf("id" to option["localId"], "kind" to option["kind"], "text" to texts[index])
                    },
                    "correct" to correct.map { text ->
                        val index = texts.indices.single { texts[it] == text }
                        options[index]["localId"]
                    },
                    "evidence" to obj(meta["evidence"])["exactText"],
                )
            }
            val wire = linkedMapOf<String, Any?>("schemaVersion" to ChapterSelfTestContract.SCHEMA_VERSION,
                "kind" to first["kind"], "bookId" to first["bookId"], "attemptId" to first["attemptId"],
                "chapterHref" to first["chapterHref"], "chapterContentHash" to first["chapterContentHash"],
                "chunkId" to first["chunkId"], "questions" to coreRows)
            val checked = ChapterSelfTestContract.parse(Json.write(wire), recapturedSource)
            require(row.id == rowId(checked.bookId, checked.attemptId) && row.bookId == checked.bookId &&
                row.chapterHref == checked.chapterHref && row.chapterTitle == recapturedSource.chapterTitle)
            rows.zip(checked.questions).forEach { (legacy, question) ->
                require(legacy.keys == legacyKeys)
                require(legacy["id"] == question.id && legacy["question"] == question.question &&
                    legacy["multiple"] == question.multiple && legacy["sourceChapterRef"] == checked.chapterHref)
                require(strings(legacy["options"]) == question.options.map { it.text } &&
                    strings(legacy["correct"]) == question.correctOptionIds.map { id -> question.options.single { it.id == id }.text })
                require(progress(legacy["sourceProgress"]) == question.evidence.sourceProgress &&
                    progress(legacy["visibleFromProgress"]) == question.evidence.sourceProgress)
                // Exact map comparison checks stored Evidence, stable/local IDs, hashes, chapter,
                // chunk range/pipeline and every repeated identity against the recaptured source.
                require(obj(legacy[METADATA_KEY]) == normalized(metadata(checked, question, recapturedSource)))
            }
            Verified(row, checked, mapAnswers(checked, answers.mapValues { strings(it.value) }, toText = false))
        } catch (_: IllegalArgumentException) {
            Opaque(row, Classification.INVALID)
        } catch (_: IllegalStateException) {
            Opaque(row, Classification.INVALID)
        } catch (_: NoSuchElementException) {
            Opaque(row, Classification.INVALID)
        }
    }

    private val legacyKeys = setOf("id", "question", "options", "correct", "multiple", "sourceProgress",
        "visibleFromProgress", "sourceChapterRef", METADATA_KEY)
    private fun rowId(bookId: Long, attemptId: String) = "chapter-self-test:$bookId:$attemptId"
    private fun progress(value: Any?): Double {
        require(value is Number)
        return value.toDouble().also { require(it.isFinite() && it in 0.0..1.0) }
    }
    private fun list(value: Any?): List<*> = value as? List<*> ?: error("Expected list")
    private fun strings(value: Any?): List<String> = list(value).map { it as? String ?: error("Expected text") }
    private fun obj(value: Any?): Map<String, Any?> {
        val map = value as? Map<*, *> ?: error("Expected object")
        require(map.keys.all { it is String })
        return map.entries.associate { (key, item) -> key as String to item }
    }

    private fun mapAnswers(quiz: ChapterSelfTest, answers: Map<String, List<String>>, toText: Boolean): Map<String, List<String>> {
        require(answers.keys.all { key -> quiz.questions.any { it.id == key } }) { "Unknown question answer" }
        return answers.mapValues { (id, selections) ->
            val question = quiz.questions.single { it.id == id }
            require(selections.distinct().size == selections.size) { "Duplicate selections" }
            val selected = selections.map { selection ->
                requireNotNull(question.options.singleOrNull { (if (toText) it.id else it.text) == selection }) { "Unknown selection" }
            }
            require(question.multiple || selected.size <= 1) { "Multiple single-choice selections" }
            require(selected.size <= 1 || selected.none { it.kind == "unsure" }) { "Mixed unsure selections" }
            selected.map { if (toText) it.text else it.id }
        }
    }

    private fun wire(quiz: ChapterSelfTest): Map<String, Any?> = linkedMapOf(
        "schemaVersion" to ChapterSelfTestContract.SCHEMA_VERSION, "kind" to ChapterSelfTestContract.KIND,
        "bookId" to quiz.bookId, "attemptId" to quiz.attemptId, "chapterHref" to quiz.chapterHref,
        "chapterContentHash" to quiz.chapterContentHash, "chunkId" to quiz.chunkId,
        "questions" to quiz.questions.map { question -> linkedMapOf(
            "id" to question.localId, "kind" to question.kind, "purpose" to question.purpose,
            "question" to question.question, "options" to question.options.map {
                mapOf("id" to it.localId, "kind" to it.kind, "text" to it.text)
            }, "correct" to question.correctOptionIds.map { id -> question.options.single { it.id == id }.localId },
            "evidence" to question.evidence.exactText,
        ) },
    )

    private fun evidence(value: ReadingEvidence) = linkedMapOf<String, Any?>(
        "chapterHref" to value.chapterHref, "chapterTitle" to value.chapterTitle, "exactText" to value.exactText,
        "startOffset" to value.startOffset, "endOffset" to value.endOffset, "sourceProgress" to value.sourceProgress,
        "chunkId" to value.chunkId, "contentHash" to value.contentHash, "chapterIndex" to value.chapterIndex,
    )
    private fun metadata(quiz: ChapterSelfTest, question: ChapterSelfTestQuestion, source: ChapterSelfTestSource) = linkedMapOf<String, Any?>(
        "version" to VERSION, "kind" to ChapterSelfTestContract.KIND,
        "bookId" to quiz.bookId, "attemptId" to quiz.attemptId, "chapterHref" to quiz.chapterHref,
        "chapterContentHash" to quiz.chapterContentHash, "chunkId" to quiz.chunkId,
        "chapterIndex" to source.chapterIndex, "chapterTitle" to source.chapterTitle,
        "chunkContentHash" to source.chunk.contentHash, "chunkStartOffset" to source.chunk.startOffset,
        "chunkEndOffset" to source.chunk.endOffset, "pipelineVersion" to source.chunk.pipelineVersion,
        "localId" to question.localId, "questionKind" to question.kind, "purpose" to question.purpose,
        "options" to question.options.map { mapOf("id" to it.id, "localId" to it.localId, "kind" to it.kind) },
        "evidence" to evidence(question.evidence),
    )
    private fun normalized(value: Any?): Any? = when (value) {
        is Int -> value.toLong()
        is Map<*, *> -> value.mapValues { normalized(it.value) }
        is List<*> -> value.map { normalized(it) }
        else -> value
    }
    private fun sameQuiz(left: ChapterSelfTest, right: ChapterSelfTest): Boolean =
        wire(left) == wire(right) && left.questions.zip(right.questions).all { (a, b) ->
            a.id == b.id && a.evidence == b.evidence && a.options.map { it.id } == b.options.map { it.id }
        }

    /** Storage grammar only; semantic candidate validation belongs exclusively to the core parser.
     * A private reader avoids Android's stub org.json in plain JVM tests and needs no dependency.
     */
    private object Json {
        fun read(raw: String?, limit: Int): Any? {
            require(raw != null && raw.length <= limit && utf8Size(raw) <= limit)
            return Reader(raw).read()
        }
        private fun utf8Size(value: String): Int = try {
            value.encodeToByteArray(throwOnInvalidSequence = true).size
        } catch (_: java.nio.charset.CharacterCodingException) {
            throw IllegalArgumentException("Invalid storage Unicode")
        }
        fun write(value: Any?): String = when (value) {
            null -> "null"
            is String -> buildString {
                append('"')
                for (c in value) when (c) {
                    '"' -> append("\\\""); '\\' -> append("\\\\")
                    in '\u0000'..'\u001f' -> append("\\u" + c.code.toString(16).padStart(4, '0'))
                    else -> append(c)
                }
                append('"')
            }
            is Boolean, is Int, is Long -> value.toString()
            is Double -> { require(value.isFinite()); value.toString() }
            is Map<*, *> -> value.entries.joinToString(",", "{", "}") { write(it.key as String) + ":" + write(it.value) }
            is List<*> -> value.joinToString(",", "[", "]") { write(it) }
            else -> error("Unsupported storage value")
        }
        private class Reader(private val text: String) {
            private var at = 0
            private var nodes = 0
            fun read(): Any? = value(0).also { space(); require(at == text.length) }
            private fun space() { while (at < text.length && text[at] in " \t\r\n") at++ }
            private fun take(c: Char): Boolean { space(); return if (at < text.length && text[at] == c) { at++; true } else false }
            private fun expect(c: Char) { require(take(c)) }
            private fun value(depth: Int): Any? {
                require(depth <= 10 && ++nodes <= 2048)
                space(); require(at < text.length)
                return when (text[at]) {
                    '{' -> {
                        at++; val result = linkedMapOf<String, Any?>()
                        if (!take('}')) {
                            do { space(); require(at < text.length && text[at] == '"')
                                val key = string(); require(key !in result); expect(':'); result[key] = value(depth + 1)
                            } while (take(','))
                            expect('}')
                        }
                        result
                    }
                    '[' -> {
                        at++; val result = mutableListOf<Any?>()
                        if (!take(']')) { do { result += value(depth + 1) } while (take(',')); expect(']') }
                        result
                    }
                    '"' -> string()
                    't' -> literal("true", true); 'f' -> literal("false", false); 'n' -> literal("null", null)
                    '-', in '0'..'9' -> number()
                    else -> error("Invalid JSON value")
                }
            }
            private fun literal(token: String, value: Any?): Any? {
                require(text.startsWith(token, at)); at += token.length; return value
            }
            private fun number(): Number {
                val start = at
                if (text[at] == '-') at++
                require(at < text.length && text[at] in '0'..'9')
                if (text[at] == '0') at++ else while (at < text.length && text[at] in '0'..'9') at++
                var decimal = false
                if (at < text.length && text[at] == '.') {
                    decimal = true; at++; val digits = at
                    while (at < text.length && text[at] in '0'..'9') at++
                    require(at > digits)
                }
                if (at < text.length && text[at] in "eE") {
                    decimal = true; at++
                    if (at < text.length && text[at] in "+-") at++
                    val digits = at
                    while (at < text.length && text[at] in '0'..'9') at++
                    require(at > digits)
                }
                val raw = text.substring(start, at)
                return if (decimal) raw.toDouble().also { require(it.isFinite()) } else raw.toLong()
            }
            private fun string(): String {
                expect('"'); val out = StringBuilder()
                while (at < text.length) {
                    val c = text[at++]
                    if (c == '"') return out.toString().also { utf8Size(it) }
                    require(c.code >= 32)
                    if (c != '\\') out.append(c) else {
                        require(at < text.length)
                        out.append(when (val escape = text[at++]) {
                            '"', '\\', '/' -> escape
                            'b' -> '\b'; 'f' -> '\u000c'; 'n' -> '\n'; 'r' -> '\r'; 't' -> '\t'
                            'u' -> {
                                require(at + 4 <= text.length)
                                val hex = text.substring(at, at + 4)
                                require(hex.all { it.digitToIntOrNull(16) != null }); at += 4; hex.toInt(16).toChar()
                            }
                            else -> error("Invalid JSON escape")
                        })
                    }
                }
                error("Unclosed JSON string")
            }
        }
    }
}
