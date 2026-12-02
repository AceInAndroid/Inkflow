package com.aceinandroid.inkflow

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeReadingSessionsTest {
    @Test fun onlyResumedHandleForExactBookCanBeResolved() {
        val handle = NativeReadingSessions.open(1, NativeReadingSessions.newId())
        try {
            assertNull(NativeReadingSessions.activeFor(1))
            handle.resume()
            assertSame(handle, NativeReadingSessions.activeFor(1))
            assertNull(NativeReadingSessions.activeFor(2))
            handle.pause()
            assertNull(NativeReadingSessions.activeFor(1))
        } finally { handle.close() }
    }

    @Test fun foregroundCyclesKeepSameIdentityAndDoNotCreateDistinctWitnesses() {
        val handle = NativeReadingSessions.open(1, NativeReadingSessions.newId())
        try {
            val originalId = handle.id
            repeat(5) {
                handle.resume()
                handle.resume()
                assertEquals(originalId, NativeReadingSessions.activeFor(1)?.id)
                handle.pause()
                handle.pause()
            }
        } finally { handle.close() }
    }

    @Test fun savedReaderRestorationRetainsIdentityAndDelayedOldCloseCannotRevokeIt() {
        val before = NativeReadingSessions.open(1, NativeReadingSessions.newId())
        val restored = NativeReadingSessions.open(1, before.id)
        try {
            before.resume()
            restored.resume()
            before.close()
            assertEquals(before.id, restored.id)
            assertSame(restored, NativeReadingSessions.activeFor(1))
        } finally { before.close(); restored.close() }
    }

    @Test fun explicitNewBookOpeningCreatesDifferentSessionEvenForSameBook() {
        val before = NativeReadingSessions.open(1, NativeReadingSessions.newId())
        before.resume()
        before.close()
        val after = NativeReadingSessions.open(1, NativeReadingSessions.newId())
        try {
            after.resume()
            assertNotEquals(before.id, after.id)
            assertSame(after, NativeReadingSessions.activeFor(1))
        } finally { after.close() }
    }

    @Test fun switchedReaderCannotBorrowAnotherBooksSession() {
        val first = NativeReadingSessions.open(1, NativeReadingSessions.newId())
        val next = NativeReadingSessions.open(2, NativeReadingSessions.newId())
        try {
            first.resume()
            next.resume()
            first.pause()
            assertNull(NativeReadingSessions.activeFor(1))
            assertSame(next, NativeReadingSessions.activeFor(2))
        } finally { first.close(); next.close() }
    }

    @Test fun closedSessionCannotBecomeActiveAgain() {
        val handle = NativeReadingSessions.open(1, NativeReadingSessions.newId())
        handle.resume()
        handle.close()
        assertNull(NativeReadingSessions.activeFor(1))
        assertThrows(IllegalStateException::class.java) { handle.resume() }
    }

    @Test fun repeatedForegroundAndRestorationCannotSatisfyThreeDistinctSessions() {
        var profile: com.aceinandroid.inkflow.core.ai.ReaderProfileRecord? = null
        var time = 1L
        repeat(3) { opening ->
            val original = NativeReadingSessions.open(1, NativeReadingSessions.newId())
            val restored = NativeReadingSessions.open(1, original.id)
            try {
                for (handle in listOf(original, original, restored, restored)) {
                    handle.resume()
                    val active = requireNotNull(NativeReadingSessions.activeFor(1))
                    profile = com.aceinandroid.inkflow.core.ai.ReaderProfileRules.recordEvidence(
                        profile, "explanationDepth", mapOf("depth" to "brief"), active.id, time++)
                    assertEquals(opening + 1, profile!!.evidenceSessionIds.size)
                    assertEquals(opening == 2, profile!!.canSuggest)
                    handle.pause()
                }
            } finally { original.close(); restored.close() }
        }
        // Candidate readiness is not confirmation or permission to adopt it.
        assertNull(profile!!.confirmedValueOrNull())
    }

    @Test fun malformedNonReaderIdentitiesAreRejected() {
        for (id in listOf("", "chat-session", "model-session-3", "11111111-1111-1111-1111-111111111111 ",
            "11111111-1111-1111-1111-11111111111G")) {
            assertThrows(IllegalArgumentException::class.java) { NativeReadingSessions.open(1, id) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            NativeReadingSessions.open(0, NativeReadingSessions.newId())
        }
    }
}
