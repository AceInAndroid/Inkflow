package com.aceinandroid.inkflow.core.ai

import com.aceinandroid.inkflow.core.ai.ReaderPreferenceRegister.Decision
import com.aceinandroid.inkflow.core.ai.ReaderPreferenceRegister.Operation
import com.aceinandroid.inkflow.core.ai.ReaderPreferenceRegister.Record
import com.aceinandroid.inkflow.core.ai.ReaderPreferenceRegister.Revision
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ReaderPreferenceRegisterTest {
    private val key = "explanationDepth"
    private fun effective(status: String = "confirmed", value: Map<String, Any?> = mapOf("depth" to "brief"),
                          created: Long = 10, decided: Long = 20, until: Long? = null): Map<String, Any?> = mapOf(
        "status" to status, "value" to value, "createdAt" to created,
        "decidedAt" to decided, "rejectedUntil" to until,
    )
    private fun fields(counter: Long = 1, device: String = "device-a", operation: String = "decision",
                       decision: Map<String, Any?>? = effective(), ack: Revision? = null): Map<String, Any?> = mapOf(
        "kind" to ReaderPreferenceRegister.KIND, "schemaVersion" to 1L, "key" to key,
        "revision" to mapOf("counter" to counter, "deviceId" to device), "operation" to operation,
        "effective" to decision,
        "acknowledgedReset" to ack?.let { mapOf("counter" to it.counter, "deviceId" to it.deviceId) },
    )
    private fun record(counter: Long = 1, device: String = "device-a", operation: String = "decision",
                       decision: Map<String, Any?>? = effective(), ack: Revision? = null): Record =
        ReaderPreferenceRegister.decode(fields(counter, device, operation, decision, ack))
    private fun reset(counter: Long = 5, device: String = "device-a"): Record =
        record(counter, device, "reset", null)
    private fun mergeBoth(a: Record, b: Record, expected: Record) {
        assertSame(expected, ReaderPreferenceRegister.merge(a, b))
        assertSame(expected, ReaderPreferenceRegister.merge(b, a))
    }

    @Test fun revisionsArePositiveCanonicalBoundedAndOrderedWithoutSubtraction() {
        assertTrue(Revision(Long.MAX_VALUE, "a") > Revision(1, "z"))
        assertTrue(Revision(2, "a") > Revision(1, "z"))
        assertTrue(Revision(2, "b") > Revision(2, "a"))
        Revision(1, "a".repeat(128))
        for (counter in listOf(0L, -1L, Long.MIN_VALUE)) {
            assertFailsWith<IllegalArgumentException> { Revision(counter, "a") }
        }
        for (device in listOf("", "Device-a", " a", "a ", ".", "..", "a/b", "a\nb", "设备", "a".repeat(129))) {
            assertFailsWith<IllegalArgumentException> { Revision(1, device) }
        }
    }

    @Test fun everySupportedKeyAndBothOperationsRoundTrip() {
        for (supported in ReaderProfileRules.supportedKeys) {
            for (source in listOf(fields(), fields(operation = "reset", decision = null))) {
                val envelope = source + ("key" to supported)
                val record = ReaderPreferenceRegister.decode(envelope)
                assertTrue(record.isSupported)
                assertEquals(envelope, ReaderPreferenceRegister.encode(record))
                assertEquals(supported, record.key)
                assertEquals(Revision(1, "device-a"), record.revision)
            }
        }
        val noAck = ReaderPreferenceRegister.decode(fields() - "acknowledgedReset")
        assertNull(noAck.acknowledgedReset)
        assertSame(noAck, ReaderPreferenceRegister.merge(noAck, record()))
        assertEquals(ReaderPreferenceRegister.encode(record()),
            ReaderPreferenceRegister.encode(ReaderPreferenceRegister.merge(record(), noAck)))
    }

    @Test fun decisionOrderingUsesCounterThenDeviceAndEqualRevisionIsIdempotent() {
        val first = record(2, "z")
        val newer = record(3, "a")
        mergeBoth(first, newer, newer)
        val deviceWinner = record(3, "z", decision = effective("rejected", until = 30))
        mergeBoth(newer, deviceWinner, deviceWinner)
        assertSame(newer, ReaderPreferenceRegister.merge(newer, record(3, "a")))
    }

    @Test fun resetWinsEqualCountersAndAllUnacknowledgedDecisionsEvenFutureCounters() {
        val reset = reset()
        for (counter in listOf(1L, 5L, 6L, Long.MAX_VALUE)) {
            mergeBoth(reset, record(counter, "z"), reset)
        }
        val tiedReset = reset(device = "z")
        mergeBoth(reset, tiedReset, tiedReset)
        mergeBoth(reset, record(10, ack = Revision(4, "z")), reset)
    }

    @Test fun onlyNewerDecisionsAcknowledgingAtLeastTheResetCanPass() {
        val reset = reset()
        val accepted = record(6, ack = Revision(5, "device-a"))
        mergeBoth(reset, accepted, accepted)
        val acknowledgesLaterReset = record(9, ack = Revision(7, "z"))
        mergeBoth(reset, acknowledgesLaterReset, acknowledgesLaterReset)
        // Same counter, but a lower reset device is still an insufficient acknowledgement.
        val laterDeviceReset = reset(5, "z")
        mergeBoth(laterDeviceReset, record(6, ack = Revision(5, "a")), laterDeviceReset)
    }

    @Test fun acknowledgedFenceSurvivesLaterMergeWithAnUnacknowledgedDecision() {
        val acknowledged = record(6, ack = Revision(5, "a"))
        mergeBoth(acknowledged, record(100), acknowledged)
        val newer = record(7, ack = Revision(5, "b"))
        mergeBoth(acknowledged, newer, newer)
    }

    @Test fun exactRevisionConflictingPayloadAlwaysFailsBeforeTieRules() {
        val original = record()
        val conflicts = listOf(
            fields(decision = effective(value = mapOf("depth" to "detailed"))),
            fields(decision = effective(decided = 21)),
            fields(operation = "reset", decision = null),
        )
        for (conflict in conflicts) {
            val incoming = ReaderPreferenceRegister.decode(conflict)
            assertFailsWith<IllegalArgumentException> { ReaderPreferenceRegister.merge(original, incoming) }
            assertFailsWith<IllegalArgumentException> { ReaderPreferenceRegister.merge(incoming, original) }
        }
        assertFailsWith<IllegalArgumentException> {
            ReaderPreferenceRegister.merge(record(6, ack = Revision(4, "a")), record(6, ack = Revision(5, "a")))
        }
    }

    @Test fun explicitOperationsAllocateAboveEveryObservedRevisionAndAcknowledgement() {
        val observed = listOf(record(2), record(20, "z"), reset(15))
        val decision = Decision(ReaderProfileStatus.CONFIRMED, mapOf("depth" to "brief"), 10, 20)
        assertFailsWith<IllegalArgumentException> {
            ReaderPreferenceRegister.decide(key, decision, "a", observed)
        }
        val next = ReaderPreferenceRegister.decide(key, decision, "a", observed, Revision(30, "b"))
        assertEquals(Revision(31, "a"), next.revision)
        assertEquals(Revision(30, "b"), next.acknowledgedReset)
        assertEquals(Revision(21, "a"), ReaderPreferenceRegister.reset(key, "a", observed).revision)
        assertEquals(Revision(1, "a"), ReaderPreferenceRegister.reset(key, "a").revision)
        assertFailsWith<IllegalArgumentException> {
            ReaderPreferenceRegister.decide(key, decision, "a", listOf(reset(5, "z")), Revision(5, "a"))
        }
    }

    @Test fun resetFenceMergeIsAssociativeAcrossDistinctRevisionsAndArrivalOrders() {
        val samples = listOf(reset(1, "a"), reset(3, "b"), reset(5, "a"),
            record(2, "a"), record(4, "a"), record(6, "a"),
            record(2, "b", ack = Revision(1, "a")),
            record(4, "b", ack = Revision(1, "a")),
            record(6, "b", ack = Revision(3, "b")),
            record(7, "a", ack = Revision(5, "a")))
        for (a in samples) for (b in samples) for (c in samples) {
            val left = ReaderPreferenceRegister.merge(ReaderPreferenceRegister.merge(a, b), c)
            val right = ReaderPreferenceRegister.merge(a, ReaderPreferenceRegister.merge(b, c))
            assertEquals(ReaderPreferenceRegister.encode(left), ReaderPreferenceRegister.encode(right))
            assertEquals(ReaderPreferenceRegister.encode(left), ReaderPreferenceRegister.encode(
                ReaderPreferenceRegister.merge(c, ReaderPreferenceRegister.merge(b, a))))
        }
    }

    @Test fun undoRestoresExpiredRejectionVerbatimWithFreshRevisionAndNoClockRenewal() {
        val previous = record(1, decision = effective("rejected", until = 30))
        val confirmed = record(100)
        val undone = ReaderPreferenceRegister.undo(confirmed, previous, "b", listOf(record(200)))
        assertEquals(Revision(201, "b"), undone.revision)
        assertEquals(ReaderPreferenceRegister.encode(previous)["effective"],
            ReaderPreferenceRegister.encode(undone)["effective"])
        assertEquals(30L, undone.effective!!.rejectedUntil)
        assertEquals(20L, undone.effective.decidedAt)
        assertEquals(ReaderProfileStatus.REJECTED, undone.effective.status)
        mergeBoth(confirmed, undone, undone)
        assertEquals(ReaderPreferenceRegister.encode(undone),
            ReaderPreferenceRegister.encode(ReaderPreferenceRegister.decode(ReaderPreferenceRegister.encode(undone))))
    }

    @Test fun undoResetAcknowledgesItsFenceAndUndoRejectionRestoresConfirmation() {
        val confirmed = record()
        val reset = reset()
        val undone = ReaderPreferenceRegister.undo(reset, confirmed, "b")
        assertEquals(Revision(6, "b"), undone.revision)
        assertEquals(reset.revision, undone.acknowledgedReset)
        mergeBoth(reset, undone, undone)
        val rejection = record(10, decision = effective("rejected", until = 30))
        val restored = ReaderPreferenceRegister.undo(rejection, confirmed, "b")
        assertEquals(ReaderProfileStatus.CONFIRMED, restored.effective!!.status)
        assertNull(restored.effective.rejectedUntil)
        assertEquals(ReaderPreferenceRegister.encode(confirmed)["effective"],
            ReaderPreferenceRegister.encode(restored)["effective"])
    }

    @Test fun undoAbsenceOrResetCreatesANewResetInsteadOfDeletingAFence() {
        for (previous in listOf(null, reset(2))) {
            val undone = ReaderPreferenceRegister.undo(record(10), previous, "b")
            assertEquals(Revision(11, "b"), undone.revision)
            assertEquals(Operation.RESET, undone.operation)
            assertNull(undone.effective)
            assertNull(undone.acknowledgedReset)
        }
    }

    @Test fun unknownDiscriminatorsRoundTripOpaqueAndCannotExecute() {
        val variants = listOf(fields() + ("kind" to "future-register"), fields() + ("schemaVersion" to 2L),
            fields() + ("key" to "futurePreference"), fields(operation = "future-operation"),
            (fields() + ("kind" to "future-register")) - "operation",
            (fields() + ("schemaVersion" to 2L)) - "operation",
            (fields() + ("key" to "futurePreference")) - "operation")
        for (variant in variants) {
            val withFuture = variant + ("future" to mapOf("nested" to listOf("preserve", 7L)))
            val opaque = ReaderPreferenceRegister.decode(withFuture)
            assertFalse(opaque.isSupported)
            assertEquals(withFuture, ReaderPreferenceRegister.encode(opaque))
            assertNull(opaque.revision); assertNull(opaque.operation)
            assertNull(opaque.effective); assertNull(opaque.acknowledgedReset)
            assertFailsWith<IllegalArgumentException> { ReaderPreferenceRegister.merge(record(), opaque) }
            assertFailsWith<IllegalArgumentException> { ReaderPreferenceRegister.merge(opaque, record()) }
            assertFailsWith<IllegalArgumentException> { ReaderPreferenceRegister.reset(key, "a", listOf(opaque)) }
            assertFailsWith<IllegalArgumentException> { ReaderPreferenceRegister.undo(record(), opaque, "a") }
        }
    }

    @Test fun malformedKnownEnvelopeFieldsVersionsAndRevisionsReject() {
        val bad = listOf(fields() - "effective", fields() - "revision", fields() - "operation",
            fields() + ("extra" to true),
            fields() + ("schemaVersion" to 1.0), fields() + ("schemaVersion" to 0L),
            fields() + ("revision" to mapOf("counter" to 1L, "deviceId" to "a", "extra" to null)),
            fields() + ("revision" to mapOf("counter" to 1.0, "deviceId" to "a")),
            fields() + ("revision" to mapOf("counter" to 0L, "deviceId" to "a")),
            fields() + ("revision" to mapOf("counter" to 1L, "deviceId" to "A")),
            fields() + ("acknowledgedReset" to emptyMap<String, Any?>()),
            fields(ack = Revision(1, "a")), fields(ack = Revision(2, "a")),
            fields(operation = "reset"), fields(operation = "reset", decision = null, ack = Revision(1, "a")),
            fields(decision = null))
        for (invalid in bad) assertFailsWith<IllegalArgumentException> { ReaderPreferenceRegister.decode(invalid) }
    }

    @Test fun malformedEffectiveStatesAndTimesRejectWithoutInterpretingRevisionAsTime() {
        val bad = listOf(effective("candidate"), effective("future-status"), effective(created = -1),
            effective(created = 21), effective("rejected"), effective("rejected", until = 20),
            effective("rejected", until = 19), effective(until = 30), effective() - "value",
            effective() + ("extra" to "instruction"), effective() + ("value" to "raw text"),
            effective() + ("decidedAt" to 20.0), effective("rejected") + ("rejectedUntil" to 30.0))
        for (invalid in bad) assertFailsWith<IllegalArgumentException> {
            ReaderPreferenceRegister.decode(fields(decision = invalid))
        }
        val valid = record(Long.MAX_VALUE, decision = effective("rejected", until = 30))
        assertEquals(30L, valid.effective!!.rejectedUntil)
        assertFailsWith<IllegalArgumentException> { Decision(ReaderProfileStatus.CANDIDATE, emptyMap(), 0, 0) }
    }

    @Suppress("UNCHECKED_CAST")
    @Test fun snapshotsDetachValuesAndPreserveBoundedJsonWithoutAddingWitnesses() {
        val nested = mutableListOf<Any?>("original", 1)
        val value = mutableMapOf<String, Any?>("nested" to nested)
        val decision = Decision(ReaderProfileStatus.CONFIRMED, value, 10, 20)
        nested[0] = "changed"; value["extra"] = "changed"
        assertEquals(mapOf("nested" to listOf("original", 1L)), decision.value)
        (decision.value["nested"] as MutableList<Any?>)[0] = "changed again"
        val record = ReaderPreferenceRegister.decide(key, decision, "a")
        val encoded = ReaderPreferenceRegister.encode(record)
        assertEquals(setOf("kind", "schemaVersion", "key", "revision", "operation", "effective", "acknowledgedReset"), encoded.keys)
        assertEquals(setOf("status", "value", "createdAt", "decidedAt", "rejectedUntil"),
            (encoded["effective"] as Map<*, *>).keys)
        assertEquals(mapOf("nested" to listOf("original", 1L)), record.effective!!.value)
        ((encoded["effective"] as Map<*, *>)["value"] as MutableMap<String, Any?>)["extra"] = "external"
        assertEquals(mapOf("nested" to listOf("original", 1L)), record.effective.value)
        for (source in listOf(fields() + ("evidenceSessionIds" to listOf("invented")),
            fields(decision = effective() + ("evidenceSessionIds" to listOf("invented"))))) {
            assertFailsWith<IllegalArgumentException> { ReaderPreferenceRegister.decode(source) }
        }
    }

    @Test fun knownAndOpaqueEnvelopesUseTheExistingDeepJsonBounds() {
        var deep: Any? = "leaf"
        repeat(ReaderProfileCodec.MAX_DEPTH + 1) { deep = listOf(deep) }
        val invalid = listOf(mapOf("v" to "x".repeat(ReaderProfileCodec.MAX_STRING_UNITS + 1)),
            mapOf("v" to List(ReaderProfileCodec.MAX_MEMBERS + 1) { null }), mapOf("v" to deep),
            mapOf("v" to Double.NaN), mapOf("v" to Double.POSITIVE_INFINITY), mapOf("v" to "\uD800"),
            mapOf("v" to Any()), mapOf("v" to mapOf(1 to "invalid key")),
            (0..128).associate { "k$it" to null },
            (0..5).associate { "k$it" to "x".repeat(4000) },
            mapOf("v" to List(5) { List(110) { null } }))
        for (value in invalid) {
            assertFails {
                Decision(ReaderProfileStatus.CONFIRMED, value, 10, 20)
            }
            assertFails {
                ReaderPreferenceRegister.decode(fields() + mapOf("kind" to "future", "future" to value))
            }
        }
    }

    @Test fun counterExhaustionAndUnsupportedMutationInputsFailClosed() {
        val exhausted = record(Long.MAX_VALUE)
        val decision = Decision(ReaderProfileStatus.CONFIRMED, emptyMap(), 0, 0)
        assertFailsWith<IllegalArgumentException> { ReaderPreferenceRegister.reset(key, "a", listOf(exhausted)) }
        assertFailsWith<IllegalArgumentException> { ReaderPreferenceRegister.decide(key, decision, "a", listOf(exhausted)) }
        assertFailsWith<IllegalArgumentException> { ReaderPreferenceRegister.undo(exhausted, record(), "a") }
        assertFailsWith<IllegalArgumentException> {
            ReaderPreferenceRegister.decide(key, decision, "a", acknowledgedReset = Revision(Long.MAX_VALUE, "a"))
        }
        assertFailsWith<IllegalArgumentException> { ReaderPreferenceRegister.reset("unknown", "a") }
        val otherKey = ReaderPreferenceRegister.decode(fields() + ("key" to "teachingStyle"))
        assertFailsWith<IllegalArgumentException> { ReaderPreferenceRegister.merge(record(), otherKey) }
        assertFailsWith<IllegalArgumentException> { ReaderPreferenceRegister.reset(key, "a", listOf(otherKey)) }
        assertFailsWith<IllegalArgumentException> { ReaderPreferenceRegister.undo(record(), otherKey, "a") }
    }
}
