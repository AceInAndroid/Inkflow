package com.aceinandroid.inkflow.core.ai

enum class ReaderProfileStatus(val id: String) {
    CANDIDATE("candidate"), CONFIRMED("confirmed"), REJECTED("rejected")
}

/** A local decision, not a grant of database, task or model authority. */
enum class ReaderProfileDecision { CONFIRM, REJECT, UNCONFIRM }

/**
 * Pure local rules. Callers must authenticate reading-session identity, gate collection on
 * Beta, and commit state plus undo journal through the existing authorized action boundary.
 */
object ReaderProfileRules {
    const val REQUIRED_SESSIONS = 3
    const val REJECTION_MILLIS = 90L * 24 * 60 * 60 * 1000
    val supportedKeys: Set<String> get() = setOf(
        "explanationDepth", "explanationOrder", "teachingStyle",
        "outputStructure", "interruptionTolerance",
    )

    fun recordEvidence(
        current: ReaderProfileRecord?,
        key: String,
        value: Map<String, Any?>,
        readingSessionId: String,
        now: Long,
        explicit: Boolean = false,
    ): ReaderProfileRecord {
        require(key in supportedKeys) { "Unknown reader profile key" }
        require(now >= 0) { "Invalid reader profile clock" }
        requireSessionId(readingSessionId)
        current?.let {
            require(it.isSupported && it.key == key) { "Unsupported or different reader profile" }
            require(now >= it.updatedAt!!) { "Reader profile clock moved backwards" }
        }
        // Validate and detach even suppressed input; caller-owned maps never become state.
        val incoming = ReaderProfileCodec.decode(mapOf(
            "kind" to ReaderProfileCodec.KIND,
            "schemaVersion" to ReaderProfileCodec.SCHEMA_VERSION,
            "key" to key,
            "value" to value,
            "status" to ReaderProfileStatus.CANDIDATE.id,
            "confidence" to if (explicit) 1.0 else 1.0 / REQUIRED_SESSIONS,
            "evidenceSessionIds" to listOf(readingSessionId),
            "rejectedUntil" to null,
            "createdAt" to (current?.createdAt ?: now),
            "updatedAt" to now,
        ))
        if (current == null) return incoming
        // Evidence cannot silently overwrite or demote a confirmed preference.
        if (current.status == ReaderProfileStatus.CONFIRMED) return current
        if (current.status == ReaderProfileStatus.REJECTED) {
            if (now < current.rejectedUntil!!) return current
            // Expiry starts a fresh observation window, including for the same value.
            return incoming
        }
        if (current.valueCopy() != incoming.valueCopy()) return incoming
        val sessions = (current.evidenceSessionIds + readingSessionId).distinct()
            .take(REQUIRED_SESSIONS).sorted()
        val confidence = if (explicit || current.canSuggest) 1.0
            else sessions.size.toDouble() / REQUIRED_SESSIONS
        if (sessions == current.evidenceSessionIds && confidence == current.confidence) return current
        return ReaderProfileCodec.decode(incoming.fieldsCopy() + mapOf(
            "evidenceSessionIds" to sessions,
            "confidence" to confidence,
        ))
    }

    /** Explicit caller decisions still require the native transactional authorization gate. */
    fun decide(current: ReaderProfileRecord, decision: ReaderProfileDecision, now: Long): ReaderProfileRecord {
        require(current.isSupported) { "Unsupported reader profile" }
        require(now >= current.updatedAt!!) { "Reader profile clock moved backwards" }
        val changes: Map<String, Any?> = when (decision) {
            ReaderProfileDecision.CONFIRM -> {
                require(current.canSuggest) { "Only a ready candidate can be confirmed" }
                mapOf("status" to ReaderProfileStatus.CONFIRMED.id, "confidence" to 1.0,
                    "rejectedUntil" to null)
            }
            ReaderProfileDecision.REJECT -> {
                require(current.status != ReaderProfileStatus.REJECTED) { "Already rejected" }
                require(now <= Long.MAX_VALUE - REJECTION_MILLIS) { "Rejection clock overflow" }
                mapOf("status" to ReaderProfileStatus.REJECTED.id, "rejectedUntil" to now + REJECTION_MILLIS)
            }
            ReaderProfileDecision.UNCONFIRM -> {
                require(current.status == ReaderProfileStatus.CONFIRMED) { "Only confirmation can be revoked" }
                mapOf("status" to ReaderProfileStatus.CANDIDATE.id, "rejectedUntil" to null)
            }
        }
        return ReaderProfileCodec.decode(current.fieldsCopy() + changes + ("updatedAt" to now))
    }

    internal fun requireSessionId(id: String) {
        require(id.length in 1..128 && id.none { it.isWhitespace() || it.code < 32 || it.code == 127 }) {
            "Invalid reading session ID"
        }
    }
}
