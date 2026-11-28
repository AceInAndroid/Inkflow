package com.aceinandroid.inkflow.ui.reader

import org.junit.Assert.*
import org.junit.Test

class ReaderPageTransitionTest {
    @Test fun slideMovesBothRealPagesInTheTurnDirection() {
        assertEquals(ReaderPageTransitionFrame(-100f, 300f, false, 400f, 400f),
            readerPageTransitionFrame(ReaderPageTurnAnimation.SLIDE, true, .25f, 400f))
        assertEquals(ReaderPageTransitionFrame(100f, -300f, false, 400f, 400f),
            readerPageTransitionFrame(ReaderPageTurnAnimation.SLIDE, false, .25f, 400f))
    }

    @Test fun coverPushesTheNewPageOverTheOldAndRevealsItOnReverse() {
        assertEquals(ReaderPageTransitionFrame(0f, 300f, false, 300f, 400f),
            readerPageTransitionFrame(ReaderPageTurnAnimation.COVER, true, .25f, 400f))
        assertEquals(ReaderPageTransitionFrame(100f, 0f, true, 400f, 100f),
            readerPageTransitionFrame(ReaderPageTurnAnimation.COVER, false, .25f, 400f))
    }

    @Test fun endpointsAndOvershootNeverLeaveTheDestinationDisplaced() {
        for (mode in listOf(ReaderPageTurnAnimation.SLIDE, ReaderPageTurnAnimation.COVER)) {
            for (forward in listOf(false, true)) {
                assertEquals(readerPageTransitionFrame(mode, forward, 0f, 400f),
                    readerPageTransitionFrame(mode, forward, -1f, 400f))
                assertEquals(0f, readerPageTransitionFrame(mode, forward, 1f, 400f).incomingX, 0f)
                assertEquals(readerPageTransitionFrame(mode, forward, 1f, 400f),
                    readerPageTransitionFrame(mode, forward, 2f, 400f))
            }
        }
        assertEquals(200, READER_PAGE_TURN_DURATION_MS)
    }

    @Test fun noneEInkReducedMotionSelectionAndDisabledGesturesAreStatic() {
        for (mode in ReaderPageTurnAnimation.entries) {
            assertFalse(readerPageTurnEligible(mode, true, true, false, true))
            assertFalse(readerPageTurnEligible(mode, false, false, false, true))
            assertFalse(readerPageTurnEligible(mode, false, true, true, true))
            assertFalse(readerPageTurnEligible(mode, false, true, false, false))
            assertEquals(mode != ReaderPageTurnAnimation.NONE,
                readerPageTurnEligible(mode, false, true, false, true))
        }
        assertEquals(ReaderPageTransitionFrame(0f, 0f, false, 400f, 400f),
            readerPageTransitionFrame(ReaderPageTurnAnimation.NONE, true, .5f, 400f))
    }

    @Test fun initialRestoreExternalJumpAndUnacknowledgedTurnsDoNotAnimate() {
        assertNull(readerPageTransitionForPage(null, 12))
        val request = ReaderPageTurnRequest(12, 13, ReaderPageTurnAnimation.SLIDE)
        assertNull(readerPageTransitionForPage(request, 12))
        assertNull(readerPageTransitionForPage(request, 5))
        assertSame(request, readerPageTransitionForPage(request, 13))
        assertNull(readerPageTransitionForPage(ReaderPageTurnRequest(12, 12, ReaderPageTurnAnimation.SLIDE), 12))
    }

    @Test fun rapidTurnsAccumulateBeforeAcknowledgementAndRestartFromTheVisiblePage() {
        val first = ReaderPageTurnRequest(2, 3, ReaderPageTurnAnimation.SLIDE)
        assertEquals(4, readerPageTurnTarget(2, first, true))
        assertEquals(4, readerPageTurnTarget(3, first, true))
        val replacement = ReaderPageTurnRequest(3, 4, ReaderPageTurnAnimation.SLIDE)
        assertNull(readerPageTransitionForPage(first, 4))
        assertSame(replacement, readerPageTransitionForPage(replacement, 4))
        assertTrue(replacement.forward)
        val reverse = ReaderPageTurnRequest(4, readerPageTurnTarget(4, replacement, false), ReaderPageTurnAnimation.COVER)
        assertEquals(3, reverse.toPage)
        assertFalse(reverse.forward)
        assertSame(reverse, readerPageTransitionForPage(reverse, 3))
        assertNotSame(first, ReaderPageTurnRequest(2, 3, ReaderPageTurnAnimation.SLIDE))
    }

