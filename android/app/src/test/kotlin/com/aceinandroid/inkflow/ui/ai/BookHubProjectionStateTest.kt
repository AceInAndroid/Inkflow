package com.aceinandroid.inkflow.ui.ai

import com.aceinandroid.inkflow.core.ai.BookMaterial
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BookHubProjectionStateTest {
    private fun material(id: String) = BookMaterial(id, 1L, "wiki.chapter", id,
        "summary-$id", "body-$id", 0.8, "textFact", emptyList())

    @Test fun slowerOldLoadCannotOverwriteNewSafeProjectionOrReopenItsSource() = runBlocking {
        val state = BookHubProjectionState()
        val entered = CompletableDeferred<Unit>()
        val oldResult = CompletableDeferred<BookHubProjectionState.Data>()
        val old = launch {
            val request = state.beginRefresh()
            entered.complete(Unit)
            assertFalse(state.publish(request, oldResult.await()))
        }
        entered.await()
        val current = state.beginRefresh()
        assertTrue(state.publish(current, BookHubProjectionState.Data(0.2, emptyList())))
        oldResult.complete(BookHubProjectionState.Data(1.0, listOf(material("later"))))
        old.join()
        assertEquals(0.2, state.data!!.boundary, 0.0)
        assertNull(state.material("later"))
    }

    @Test fun newerPendingLoadAlreadyInvalidatesEarlierCompletion() = runBlocking {
        val state = BookHubProjectionState()
        val old = state.beginRefresh()
        val newer = state.beginRefresh()
        // The newer load has not returned; the earlier response still cannot publish.
        assertFalse(state.publish(old, BookHubProjectionState.Data(1.0, listOf(material("late")))))
        assertNull(state.data)
        assertTrue(state.publish(newer, BookHubProjectionState.Data(0.1, emptyList())))
    }

    @Test fun removedSourceResolvesOnlyAgainstAcceptedProjectionAndNewVersion() {
        val state = BookHubProjectionState()
        val original = material("same-id")
        state.publish(state.beginRefresh(), BookHubProjectionState.Data(1.0, listOf(original)))
        val selectedId = original.id
        val revised = original.copy(version = 2, body = "corrected")
        state.publish(state.beginRefresh(), BookHubProjectionState.Data(1.0, listOf(revised)))
        assertEquals(revised, state.material(selectedId))
        assertNotEquals(original.version, state.material(selectedId)!!.version)
        state.publish(state.beginRefresh(), BookHubProjectionState.Data(0.2, emptyList()))
        assertNull(state.material(selectedId))
    }

}
