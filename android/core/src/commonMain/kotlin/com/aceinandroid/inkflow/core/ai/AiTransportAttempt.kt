package com.aceinandroid.inkflow.core.ai

/** Local metadata only. Never add request/config/body/error text to this observation. */
enum class AiTransportAttemptStatus { STARTED, SUCCEEDED, TRANSPORT_FAILURE, CANCELLED, CALLBACK_FAILURE, FAILURE }

data class AiTransportAttempt(
    val requestId: String,
    val workload: String,
    val role: AiProviderRole,
    val providerId: String,
    val model: String,
    val ordinal: Int,
    val status: AiTransportAttemptStatus,
    val partialOutput: Boolean,
    val bookId: Long? = null,
    val taskId: String? = null,
    val httpStatus: Int? = null,
    val retryable: Boolean? = null,
    val adoptedPreferenceKeys: List<String> = emptyList(),
)

/** Synchronous best-effort sink: it cannot authorize work or control retry policy. */
fun interface AiTransportAttemptObserver {
    fun observe(attempt: AiTransportAttempt)
}
