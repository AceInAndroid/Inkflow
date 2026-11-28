package com.aceinandroid.inkflow.core.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReaderProfileCodecTest {
    private val sampleValue = mapOf<String, Any?>("depth" to "详细😀", "options" to listOf(true, null, 2L))
    private fun fields(): Map<String, Any?> = mapOf(
        "kind" to ReaderProfileCodec.KIND,
        "schemaVersion" to 1L,
        "key" to "explanationDepth",
        "value" to sampleValue,
        "status" to "candidate",
        "confidence" to 1.0 / 3,
        "evidenceSessionIds" to listOf("one"),
        "rejectedUntil" to null,
        "createdAt" to 10L,
        "updatedAt" to 10L,
    )

    @Test fun knownRoundTripKeepsUnicodeNumbersAndLocalEvidence() {
        val record = ReaderProfileCodec.decode(fields())
        assertTrue(record.isSupported)
        assertEquals(fields(), ReaderProfileCodec.encode(record))
        val restarted = ReaderProfileCodec.decode(ReaderProfileCodec.encode(record))
        val second = ReaderProfileRules.recordEvidence(restarted, record.key,
            sampleValue, "two", 20)
        assertEquals(listOf("one", "two"), second.evidenceSessionIds)
        assertFalse(second.canSuggest)
    }

    @Test fun confirmedAndRejectedRoundTripKeepOnlyConfirmedDataEligible() {
        val candidate = ReaderProfileRules.recordEvidence(null, "explanationDepth",
            mapOf("depth" to "detailed"), "one", 10, explicit = true)
        val confirmed = ReaderProfileRules.decide(candidate, ReaderProfileDecision.CONFIRM, 20)
        val restored = ReaderProfileCodec.decode(ReaderProfileCodec.encode(confirmed))
        assertEquals(ReaderProfileStatus.CONFIRMED, restored.status)
        assertEquals(mapOf("depth" to "detailed"), restored.confirmedValueOrNull())
        val rejected = ReaderProfileRules.decide(restored, ReaderProfileDecision.REJECT, 30)
        val restoredRejection = ReaderProfileCodec.decode(ReaderProfileCodec.encode(rejected))
        assertEquals(rejected.rejectedUntil, restoredRejection.rejectedUntil)
        assertNull(restoredRejection.confirmedValueOrNull())
    }

    @Test fun unknownKindsKeysStatusesVersionsAndFieldsStayOpaqueAcrossRoundTrip() {
        val variants = listOf(
            fields() + ("kind" to "future-profile"),
            fields() + ("key" to "futurePreference"),
            fields() + ("status" to "future-status"),
            fields() + ("schemaVersion" to 2L),
            fields() + ("futureField" to mapOf("nested" to listOf("preserve", 7L))),
        )
        for (variant in variants) {
            val record = ReaderProfileCodec.decode(variant)
            assertFalse(record.isSupported)
            assertFalse(record.canSuggest)
            assertNull(record.status)
            assertNull(record.confidence)
            assertNull(record.confirmedValueOrNull())
            assertTrue(record.evidenceSessionIds.isEmpty())
            assertEquals(variant, ReaderProfileCodec.encode(record))
            assertFalse(ReaderProfileCodec.decode(ReaderProfileCodec.encode(record)).isSupported)
        }
    }

    @Test fun unknownConfirmedLookingValueNeverBecomesAUserFact() {
        val future = fields() + mapOf("kind" to "future-profile", "status" to "confirmed", "confidence" to 1.0)
        val record = ReaderProfileCodec.decode(future)
        assertNull(record.confirmedValueOrNull())
        assertEquals(future, ReaderProfileCodec.encode(record))
    }

    @Test fun mutableInputsAndOutputsDoNotAliasStoredState() {
        val options = mutableListOf<Any?>("original")
        val value = mutableMapOf<String, Any?>("depth" to "detailed", "options" to options)
        val sessions = mutableListOf("one")
        val input = (fields() + mapOf("value" to value, "evidenceSessionIds" to sessions,
            "status" to "confirmed", "confidence" to 1.0)).toMutableMap()
        val record = ReaderProfileCodec.decode(input)
        input["status"] = "rejected"
        value["depth"] = "changed"
        options[0] = "changed"
        sessions[0] = "changed"
        assertEquals(ReaderProfileStatus.CONFIRMED, record.status)
        assertEquals(listOf("one"), record.evidenceSessionIds)
        val expected = mapOf("depth" to "detailed", "options" to listOf("original"))
        assertEquals(expected, record.confirmedValueOrNull())
        @Suppress("UNCHECKED_CAST")
        val exposed = ReaderProfileCodec.encode(record)["value"] as MutableMap<String, Any?>
        exposed["depth"] = "external edit"
        @Suppress("UNCHECKED_CAST")
        val exposedOptions = record.confirmedValueOrNull()!!["options"] as MutableList<Any?>
        exposedOptions[0] = "external edit"
        assertEquals(expected, record.confirmedValueOrNull())
    }

    @Test fun knownMalformedFieldsFailClosed() {
        val invalid = listOf(
            fields() - "value",
            fields() + ("value" to "not an object"),
            fields() + ("confidence" to -0.1),
            fields() + ("confidence" to 1.1),
            fields() + ("confidence" to 0.5),
            fields() + ("confidence" to "1"),
            fields() + ("createdAt" to -1L),
            fields() + ("updatedAt" to 9L),
            fields() + ("updatedAt" to 10.0),
            fields() + ("rejectedUntil" to 30L),
            fields() + ("status" to "rejected"),
            fields() + mapOf("status" to "rejected", "rejectedUntil" to 10L),
            fields() + ("status" to "confirmed"),
            fields() + ("evidenceSessionIds" to listOf("one", "one")),
            fields() + ("evidenceSessionIds" to listOf("one", "two", "three", "four")),
            fields() + ("evidenceSessionIds" to listOf(1L)),
            fields() + ("evidenceSessionIds" to listOf("")),
            fields() + ("evidenceSessionIds" to listOf("one two")),
            fields() + mapOf("evidenceSessionIds" to emptyList<String>(), "confidence" to 1.0),
            fields() + ("schemaVersion" to 0L),
            fields() + ("kind" to ""),
        )
        for (bad in invalid) {
            assertFailsWith<IllegalArgumentException> { ReaderProfileCodec.decode(bad) }
        }
    }

    @Test fun integralNumbersNormalizeWithoutLosingLongPrecision() {
        val record = ReaderProfileCodec.decode(fields() + mapOf("schemaVersion" to 1,
            "createdAt" to 10, "updatedAt" to Long.MAX_VALUE,
            "value" to mapOf("integer" to Long.MAX_VALUE, "small" to 2, "fraction" to 0.5)))
        val encoded = ReaderProfileCodec.encode(record)
        assertEquals(1L, encoded["schemaVersion"])
        assertEquals(10L, encoded["createdAt"])
        assertEquals(Long.MAX_VALUE, encoded["updatedAt"])
        assertEquals(mapOf("integer" to Long.MAX_VALUE, "small" to 2L, "fraction" to 0.5), encoded["value"])
    }

    @Test fun nonJsonTypesNonFiniteNumbersAndInvalidUnicodeAreRejected() {
        for (invalid in listOf<Any?>(Double.NaN, Double.POSITIVE_INFINITY,
            Double.NEGATIVE_INFINITY, Float.NaN, setOf("one"), byteArrayOf(1))) {
            assertFailsWith<IllegalArgumentException> {
                ReaderProfileCodec.decode(fields() + ("value" to mapOf("bad" to invalid)))
            }
        }
        assertFailsWith<IllegalArgumentException> {
            ReaderProfileCodec.decode(fields() + ("value" to mapOf(1 to "non-string key")))
        }
        assertFails {
            ReaderProfileCodec.decode(fields() + ("value" to mapOf("bad" to "\uD800")))
        }
        assertFails {
            ReaderProfileCodec.decode(fields() + ("value" to mapOf("bad" to "\uDC00")))
        }
    }

    @Test fun recordBudgetLimitsApplyToOpaqueRecordsToo() {
        val opaque = fields() + ("kind" to "future-profile")
        val overString = "x".repeat(ReaderProfileCodec.MAX_STRING_UNITS + 1)
        val overBytes = List(4) { "x".repeat(ReaderProfileCodec.MAX_STRING_UNITS) }
        val overMembers = List(ReaderProfileCodec.MAX_MEMBERS + 1) { null }
        val overNodes = List(6) { List(100) { null } }
        var overDepth: Any? = "leaf"
        repeat(ReaderProfileCodec.MAX_DEPTH + 1) { overDepth = mapOf("nested" to overDepth) }
        for (value in listOf(overString, overBytes, overMembers, overNodes, overDepth)) {
            assertFailsWith<IllegalArgumentException> {
                ReaderProfileCodec.decode(opaque + ("value" to mapOf("large" to value)))
            }
        }
        val cycle = mutableMapOf<String, Any?>()
        cycle["self"] = cycle
        assertFailsWith<IllegalArgumentException> {
            ReaderProfileCodec.decode(opaque + ("value" to cycle))
        }
    }

    @Test fun sessionOrderingNormalizesWithoutManufacturingWitnesses() {
        val record = ReaderProfileCodec.decode(fields() + mapOf("confidence" to 1.0,
            "evidenceSessionIds" to listOf("two", "one", "three")))
        assertEquals(listOf("one", "three", "two"), record.evidenceSessionIds)
        assertTrue(record.canSuggest)
        val hidden = ReaderProfileCodec.decode(fields() + mapOf("confidence" to 0.0,
            "evidenceSessionIds" to emptyList<String>()))
        assertFalse(hidden.canSuggest)
        assertNull(hidden.confirmedValueOrNull())
    }
}
