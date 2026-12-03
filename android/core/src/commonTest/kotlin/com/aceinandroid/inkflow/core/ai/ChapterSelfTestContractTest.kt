package com.aceinandroid.inkflow.core.ai

import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ChapterSelfTestContractTest {
    private val chapter = "Read evidence supports careful reasoning. Another claim needs a clear example."
    private val source = source(chapter)

    private fun source(text: String, chunk: ReadingChunk = ReadingChunker().chunk("chapter/one", text).first()) =
        ChapterSelfTestSource(7, "attempt-1", 2, "One", text, readingContentHash(text), chunk,
            ReadingContextSnapshot("Book", "Author", "One", progressPercent = 40,
                readingProgress = .4, chapterIndex = 2, readOffset = text.length), .4)

    private fun option(id: String, text: String, kind: String = "answer") =
        """{"id":"$id","kind":"$kind","text":"$text"}"""

    private fun question(
        id: String = "q1", kind: String = "single_choice", correct: String = "[\"a\"]",
        quote: String = "Read evidence supports careful reasoning.",
        options: String = listOf(option("a", "Use evidence"), option("b", "Guess"),
            option("c", "Ignore the source"), option("u", "Not sure", "unsure")).joinToString(","),
        purpose: String = when (id) { "q1" -> "recall"; "q2" -> "structure"; else -> "reflection" },
        text: String = when (purpose) {
            "recall" -> "What supports reasoning?"
            "structure" -> "How does the chapter build its claim?"
            else -> "Which critique connects to the claim?"
        },
    ) = """{"id":"$id","kind":"$kind","purpose":"$purpose","question":"$text","options":[$options],"correct":$correct,"evidence":"$quote"}"""

    private fun document(
        source: ChapterSelfTestSource = this.source,
        rows: List<String> = listOf(question(), question("q2"), question("q3")),
    ) = """{"schemaVersion":1,"kind":"chapter_self_test","bookId":${source.bookId},"attemptId":"${source.attemptId}","chapterHref":"${source.chunk.chapterHref}","chapterContentHash":"${source.chapterContentHash}","chunkId":"${source.chunk.id}","questions":[${rows.joinToString(",")}]}"""

    private fun reject(output: String = document(), source: ChapterSelfTestSource = this.source) {
        assertFailsWith<IllegalArgumentException> { ChapterSelfTestContract.parse(output, source) }
    }

    @Test fun validOutputHasThreeQuestionsAndResolvedOriginalEvidence() {
        val result = ChapterSelfTestContract.parse(document(), source)
        assertEquals(7L, result.bookId)
        assertEquals(source.attemptId, result.attemptId)
        assertEquals(source.chapterContentHash, result.chapterContentHash)
        assertEquals(source.chunk.id, result.chunkId)
        assertEquals(3, result.questions.size)
        assertEquals(listOf("recall", "structure", "reflection"), result.questions.map { it.purpose })
        result.questions.forEach { question ->
            assertEquals(4, question.options.size)
            assertEquals(3, question.options.count { it.kind == "answer" })
            assertEquals(listOf(question.options[0].id), question.correctOptionIds)
            assertEquals("Not sure", question.options.single { it.kind == "unsure" }.text)
            val evidence = question.evidence
            assertEquals("Read evidence supports careful reasoning.", evidence.exactText)
            assertEquals(evidence.exactText, chapter.substring(evidence.startOffset, evidence.endOffset))
            assertEquals(source.chunk.id, evidence.chunkId)
            assertEquals(source.chunk.contentHash, evidence.contentHash)
            assertEquals(source.chapterIndex, evidence.chapterIndex)
            assertEquals(source.sourceProgress, evidence.sourceProgress)
        }
    }

    @Test fun identitiesSurviveQuestionOptionReorderingAndRepeatedParsing() {
        val original = ChapterSelfTestContract.parse(document(), source)
        val reorderedOptions = listOf(option("u", "Not sure", "unsure"), option("b", "Guess"),
            option("c", "Ignore the source"), option("a", "Use evidence")).joinToString(",")
        val reordered = ChapterSelfTestContract.parse(document(rows = listOf(question("q3"),
            question("q2"), question(options = reorderedOptions))), source)
        original.questions.forEach { before ->
            val after = reordered.questions.single { it.localId == before.localId }
            assertEquals(before.id, after.id)
            assertEquals(before.purpose, after.purpose)
            assertEquals(before.options.associate { it.localId to it.id }, after.options.associate { it.localId to it.id })
            assertEquals(before.correctOptionIds, after.correctOptionIds)
        }
        assertEquals(original.questions.map { it.id }, ChapterSelfTestContract.parse(document(), source).questions.map { it.id })
        val nextAttempt = source.copy(attemptId = "attempt-2")
        val nextBook = source.copy(bookId = 8)
        assertNotEquals(original.questions[0].id, ChapterSelfTestContract.parse(document(nextAttempt), nextAttempt).questions[0].id)
        assertNotEquals(original.questions[0].id, ChapterSelfTestContract.parse(document(nextBook), nextBook).questions[0].id)
        assertNotEquals(original.questions[0].options[0].id, original.questions[1].options[0].id)
    }

    @Test fun threeToFiveAnswersPlusUnsureAndMultipleChoiceAreSupported() {
        for (count in 3..5) {
            val options = ((0 until count).map { option("a$it", "Choice $it") } +
                option("u", "暂不确定", "unsure")).joinToString(",")
            for (kind in listOf("single_choice", "multiple_choice")) {
                val correct = if (kind == "single_choice") "[\"a0\"]" else "[\"a0\",\"a1\"]"
                val rows = (1..3).map { question("q$it", kind, correct, options = options) }
                val result = ChapterSelfTestContract.parse(document(rows = rows), source)
                assertTrue(result.questions.all { it.kind == kind && it.options.size == count + 1 &&
                    it.options.count { option -> option.kind == "answer" } == count &&
                    it.options.count { option -> option.kind == "unsure" } == 1 &&
                    it.correctOptionIds.size == if (it.multiple) 2 else 1 })
            }
        }
    }

    @Test fun purposeCoverageIsStructuralAndIndependentOfOrderAndQuestionText() {
        val rows = listOf(question("q3", purpose = "structure", text = "Arbitrary first prompt?"),
            question("q1", purpose = "reflection", text = "Arbitrary second prompt?"),
            question("q2", purpose = "recall", text = "Arbitrary third prompt?"))
        val result = ChapterSelfTestContract.parse(document(rows = rows), source)
        assertEquals(listOf("structure", "reflection", "recall"), result.questions.map { it.purpose })
        assertEquals("Arbitrary first prompt?", result.questions[0].question)
    }

    @Test fun missingMalformedUnknownAndDuplicatePurposesFailClosed() {
        val valid = document()
        for (purpose in listOf("\"future_purpose\"", "\"Recall\"", "\" recall\"", "\"\"", "null", "1", "true")) {
            reject(valid.replace("\"purpose\":\"recall\"", "\"purpose\":$purpose"))
        }
        reject(valid.replace("\"purpose\":\"recall\",", ""))
        reject(valid.replace("\"purpose\":\"structure\"", "\"purpose\":\"recall\""))
        reject(valid.replace("\"purpose\":\"reflection\"", "\"purpose\":\"structure\""))
        reject(valid.replace("\"purpose\":\"recall\"", "\"purpose\":\"recall\",\"purpose\":\"recall\""))
    }

    @Test fun duplicateQuestionTextUsesTheSameDisplayNormalizationAsOptions() {
        for (duplicate in listOf("What supports reasoning?", " what SUPPORTS reasoning? ",
            "What  supports reasoning?", "Ｗｈａｔ supports reasoning?", "What\u3000supports reasoning?")) {
            val rows = listOf(question(), question("q2", text = duplicate), question("q3"))
            val failure = assertFailsWith<IllegalArgumentException> {
                ChapterSelfTestContract.parse(document(rows = rows), source)
            }
            assertEquals("Duplicate questions", failure.message)
        }
    }

    @Test fun questionCountIsExactAndNoInvalidRowCanBeDropped() {
        for (rows in listOf(emptyList(), listOf(question()), listOf(question(), question("q2")),
            (1..4).map { question("q$it") }, listOf(question(), "null", question("q3")))) {
            reject(document(rows = rows))
        }
        reject(document().replace("\"questions\":[", "\"questions\":{\"rows\":["))
    }

    @Test fun malformedMissingDuplicateAndFutureSchemaFieldsFailClosed() {
        val valid = document()
        for (bad in listOf("", "[]", "null", "```json\n$valid\n```", "$valid trailing",
            valid.dropLast(1), valid.replace("\"schemaVersion\":1", "\"schemaVersion\":2"),
            valid.replace("\"schemaVersion\":1", "\"schemaVersion\":\"1\""),
            valid.replace("\"schemaVersion\":1", "\"schemaVersion\":1.0"),
            valid.replace("\"schemaVersion\":1", "\"schemaVersion\":01"),
            valid.replace("\"schemaVersion\":1", "\"schemaVersion\":9223372036854775808"),
            valid.replace("\"schemaVersion\":1,", ""),
            valid.replace("\"schemaVersion\":1", "\"schemaVersion\":1,\"schemaVersion\":1"),
            valid.replace("chapter_self_test", "future_self_test"),
            valid.replace("\"questions\":", "\"futureField\":null,\"questions\":"),
            valid.replace("\"question\":", "\"futureField\":null,\"question\":"),
            valid.replace("\"text\":", "\"futureField\":null,\"text\":"),
            valid.replace("\"kind\":\"single_choice\"", "\"kind\":\"free_text\""),
            valid.replace("\"kind\":\"answer\"", "\"kind\":\"future_option\""),
            valid.replace("\"id\":\"q1\",", ""), valid.replace("\"options\":[", "\"options\":null,\"ignored\":["))) {
            reject(bad)
        }
    }

    @Test fun idsAreStrictUniqueAndNeverRepairedOrCoerced() {
        for (bad in listOf("", " q1", "q1 ", "q:1", "q/1", "问一", "a".repeat(65))) {
            reject(document(rows = listOf(question(bad), question("q2"), question("q3"))))
        }
        reject(document(rows = listOf(question(), question(), question("q3"))))
        reject(document().replace("\"id\":\"q1\"", "\"id\":1"))
        reject(document().replace("\"id\":\"b\"", "\"id\":\"a\""))
        reject(document().replace("\"id\":\"b\"", "\"id\":\" a\""))
        reject(document().replace("\"id\":\"b\"", "\"id\":null"))
    }

    @Test fun optionCountsAndDisplayDuplicatesAreRejected() {
        for (answerCount in listOf(0, 1, 2, 6)) {
            val options = ((0 until answerCount).map { option("a$it", "Choice $it") } +
                option("u", "Unsure", "unsure")).joinToString(",")
            val failure = assertFailsWith<IllegalArgumentException> {
                ChapterSelfTestContract.parse(document(rows = listOf(question(options = options,
                    correct = "[\"a0\"]"), question("q2"), question("q3"))), source)
            }
            assertEquals("Expected three to five answers plus one unsure exit", failure.message)
        }
        reject(document(rows = listOf(question(options = ""), question("q2"), question("q3"))))
        for (duplicate in listOf("Use evidence", " use EVIDENCE ", "Use  evidence", "Ｕｓｅ evidence", "Use\u3000evidence")) {
            reject(document().replace("\"text\":\"Guess\"", "\"text\":\"$duplicate\""))
        }
    }

    @Test fun unsureExitAndCorrectReferencesAreValidatedWithoutGrading() {
        for (correct in listOf("[]", "[\"missing\"]", "[\"u\"]", "[\"a\",\"a\"]", "[\"a\",\"b\"]",
            "[1]", "\"a\"", "null")) {
            reject(document(rows = listOf(question(correct = correct), question("q2"), question("q3"))))
        }
        reject(document().replace("\"kind\":\"unsure\"", "\"kind\":\"answer\""))
        reject(document().replace("\"id\":\"b\",\"kind\":\"answer\"", "\"id\":\"b\",\"kind\":\"unsure\""))
        val twoExits = listOf(option("a", "Use evidence"), option("b", "Guess"),
            option("c", "Ignore the source"), option("u", "Not sure", "unsure"),
            option("v", "Skip", "unsure")).joinToString(",")
        reject(document(rows = listOf(question(options = twoExits), question("q2"), question("q3"))))
        val multi = listOf(question(kind = "multiple_choice", correct = "[\"a\",\"a\"]"), question("q2"), question("q3"))
        reject(document(rows = multi))
    }

    @Test fun textAndOutputBudgetsRejectOversizeBlankControlsAndInvalidUnicode() {
        for ((field, limit) in listOf("question" to ChapterSelfTestContract.MAX_QUESTION_CHARS,
            "text" to ChapterSelfTestContract.MAX_OPTION_CHARS, "evidence" to ChapterSelfTestContract.MAX_QUOTE_CHARS)) {
            val old = when (field) { "question" -> "What supports reasoning?"; "text" -> "Guess"; else -> "Read evidence supports careful reasoning." }
            for (bad in listOf("", "   ", "x".repeat(limit + 1), "bad\\u0000text", "bad\\uD800text")) {
                reject(document().replace("\"$field\":\"$old\"", "\"$field\":\"$bad\""))
            }
        }
        for (bad in listOf("two\\nlines", "two\\tlines", "two\\u2028lines", "two\\u2029lines")) {
            reject(document().replace("\"text\":\"Guess\"", "\"text\":\"$bad\""))
        }
        reject(" ".repeat(ChapterSelfTestContract.MAX_OUTPUT_BYTES + 1))
        val multibyte = document() + "界".repeat(12_000)
        assertTrue(multibyte.length < ChapterSelfTestContract.MAX_OUTPUT_BYTES)
        val tooLarge = assertFailsWith<IllegalArgumentException> { ChapterSelfTestContract.parse(multibyte, source) }
        assertEquals("Chapter self-test output exceeds 32 KiB", tooLarge.message)
        reject(document().replace("Guess", "bad\\xescape"))
        reject(document().replace("Guess", "bad\\uZZZZescape"))
        reject("[".repeat(10) + "0" + "]".repeat(10))
        reject("[" + List(300) { "0" }.joinToString(",") + "]")
    }

    @Test fun everyModelSourceIdentityMustMatchTheFrozenInput() {
        for (bad in listOf(document().replace("\"bookId\":7", "\"bookId\":8"),
            document().replace("\"bookId\":7", "\"bookId\":\"7\""),
            document().replace("attempt-1", "attempt-2"), document().replace("chapter/one", "chapter/two"),
            document().replace(source.chapterContentHash, "0000000000000000"),
            document().replace(source.chunk.id, "future-chunk"))) {
            reject(bad)
        }
    }

    @Test fun changedWholeChapterInvalidatesEvenAnUnchangedEvidenceChunk() {
        val changed = source.copy(chapterText = chapter + " Changed suffix.")
        reject(source = changed)
        val refreshed = changed.copy(chapterContentHash = readingContentHash(changed.chapterText))
        reject(source = refreshed) // Old response cannot acquire the refreshed source identity.
        val fresh = ChapterSelfTestContract.parse(document(refreshed), refreshed)
        assertNotEquals(ChapterSelfTestContract.parse(document(), source).questions[0].id, fresh.questions[0].id)
    }

    @Test fun fabricatedTinyEmptyAndCrossChunkEvidenceRejectTheEntireResult() {
        for (quote in listOf("Fabricated evidence never written here.", "", "   ", "Read ... reasoning.")) {
            reject(document(rows = listOf(question(), question("q2", quote = quote), question("q3"))))
        }
        reject(document(rows = listOf(question(quote = "Rea"), question("q2"), question("q3"))))
        val text = "Safe evidence at the beginning. ".padEnd(64, 'x') + "Secret evidence only in the later chunk."
        val firstChunk = ReadingChunker(64).chunk("chapter/one", text).first()
        val bounded = source(text, firstChunk)
        reject(document(bounded, (1..3).map { question("q$it", quote = "Secret evidence only in the later chunk.") }), bounded)
        reject(document(bounded, (1..3).map { question("q$it", quote = "xxSecret evidence") }), bounded)
        assertEquals(3, ChapterSelfTestContract.parse(document(bounded,
            (1..3).map { question("q$it", quote = "Safe evidence at the beginning.") }), bounded).questions.size)
    }

    @Test fun normalizedEvidenceReturnsOriginalUtf16SliceAfterEmojiAndWhitespace() {
        val text = "😀 前言：ＡＢＣ，  原文\n\t证据。后记"
        val current = source(text)
        val rows = (1..3).map { question("q$it", quote = "「ABC, 原文 证据.」") }
        val evidence = ChapterSelfTestContract.parse(document(current, rows), current).questions[0].evidence
        assertEquals("ＡＢＣ，  原文\n\t证据。", evidence.exactText)
        assertEquals(text.indexOf('Ａ'), evidence.startOffset)
        assertEquals(evidence.exactText, text.substring(evidence.startOffset, evidence.endOffset))
    }

    @Test fun unreadOrUnknownExactBoundariesAndNonFiniteProgressFailClosed() {
        for (snapshot in listOf(source.snapshot.copy(chapterIndex = 1), source.snapshot.copy(chapterIndex = -1),
            source.snapshot.copy(readOffset = -1), source.snapshot.copy(readOffset = chapter.length - 1),
            source.snapshot.copy(readOffset = chapter.length + 1),
            source.snapshot.copy(readingProgress = .39), source.snapshot.copy(readingProgress = Double.NaN),
            source.snapshot.copy(readingProgress = Double.POSITIVE_INFINITY), source.snapshot.copy(progressPercent = 101))) {
            reject(source = source.copy(snapshot = snapshot))
        }
        for (progress in listOf(-.1, .41, 1.1, Double.NaN, Double.POSITIVE_INFINITY)) {
            reject(source = source.copy(sourceProgress = progress))
        }
        reject(source = source.copy(chapterIndex = -1))
        reject(source = source.copy(bookId = 0))
        reject(source = source.copy(attemptId = ""))
        // A later, verified chapter cursor permits this earlier chapter at the same book progress.
        val earlier = source.copy(snapshot = source.snapshot.copy(chapterIndex = 3, readOffset = 0))
        assertEquals(3, ChapterSelfTestContract.parse(document(), earlier).questions.size)
    }

    @Test fun safeQuoteCannotLaunderAnUnreadChunkTail() {
        val unreadTail = source.copy(snapshot = source.snapshot.copy(readOffset = 45))
        // The quote ends before offset 45, but the supplied generation chunk includes unread text.
        reject(source = unreadTail)
    }

    @Test fun corruptChunksAndOversizedSlicesCannotSupplyEvidence() {
        for (chunk in listOf(source.chunk.copy(contentHash = "bad"), source.chunk.copy(content = "Changed"),
            source.chunk.copy(startOffset = -1), source.chunk.copy(endOffset = chapter.length + 1),
            source.chunk.copy(endOffset = 0), source.chunk.copy(id = ""), source.chunk.copy(chapterHref = ""),
            source.chunk.copy(pipelineVersion = ""))) {
            val corrupted = source.copy(chunk = chunk)
            reject(document(corrupted), corrupted)
        }
        val large = source("Read evidence supports careful reasoning. " + "x".repeat(6000),
            ReadingChunker(7000).chunk("chapter/one", "Read evidence supports careful reasoning. " + "x".repeat(6000)).single())
        reject(document(large), large)
    }

    @Test fun surrogateSplittingAtEitherChunkBoundaryIsRejected() {
        val text = "Read evidence supports careful reasoning. 😀 Tail."
        val emoji = text.indexOf("😀")
        val whole = ReadingChunker().chunk("chapter/one", text).single()
        val prefix = text.substring(0, emoji + 1)
        val suffix = text.substring(emoji + 1)
        for (chunk in listOf(whole.copy(endOffset = emoji + 1, content = prefix, contentHash = readingContentHash(prefix)),
            whole.copy(startOffset = emoji + 1, content = suffix, contentHash = readingContentHash(suffix)))) {
            val corrupted = source(text, chunk)
            reject(document(corrupted), corrupted)
        }
    }
}
