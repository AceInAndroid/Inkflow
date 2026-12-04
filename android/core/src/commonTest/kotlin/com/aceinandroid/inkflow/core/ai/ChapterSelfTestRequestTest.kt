package com.aceinandroid.inkflow.core.ai

import com.aceinandroid.inkflow.core.*
import kotlin.coroutines.*
import kotlin.test.*

internal fun confirmedFragmentSelfTestRequest(): AiRequest {
    val chunk = ReadingChunker().chunk("one.xhtml", "Already read fragment with exact evidence.").single()
    return AiRequest("task:${chunk.id}", "reading.self_test",
        ReadingContextSnapshot("Book", "Author", "One", progressPercent = 50,
            readingProgress = .5, chapterIndex = 1, readOffset = 0),
        "Create a fragment exercise: ${chunk.content}", userAuthorized = true, bookId = 7,
        generationAuthorization = GenerationAuthorization(7, "task", GenerationScope.READ_BOUNDARY, .5,
            listOf("one.xhtml"), "a".repeat(64), true),
        generationSource = GenerationRequestSource(1, 0, chunk))
}

class ChapterSelfTestRequestTest {
    private fun <T> run(block: suspend () -> T): T {
        var value: Result<T>? = null
        block.startCoroutine(object : Continuation<T> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(result: Result<T>) { value = result }
        })
        return checkNotNull(value).getOrThrow()
    }

    @Test fun registeredFragmentWorkloadKeepsOriginalScopeAndExcludesPresentationLearning() {
        var preferenceReads = 0
        val input = confirmedFragmentSelfTestRequest()
        val prepared = AiContextAssembler(readerPreferences = {
            preferenceReads++; ReaderPreferenceContext.project(emptyList())
        }).assemble(input)
        assertEquals(AiProviderRole.CONVERSATION, AiWorkloads.registered.getValue(input.workload).role)
        assertSame(input, prepared.request)
        assertTrue(prepared.systemPrompt.contains("ONLY the supplied already-read fragment"))
        assertEquals(.5, prepared.request.snapshot.readingProgress)
        assertTrue(prepared.history.isEmpty())
        assertEquals(0, preferenceReads)
    }

    @Test fun unconfirmedOrExpandedFragmentRequestsFailBeforeContextAssembly() {
        val original = confirmedFragmentSelfTestRequest()
        val grant = original.generationAuthorization!!
        val inputs = listOf(original.copy(generationAuthorization = null), original.copy(generationSource = null),
            original.copy(userAuthorized = false), original.copy(bookId = 8), original.copy(id = "foreign:chunk"),
            original.copy(generationAuthorization = grant.copy(userConfirmed = false)),
            original.copy(generationAuthorization = grant.copy(scope = GenerationScope.WHOLE_BOOK)),
            original.copy(generationAuthorization = grant.copy(scope = GenerationScope.SELECTED_CHAPTERS)),
            original.copy(generationAuthorization = grant.copy(chapterHrefs = listOf("one.xhtml", "two.xhtml"))),
            original.copy(bookViewAuthorization = BookViewAuthorization(7, true)))
        inputs.forEach { input -> assertFailsWith<IllegalArgumentException> { AiContextAssembler().assemble(input) } }
    }

    @Test fun fragmentContextCannotAdoptHistoryLocalPacksSelectionsSkillsOrAnotherAgent() {
        val original = confirmedFragmentSelfTestRequest()
        val inputs = listOf(original.copy(history = listOf(AiChatMessage("h", AiRole.USER, "other chapter"))),
            original.copy(bookContext = listOf(BookContextNode("other material", 0, "wiki"))),
            original.copy(snapshot = original.snapshot.copy(selectedText = "unrelated selection")),
            original.copy(snapshot = original.snapshot.copy(precedingContext = "unrelated preceding text")),
            original.copy(skillId = "reading.foreign-language"), original.copy(agentId = "unknown"))
        inputs.forEach { input -> assertFailsWith<IllegalArgumentException> { AiContextAssembler().assemble(input) } }
    }

    @Test fun persistentGateIsMandatoryAndRetriedBeforeEachTransportAttempt() {
        val input = confirmedFragmentSelfTestRequest()
        val registry = AiProviderRegistry(listOf(RegisteredAiProvider("main", "Main", AiProviderConfig(apiKey = "one"), listOf("one", "two"))))
        var calls = 0
        var checks = 0
        val transport = AiStreamTransport { _, prepared, emit ->
            assertEquals(input, prepared.request)
            calls++
            if (calls == 1) throw AiTransportFailure("Retry", true)
            emit("response"); AiTokenUsage(2, 1)
        }
        assertFailsWith<IllegalArgumentException> { run { AiRequestGateway(registry, transport).execute(input) {} } }
        assertEquals(0, calls)
        val result = run { AiRequestGateway(registry, transport,
            preflight = AiRequestPreflight { checks++; assertEquals(input, it) }).execute(input) {} }
        assertEquals(2, calls); assertEquals(2, checks); assertEquals("main", result.providerId)
    }

    @Test fun registeredTaskRestoresPausedAndNeedsExplicitResume() {
        val machine = ReadingTaskStateMachine()
        val restored = machine.restore(ReadingTaskState("native.book.self_test.v1", "running"))
        assertEquals("paused", restored.status)
        assertFailsWith<IllegalArgumentException> { machine.transition(restored, ReadingTaskEvent.RESUME) }
        assertEquals("running", machine.transition(restored, ReadingTaskEvent.RESUME, true).status)
        assertEquals("future.task", machine.restore(ReadingTaskState("future.task", "running")).type)
    }
}
