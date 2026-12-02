package com.aceinandroid.inkflow.core.ai

import kotlin.test.*

class ReaderPreferenceRevisionCeilingTest {
    private val key = "explanationDepth"
    private fun confirmed() = ReaderPreferenceRegister.Decision(ReaderProfileStatus.CONFIRMED,
        mapOf("depth" to "brief"), 1, 2)

    @Test fun decisionUsesDurableLosingObservationCeiling() {
        val result = ReaderPreferenceRegister.decide(key, confirmed(), "local", observedCounter = 999)
        assertEquals(1000L, result.revision!!.counter)
    }

    @Test fun resetUsesDurableCeilingWithoutFabricatingAnotherOperation() {
        val result = ReaderPreferenceRegister.reset(key, "local", observedCounter = 999)
        assertEquals(1000L, result.revision!!.counter)
        assertNull(result.effective)
        assertNull(result.acknowledgedReset)
    }

    @Test fun undoRestoresOriginalDecisionTimesAboveTheObservedCeiling() {
        val previous = ReaderPreferenceRegister.decide(key, confirmed(), "local")
        val reset = ReaderPreferenceRegister.reset(key, "local", listOf(previous))
        val result = ReaderPreferenceRegister.undo(reset, previous, "local", observedCounter = 999)
        assertEquals(1000L, result.revision!!.counter)
        assertEquals(1L, result.effective!!.createdAt)
        assertEquals(2L, result.effective!!.decidedAt)
        assertEquals(reset.revision, result.acknowledgedReset)
    }

    @Test fun undoAbsentStateEmitsFreshResetAboveDurableCeiling() {
        val current = ReaderPreferenceRegister.decide(key, confirmed(), "local")
        val result = ReaderPreferenceRegister.undo(current, null, "local", observedCounter = 999)
        assertEquals(1000L, result.revision!!.counter)
        assertEquals(ReaderPreferenceRegister.Operation.RESET, result.operation)
    }

    @Test fun actualOperationsAndAcknowledgedFenceRemainPartOfTheMaximum() {
        val reset = ReaderPreferenceRegister.reset(key, "remote", observedCounter = 999)
        val result = ReaderPreferenceRegister.decide(key, confirmed(), "local", listOf(reset),
            reset.revision, observedCounter = 5)
        assertEquals(1001L, result.revision!!.counter)
    }

    @Test fun invalidOrExhaustedDurableCounterFailsClosed() {
        for (floor in listOf(-1L, Long.MAX_VALUE)) {
            assertFailsWith<IllegalArgumentException> {
                ReaderPreferenceRegister.decide(key, confirmed(), "local", observedCounter = floor)
            }
            assertFailsWith<IllegalArgumentException> {
                ReaderPreferenceRegister.reset(key, "local", observedCounter = floor)
            }
            val current = ReaderPreferenceRegister.decide(key, confirmed(), "local")
            assertFailsWith<IllegalArgumentException> {
                ReaderPreferenceRegister.undo(current, null, "local", observedCounter = floor)
            }
        }
    }
}
