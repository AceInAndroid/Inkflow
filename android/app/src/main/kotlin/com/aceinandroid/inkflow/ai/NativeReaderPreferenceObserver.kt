package com.aceinandroid.inkflow.ai

import com.aceinandroid.inkflow.BookStore
import com.aceinandroid.inkflow.core.ai.AcceptedAiRequest
import com.aceinandroid.inkflow.core.ai.AiRequestAcceptanceObserver

/** Local acceptance side effect; ordinary reading, draft edits and transport retries never call it. */
internal class NativeReaderPreferenceObserver(
    private val books: BookStore,
    private val enabled: () -> Boolean,
    private val deviceId: () -> String,
) : AiRequestAcceptanceObserver {
    override fun accepted(accepted: AcceptedAiRequest) {
        // An unavailable/opaque local profile must not prevent the user's otherwise valid send.
        try { NativeReadingActions(books).readerPreferences.observeAccepted(accepted, enabled, deviceId) }
        catch (cancelled: kotlin.coroutines.cancellation.CancellationException) { throw cancelled }
        catch (_: Exception) { android.util.Log.w("ReaderPreference", "Local observation was not recorded") }
    }
}
