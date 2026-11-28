package com.aceinandroid.inkflow.core.ai

import com.aceinandroid.inkflow.core.*
import kotlin.coroutines.*
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.*

class AiTransportAttemptTest {
    private val request = AiRequest("request", "reading.chat", ReadingContextSnapshot("Book", "Author", "Chapter"),
        "private prompt", userAuthorized = true)
    private val registry = AiProviderRegistry(listOf(RegisteredAiProvider("primary", "Primary",
        AiProviderConfig(model = "model", apiKey = "secret-one"), listOf("secret-one", "secret-two"))))
    private fun <T> run(block: suspend () -> T): T {
        var outcome: Result<T>? = null
        block.startCoroutine(object : Continuation<T> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(result: Result<T>) { outcome = result }
        })
        return checkNotNull(outcome).getOrThrow()
    }
    private val events = mutableListOf<AiTransportAttempt>()
    private val observer = AiTransportAttemptObserver(events::add)

    @Test fun successRecordsOneStartAndTerminalWithoutDuplicatingTokens() {
        val gateway = AiRequestGateway(registry, AiStreamTransport { _, _, emit -> emit("answer"); AiTokenUsage(7, 3) },
            attemptObserver = observer)
        val result = run { gateway.execute(request) {} }
        assertEquals(listOf(AiTransportAttemptStatus.STARTED, AiTransportAttemptStatus.SUCCEEDED), events.map { it.status })
        assertEquals(listOf(false, true), events.map { it.partialOutput })
        assertTrue(events.all { it.providerId == "primary" && it.model == "model" && it.ordinal == 1 })
        assertEquals(AiTokenUsage(7, 3), result.usage)
        assertEquals(1, result.attempts)
        assertFalse(events.toString().contains("private prompt"))
        assertFalse(events.toString().contains("secret-one"))
    }
    @Test fun retryKeepsActualProviderAndEachOrdinal() {
        var calls = 0
        val gateway = AiRequestGateway(registry, AiStreamTransport { _, _, _ ->
            if (++calls == 1) throw AiTransportFailure("private transport message", true, 503)
            AiTokenUsage(2, 1)
        }, attemptObserver = observer)
        assertEquals(2, run { gateway.execute(request) {} }.attempts)
        assertEquals(listOf(1, 1, 2, 2), events.map { it.ordinal })
        assertEquals(listOf(AiTransportAttemptStatus.STARTED, AiTransportAttemptStatus.TRANSPORT_FAILURE,
            AiTransportAttemptStatus.STARTED, AiTransportAttemptStatus.SUCCEEDED), events.map { it.status })
        assertFalse(events.toString().contains("private transport message"))
        assertEquals(503, events[1].httpStatus)
        assertEquals(true, events[1].retryable)
        assertNull(events.last().httpStatus)
    }
    @Test fun selectedProviderAndFourKeyAttemptLimitRemainUnchanged() {
        val routes = AiProviderRegistry(listOf(
            RegisteredAiProvider("selected", "Selected", AiProviderConfig(model = "main-model", apiKey = "key.1"),
                (1..5).map { "key.$it" }),
            RegisteredAiProvider("light", "Light", AiProviderConfig(model = "light-model", apiKey = "light-key"))),
            lightweightId = "light")
        var calls = 0
        val failing = AiRequestGateway(routes, AiStreamTransport { _, _, _ ->
            calls++; throw AiTransportFailure("temporary", true)
        }, attemptObserver = observer)
        assertFailsWith<AiTransportFailure> { run { failing.execute(request) {} } }
        assertEquals(4, calls)
        assertTrue(events.all { it.providerId == "selected" && it.model == "main-model" })
        assertEquals((1..4).toList(), events.filter { it.status == AiTransportAttemptStatus.STARTED }.map { it.ordinal })
        events.clear()
        val lightweight = AiRequestGateway(routes, AiStreamTransport { _, _, _ -> AiTokenUsage(5, 1) }, attemptObserver = observer)
        assertEquals("light", run { lightweight.execute(request.copy(workload = "reading.translate")) {} }.providerId)
        assertTrue(events.all { it.providerId == "light" && it.model == "light-model" && it.role == AiProviderRole.LIGHTWEIGHT })
    }

    @Test fun cancellationRecordsTerminalAndNeverRetries() {
        var calls = 0
        val gateway = AiRequestGateway(registry, AiStreamTransport { _, _, emit ->
            calls++; emit("partial"); throw CancellationException("stop")
        }, attemptObserver = observer)
        assertFailsWith<CancellationException> { run { gateway.execute(request) {} } }
        assertEquals(1, calls)
        assertEquals(AiTransportAttemptStatus.CANCELLED, events.last().status)
        assertTrue(events.last().partialOutput)
    }
    @Test fun partialTransportFailureRemainsSingleAttempt() {
        var calls = 0
        val gateway = AiRequestGateway(registry, AiStreamTransport { _, _, emit ->
            calls++; emit("partial"); throw AiTransportFailure("broken", true)
        }, attemptObserver = observer)
        assertFailsWith<AiTransportFailure> { run { gateway.execute(request) {} } }
        assertEquals(1, calls)
        assertEquals(AiTransportAttemptStatus.TRANSPORT_FAILURE, events.last().status)
        assertTrue(events.last().partialOutput)
    }
    @Test fun callbackFailureIncludingEmptyDeltaCannotBecomeTransportRetry() {
        var calls = 0
        val gateway = AiRequestGateway(registry, AiStreamTransport { _, _, emit ->
            calls++; emit(""); null
        }, attemptObserver = observer)
        assertFailsWith<AiTransportFailure> { run { gateway.execute(request) { throw AiTransportFailure("consumer", true) } } }
        assertEquals(1, calls)
        assertEquals(AiTransportAttemptStatus.CALLBACK_FAILURE, events.last().status)
        assertFalse(events.last().partialOutput)
    }
    @Test fun validationRejectionDoesNotCreateAttempt() {
        var calls = 0
        val gateway = AiRequestGateway(registry, AiStreamTransport { _, _, _ -> calls++; null },
            preflight = AiRequestPreflight { error("stale evidence") }, attemptObserver = observer)
        assertFailsWith<IllegalStateException> { run { gateway.execute(request) {} } }
        assertTrue(events.isEmpty())
        assertEquals(0, calls)
        assertFailsWith<IllegalArgumentException> { run { gateway.execute(request.copy(userAuthorized = false)) {} } }
        assertTrue(events.isEmpty())
    }
    @Test fun observerFailureDoesNotChangeSuccessOrProviderFailure() {
        val broken = AiTransportAttemptObserver { error("store unavailable") }
        val healthy = AiRequestGateway(registry, AiStreamTransport { _, _, _ -> AiTokenUsage(4, 2) }, attemptObserver = broken)
        assertEquals(AiTokenUsage(4, 2), run { healthy.execute(request) {} }.usage)
        var calls = 0
        val failing = AiRequestGateway(registry, AiStreamTransport { _, _, _ ->
            calls++; throw AiTransportFailure("not retryable", false)
        }, attemptObserver = broken)
        assertFailsWith<AiTransportFailure> { run { failing.execute(request) {} } }
        assertEquals(1, calls)
    }
    @Test fun assertionFromStartObserverCannotPreventTransport() {
        var calls = 0
        val gateway = AiRequestGateway(registry, AiStreamTransport { _, _, _ -> calls++; AiTokenUsage(3, 2) },
            attemptObserver = AiTransportAttemptObserver { if (it.status == AiTransportAttemptStatus.STARTED) throw AssertionError("diagnostic") })
        assertEquals(AiTokenUsage(3, 2), run { gateway.execute(request) {} }.usage)
        assertEquals(1, calls)
    }
    @Test fun assertionFromSuccessObserverCannotDiscardResponse() {
        val output = StringBuilder()
        val gateway = AiRequestGateway(registry, AiStreamTransport { _, _, emit -> emit("answer"); AiTokenUsage(3, 2) },
            attemptObserver = AiTransportAttemptObserver { if (it.status == AiTransportAttemptStatus.SUCCEEDED) throw AssertionError("diagnostic") })
        assertEquals(AiTokenUsage(3, 2), run { gateway.execute(request) { output.append(it) } }.usage)
        assertEquals("answer", output.toString())
    }
    @Test fun assertionFromFailureObserverCannotReplaceOriginalFailure() {
        val failure = AiTransportFailure("original", false)
        val gateway = AiRequestGateway(registry, AiStreamTransport { _, _, _ -> throw failure },
            attemptObserver = AiTransportAttemptObserver { if (it.status == AiTransportAttemptStatus.TRANSPORT_FAILURE) throw AssertionError("diagnostic") })
        assertSame(failure, assertFailsWith<AiTransportFailure> { run { gateway.execute(request) {} } })
    }
    @Test fun assertionFromCancelObserverCannotReplaceOriginalCancellation() {
        val cancel = CancellationException("original")
        val gateway = AiRequestGateway(registry, AiStreamTransport { _, _, _ -> throw cancel },
            attemptObserver = AiTransportAttemptObserver { if (it.status == AiTransportAttemptStatus.CANCELLED) throw AssertionError("diagnostic") })
        assertSame(cancel, assertFailsWith<CancellationException> { run { gateway.execute(request) {} } })
    }
    @Test fun otherRuntimeErrorsAreNeverSilentlySwallowed() {
        val fatal = Error("runtime failure")
        var calls = 0
        val gateway = AiRequestGateway(registry, AiStreamTransport { _, _, _ -> calls++; null },
            attemptObserver = AiTransportAttemptObserver { throw fatal })
        assertSame(fatal, assertFailsWith<Error> { run { gateway.execute(request) {} } })
        assertEquals(0, calls)
    }

    @Test fun unclassifiedFailureIsNotRetriedOrExposed() {
        val gateway = AiRequestGateway(registry, AiStreamTransport { _, _, _ -> error("private error") }, attemptObserver = observer)
        assertFailsWith<IllegalStateException> { run { gateway.execute(request) {} } }
        assertEquals(AiTransportAttemptStatus.FAILURE, events.last().status)
        assertFalse(events.toString().contains("private error"))
    }
}
