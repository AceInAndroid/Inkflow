package com.aceinandroid.inkflow

import com.aceinandroid.inkflow.ai.NativeChapterSelfTestCodec as Codec
import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import com.aceinandroid.inkflow.core.ai.ChapterSelfTest
import com.aceinandroid.inkflow.core.ai.ChapterSelfTestContract
import com.aceinandroid.inkflow.core.ai.ChapterSelfTestSource
import com.aceinandroid.inkflow.core.ai.ReadingChunker
import com.aceinandroid.inkflow.core.ai.readingContentHash
import org.junit.Assert.*
import org.junit.Test

class NativeChapterSelfTestCodecTest {
    private val text = "Read evidence supports careful reasoning. Another claim needs a clear example."
    private val source = source(text)
    private fun source(text: String) = ChapterSelfTestSource(7, "attempt-1", 2, "One", text,
        readingContentHash(text), ReadingChunker().chunk("chapter/one", text).single(),
        ReadingContextSnapshot("Book", "Author", "One", progressPercent = 40, readingProgress = .4,
            chapterIndex = 2, readOffset = text.length), .4)
    private fun quiz(source: ChapterSelfTestSource = this.source, quote: String = "Read evidence supports careful reasoning."): ChapterSelfTest {
        val rows = listOf("recall", "structure", "reflection").mapIndexed { index, purpose ->
            val question = listOf("What supports reasoning?", "How does the chapter build its claim?",
                "Which critique connects to the claim?")[index]
            """{"id":"q${index + 1}","kind":"${if (index == 1) "multiple_choice" else "single_choice"}","purpose":"$purpose","question":"$question","options":[{"id":"a","kind":"answer","text":"Use evidence"},{"id":"b","kind":"answer","text":"Guess"},{"id":"c","kind":"answer","text":"Ignore the source"},{"id":"u","kind":"unsure","text":"Not sure"}],"correct":${if (index == 1) "[\"a\",\"b\"]" else "[\"a\"]"},"evidence":${jsonString(quote)}}"""
        }
        return ChapterSelfTestContract.parse("""{"schemaVersion":1,"kind":"chapter_self_test","bookId":${source.bookId},"attemptId":"${source.attemptId}","chapterHref":"${source.chunk.chapterHref}","chapterContentHash":"${source.chapterContentHash}","chunkId":"${source.chunk.id}","questions":[${rows.joinToString(",")}]}""", source)
    }
    private val candidate get() = quiz()
    private fun row() = Codec.encode(candidate, source)
    private fun verified(row: Codec.Row, source: ChapterSelfTestSource = this.source): Codec.Verified {
        val result = Codec.decode(row, source)
        assertTrue("Expected verified, got $result", result is Codec.Verified)
        return result as Codec.Verified
    }
    private fun opaque(row: Codec.Row, classification: Codec.Classification? = null, source: ChapterSelfTestSource? = this.source) {
        val result = Codec.decode(row, source)
        assertTrue("Must not expose a verified quiz", result is Codec.Opaque)
        assertSame("Retain original row and raw JSON", row, result.raw)
        if (classification != null) assertEquals(classification, (result as Codec.Opaque).classification)
    }
    private fun rejectEncode(answers: Map<String, List<String>>, source: ChapterSelfTestSource = this.source) {
        assertThrows(IllegalArgumentException::class.java) { Codec.encode(candidate, source, answers) }
    }
    private fun replace(row: Codec.Row, from: String, to: String): Codec.Row {
        assertTrue("Missing mutation target $from", row.questions!!.contains(from))
        return row.copy(questions = row.questions.replace(from, to))
    }
    private fun selections(quiz: ChapterSelfTest) = quiz.questions.associate { q -> q.id to when (q.localId) {
        "q1" -> listOf(q.options[0].id)
        "q2" -> listOf(q.options[0].id, q.options[1].id)
        else -> listOf(q.options.last().id)
    } }

