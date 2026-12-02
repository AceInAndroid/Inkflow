package com.aceinandroid.inkflow

import java.util.UUID

/** Device-local reader lifetime; IDs are neither chat IDs nor model-supplied evidence.
 * A handle only identifies a resumed reader. It grants no profile write or model authority.
 */
internal object NativeReadingSessions {
    private val lock = Any()
    private var active: Session? = null

    fun newId(): String = UUID.randomUUID().toString()

    /** Only the reader's own SavedState restores this ID, never portable/imported data. */
    fun open(bookId: Long, savedId: String): Session {
        require(bookId > 0) { "Invalid reading session book" }
        require(savedId.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))) {
            "Invalid reading session identity"
        }
        return Session(bookId, savedId)
    }

    fun activeFor(bookId: Long): Session? = synchronized(lock) { active?.takeIf { it.bookId == bookId } }

    /** Keep the active reader stable through a local observation commit. */
    fun <T> withActive(bookId: Long, id: String, block: (Session) -> T): T? = synchronized(lock) {
        active?.takeIf { it.bookId == bookId && it.id == id }?.let(block)
    }

    class Session internal constructor(val bookId: Long, val id: String) {
        private var closed = false

        fun resume() = synchronized(lock) {
            check(!closed) { "Reading session is closed" }
            active = this
        }

        fun pause() = synchronized(lock) {
            // An old reader's delayed disposal must not revoke its replacement.
            if (active === this) active = null
        }

        fun close() = synchronized(lock) {
            pause()
            closed = true
        }
    }
}
