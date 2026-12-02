package com.aceinandroid.inkflow.core.ai

import com.aceinandroid.inkflow.core.*
import kotlin.coroutines.*
import kotlin.test.*

class ReaderPreferenceObservationTest {
    private val request = AiRequest("request", "reading.chat", ReadingContextSnapshot("Book", "Author", "Chapter"),
        "Explain", userAuthorized = true, bookId = 42, readingSessionId = "reader-1",
        outputStructure = ReadingOutputStructure.BULLETS)
    private val registry = AiProviderRegistry(listOf(RegisteredAiProvider("main", "Main",
        AiProviderConfig(model = "model", apiKey = "dummy"), listOf("dummy", "dummy-2"))), "main", "main")

    @Test fun onlyAnAcceptedExplicitTypedReadingSendInTheActiveSessionCanBecomeEvidence() {
        assertNotNull(ReaderPreferenceObservations.fromAccepted(request, true, "reader-1"))
        assertNotNull(ReaderPreferenceObservations.fromAccepted(request.copy(workload = "reading.explain"), true, "reader-1"))
        assertNull(ReaderPreferenceObservations.fromAccepted(request, false, "reader-1"))
        assertNull(ReaderPreferenceObservations.fromAccepted(request, true, null))
        assertNull(ReaderPreferenceObservations.fromAccepted(request, true, "chat-id"))
        for (invalid in listOf(request.copy(userAuthorized = false), request.copy(prompt = " "),
            request.copy(bookId = null), request.copy(bookId = -1), request.copy(readingSessionId = null),
            request.copy(outputStructure = null)) + (AiWorkloads.registered.keys - setOf("reading.chat", "reading.explain") + "unknown")
                .map { request.copy(workload = it) }) {
            assertNull(ReaderPreferenceObservations.fromAccepted(invalid, true, "reader-1"))
        }
    }

    @Test fun thirdDistinctReadingSessionIsRequiredAndRepeatedSendsDoNotAdvanceOrConfirm() {
        var candidate: ReaderProfileRecord? = null
        for ((index, session) in listOf("reader-1", "reader-1", "reader-2", "reader-2", "reader-3", "reader-4").withIndex()) {
            val signal = ReaderPreferenceObservations.fromAccepted(request.copy(readingSessionId = session), true, session)!!
            candidate = ReaderPreferenceObservations.record(candidate, null, signal, index.toLong())
            assertEquals(index >= 4, candidate!!.canSuggest)
            assertEquals(ReaderProfileStatus.CANDIDATE, candidate.status)
        }
        assertEquals(3, candidate!!.evidenceSessionIds.size)
        assertTrue(ReaderPreferenceContext.project(emptyList()).adoptedKeys.isEmpty())
    }

    @Test fun rejectionSuppressesBothChoicesForNinetyDaysAndExpiryStartsFresh() {
        val now = 20L
        val until = now + ReaderProfileRules.REJECTION_MILLIS
        val decision = ReaderPreferenceRegister.Decision(ReaderProfileStatus.REJECTED, mapOf("structure" to "bullets"), 10, now, until)
        for (choice in ReadingOutputStructure.entries) {
            val signal = ReaderPreferenceObservations.fromAccepted(request.copy(outputStructure = choice), true, "reader-1")!!
            assertNull(ReaderPreferenceObservations.record(null, decision, signal, until - 1))
            val fresh = ReaderPreferenceObservations.record(null, decision, signal, until)!!
            assertEquals(until, fresh.createdAt)
            assertFalse(fresh.canSuggest)
            assertEquals(listOf("reader-1"), fresh.evidenceSessionIds)
            assertNull(ReaderPreferenceObservations.record(null, ReaderPreferenceRegister.Decision(ReaderProfileStatus.CONFIRMED, decision.value, 10, now), signal, until))
        }
    }