    @Test fun roundtripRetainsCoreIdentityEvidenceAndTextValuedAnswers() {
        val quiz = candidate
        val selections = selections(quiz)
        val row = Codec.encode(quiz, source, selections, updatedAt = 123)
        val decoded = verified(row)
        assertSame(row, decoded.raw)
        assertEquals(selections, decoded.answersByOptionId)
        assertTrue(row.questions!!.startsWith("[{"))
        assertTrue(row.questions.contains("\"options\":[\"Use evidence\",\"Guess\",\"Ignore the source\",\"Not sure\"]"))
        assertTrue(row.questions.contains("\"correct\":[\"Use evidence\",\"Guess\"]"))
        assertTrue(row.questions.contains("\"sourceProgress\":0.4,\"visibleFromProgress\":0.4"))
        assertTrue(row.answers!!.contains("[\"Use evidence\",\"Guess\"]"))
        assertTrue(row.answers.contains("[\"Not sure\"]"))
        assertNull(row.mastery); assertFalse(row.completed)
        quiz.questions.zip(decoded.quiz.questions).forEach { (a, b) ->
            assertEquals(a.id, b.id); assertEquals(a.localId, b.localId); assertEquals(a.kind, b.kind)
            assertEquals(a.purpose, b.purpose); assertEquals(a.question, b.question); assertEquals(a.evidence, b.evidence)
            assertEquals(a.correctOptionIds, b.correctOptionIds)
            assertEquals(a.options.map { listOf(it.id, it.localId, it.kind, it.text) },
                b.options.map { listOf(it.id, it.localId, it.kind, it.text) })
        }
        assertEquals(row, Codec.encode(decoded.quiz, source, decoded.answersByOptionId, 123))
    }

    @Test fun sharedSyntheticFixtureMatchesEncodedV22ColumnsExactly() {
        val row = Codec.encode(candidate, source, selections(candidate), 123)
        val fixture = requireNotNull(javaClass.getResource("/chapter-self-test-v22.json")).readText()
        assertTrue("Shared fixture questions drifted", fixture.contains("\"questions\": ${jsonString(row.questions!!)}"))
        assertTrue("Shared fixture answers drifted", fixture.contains("\"answers\": ${jsonString(row.answers!!)}"))
        assertTrue(fixture.contains("\"id\": ${jsonString(row.id)}"))
        assertTrue(fixture.contains("\"completed\": 0"))
        verified(row)
    }

    @Test fun emptyAnswersDoNotInferCompletionOrMastery() {
        assertEquals(emptyMap<String, List<String>>(), verified(row()).answersByOptionId)
        val id = candidate.questions[0].id
        val row = Codec.encode(candidate, source, mapOf(id to emptyList()))
        assertEquals(mapOf(id to emptyList<String>()), verified(row.copy(completed = true, mastery = "solid")).answersByOptionId)
    }

    @Test fun legacyRowsRemainOpaqueEvenWithCompletionAndMastery() {
        for (questions in listOf("[]", """[{"id":"q1","question":"Old?","options":["Yes","No"],"correct":["Yes"],"multiple":false,"sourceProgress":1,"visibleFromProgress":1,"sourceChapterRef":"chapter/one"}]"""))
            opaque(row().copy(questions = questions, answers = "{\"q1\":[\"Yes\"]}", completed = true,
                mastery = "solid"), Codec.Classification.LEGACY)
    }

    @Test fun futureMixedAndMissingVersionsNeverCreateVerifiedState() {
        val row = row()
        opaque(replace(row, "\"version\":1", "\"version\":2"), Codec.Classification.FUTURE)
        opaque(row.copy(questions = row.questions!!.replaceFirst("\"version\":1", "\"version\":9")), Codec.Classification.FUTURE)
        for (version in listOf("0", "1.0", "\"1\"", "null"))
            opaque(replace(row, "\"version\":1", "\"version\":$version"), Codec.Classification.MALFORMED)
        opaque(row.copy(questions = row.questions!!.replaceFirst(Codec.METADATA_KEY, "other.namespace")), Codec.Classification.MALFORMED)
        opaque(row, Codec.Classification.SOURCE_UNAVAILABLE, source = null)
    }

