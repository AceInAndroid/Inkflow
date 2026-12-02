package com.aceinandroid.inkflow.core.ai

/** Detached local state. Opaque records round-trip but cannot participate in profile rules. */
class ReaderProfileRecord internal constructor(
    private val fields: Map<String, Any?>,
    val isSupported: Boolean,
) {
    val key: String get() = fields.getValue("key") as String
    val status: ReaderProfileStatus? get() = if (isSupported)
        ReaderProfileStatus.entries.single { it.id == fields["status"] } else null
    val confidence: Double? get() = if (isSupported) fields["confidence"] as Double else null
    val evidenceSessionIds: List<String> get() = if (isSupported)
        (fields["evidenceSessionIds"] as List<*>).map { it as String } else emptyList()
    val rejectedUntil: Long? get() = if (isSupported) fields["rejectedUntil"] as Long? else null
    val createdAt: Long? get() = if (isSupported) fields["createdAt"] as Long else null
    val updatedAt: Long? get() = if (isSupported) fields["updatedAt"] as Long else null
    val canSuggest: Boolean get() = status == ReaderProfileStatus.CANDIDATE &&
        confidence == 1.0 && evidenceSessionIds.isNotEmpty()

    /** Data only. A future typed context assembler must still validate the value vocabulary. */
    fun confirmedValueOrNull(): Map<String, Any?>? =
        if (status == ReaderProfileStatus.CONFIRMED) valueCopy() else null

    internal fun fieldsCopy(): Map<String, Any?> = ReaderProfileCodec.snapshot(fields)

    @Suppress("UNCHECKED_CAST")
    internal fun valueCopy(): Map<String, Any?> = fieldsCopy().getValue("value") as Map<String, Any?>
}

/**
 * Codec for already-parsed JSON fields, not a JSON parser, database row mapper or sync protocol.
 * Raw-byte limits and duplicate JSON keys belong to the caller's existing platform parser.
 */
object ReaderProfileCodec {
    const val KIND = "reader-profile"
    const val SCHEMA_VERSION = 1L
    const val MAX_BYTES = 16 * 1024
    const val MAX_NODES = 512
    const val MAX_DEPTH = 8
    const val MAX_MEMBERS = 128
    const val MAX_STRING_UNITS = 4096
    private val knownFields = setOf("kind", "schemaVersion", "key", "value", "status",
        "confidence", "evidenceSessionIds", "rejectedUntil", "createdAt", "updatedAt")

