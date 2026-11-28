package com.aceinandroid.inkflow.core.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ReaderProfileTest {
    private val key = "explanationDepth"
    private val value = mapOf<String, Any?>("depth" to "detailed")

    private fun observe(current: ReaderProfileRecord? = null, session: String = "one",
                        now: Long = 10, explicit: Boolean = false,
                        nextValue: Map<String, Any?> = value): ReaderProfileRecord =
        ReaderProfileRules.recordEvidence(current, key, nextValue, session, now, explicit)

    private fun ready(): ReaderProfileRecord = observe(explicit = true)

    @Test fun candidateSurfacesOnExactlyThirdDistinctReadingSession() {
        val first = observe()
        assertEquals(1.0 / 3, first.confidence)
        assertFalse(first.canSuggest)
        assertNull(first.confirmedValueOrNull())
        val second = observe(first, "two", 20)
        assertEquals(2.0 / 3, second.confidence)
        assertFalse(second.canSuggest)
        val duplicate = observe(second, "two", 30)
        assertSame(second, duplicate)
        assertEquals(20L, duplicate.updatedAt)
        val third = observe(duplicate, "three", 40)
        assertTrue(third.canSuggest)
        assertEquals(1.0, third.confidence)
        assertEquals(listOf("one", "three", "two"), third.evidenceSessionIds)
        assertEquals(ReaderProfileStatus.CANDIDATE, third.status)
        assertNull(third.confirmedValueOrNull())
        // Extra reading events cannot grow local witnesses or implicitly confirm.
        assertSame(third, observe(third, "four", 50))
        assertSame(third, observe(third, "one", 60))
    }

    @Test fun manyInteractionsWithinOneSessionNeverMeetTheThreshold() {
        var item = observe()
        repeat(20) { item = observe(item, "one", 20L + it) }
        assertEquals(listOf("one"), item.evidenceSessionIds)
        assertFalse(item.canSuggest)
        assertFailsWith<IllegalArgumentException> {
            ReaderProfileRules.decide(item, ReaderProfileDecision.CONFIRM, 50)
        }
    }

    @Test fun changingValueResetsWitnessesAndExplicitReadiness() {
        val original = ready()
        val replacement = observe(original, "two", 20, nextValue = mapOf("depth" to "brief"))
        assertEquals(listOf("two"), replacement.evidenceSessionIds)
        assertFalse(replacement.canSuggest)
        assertEquals(1.0 / 3, replacement.confidence)
        assertEquals(original.createdAt, replacement.createdAt)
        assertEquals(20L, replacement.updatedAt)
        val second = observe(replacement, "three", 30, nextValue = mapOf("depth" to "brief"))
        assertFalse(second.canSuggest)
        assertTrue(observe(second, "four", 40, nextValue = mapOf("depth" to "brief")).canSuggest)
    }

    @Test fun valueEqualityIgnoresObjectOrderAndIntegralPlatformTypes() {
        val first = observe(nextValue = linkedMapOf("a" to 1, "b" to listOf("😀", true)))
        val second = observe(first, "two", 20,
            nextValue = linkedMapOf("b" to listOf("😀", true), "a" to 1L))
        assertEquals(2, second.evidenceSessionIds.size)
        // Floating representation is deliberately distinct from an integer value.
        val different = observe(second, "three", 30,
            nextValue = mapOf("a" to 1.0, "b" to listOf("😀", true)))
        assertEquals(listOf("three"), different.evidenceSessionIds)
        assertFalse(different.canSuggest)
    }

    @Test fun explicitPreferenceIsOnlyACandidateAndStaysReadyOnPassiveEvidence() {
        val explicit = ready()
        assertTrue(explicit.canSuggest)
        assertEquals(ReaderProfileStatus.CANDIDATE, explicit.status)
        assertNull(explicit.confirmedValueOrNull())
        val passive = observe(explicit, "two", 20)
        assertTrue(passive.canSuggest)
        assertEquals(1.0, passive.confidence)
        val upgraded = observe(observe(), "one", 20, explicit = true)
        assertTrue(upgraded.canSuggest)
        assertEquals(listOf("one"), upgraded.evidenceSessionIds)
    }

    @Test fun onlyExplicitDecisionConfirmsAndUnconfirmationExcludesContextData() {
        val candidate = ready()
        val confirmed = ReaderProfileRules.decide(candidate, ReaderProfileDecision.CONFIRM, 20)
        assertEquals(ReaderProfileStatus.CONFIRMED, confirmed.status)
        assertFalse(confirmed.canSuggest)
        assertEquals(value, confirmed.confirmedValueOrNull())
        val revoked = ReaderProfileRules.decide(confirmed, ReaderProfileDecision.UNCONFIRM, 30)
        assertEquals(ReaderProfileStatus.CANDIDATE, revoked.status)
        assertTrue(revoked.canSuggest)
        assertNull(revoked.confirmedValueOrNull())
        assertFailsWith<IllegalArgumentException> {
            ReaderProfileRules.decide(revoked, ReaderProfileDecision.UNCONFIRM, 40)
        }
        assertFailsWith<IllegalArgumentException> {
            ReaderProfileRules.decide(confirmed, ReaderProfileDecision.CONFIRM, 40)
        }
    }

    @Test fun observationCannotDemoteOrOverwriteConfirmedEvenWhenExplicit() {
        val confirmed = ReaderProfileRules.decide(ready(), ReaderProfileDecision.CONFIRM, 20)
        assertSame(confirmed, observe(confirmed, "two", 30))
        assertSame(confirmed, observe(confirmed, "three", 40, explicit = true,
            nextValue = mapOf("depth" to "brief")))
        assertEquals(value, confirmed.confirmedValueOrNull())
        assertEquals(20L, confirmed.updatedAt)
    }

    @Test fun rejectionSuppressesAllValuesAndExpiryRequiresThreeNewWitnesses() {
        val rejected = ReaderProfileRules.decide(ready(), ReaderProfileDecision.REJECT, 20)
        val until = 20 + ReaderProfileRules.REJECTION_MILLIS
        assertEquals(until, rejected.rejectedUntil)
        assertFalse(rejected.canSuggest)
        assertNull(rejected.confirmedValueOrNull())
        assertSame(rejected, observe(rejected, "two", until - 1))
        assertSame(rejected, observe(rejected, "three", until - 1, explicit = true,
            nextValue = mapOf("depth" to "brief")))
        assertFailsWith<IllegalArgumentException> {
            ReaderProfileRules.decide(rejected, ReaderProfileDecision.CONFIRM, until)
        }
        val restarted = observe(rejected, "one", until)
        assertEquals(listOf("one"), restarted.evidenceSessionIds)
        assertFalse(restarted.canSuggest)
        assertEquals(1.0 / 3, restarted.confidence)
        assertNull(restarted.rejectedUntil)
        val second = observe(restarted, "two", until + 1)
        assertFalse(second.canSuggest)
        assertTrue(observe(second, "three", until + 2).canSuggest)
    }

    @Test fun rejectionExpiryDoesNotReuseThePreviousThreeSessionWindow() {
        val inferred = observe(observe(observe(), "two", 20), "three", 30)
        assertTrue(inferred.canSuggest)
        val rejected = ReaderProfileRules.decide(inferred, ReaderProfileDecision.REJECT, 40)
        val until = rejected.rejectedUntil!!
        val fresh = observe(rejected, "two", until)
        assertEquals(listOf("two"), fresh.evidenceSessionIds)
        assertFalse(fresh.canSuggest)
        assertEquals(1.0 / 3, fresh.confidence)
        assertFalse(observe(fresh, "three", until + 1).canSuggest)
    }

    @Test fun confirmedCanBeExplicitlyRejectedAndRepeatedRejectionDoesNotExtendExpiry() {
        val confirmed = ReaderProfileRules.decide(ready(), ReaderProfileDecision.CONFIRM, 20)
        val rejected = ReaderProfileRules.decide(confirmed, ReaderProfileDecision.REJECT, 30)
        assertEquals(ReaderProfileStatus.REJECTED, rejected.status)
        assertNull(rejected.confirmedValueOrNull())
        assertFailsWith<IllegalArgumentException> {
            ReaderProfileRules.decide(rejected, ReaderProfileDecision.REJECT, 40)
        }
    }

    @Test fun unknownEnvelopeCannotBeSuggestedConfirmedOrMutated() {
        val unknown = ReaderProfileCodec.decode(ReaderProfileCodec.encode(ready()) + ("kind" to "future-profile"))
        assertFalse(unknown.isSupported)
        assertFalse(unknown.canSuggest)
        assertNull(unknown.confirmedValueOrNull())
        for (decision in ReaderProfileDecision.entries) {
            assertFailsWith<IllegalArgumentException> { ReaderProfileRules.decide(unknown, decision, 20) }
        }
        assertFailsWith<IllegalArgumentException> { observe(unknown, "two", 20) }
    }

    @Test fun allExistingKeysAreSupportedButOtherKeysAndMixedStateAreRejected() {
        assertEquals(5, ReaderProfileRules.supportedKeys.size)
        for (supported in ReaderProfileRules.supportedKeys) {
            val item = ReaderProfileRules.recordEvidence(null, supported, value, "one", 10, explicit = true)
            assertEquals(supported, item.key)
            assertTrue(item.canSuggest)
        }
        assertFailsWith<IllegalArgumentException> {
            ReaderProfileRules.recordEvidence(null, "madeUp", value, "one", 10)
        }
        assertFailsWith<IllegalArgumentException> {
            ReaderProfileRules.recordEvidence(ready(), "teachingStyle", value, "two", 20)
        }
    }

    @Test fun invalidSessionsAndBackwardsClocksFailBeforeTransition() {
        for (session in listOf("", " ", "chat session", "a\nb", "x".repeat(129))) {
            assertFailsWith<IllegalArgumentException> { observe(session = session) }
        }
        assertFailsWith<IllegalArgumentException> { observe(now = -1) }
        val item = ready()
        assertFailsWith<IllegalArgumentException> { observe(item, "two", 9) }
        for (decision in ReaderProfileDecision.entries) {
            assertFailsWith<IllegalArgumentException> { ReaderProfileRules.decide(item, decision, 9) }
        }
        assertNotNull(ReaderProfileRules.decide(item, ReaderProfileDecision.CONFIRM, 10))
    }

    @Test fun rejectionClockAdditionCannotOverflow() {
        val item = ready()
        val lastSafe = Long.MAX_VALUE - ReaderProfileRules.REJECTION_MILLIS
        val rejected = ReaderProfileRules.decide(item, ReaderProfileDecision.REJECT, lastSafe)
        assertEquals(Long.MAX_VALUE, rejected.rejectedUntil)
        assertFailsWith<IllegalArgumentException> {
            ReaderProfileRules.decide(item, ReaderProfileDecision.REJECT, lastSafe + 1)
        }
    }
}
