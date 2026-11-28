package com.aceinandroid.inkflow.ui.ai

import com.aceinandroid.inkflow.core.AiChatMessage
import com.aceinandroid.inkflow.core.AiRole
import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import com.aceinandroid.inkflow.core.ai.ReadingSkillRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class ReadingQuestionSuggestionsTest {
    private val snapshot = ReadingContextSnapshot("Book", "Author", "Current chapter",
        precedingContext = "Only the already-read passage.", progressPercent = 30,
        readingProgress = .3, chapterIndex = 2, readOffset = 120)
    private val skill = ReadingSkillRegistry().find("reading.argument")!!
    private val scope = ReadingQuestionScope(7, snapshot, "agent.argument", skill)

    @Test fun coldStartAlwaysBuildsThreeDeterministicLocalQuestions() {
        val expected = ReadingQuestionSuggestions.generate(scope)
        repeat(10) { assertEquals(expected, ReadingQuestionSuggestions.generate(scope)) }
        assertEquals(3, expected.size)
        assertEquals(ReadingQuestionKind.PASSAGE, expected[0].kind)
        assertEquals(snapshot.precedingContext, expected[0].subject)
        assertEquals(ReadingQuestionKind.ARGUMENT, expected[1].kind)
        assertEquals(ReadingQuestionKind.METHOD, expected[2].kind)
    }

    @Test fun selectedPassageTakesPrecedenceOverPrecedingContext() {
        val selected = scope.copy(snapshot = snapshot.copy(selectedText = "  Selected\ntext  "))
        assertEquals("Selected text", ReadingQuestionSuggestions.generate(selected)[0].subject)
        assertEquals("Only the already-read passage.", ReadingQuestionSuggestions.generate(scope)[0].subject)
    }

    @Test fun chapterTitleThenGenericQuestionAreSafeLocalFallbacks() {
        val chapter = scope.copy(snapshot = snapshot.copy(precedingContext = ""))
        assertEquals(ReadingQuestionSuggestion(ReadingQuestionKind.CHAPTER, "Current chapter"),
            ReadingQuestionSuggestions.generate(chapter)[0])
        val empty = chapter.copy(snapshot = chapter.snapshot.copy(chapterTitle = ""))
        assertEquals(ReadingQuestionSuggestion(ReadingQuestionKind.GENERAL),
            ReadingQuestionSuggestions.generate(empty)[0])
        assertEquals(3, ReadingQuestionSuggestions.generate(empty).size)
    }

    @Test fun unsafeOrUnknownBoundariesCannotContributeBookTextOrAnswerText() {
        val invalid = listOf(
            snapshot.copy(selectionWithinBoundary = false), snapshot.copy(chapterIndex = -1),
            snapshot.copy(readOffset = -1), snapshot.copy(readingProgress = Double.NaN),
            snapshot.copy(readingProgress = Double.POSITIVE_INFINITY), snapshot.copy(readingProgress = 1.01),
            snapshot.copy(readingProgress = -.01), snapshot.copy(progressPercent = 101),
            snapshot.copy(progressPercent = -1),
        )
        invalid.forEach { bad ->
            val current = scope.copy(snapshot = bad.copy(selectedText = "UNSAFE"))
            val generated = ReadingQuestionSuggestions.generate(current, "session", answer(current))
            assertEquals(ReadingQuestionKind.GENERAL, generated[0].kind)
            assertTrue(generated.all { it.subject.isBlank() })
        }
    }

    @Test fun unknownOrDisabledSelectionsAreHidden() {
        assertTrue(ReadingQuestionSuggestions.generate(scope.copy(agentId = "agent.unknown")).isEmpty())
        assertTrue(ReadingQuestionSuggestions.generate(scope.copy(agentId = "agent.coach")).isEmpty())
        assertTrue(ReadingQuestionSuggestions.generate(scope.copy(skill = null)).isEmpty())
    }

    @Test fun actualSelectedAgentAndCustomQuickPromptDriveSeparateSuggestions() {
        val custom = skill.copy(id = "custom.method", quickPrompts = listOf("  ", "Compare the stated premises?"))
        val questions = ReadingQuestionSuggestions.generate(scope.copy(agentId = "agent.story", skill = custom))
        assertEquals(ReadingQuestionKind.CHARACTERS, questions[1].kind)
        assertEquals("Compare the stated premises?", questions[2].subject)
        val withoutQuickPrompt = custom.copy(quickPrompts = listOf("x".repeat(241)))
        assertEquals("", ReadingQuestionSuggestions.generate(scope.copy(skill = withoutQuickPrompt))[2].subject)
    }

    @Test fun completedAuthorizedAnswerProducesThreeLocalFollowUps() {
        val answer = answer()
        val followUps = ReadingQuestionSuggestions.generate(scope, "session", answer)
        assertEquals(3, followUps.size)
        assertEquals(ReadingQuestionSuggestion(ReadingQuestionKind.ANSWER_EXPLANATION, "Current answer."), followUps[0])
        assertEquals(ReadingQuestionKind.ANSWER_EVIDENCE, followUps[1].kind)
        assertEquals(ReadingQuestionKind.METHOD, followUps[2].kind)
    }

    @Test fun bookBoundaryContextAndMethodChangesInvalidateAnswerSuggestions() {
        val changed = listOf(
            scope.copy(bookId = 8), scope.copy(agentId = "agent.story"),
            scope.copy(skill = skill.copy(quickPrompts = listOf("New method question"))),
            scope.copy(skill = skill.copy(instructions = "Revised method")),
            scope.copy(snapshot = snapshot.copy(chapterIndex = 1)),
            scope.copy(snapshot = snapshot.copy(chapterIndex = 3)),
            scope.copy(snapshot = snapshot.copy(readOffset = 119)),
            scope.copy(snapshot = snapshot.copy(readOffset = 121)),
            scope.copy(snapshot = snapshot.copy(readingProgress = .299)),
            scope.copy(snapshot = snapshot.copy(readingProgress = .301)),
            scope.copy(snapshot = snapshot.copy(progressPercent = 29)),
            scope.copy(snapshot = snapshot.copy(precedingContext = "Updated safe context")),
            scope.copy(snapshot = snapshot.copy(selectedText = "New selection")),
        )
        changed.forEach { current ->
            assertNotEquals(scope, current)
            assertEquals(ReadingQuestionSuggestions.generate(current),
                ReadingQuestionSuggestions.generate(current, "session", answer()))
        }
    }

    @Test fun otherSessionsAndPartialFailedOrOutOfBoundaryAnswersUseColdStart() {
        val safe = answer()
        val cold = ReadingQuestionSuggestions.generate(scope)
        assertEquals(cold, ReadingQuestionSuggestions.generate(scope, "other-session", safe))
        val invalid = listOf(
            safe.message.copy(content = ""), safe.message.copy(content = "   "),
            safe.message.copy(isError = true), safe.message.copy(role = AiRole.USER),
            safe.message.copy(chapterIndex = 3), safe.message.copy(readOffset = 121),
            safe.message.copy(visibleFromProgress = 100), safe.message.copy(sourceProgress = 1.0),
            safe.message.copy(sourceProgress = Double.NaN),
        )
        invalid.forEach { message ->
            assertEquals(cold, ReadingQuestionSuggestions.generate(scope, "session", safe.copy(message = message)))
        }
    }

    @Test fun excerptsAreBoundedAndResponseTextIsKeptDistinctFromBookText() {
        val longAnswer = answer().let { it.copy(message = it.message.copy(content = "Answer ".repeat(100))) }
        val followUp = ReadingQuestionSuggestions.generate(scope, "session", longAnswer)[0]
        assertEquals(ReadingQuestionKind.ANSWER_EXPLANATION, followUp.kind)
        assertEquals(96, followUp.subject.length)
        assertFalse(followUp.subject.contains(snapshot.precedingContext))
    }

    @Test fun sheetInitializationAndMaterialsNavigationHaveNoSendSideEffects() {
        // Source contract complements pure generation tests without a Compose runtime or provider.
        val source = sourceFile("AiReadingSheet.kt").readText()
        val effects = Regex("(?:LaunchedEffect|DisposableEffect)\\([^\\n]*\\)\\s*\\{").findAll(source).toList()
        assertTrue(effects.isNotEmpty())
        effects.forEach { effect ->
            val body = braceBody(source, effect.range.last)
            assertFalse(body, Regex("(?:sendPrompt|onSend|executeWithEvents|\\.send)\\s*\\(").containsMatchIn(body))
        }
        assertTrue(source.contains("openMaterialsRequest: Int = 0"))
        val materials = source.indexOf("LaunchedEffect(bookId, openMaterialsRequest)")
        assertTrue(materials >= 0)
        assertTrue(braceBody(source, source.indexOf('{', materials)).contains("if (openMaterialsRequest > 0) bookTab = true"))
        assertTrue(source.contains("draft = question\n                                        sendPrompt(question)"))
        val projection = sourceFile("ReadingQuestionSuggestions.kt").readText()
        assertFalse(Regex("NativeAi|AiRequest|onSend|sendPrompt|kotlinx.coroutines").containsMatchIn(projection))
    }

    private fun answer(current: ReadingQuestionScope = scope) = ReadingQuestionAnswer(current, "session",
        AiChatMessage("answer", AiRole.ASSISTANT, "Current answer.", visibleFromProgress = current.snapshot.progressPercent,
            chapterIndex = current.snapshot.chapterIndex, readOffset = current.snapshot.readOffset,
            sourceProgress = current.snapshot.readingProgress))

    private fun sourceFile(name: String): File = listOf("src/main", "app/src/main", "android/app/src/main")
        .map { File(it, "kotlin/com/aceinandroid/inkflow/ui/ai/$name") }.first { it.isFile }

    private fun braceBody(source: String, start: Int): String {
        var depth = 0
        for (index in start until source.length) {
            if (source[index] == '{') depth++
            if (source[index] == '}' && --depth == 0) return source.substring(start, index + 1)
        }
        error("Unclosed effect")
    }
}