    @Test fun metadataLegacyMirrorsAndStoredEvidenceAreCheckedExactly() {
        val row = row()
        val mutations = listOf(
            "\"multiple\":false" to "\"multiple\":true",
            "\"sourceProgress\":0.4" to "\"sourceProgress\":\"0.4\"",
            "\"visibleFromProgress\":0.4" to "\"visibleFromProgress\":0.3",
            "\"sourceChapterRef\":\"chapter/one\"" to "\"sourceChapterRef\":\"chapter/two\"",
            "\"purpose\":\"recall\"" to "\"purpose\":\"unsupported\"",
            "\"questionKind\":\"single_choice\"" to "\"questionKind\":\"multiple_choice\"",
            "\"localId\":\"a\"" to "\"localId\":\"unknown\"",
            "\"kind\":\"unsure\"" to "\"kind\":\"answer\"",
            "\"startOffset\":0" to "\"startOffset\":1",
            "\"endOffset\":41" to "\"endOffset\":42",
            "\"chapterIndex\":2" to "\"chapterIndex\":1",
            "\"chunkStartOffset\":0" to "\"chunkStartOffset\":1",
            "\"pipelineVersion\":\"native.reading.v1\"" to "\"pipelineVersion\":\"future\"",
            "\"contentHash\":\"${source.chunk.contentHash}\"" to "\"contentHash\":\"bad\"",
            "\"chunkContentHash\":\"${source.chunk.contentHash}\"" to "\"chunkContentHash\":\"bad\"",
            "\"kind\":\"chapter_self_test\"" to "\"kind\":\"unknown\"",
            "\"purpose\":\"recall\"" to "\"purpose\":\"recall\",\"unexpected\":true")
        mutations.forEach { (from, to) -> opaque(replace(row, from, to), Codec.Classification.INVALID) }
        opaque(replace(row, "Use evidence", "Use evidence "), Codec.Classification.INVALID)
        listOf(row.copy(id = "other"), row.copy(bookId = 8), row.copy(chapterHref = "other"),
            row.copy(chapterTitle = "Other")).forEach { opaque(it, Codec.Classification.INVALID) }
    }

    @Test fun unknownDuplicateAndUnsureCorrectKeysRejectInsteadOfRepair() {
        val row = row()
        for (correct in listOf("[\"unknown\"]", "[\"Not sure\"]", "[\"Use evidence\",\"Use evidence\"]", "[\"Use evidence\",\"Guess\"]"))
            opaque(replace(row, "\"correct\":[\"Use evidence\"]", "\"correct\":$correct"), Codec.Classification.INVALID)
    }

    @Test fun recapturedSourceRejectsChangedIdentityEvidenceAndCursor() {
        val row = row()
        val changes = listOf(source.copy(bookId = 8), source.copy(attemptId = "attempt-2"), source(text + " Changed."),
            source.copy(chapterTitle = "Renamed"), source.copy(chapterIndex = 1), source.copy(sourceProgress = .3),
            source.copy(chapterContentHash = "bad"), source.copy(chunk = source.chunk.copy(id = "other")),
            source.copy(chunk = ReadingChunker(pipelineVersion = "new").chunk("chapter/one", text).single()),
            source.copy(chunk = source.chunk.copy(contentHash = "bad")),
            source.copy(snapshot = source.snapshot.copy(readOffset = text.length - 1)),
            source.copy(snapshot = source.snapshot.copy(readingProgress = .2)))
        changes.forEach { current -> opaque(row, Codec.Classification.INVALID, current); rejectEncode(emptyMap(), current) }
        opaque(row, Codec.Classification.INVALID, source.copy(chunk = source.chunk.copy(pipelineVersion = "new")))
        verified(row, source.copy(snapshot = source.snapshot.copy(chapterIndex = 3, readOffset = 0)))
    }

