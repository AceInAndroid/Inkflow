package com.aceinandroid.inkflow.core.ai

/**
 * Pure proposals and bounded parsed-map interchange, not persistence, prompt or mutation authority.
 * Native callers own authorization, undo hash/TTL checks and durable retention of reset fences.
 */
object ReaderPreferenceRegister {
    const val KIND = "reader-preference-register"
    const val SCHEMA_VERSION = 1L

    /** Canonical lowercase ASCII identity; never normalized silently. No wall-clock meaning. */
    data class Revision(val counter: Long, val deviceId: String) : Comparable<Revision> {
        init {
            require(counter > 0) { "Invalid preference revision counter" }
            require(deviceId.matches(Regex("[a-z0-9][a-z0-9._-]{0,127}"))) {
                "Invalid preference revision device"
            }
        }
        override fun compareTo(other: Revision): Int =
            counter.compareTo(other.counter).takeIf { it != 0 } ?: deviceId.compareTo(other.deviceId)

        internal fun fields(): Map<String, Any?> = mapOf("counter" to counter, "deviceId" to deviceId)
    }

    enum class Operation(val id: String) { DECISION("decision"), RESET("reset") }

    /** Evidence-free effective state. Expiry belongs to the original decision, never its revision. */
    class Decision(
        val status: ReaderProfileStatus,
        value: Map<String, Any?>,
        val createdAt: Long,
        val decidedAt: Long,
        val rejectedUntil: Long? = null,
    ) {
        private val storedValue = ReaderProfileCodec.snapshot(value)
        val value: Map<String, Any?> get() = ReaderProfileCodec.snapshot(storedValue)
        init {
            require(status == ReaderProfileStatus.CONFIRMED || status == ReaderProfileStatus.REJECTED) {
                "Unsupported effective preference status"
            }
            require(createdAt >= 0 && decidedAt >= createdAt) { "Invalid preference decision time" }
            require(if (status == ReaderProfileStatus.REJECTED)
                rejectedUntil != null && rejectedUntil > decidedAt else rejectedUntil == null) {
                "Invalid preference rejection expiry"
            }
        }
        internal fun fields(): Map<String, Any?> = mapOf(
            "status" to status.id, "value" to value, "createdAt" to createdAt,
            "decidedAt" to decidedAt, "rejectedUntil" to rejectedUntil,
        )
    }

    /** Opaque records round-trip, but expose no executable operation, revision or effective state. */
    class Record internal constructor(
        private val fields: Map<String, Any?>,
        val isSupported: Boolean,
        val revision: Revision? = null,
        val operation: Operation? = null,
        val effective: Decision? = null,
        val acknowledgedReset: Revision? = null,
    ) {
        val key: String get() = fields.getValue("key") as String
        internal fun fieldsCopy(): Map<String, Any?> = ReaderProfileCodec.snapshot(fields)
    }

    private val requiredFields = setOf("kind", "schemaVersion", "key", "revision", "operation", "effective")
    private val decisionFields = setOf("status", "value", "createdAt", "decidedAt", "rejectedUntil")

    /** Caller parsers own duplicate JSON keys and raw input byte limits. */
    fun decode(fields: Map<String, Any?>): Record {
        val copy = ReaderProfileCodec.snapshot(fields)
        for (field in listOf("kind", "key")) {
            val text = copy[field] as? String
            require(text != null && text.isNotBlank() && text.length <= 128 &&
                text.none { it.code < 32 || it.code == 127 }) { "Invalid preference $field" }
        }
        val version = copy["schemaVersion"] as? Long
        require(version != null && version > 0) { "Invalid preference schema version" }
        if (copy["kind"] != KIND || version != SCHEMA_VERSION ||
            copy["key"] !in ReaderProfileRules.supportedKeys) return Record(copy, false)
        val operationId = copy["operation"] as? String
        require(operationId != null && operationId.isNotBlank() && operationId.length <= 128 &&
            operationId.none { it.code < 32 || it.code == 127 }) { "Invalid preference operation" }
        val operation = Operation.entries.singleOrNull { it.id == operationId } ?: return Record(copy, false)
        require(copy.keys.containsAll(requiredFields) &&
            copy.keys.all { it in requiredFields || it == "acknowledgedReset" }) { "Invalid preference fields" }
        val revision = revision(copy["revision"])
        val acknowledged = copy["acknowledgedReset"]?.let(::revision)
        require(acknowledged == null || acknowledged.counter < revision.counter) {
            "Reset acknowledgement must precede its operation"
        }
        val effective = if (operation == Operation.RESET) {
            require(copy["effective"] == null && acknowledged == null) { "Reset cannot carry a decision" }
            null
        } else decision(copy["effective"])
        return Record(copy, true, revision, operation, effective, acknowledged)
    }

    fun encode(record: Record): Map<String, Any?> = record.fieldsCopy()