    @Test fun oneShotUsesFixedHintOverridesOnlyStructureAndDoesNotAuditItAsAConfirmedPreference() {
        val registers = listOf("outputStructure" to "prose", "explanationDepth" to "brief").map { (key, choice) ->
            ReaderPreferenceRegister.decide(key, ReaderPreferenceRegister.Decision(ReaderProfileStatus.CONFIRMED,
                ReaderPreferenceVocabulary.value(key, choice)!!, 10, 20), "device")
        }
        val assembler = AiContextAssembler(readerPreferences = { ReaderPreferenceContext.project(registers) })
        val prepared = assembler.assemble(request)
        assertTrue(prepared.systemPrompt.contains("For this response only: Use bullet points"))
        assertFalse(prepared.systemPrompt.contains("Use connected prose."))
        assertEquals(listOf("explanationDepth"), prepared.adoptedPreferenceKeys)
        assertEquals(listOf("explanationDepth", "outputStructure"), assembler.assemble(request.copy(outputStructure = null)).adoptedPreferenceKeys)
        for (workload in listOf("reading.translate", "reading.wiki", "provider.test")) {
            assertFalse(assembler.assemble(request.copy(workload = workload)).systemPrompt.contains("For this response only:"))
        }
    }

    @Test fun acceptanceHappensOnceAfterValidationBeforeTransportEvenWithFallback() {
        val events = mutableListOf<String>()
        var attempts = 0
        val gateway = AiRequestGateway(registry, AiStreamTransport { _, _, _ ->
            events += "transport"
            if (++attempts == 1) throw AiTransportFailure("retry", true)
            AiTokenUsage(1, 1)
        }, preflight = AiRequestPreflight { events += "preflight" },
            acceptanceObserver = AiRequestAcceptanceObserver { _: AcceptedAiRequest -> events += "accepted" })
        run { gateway.execute(request) {} }
        assertEquals(listOf("preflight", "accepted", "transport", "preflight", "transport"), events)
    }

    @Test fun unconfiguredUnauthorizedEmptyUnknownPreflightOrAssemblyFailureNeverCollects() {
        var accepted = 0
        var calls = 0
        val transport = AiStreamTransport { _, _, _ -> calls++; AiTokenUsage(1, 1) }
        val observer = AiRequestAcceptanceObserver { _: AcceptedAiRequest -> accepted++ }
        for (invalid in listOf(request.copy(userAuthorized = false), request.copy(prompt = ""),
            request.copy(workload = "unknown"), request.copy(snapshot = request.snapshot.copy(selectionWithinBoundary = false)))) {
            assertFails { run { AiRequestGateway(registry, transport, acceptanceObserver = observer).execute(invalid) {} } }
        }
        assertFails { run { AiRequestGateway(AiProviderRegistry(emptyList()), transport, acceptanceObserver = observer).execute(request) {} } }
        assertFails { run { AiRequestGateway(registry, transport, preflight = AiRequestPreflight { error("stale") },
            acceptanceObserver = observer).execute(request) {} } }
        assertEquals(0, accepted)
        assertEquals(0, calls)
    }

    @Test fun cancellationBeforeAdmissionNeverCollectsButAnAdmittedFailedSendCountsOnce() {
        var accepted = 0
        val observer = AiRequestAcceptanceObserver { _: AcceptedAiRequest -> accepted++ }
        assertFailsWith<kotlin.coroutines.cancellation.CancellationException> {
            run { AiRequestGateway(registry, AiStreamTransport { _, _, _ -> error("must not send") },
                preflight = AiRequestPreflight { throw kotlin.coroutines.cancellation.CancellationException() },
                acceptanceObserver = observer).execute(request) {} }
        }
        assertEquals(0, accepted)
        assertFailsWith<AiTransportFailure> {
            run { AiRequestGateway(registry, AiStreamTransport { _, _, _ -> throw AiTransportFailure("failed", false) },
                acceptanceObserver = observer).execute(request) {} }
        }
        assertEquals(1, accepted)
    }

    private fun <T> run(block: suspend () -> T): T {
        var outcome: Result<T>? = null
        block.startCoroutine(object : Continuation<T> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(result: Result<T>) { outcome = result }
        })
        return checkNotNull(outcome).getOrThrow()
    }
}