    fun decode(fields: Map<String, Any?>): ReaderProfileRecord {
        val copy = snapshot(fields).toMutableMap()
        for (name in listOf("kind", "key", "status")) {
            val text = copy[name] as? String
            require(text != null && text.isNotBlank() && text.length <= 128 &&
                text.none { it.code < 32 || it.code == 127 }) { "Invalid profile $name" }
        }
        val version = copy["schemaVersion"] as? Long
        require(version != null && version > 0) { "Invalid profile schema version" }
        val key = copy.getValue("key") as String
        val supported = copy["kind"] == KIND && version == SCHEMA_VERSION &&
            key in ReaderProfileRules.supportedKeys &&
            ReaderProfileStatus.entries.any { it.id == copy["status"] } && copy.keys == knownFields
        if (!supported) {
            // Missing fields on a recognized envelope are malformed, not a compatibility escape.
            if (copy["kind"] == KIND && version == SCHEMA_VERSION &&
                key in ReaderProfileRules.supportedKeys &&
                ReaderProfileStatus.entries.any { it.id == copy["status"] }) {
                require(copy.keys.containsAll(knownFields)) { "Missing profile fields" }
            }
            return ReaderProfileRecord(copy, false)
        }
        require(copy["value"] is Map<*, *>) { "Profile value must be a JSON object" }
        val confidence = (copy["confidence"] as? Number)?.toDouble()
        require(confidence != null && confidence.isFinite() && confidence in 0.0..1.0) {
            "Invalid profile confidence"
        }
        val sessions = copy["evidenceSessionIds"] as? List<*>
            ?: throw IllegalArgumentException("Invalid profile sessions")
        require(sessions.size <= ReaderProfileRules.REQUIRED_SESSIONS && sessions.all { it is String }) {
            "Invalid profile sessions"
        }
        val ids = sessions.map { it as String }
        ids.forEach(ReaderProfileRules::requireSessionId)
        require(ids.distinct().size == ids.size) { "Duplicate profile sessions" }
        val created = copy["createdAt"] as? Long
        val updated = copy["updatedAt"] as? Long
        require(created != null && updated != null && created >= 0 && updated >= created) {
            "Invalid profile timestamps"
        }
        if (copy["status"] == ReaderProfileStatus.REJECTED.id) {
            val until = copy["rejectedUntil"] as? Long
            require(until != null && until > updated) { "Invalid rejection expiry" }
        } else {
            require(copy["rejectedUntil"] == null) { "Unexpected rejection expiry" }
        }
        if (copy["status"] == ReaderProfileStatus.CONFIRMED.id) {
            require(confidence == 1.0 && ids.isNotEmpty()) { "Confirmed local profile needs evidence" }
        } else {
            require(confidence == ids.size.toDouble() / ReaderProfileRules.REQUIRED_SESSIONS ||
                (confidence == 1.0 && ids.isNotEmpty())) { "Invalid candidate evidence confidence" }
        }
        copy["confidence"] = confidence
        copy["evidenceSessionIds"] = ids.sorted()
        return ReaderProfileRecord(snapshot(copy), true)
    }

    fun encode(record: ReaderProfileRecord): Map<String, Any?> = record.fieldsCopy()

    /** Bounded detached JSON fields for native state envelopes; grants no profile authority. */
    @Suppress("UNCHECKED_CAST")
    fun snapshot(fields: Map<String, Any?>): Map<String, Any?> =
        Budget().copy(fields, 0) as Map<String, Any?>

    private class Budget {
        private var bytes = 0
        private var nodes = 0
        private fun consume(count: Int) {
            require(count <= MAX_BYTES - bytes) { "Reader profile exceeds byte limit" }
            bytes += count
        }
        private fun string(text: String): String {
            require(text.length <= MAX_STRING_UNITS) { "Reader profile string exceeds limit" }
            text.encodeToByteArray(throwOnInvalidSequence = true)
            consume(SkillCodec.quote(text).encodeToByteArray(throwOnInvalidSequence = true).size)
            return text
        }
        fun copy(value: Any?, depth: Int): Any? {
            require(depth <= MAX_DEPTH && ++nodes <= MAX_NODES) { "Reader profile structure exceeds limit" }
            return when (value) {
                null -> { consume(4); null }
                is String -> string(value)
                is Boolean -> { consume(if (value) 4 else 5); value }
                is Byte, is Short, is Int, is Long -> (value as Number).toLong().also {
                    consume(it.toString().length)
                }
                is Float, is Double -> (value as Number).toDouble().also {
                    require(it.isFinite()) { "Non-finite profile number" }
                    consume(it.toString().length)
                }
                is Map<*, *> -> {
                    require(value.size <= MAX_MEMBERS && value.keys.all { it is String && it.length <= 128 }) {
                        "Invalid reader profile object"
                    }
                    consume(2 + (value.size - 1).coerceAtLeast(0))
                    value.keys.map { it as String }.sorted().associateWith { key ->
                        string(key)
                        consume(1)
                        copy(value[key], depth + 1)
                    }
                }
                is List<*> -> {
                    require(value.size <= MAX_MEMBERS) { "Reader profile list exceeds limit" }
                    consume(2 + (value.size - 1).coerceAtLeast(0))
                    value.map { copy(it, depth + 1) }
                }
                else -> throw IllegalArgumentException("Non-JSON reader profile value")
            }
        }
    }
}
