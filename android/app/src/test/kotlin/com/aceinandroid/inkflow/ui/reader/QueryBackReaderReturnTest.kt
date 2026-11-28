package com.aceinandroid.inkflow.ui.reader

import com.aceinandroid.inkflow.ui.ai.QueryBackReaderAnchor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class QueryBackReaderReturnTest {
    private val anchor = QueryBackReaderAnchor(7, 2, 11748, "epubcfi(/6/6!/4/2:11748)")

    @Test fun returnDuringParseWaitsAndPersistsTheExactOriginalAnchor() = runBlocking {
        val state = MutableStateFlow(QueryBackReaderLoadState(current = true, loaded = false))
        val restored = mutableListOf<QueryBackReaderAnchor>()
        val returning = launch { restoreQueryBackAfterLoad(state) { restored += anchor } }
        yield()
        assertTrue("Parsing must not discard the return or save against the previous body", restored.isEmpty())
        assertTrue(returning.isActive)
        state.value = QueryBackReaderLoadState(current = true, loaded = true)
        withTimeout(2000) { returning.join() }
        assertEquals(listOf(anchor), restored)
    }

    @Test fun returnAfterSourceOffsetWasConsumedWaitsForItsQueuedWriteThenWins() = runBlocking {
        val state = MutableStateFlow(QueryBackReaderLoadState(current = true, loaded = false))
        val sourceWriteEntered = CompletableDeferred<Unit>()
        val finishSourceWrite = CompletableDeferred<Unit>()
        val writes = mutableListOf<Int>()
        var resumeOffset = 40 // The loader has already consumed the source offset.
        val loading = launch {
            sourceWriteEntered.complete(Unit)
            finishSourceWrite.await()
            writes += resumeOffset
            state.value = QueryBackReaderLoadState(current = true, loaded = true)
        }
        sourceWriteEntered.await()
        val returning = launch {
            restoreQueryBackAfterLoad(state) {
                resumeOffset = anchor.offset
                writes += anchor.offset
            }
        }
        yield()
        assertTrue(writes.isEmpty())
        assertEquals(40, resumeOffset)
        finishSourceWrite.complete(Unit)
        withTimeout(2000) { loading.join(); returning.join() }
        assertEquals(listOf(40, 11748), writes)
        assertEquals(anchor.offset, resumeOffset)
    }

    @Test fun dismissalOrChapterChangeWhileLoadingCannotApplyAnOldReturn() = runBlocking {
        val state = MutableStateFlow(QueryBackReaderLoadState(current = true, loaded = false))
        var restores = 0
        val returning = launch { restoreQueryBackAfterLoad(state) { restores++ } }
        yield()
        state.value = QueryBackReaderLoadState(current = false, loaded = false)
        withTimeout(2000) { returning.join() }
        state.value = QueryBackReaderLoadState(current = true, loaded = true)
        yield()
        assertEquals(0, restores)
    }

    @Test fun anotherSourceOrReturnToAiCancelsThePendingReturn() = runBlocking {
        val state = MutableStateFlow(QueryBackReaderLoadState(current = true, loaded = false))
        var restores = 0
        val returning = launch { restoreQueryBackAfterLoad(state) { restores++ } }
        yield()
        returning.cancelAndJoin()
        state.value = QueryBackReaderLoadState(current = true, loaded = true)
        yield()
        assertEquals(0, restores)
    }

    @Test fun alreadyLoadedOriginRestoresOnceButInvalidOriginNeverRestores() = runBlocking {
        val restored = mutableListOf<QueryBackReaderAnchor>()
        restoreQueryBackAfterLoad(MutableStateFlow(QueryBackReaderLoadState(current = true, loaded = true))) {
            restored += anchor
        }
        restoreQueryBackAfterLoad(MutableStateFlow(QueryBackReaderLoadState(current = false, loaded = true))) {
            fail("An invalidated return must not use a loaded body")
        }
        assertEquals(listOf(anchor), restored)
    }
}