    /** Only complete known envelopes participate; preserve opaque inputs separately. */
    fun merge(current: Record, incoming: Record): Record {
        requireKnown(current); requireKnown(incoming)
        require(current.key == incoming.key) { "Different preference keys" }
        if (current.revision == incoming.revision) {
            require(current.operation == incoming.operation &&
                current.acknowledgedReset == incoming.acknowledgedReset &&
                current.effective?.fields() == incoming.effective?.fields()) { "Conflicting preference revision" }
            return current
        }
        val records = listOf(current, incoming)
        // A decision carries the fence it acknowledged, including after the reset itself loses.
        val fence = records.mapNotNull {
            if (it.operation == Operation.RESET) it.revision else it.acknowledgedReset
        }.maxOrNull()
        val eligible = records.filter {
            it.operation == Operation.RESET || fence == null ||
                (it.acknowledgedReset != null && it.acknowledgedReset >= fence &&
                    it.revision!!.counter > fence.counter)
        }
        // A reset's counter wins before the device tie-break, even against a later device ID.
        return eligible.maxWithOrNull(compareBy<Record> { it.revision!!.counter }
            .thenBy { if (it.operation == Operation.RESET) 1 else 0 }
            .thenBy { it.revision!!.deviceId })!!
    }

    fun decide(key: String, effective: Decision, deviceId: String,
               observed: List<Record> = emptyList(), acknowledgedReset: Revision? = null,
               observedCounter: Long = 0): Record {
        requireObserved(key, observed)
        val fence = observed.mapNotNull {
            if (it.operation == Operation.RESET) it.revision else it.acknowledgedReset
        }.maxOrNull()
        require(fence == null || acknowledgedReset != null && acknowledgedReset >= fence) {
            "Decision must acknowledge the observed reset"
        }
        return create(key, next(deviceId, observed, acknowledgedReset, observedCounter), Operation.DECISION,
            effective, acknowledgedReset)
    }

    fun reset(key: String, deviceId: String, observed: List<Record> = emptyList(),
              observedCounter: Long = 0): Record {
        requireObserved(key, observed)
        return create(key, next(deviceId, observed, observedCounter = observedCounter), Operation.RESET, null, null)
    }

    /** A proposal only: caller must verify the authorized action's current hash and undo lifetime. */
    fun undo(current: Record, previous: Record?, deviceId: String,
             observed: List<Record> = emptyList(), observedCounter: Long = 0): Record {
        val all = observed + listOfNotNull(current, previous)
        requireObserved(current.key, all)
        val effective = previous?.effective ?: return reset(current.key, deviceId, all, observedCounter)
        val fence = all.mapNotNull {
            if (it.operation == Operation.RESET) it.revision else it.acknowledgedReset
        }.maxOrNull()
        return decide(current.key, effective, deviceId, all, fence, observedCounter)
    }

    private fun create(key: String, revision: Revision, operation: Operation,
                       effective: Decision?, acknowledgedReset: Revision?): Record = decode(mapOf(
        "kind" to KIND, "schemaVersion" to SCHEMA_VERSION, "key" to key,
        "revision" to revision.fields(), "operation" to operation.id,
        "effective" to effective?.fields(), "acknowledgedReset" to acknowledgedReset?.fields(),
    ))

    private fun next(deviceId: String, observed: List<Record>, acknowledged: Revision? = null,
        observedCounter: Long = 0): Revision {
        require(observedCounter >= 0) { "Invalid observed preference counter" }
        val ceiling = maxOf(observed.maxOfOrNull { it.revision!!.counter } ?: 0,
            acknowledged?.counter ?: 0, observedCounter)
        require(ceiling < Long.MAX_VALUE) { "Preference revision counter exhausted" }
        return Revision(ceiling + 1, deviceId)
    }

    private fun requireObserved(key: String, observed: List<Record>) {
        require(key in ReaderProfileRules.supportedKeys) { "Unsupported preference key" }
        observed.forEach { requireKnown(it); require(it.key == key) { "Different preference keys" } }
    }

    private fun requireKnown(record: Record) = require(record.isSupported) { "Opaque preference register" }

    private fun revision(raw: Any?): Revision {
        val fields = raw as? Map<*, *> ?: throw IllegalArgumentException("Invalid preference revision")
        require(fields.keys == setOf("counter", "deviceId")) { "Invalid preference revision fields" }
        return Revision(fields["counter"] as? Long ?: throw IllegalArgumentException("Invalid revision counter"),
            fields["deviceId"] as? String ?: throw IllegalArgumentException("Invalid revision device"))
    }

    @Suppress("UNCHECKED_CAST")
    private fun decision(raw: Any?): Decision {
        val fields = raw as? Map<*, *> ?: throw IllegalArgumentException("Missing effective decision")
        require(fields.keys == decisionFields) { "Invalid effective decision fields" }
        val status = ReaderProfileStatus.entries.singleOrNull { it.id == fields["status"] }
            ?: throw IllegalArgumentException("Invalid effective decision status")
        val value = fields["value"] as? Map<String, Any?>
            ?: throw IllegalArgumentException("Invalid effective decision value")
        val created = fields["createdAt"] as? Long ?: throw IllegalArgumentException("Invalid decision creation time")
        val decided = fields["decidedAt"] as? Long ?: throw IllegalArgumentException("Invalid decision time")
        val until = fields["rejectedUntil"]
        require(until == null || until is Long) { "Invalid rejection expiry type" }
        return Decision(status, value, created, decided, until as Long?)
    }
}
