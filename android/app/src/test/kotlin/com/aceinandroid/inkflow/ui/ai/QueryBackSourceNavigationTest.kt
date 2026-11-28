package com.aceinandroid.inkflow.ui.ai

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class QueryBackSourceNavigationTest {
    @Test fun effectiveSendCancelsAnInFlightLookupWithoutChangingTheSameSessionOrSnapshot() = runBlocking {
        val navigation = QueryBackSourceNavigation(this)
        val entered = CompletableDeferred<Unit>()
        val resolved = CompletableDeferred<String>()
        val delivered = mutableListOf<String>()
        val lookup = navigation.open(resolve = {
            entered.complete(Unit)
            resolved.await()
        }, deliver = { delivered += it })
        entered.await()
        // Effective send invalidates even when session ID and display snapshot are unchanged.
        navigation.invalidate()
        resolved.complete("old source and draft")
        withTimeout(2000) { lookup.join() }
        assertTrue(lookup.isCancelled)
        assertTrue(delivered.isEmpty())
    }

    @Test fun lateNonCancellableResolverCannotRestoreTheOldDraftAfterSend() = runBlocking {
        val navigation = QueryBackSourceNavigation(this)
        val entered = CompletableDeferred<Unit>()
        val resolved = CompletableDeferred<String>()
        var draft = "old draft"
        var navigations = 0
        val lookup = navigation.open(resolve = {
            withContext(NonCancellable) {
                entered.complete(Unit)
                resolved.await()
            }
        }, deliver = { draft = it; navigations++ })
        entered.await()
        navigation.invalidate()
        draft = "new question sent"
        resolved.complete("old draft")
        withTimeout(2000) { lookup.join() }
        assertEquals("new question sent", draft)
        assertEquals(0, navigations)
    }

    @Test fun secondSourceWinsEvenWhenTheFirstResolverCompletesLast() = runBlocking {
        val navigation = QueryBackSourceNavigation(this)
        val firstEntered = CompletableDeferred<Unit>()
        val firstResult = CompletableDeferred<String>()
        val delivered = mutableListOf<String>()
        val first = navigation.open(resolve = {
            withContext(NonCancellable) {
                firstEntered.complete(Unit)
                firstResult.await()
            }
        }, deliver = { delivered += it })
        firstEntered.await()
        val second = navigation.open(resolve = { "second verified source" }, deliver = { delivered += it })
        withTimeout(2000) { second.join() }
        firstResult.complete("stale first verified source")
        withTimeout(2000) { first.join() }
        assertEquals(listOf("second verified source"), delivered)
    }

    @Test fun freshLookupAfterInvalidationCanNavigateNormally() = runBlocking {
        val navigation = QueryBackSourceNavigation(this)
        navigation.invalidate()
        val delivered = mutableListOf<String>()
        val lookup = navigation.open(resolve = { "current verified source" }, deliver = { delivered += it })
        withTimeout(2000) { lookup.join() }
        assertFalse(lookup.isCancelled)
        assertEquals(listOf("current verified source"), delivered)
        navigation.invalidate()
        assertEquals(1, delivered.size)
    }
}
