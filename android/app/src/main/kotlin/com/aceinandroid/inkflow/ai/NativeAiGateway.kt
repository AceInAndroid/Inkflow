package com.aceinandroid.inkflow.ai

import android.content.Context
import com.aceinandroid.inkflow.core.ai.*

/** Shared native entry point for explicit chat, translation and durable book tasks. */
class NativeAiGateway(private val context: Context, private val bookStore: com.aceinandroid.inkflow.BookStore? = null) {
    private val store = NativeAiStore(context)
    private val attempts = NativeAiAttemptJournal(context)
    suspend fun testProvider(provider: RegisteredAiProvider): AiRequestResult {
        val request = AiRequest(java.util.UUID.randomUUID().toString(), "provider.test",
            com.aceinandroid.inkflow.core.ReadingContextSnapshot("", "", ""), "Reply OK", userAuthorized = true)
        val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            AiRequestGateway(AiProviderRegistry(listOf(provider)), NativeAiClient(), attemptObserver = attempts.observer())
                .execute(request) { }
        }
        store.recordUsage(request, result)
        return result
    }
    suspend fun execute(request: AiRequest, onDelta: suspend (String) -> Unit): AiRequestResult =
        executeWithEvents(request, {}, onDelta)

    suspend fun executeWithEvents(request: AiRequest, onEvent: suspend (AiResponseEvent) -> Unit,
                                  onDelta: suspend (String) -> Unit): AiRequestResult {
        require(request.userAuthorized) { "Explicit user action required" }
        request.bookViewAuthorization?.validate(request)
        request.generationAuthorization?.validate(request)
        val localBookId = request.bookId
        val localStore = bookStore
        val validator = localStore?.let(::NativeAiRequestValidator)
        require(request.generationAuthorization == null || validator != null) { "Generation requires the task's BookStore" }
        try {
            onEvent(AiResponseEvent.Status(AiExecutionStage.READING_MATERIALS))
            val localContext = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                validator?.validateGeneration(request)
                validator?.context(request).orEmpty()
            }
            // Rebuild from verified persisted material; arbitrary caller text is not Evidence.
            val bounded = request.copy(bookContext = localContext)
            onEvent(AiResponseEvent.Status(AiExecutionStage.CONTEXT_READY))
            val answer = StringBuilder()
            onEvent(AiResponseEvent.Status(AiExecutionStage.GENERATING))
            val preflight = AiRequestPreflight { candidate ->
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    if (validator != null) validator.validate(candidate)
                    else require(candidate.generationAuthorization == null && candidate.bookContext.isEmpty())
                }
            }
            // Keep the synchronous, ordered diagnostic writes off the caller's UI thread.
            // Cancellation records its terminal observation inline before leaving this IO context.
            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                AiRequestGateway(store.loadRegistry(), NativeAiClient(), AiContextAssembler(store.skills(), readerPreferences = {
                    if (store.readingPreferencesEnabled() && localStore != null)
                        NativeReadingActions(localStore).readerPreferences.contextProjection()
                    else ReaderPreferenceContext.project(emptyList())
                }), preflight, attempts.observer(), acceptanceObserver = localStore?.let {
                    NativeReaderPreferenceObserver(it, store::readingPreferencesEnabled) {
                        com.aceinandroid.inkflow.NativeProgressIdentity.getOrCreate(context)
                    }
                })
                    .execute(bounded) { delta ->
                        answer.append(delta)
                        onDelta(delta)
                        onEvent(AiResponseEvent.TextDelta(delta))
                    }
            }
            store.recordUsage(request, result)
            // Only citations from the bounded persisted pack are eligible. Re-read the actual
            // book before publishing links, so stale/imported/forged source rows cannot navigate.
            onEvent(AiResponseEvent.Status(AiExecutionStage.VALIDATING_SOURCES))
            val cited = AiCitationMarkers.referenced(answer.toString(), localContext.flatMap { it.citations })
            val verified = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                if (localStore == null || localBookId == null) emptyList() else {
                    val resolver = NativeBookSourceResolver(localStore)
                    cited.filter { citation -> citation.bookId == localBookId && resolver.resolve(
                        localBookId, citation.source, request.snapshot, request.bookViewAuthorization) != null }
                }
            }
            verified.forEach { onEvent(AiResponseEvent.Citation(it)) }
            onEvent(AiResponseEvent.Finished(result))
            return result
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            onEvent(AiResponseEvent.Stopped)
            throw cancel
        } catch (failure: Exception) {
            onEvent(AiResponseEvent.Failed)
            throw failure
        }
    }

    /**
     * Unified Claude Code / Codex style multi-step Agent turn entry point.
     * Injects compact <local_memory_index>, executes sandboxed local tools inside ReadingAgentLoop,
     * validates all citations against the actual book boundary, and records token usage/attempts.
     */
    suspend fun executeAgentTurn(
        request: AiRequest,
        onEvent: suspend (AiResponseEvent) -> Unit,
        onDelta: suspend (String) -> Unit,
        transportOverride: AgentTurnTransport? = null,
    ): AgentLoopResult {
        require(request.userAuthorized) { "Explicit user action required" }
        require(request.id.isNotBlank() && request.prompt.isNotBlank())
        request.bookViewAuthorization?.validate(request)
        require(request.generationAuthorization == null) { "Use executeWithEvents for batch generation tasks" }

        val localBookId = request.bookId
        val localStore = bookStore
        val validator = localStore?.let(::NativeAiRequestValidator)
        val memoryStore = NativeLocalMemoryStore(context, localStore)
        val workload = AiWorkloads.registered[request.workload] ?: error("Unknown AI workload")

        try {
            onEvent(AiResponseEvent.Status(AiExecutionStage.READING_MATERIALS))
            val memoryIndex = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                memoryStore.buildMemoryIndex(localBookId, request.snapshot, request.bookViewAuthorization, request.preferChinese)
            }
            val bounded = request.copy(bookContext = emptyList(), memoryIndex = memoryIndex)
            val assembler = AiContextAssembler(store.skills(), readerPreferences = {
                if (store.readingPreferencesEnabled() && localStore != null) {
                    NativeReadingActions(localStore).readerPreferences.contextProjection()
                } else ReaderPreferenceContext.project(emptyList())
            })
            val prepared = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                validator?.validate(bounded)
                assembler.assemble(bounded)
            }

            val candidates = store.loadRegistry().candidates(workload.role)
                .filter { request.requiredProviderId == null || it.first == request.requiredProviderId }
                .take(4)
            check(candidates.isNotEmpty()) { "AI provider is not configured" }
            val (providerId, config) = candidates.first()

            onEvent(AiResponseEvent.Status(AiExecutionStage.CONTEXT_READY))
            val executor = NativeReadingToolExecutor(
                context = context,
                store = localStore,
                bookId = localBookId,
                snapshot = request.snapshot,
                viewAuthorization = request.bookViewAuthorization,
                preferChinese = request.preferChinese,
            )
            val tools = if (request.workload == "reading.translate") emptyList() else ReadingAgentToolCatalog.defaultTools
            val transport = transportOverride ?: NativeAiClient()
            val attemptObserver = attempts.observer()

            fun observe(status: AiTransportAttemptStatus, hasOutput: Boolean, failure: AiTransportFailure? = null) {
                try {
                    attemptObserver.observe(
                        AiTransportAttempt(
                            requestId = request.id,
                            workload = workload.id,
                            role = workload.role,
                            providerId = providerId,
                            model = config.model,
                            ordinal = 1,
                            status = status,
                            partialOutput = hasOutput,
                            bookId = localBookId,
                            httpStatus = failure?.httpStatus,
                            retryable = failure?.retryable,
                            adoptedPreferenceKeys = prepared.adoptedPreferenceKeys,
                        ),
                    )
                } catch (_: Exception) {
                } catch (_: AssertionError) {
                }
            }

            var streamedAny = false
            observe(AiTransportAttemptStatus.STARTED, false)
            val loopResult = try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    ReadingAgentLoop(transport, executor).run(
                        config = config,
                        systemPrompt = prepared.systemPrompt,
                        history = prepared.history,
                        userPrompt = request.prompt,
                        tools = tools,
                        preferChinese = request.preferChinese,
                        onEvent = onEvent,
                        onTextDelta = { delta ->
                            streamedAny = true
                            onDelta(delta)
                        },
                    )
                }
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                observe(AiTransportAttemptStatus.CANCELLED, streamedAny)
                throw cancel
            } catch (failure: AiTransportFailure) {
                observe(AiTransportAttemptStatus.TRANSPORT_FAILURE, streamedAny, failure)
                throw failure
            } catch (failure: Exception) {
                observe(AiTransportAttemptStatus.FAILURE, streamedAny)
                throw failure
            }
            observe(AiTransportAttemptStatus.SUCCEEDED, loopResult.finalText.isNotEmpty())

            val requestResult = AiRequestResult(providerId, config.model, loopResult.usage, loopResult.steps)
            store.recordUsage(request, requestResult)
            onEvent(AiResponseEvent.Status(AiExecutionStage.VALIDATING_SOURCES))
            val referenced = AiCitationMarkers.referenced(loopResult.finalText, loopResult.citations)
            val finalCitations = (referenced + loopResult.citations).distinctBy { it.id }
            onEvent(AiResponseEvent.Finished(requestResult))
            return loopResult.copy(citations = finalCitations)
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            onEvent(AiResponseEvent.Stopped)
            throw cancel
        } catch (failure: Exception) {
            onEvent(AiResponseEvent.Failed)
            throw failure
        }
    }
}
