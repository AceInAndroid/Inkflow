package com.aceinandroid.inkflow

/**
 * Process-wide, same-thread reentrant gate for library export/restore and future profile mutations.
 * Callers must hold it from local-state capture through commit/replacement (including recovery).
 * This synchronous gate does not authorize mutations or protect writers that do not acquire it.
 */
internal object NativeLibraryMutationGate {
    private val lock = Any()

    fun <T> withLock(block: () -> T): T = synchronized(lock, block)
}