    @Test fun stableAnswerEncodingRejectsUnknownDuplicateSingleChoiceAndMixedUnsureIds() {
        val q = candidate.questions[0]; val m = candidate.questions[1]
        listOf(mapOf("unknown" to emptyList()), mapOf(q.id to listOf("unknown")),
            mapOf(q.id to listOf(q.options[0].text)), mapOf(q.id to listOf(q.options[0].id, q.options[0].id)),
            mapOf(q.id to listOf(q.options[0].id, q.options[1].id)),
            mapOf(m.id to listOf(m.options[0].id, m.options.last().id))).forEach { rejectEncode(it) }
    }

    @Test fun textAnswerDecodingRejectsUnknownDuplicateSingleChoiceAndMixedUnsureTexts() {
        val row = row(); val q = candidate.questions[0]; val m = candidate.questions[1]
        val invalid = listOf("{\"unknown\":[]}", "{${jsonString(q.id)}:[\"unknown\"]}",
            "{${jsonString(q.id)}:[${jsonString(q.options[0].id)}]}",
            "{${jsonString(q.id)}:[\"Use evidence\",\"Use evidence\"]}",
            "{${jsonString(q.id)}:[\"Use evidence\",\"Guess\"]}",
            "{${jsonString(m.id)}:[\"Use evidence\",\"Not sure\"]}",
            "{${jsonString(q.id)}:\"Use evidence\"}", "{${jsonString(q.id)}:[null]}",
            "{${jsonString(q.id)}:[\" Use evidence\"]}")
        invalid.forEach { opaque(row.copy(answers = it), Codec.Classification.INVALID) }
    }

    @Test fun malformedOversizedDeepDuplicateAndNonStrictRawJsonRetainsRaw() {
        val row = row()
        val invalid = listOf(null, "", "{}", "[null]", "[1]", "[{\"a\":1,\"a\":2}]", "[] trailing",
            "[{'id':'q'}]", "[1,]", "/*comment*/[]", "[NaN]", "[01]", "[1e9999]", "[1e]",
            "[\"\\uD800\"]", "[\"\uD800\"]", "[\"\u0001\"]",
            "[".repeat(12) + "0" + "]".repeat(12), "[" + "0,".repeat(2050) + "0]",
            " ".repeat(Codec.MAX_QUESTIONS_BYTES + 1), "[\"" + "汉".repeat(23000) + "\"]")
        invalid.forEach { opaque(row.copy(questions = it), Codec.Classification.MALFORMED) }
        listOf(null, "[]", "{\"q\":[],\"q\":[]}", "{} false", " ".repeat(Codec.MAX_ANSWERS_BYTES + 1))
            .forEach { opaque(row.copy(answers = it), Codec.Classification.MALFORMED) }
    }

    @Test fun normalizedEvidenceRoundtripRetainsExactOriginalUtf16Slice() {
        val current = source("😀 前言：ＡＢＣ，  原文\n\t证据。后记")
        val quiz = quiz(current, "「ABC, 原文 证据.」")
        val decoded = verified(Codec.encode(quiz, current), current)
        assertEquals("ＡＢＣ，  原文\n\t证据。", decoded.quiz.questions[0].evidence.exactText)
        assertEquals(quiz.questions[0].evidence, decoded.quiz.questions[0].evidence)
    }

    @Test fun duplicateAndUnknownQuestionOptionIdsCannotBePromoted() {
        val row = row(); val q = candidate.questions[0]
        opaque(replace(row, q.options[0].id, q.options[0].id + "unknown"), Codec.Classification.INVALID)
        opaque(replace(row, "\"localId\":\"q2\"", "\"localId\":\"q1\""), Codec.Classification.INVALID)
        opaque(replace(row, "\"localId\":\"b\"", "\"localId\":\"a\""), Codec.Classification.INVALID)
        opaque(replace(row, "\"question\":", "\"unexpected\":true,\"question\":"), Codec.Classification.INVALID)
    }

    /** Fixture comparison helper, not a parser or candidate validator. */
    private fun jsonString(text: String): String = buildString {
        append('"')
        text.forEach { c -> when (c) {
            '"' -> append("\\\""); '\\' -> append("\\\\"); '\n' -> append("\\n"); '\r' -> append("\\r"); '\t' -> append("\\t")
            else -> append(c)
        } }
        append('"')
    }
}
