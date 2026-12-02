package com.aceinandroid.inkflow.core.ai

/** An explicit format for one submitted response; never a confirmed global preference. */
enum class ReadingOutputStructure(val choice: String) { BULLETS("bullets"), PROSE("prose") }

/** Typed local behavioral signal. No prompt, answer, chat ID or source text is retained. */
data class ReaderPreferenceObservation(
    val requestId: String,
    val bookId: Long,
    val readingSessionId: String,
    val outputStructure: ReadingOutputStructure,
) {
    init {
        require(requestId.length in 1..128 && requestId.none { it.isWhitespace() || it.code < 32 || it.code == 127 })
        require(bookId > 0)
        ReaderProfileRules.requireSessionId(readingSessionId)
    }
    val key: String get() = "outputStructure"
    val value: Map<String, Any?> get() = ReaderPreferenceVocabulary.value(key, outputStructure.choice)!!
}

/** Called only at gateway acceptance. Native callers must supply an authenticated active reader ID. */
object ReaderPreferenceObservations {
    fun fromAccepted(request: AiRequest, enabled: Boolean, activeReadingSessionId: String?): ReaderPreferenceObservation? {
        if (!enabled || activeReadingSessionId == null || request.readingSessionId != activeReadingSessionId ||
            !request.userAuthorized || request.prompt.isBlank() || request.generationAuthorization != null ||
            request.workload !in setOf("reading.chat", "reading.explain")) return null
        val structure = request.outputStructure ?: return null
        val bookId = request.bookId?.takeIf { it > 0 } ?: return null
        return ReaderPreferenceObservation(request.id, bookId, activeReadingSessionId, structure)
    }

    fun record(candidate: ReaderProfileRecord?, decision: ReaderPreferenceRegister.Decision?,
        observation: ReaderPreferenceObservation, now: Long): ReaderProfileRecord? {
        require(now >= 0)
        // Rejection is key-wide, including conflicting format choices. Expiry starts fresh.
        if (decision != null && (decision.status == ReaderProfileStatus.CONFIRMED ||
                now < decision.rejectedUntil!!)) return null
        return ReaderProfileRules.recordEvidence(candidate, observation.key, observation.value,
            observation.readingSessionId, now, explicit = false)
    }
}
