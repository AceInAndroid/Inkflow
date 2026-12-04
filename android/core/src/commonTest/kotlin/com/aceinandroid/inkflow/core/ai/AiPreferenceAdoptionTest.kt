package com.aceinandroid.inkflow.core.ai

import com.aceinandroid.inkflow.core.*
import kotlin.coroutines.*
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.*

class AiPreferenceAdoptionTest {
    private val request = AiRequest("request", "reading.chat",
        ReadingContextSnapshot("Book", "Author", "Chapter", progressPercent = 30),
        "private prompt", userAuthorized = true)
    private val registry = AiProviderRegistry(listOf(RegisteredAiProvider("main", "Main",
        AiProviderConfig(model = "main-model", apiKey = "key-1"), (1..4).map { "key-$it" }),
        RegisteredAiProvider("light", "Light", AiProviderConfig(model = "light-model", apiKey = "light-key"))),
        "main", "light")

    private fun projection(vararg choices: Pair<String, String>) = ReaderPreferenceContext.project(choices.map { (key, choice) ->
        ReaderPreferenceRegister.decide(key, ReaderPreferenceRegister.Decision(ReaderProfileStatus.CONFIRMED,
            ReaderPreferenceVocabulary.value(key, choice)!!, 10, 20), "device-a")
    })
    private fun <T> run(block: suspend () -> T): T {
        var outcome: Result<T>? = null
        block.startCoroutine(object : Continuation<T> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(result: Result<T>) { outcome = result }
        })
        return checkNotNull(outcome).getOrThrow()
    }

    @Test fun defaultAndEmptyProjectionKeepContextAndAuditEmpty() {
        val baseline = AiContextAssembler().assemble(request)
        val explicit = AiContextAssembler(readerPreferences = { projection() }).assemble(request)
        assertEquals(baseline, explicit)
        assertTrue(baseline.adoptedPreferenceKeys.isEmpty())
        assertTrue(PreparedAiRequest(request, "system", emptyList()).adoptedPreferenceKeys.isEmpty())
        assertTrue(AiTransportAttempt("r", "reading.chat", AiProviderRole.CONVERSATION, "main", "model", 1,
            AiTransportAttemptStatus.STARTED, false).adoptedPreferenceKeys.isEmpty())
    }

    @Test fun onlyRegisteredInteractiveReadingConsultsTypedProjection() {
        var reads = 0
        val selected = projection("teachingStyle" to "examples", "explanationDepth" to "brief",
            "interruptionTolerance" to "high")
        val assembler = AiContextAssembler(readerPreferences = { reads++; selected })
        for (workload in AiWorkloads.registered.keys + "future.unknown") {
            val prepared = assembler.assemble(if (workload == "reading.self_test") confirmedFragmentSelfTestRequest() else request.copy(workload = workload))
            val eligible = workload in setOf("reading.agent", "reading.chat", "reading.explain")
            assertEquals(if (eligible) selected.adoptedKeys else emptyList(), prepared.adoptedPreferenceKeys)
            selected.instructions.forEach { assertEquals(eligible, it in prepared.systemPrompt) }
        }
        assertEquals(3, reads)
        assertEquals(listOf("explanationDepth", "teachingStyle"), selected.adoptedKeys)
        // Reassembly consults current state even for the same request object.
        assembler.assemble(request)
        assertEquals(4, reads)
    }

    @Test fun fixedHintsFollowReadingMethodAndDoNotChangeFilteringOrViewPermissions() {
        val choices = projection("outputStructure" to "outline", "explanationDepth" to "detailed")
        val assembler = AiContextAssembler(readerPreferences = { choices })
        val scoped = request.copy(bookId = 42, skillId = "future.skill",
            snapshot = request.snapshot.copy(chapterIndex = 1, readOffset = 20),
            history = listOf(
                AiChatMessage("read", AiRole.USER, "read history", visibleFromProgress = 30, chapterIndex = 1, readOffset = 20),
                AiChatMessage("future", AiRole.ASSISTANT, "future history", visibleFromProgress = 30, chapterIndex = 1, readOffset = 21)),
            bookContext = listOf(BookContextNode("visible note", 20, "note"),
                BookContextNode("future context", 70, "wiki"), BookContextNode("unknown context", 0, "future.kind")))
        for (view in listOf<BookViewAuthorization?>(null, BookViewAuthorization(42, true))) {
            val input = scoped.copy(bookViewAuthorization = view)
            val baseline = AiContextAssembler().assemble(input)
            val prepared = assembler.assemble(input)
            val hints = choices.instructions.joinToString("\n", postfix = "\n")
            assertEquals(baseline.systemPrompt, prepared.systemPrompt.replace(hints, ""))
            assertEquals(baseline.history, prepared.history)
            assertSame(input, prepared.request)
            assertTrue(prepared.systemPrompt.indexOf(hints) > prepared.systemPrompt.indexOf("Reading method:"))
            assertTrue(prepared.systemPrompt.indexOf(hints) < prepared.systemPrompt.indexOf("Local verified context"))
            assertEquals(view != null, "future context" in prepared.systemPrompt)
            assertFalse("unknown context" in prepared.systemPrompt)
            assertEquals(if (view == null) listOf("read") else listOf("read", "future"), prepared.history.map { it.id })
        }
        val projectionKeys = choices.adoptedKeys
        val prepared = assembler.assemble(request)
        (projectionKeys as MutableList<String>).clear()
        assertEquals(listOf("explanationDepth", "outputStructure"), prepared.adoptedPreferenceKeys)
        assertEquals(listOf("explanationDepth", "outputStructure"), choices.adoptedKeys)
    }

    @Test fun unauthorizedAssemblyNeverConsultsPreferences() {
        val unauthorized = request.copy(userAuthorized = false)
        val assembler = AiContextAssembler(readerPreferences = { error("Unauthorized request must not read preferences") })
        for (workload in listOf("reading.chat", "reading.explain")) {
            val input = unauthorized.copy(workload = workload)
            assertEquals(AiContextAssembler().assemble(input), assembler.assemble(input))
            assertTrue(assembler.assemble(input).adoptedPreferenceKeys.isEmpty())
        }
    }

    @Test fun generationCannotConsultPreferencesEvenWithExplicitSourceAuthorization() {
        val assembler = AiContextAssembler(readerPreferences = { error("Generation must not read preferences") })
        val authorization = GenerationAuthorization(42, "task", GenerationScope.READ_BOUNDARY, 0.3,
            listOf("chapter.xhtml"), "a".repeat(64), true)
        for (workload in listOf("reading.wiki", "reading.atlas", "reading.notes")) {
            val input = request.copy(id = "task:chapter", workload = workload, bookId = 42,
                generationAuthorization = authorization)
            val prepared = assembler.assemble(input)
            assertTrue(prepared.adoptedPreferenceKeys.isEmpty())
            assertEquals(AiContextAssembler().assemble(input), prepared)
        }
        val generationChat = request.copy(id = "task:chat", bookId = 42, generationAuthorization = authorization)
        assertFailsWith<IllegalArgumentException> { assembler.assemble(generationChat) }
        var transports = 0
        val events = mutableListOf<AiTransportAttempt>()
        val gateway = AiRequestGateway(registry, AiStreamTransport { _, _, _ -> transports++; null }, assembler,
            preflight = AiRequestPreflight { }, attemptObserver = AiTransportAttemptObserver(events::add))
        assertFailsWith<IllegalArgumentException> { run { gateway.execute(generationChat) {} } }
        assertEquals(0, transports)
        assertTrue(events.isEmpty())
    }

    @Test fun retriesRefreshHintsAndAuditActualPreparedKeysAtEveryAttempt() {
        val projections = listOf(projection("explanationDepth" to "brief"), projection("explanationDepth" to "detailed"),
            projection("teachingStyle" to "examples", "outputStructure" to "outline"), projection())
        val prepared = mutableListOf<PreparedAiRequest>()
        val events = mutableListOf<AiTransportAttempt>()
        val keys = mutableListOf<String>()
        var reads = 0
        var validations = 0
        val gateway = AiRequestGateway(registry, AiStreamTransport { config, input, _ ->
            keys += config.apiKey; prepared += input
            if (prepared.size < 4) throw AiTransportFailure("temporary", true, 503)
            AiTokenUsage(4, 2)
        }, assembler = AiContextAssembler(readerPreferences = {
            assertEquals(reads + 1, validations)
            projections[reads++]
        }), preflight = AiRequestPreflight { validations++ }, attemptObserver = AiTransportAttemptObserver(events::add))
        assertEquals(4, run { gateway.execute(request) {} }.attempts)
        assertEquals(4, reads)
        assertEquals((1..4).map { "key-$it" }, keys)
        assertTrue(events.all { it.providerId == "main" && it.model == "main-model" })
        for ((index, input) in prepared.withIndex()) {
            assertEquals(projections[index].adoptedKeys, input.adoptedPreferenceKeys)
            projections[index].instructions.forEach { assertTrue(it in input.systemPrompt) }
            val baseline = AiContextAssembler().assemble(request).systemPrompt
            assertEquals(baseline, if (projections[index].instructions.isEmpty()) input.systemPrompt else
                input.systemPrompt.replace(projections[index].instructions.joinToString("\n", postfix = "\n"), ""))
            val observed = events.filter { it.ordinal == index + 1 }
            assertEquals(listOf(AiTransportAttemptStatus.STARTED, if (index == 3) AiTransportAttemptStatus.SUCCEEDED
                else AiTransportAttemptStatus.TRANSPORT_FAILURE), observed.map { it.status })
            assertTrue(observed.all { it.adoptedPreferenceKeys == input.adoptedPreferenceKeys })
        }
    }

    @Test fun everyTerminalStatusKeepsPreparedKeysAndCancellationOrPartialOutputNeverRetries() {
        val preferences = projection("explanationDepth" to "brief", "outputStructure" to "prose")
        for (terminal in AiTransportAttemptStatus.entries.filter { it != AiTransportAttemptStatus.STARTED }) {
            var calls = 0
            var currentPreferences = preferences
            val events = mutableListOf<AiTransportAttempt>()
            val cancellation = CancellationException("cancelled")
            val failure = AiTransportFailure("failed", true, 503)
            val gateway = AiRequestGateway(registry, AiStreamTransport { _, input, emit ->
                calls++
                assertEquals(preferences.adoptedKeys, input.adoptedPreferenceKeys)
                preferences.instructions.forEach { assertTrue(it in input.systemPrompt) }
                // A changed preference after start must never relabel this attempt's terminal event.
                currentPreferences = projection()
                if (terminal == AiTransportAttemptStatus.CANCELLED) throw cancellation
                emit("partial")
                when (terminal) {
                    AiTransportAttemptStatus.TRANSPORT_FAILURE -> throw failure
                    AiTransportAttemptStatus.FAILURE -> error("unexpected failure")
                    else -> AiTokenUsage(4, 2)
                }
            }, assembler = AiContextAssembler(readerPreferences = { currentPreferences }),
                attemptObserver = AiTransportAttemptObserver(events::add))
            when (terminal) {
                AiTransportAttemptStatus.SUCCEEDED -> run { gateway.execute(request) {} }
                AiTransportAttemptStatus.CANCELLED -> assertSame(cancellation,
                    assertFailsWith<CancellationException> { run { gateway.execute(request) {} } })
                AiTransportAttemptStatus.TRANSPORT_FAILURE -> assertSame(failure,
                    assertFailsWith<AiTransportFailure> { run { gateway.execute(request) {} } })
                AiTransportAttemptStatus.CALLBACK_FAILURE -> assertFailsWith<IllegalStateException> {
                    run { gateway.execute(request) { error("consumer failure") } }
                }
                else -> assertFailsWith<IllegalStateException> { run { gateway.execute(request) {} } }
            }
            assertEquals(1, calls)
            assertEquals(listOf(AiTransportAttemptStatus.STARTED, terminal), events.map { it.status })
            assertTrue(events.all { it.adoptedPreferenceKeys == preferences.adoptedKeys })
        }
    }

    @Test fun authorizationPreflightUnknownWorkloadsAndSpoilersFailBeforePreferenceReads() {
        var reads = 0
        var calls = 0
        val events = mutableListOf<AiTransportAttempt>()
        val assembler = AiContextAssembler(readerPreferences = { reads++; projection("explanationDepth" to "brief") })
        val transport = AiStreamTransport { _, _, _ -> calls++; AiTokenUsage(1, 1) }
        val gateway = AiRequestGateway(registry, transport, assembler, attemptObserver = AiTransportAttemptObserver(events::add))
        assertFailsWith<IllegalArgumentException> { run { gateway.execute(request.copy(userAuthorized = false)) {} } }
        assertFailsWith<IllegalStateException> { run { gateway.execute(request.copy(workload = "future.unknown")) {} } }
        assertFailsWith<IllegalArgumentException> { run {
            gateway.execute(request.copy(snapshot = request.snapshot.copy(selectionWithinBoundary = false))) {}
        } }
        val rejected = AiRequestGateway(registry, transport, assembler, preflight = AiRequestPreflight { error("revoked") },
            attemptObserver = AiTransportAttemptObserver(events::add))
        assertFailsWith<IllegalStateException> { run { rejected.execute(request) {} } }
        assertEquals(0, reads); assertEquals(0, calls); assertTrue(events.isEmpty())
        val result = run { gateway.execute(request.copy(workload = "reading.translate")) {} }
        assertEquals("light", result.providerId)
        assertEquals(0, reads)
        assertTrue(events.all { it.adoptedPreferenceKeys.isEmpty() && it.role == AiProviderRole.LIGHTWEIGHT })
    }
}