    @Test fun unrelatedParentNavigationDiscardsThePendingTarget() {
        val request = ReaderPageTurnRequest(2, 3, ReaderPageTurnAnimation.COVER)
        assertEquals(9, readerPageTurnTarget(8, request, true))
        assertEquals(7, readerPageTurnTarget(8, request, false))
    }

    @Test fun returningToTheOriginalPageCancelsAnAcknowledgedTurn() {
        val request = ReaderPageTurnRequest(2, 3, ReaderPageTurnAnimation.COVER)
        assertSame(request, readerPageTurnAfterCommit(request, 2, true))
        assertSame(request, readerPageTurnAfterCommit(request, 3, true))
        assertTrue(request.acknowledged)
        assertEquals(3, readerPageTurnTarget(2, request, true))
        assertNull(readerPageTurnAfterCommit(request, 2, true))
        assertNull(readerPageTurnAfterCommit(request, 8, true))
    }

    @Test fun staticTurnsAccumulateUntilCommitAndThenReleaseTheirPendingTarget() {
        for (mode in ReaderPageTurnAnimation.entries) {
            val request = ReaderPageTurnRequest(2, 3, mode)
            assertEquals(4, readerPageTurnTarget(2, request, true))
            assertSame(request, readerPageTurnAfterCommit(request, 2, false))
            assertNull(readerPageTurnAfterCommit(request, 3, false))
        }
    }

    @Test fun hardwareTokenRequiresAPreviouslyAcknowledgedPageInTheSameLayout() {
        val identity = Any()
        val previous = ReaderPageTurnAcknowledgement(identity, 4, 12)
        assertNull(readerHardwarePageTurn(null, identity, 5, 13, ReaderPageTurnAnimation.SLIDE))
        assertNull(readerHardwarePageTurn(previous, Any(), 5, 13, ReaderPageTurnAnimation.SLIDE))
        assertNull(readerHardwarePageTurn(previous, identity, 4, 13, ReaderPageTurnAnimation.SLIDE))
        assertNull(readerHardwarePageTurn(previous, identity, 5, 12, ReaderPageTurnAnimation.SLIDE))
        val forward = requireNotNull(readerHardwarePageTurn(previous, identity, 5, 13, ReaderPageTurnAnimation.SLIDE))
        assertEquals(12, forward.fromPage)
        assertEquals(13, forward.toPage)
        assertTrue(forward.forward)
        val backward = requireNotNull(readerHardwarePageTurn(previous, identity, 5, 11, ReaderPageTurnAnimation.COVER))
        assertFalse(backward.forward)
    }

    @Test fun acknowledgedHardwareTurnDoesNotReplayAndTokenWrapIsAChange() {
        val identity = Any()
        val acknowledged = ReaderPageTurnAcknowledgement(identity, Int.MIN_VALUE, 13)
        assertNull(readerHardwarePageTurn(acknowledged, identity, Int.MIN_VALUE, 13, ReaderPageTurnAnimation.SLIDE))
        assertNotNull(readerHardwarePageTurn(ReaderPageTurnAcknowledgement(identity, Int.MAX_VALUE, 12),
            identity, Int.MIN_VALUE, 13, ReaderPageTurnAnimation.SLIDE))
    }

    @Test fun rapidReverseBeforeAcknowledgementReturnsToTheVisiblePageWithoutAnimation() {
        val request = ReaderPageTurnRequest(2, 3, ReaderPageTurnAnimation.COVER)
        val reverse = ReaderPageTurnRequest(2, readerPageTurnTarget(2, request, false), ReaderPageTurnAnimation.COVER)
        assertEquals(2, reverse.toPage)
        assertNull(readerPageTransitionForPage(reverse, 2))
    }
}
