package com.aceinandroid.inkflow.ai

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.aceinandroid.inkflow.core.ai.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Observed attempts only. Unfinished rows may represent a live call or an interrupted process. */
data class NativeAiAttemptHealth(
    val observed: Int = 0,
    val succeeded: Int = 0,
    val failed: Int = 0,
    val cancelled: Int = 0,
    val unfinished: Int = 0,
    val retries: Int = 0,
    val partialFailures: Int = 0,
    val truncated: Boolean = false,
    val unreadable: Boolean = false,
    val writeFailed: Boolean = false,
)

/** No token/cost inference, body/error logging, provider lookup, task mutation or sync. */
internal class NativeAiAttemptJournal(context: Context, private val clock: () -> Long = System::currentTimeMillis) {
    private val prefs = context.applicationContext.getSharedPreferences("native_ai_workspace", Context.MODE_PRIVATE)

    fun observer(): AiTransportAttemptObserver {
        val traceId = UUID.randomUUID().toString()
        return AiTransportAttemptObserver { record(traceId, it) }
    }

    internal fun record(traceId: String, event: AiTransportAttempt): Boolean = synchronized(NativeAiUsageJournal.lock) {
        try {
            require(UUID.fromString(traceId).toString() == traceId)
            require(event.ordinal in 1..4 && text(event.requestId) && text(event.providerId) && text(event.model))
            require(AiWorkloads.registered[event.workload]?.role == event.role)
            event.bookId?.let { require(it > 0) }
            event.taskId?.let { require(text(it)) }
            event.httpStatus?.let { require(it in 100..599) }
            require((event.httpStatus == null && event.retryable == null) || event.status == AiTransportAttemptStatus.TRANSPORT_FAILURE)
            val adoptedPreferenceKeys = event.adoptedPreferenceKeys.toList()
            validateAdoptedKeys(adoptedPreferenceKeys)
            val now = clock().also { require(it >= 0) }
            val root = prefs.getString(KEY, null)?.let(::parse) ?: empty()
            val rows = root.getJSONArray("attempts")
            val retained = (0 until rows.length()).map { rows.getJSONObject(it) }.toMutableList()
            val index = retained.indexOfFirst { it.getString("traceId") == traceId && it.getInt("ordinal") == event.ordinal }
            val old = retained.getOrNull(index)
            if (old != null) {
                require(adoptedKeys(old) == adoptedPreferenceKeys)
                require(listOf("requestId" to event.requestId, "workload" to event.workload,
                    "role" to event.role.name, "providerId" to event.providerId, "model" to event.model)
                    .all { (key, value) -> old.getString(key) == value })
                require((if (old.has("bookId")) old.getLong("bookId") else null) == event.bookId &&
                    (if (old.has("taskId")) old.getString("taskId") else null) == event.taskId)
                if (old.getString("status") != AiTransportAttemptStatus.STARTED.name) {
                    // Replayed start or duplicate terminal cannot revive or alter a completed attempt.
                    return@synchronized event.status == AiTransportAttemptStatus.STARTED ||
                        (old.getString("status") == event.status.name && old.getBoolean("partialOutput") == event.partialOutput &&
                            (if (old.has("httpStatus")) old.getInt("httpStatus") else null) == event.httpStatus &&
                            (if (old.has("retryable")) old.getBoolean("retryable") else null) == event.retryable)
                }
            }
            val started = old?.getLong("startedAt") ?: now
            val row = JSONObject().put("traceId", traceId).put("ordinal", event.ordinal)
                .put("requestId", event.requestId).put("workload", event.workload).put("role", event.role.name)
                .put("providerId", event.providerId).put("model", event.model)
                .put("status", event.status.name).put("partialOutput", event.partialOutput)
                .put("adoptedPreferenceKeys", JSONArray(adoptedPreferenceKeys))
                .put("startedAt", started).put("updatedAt", maxOf(started, now))
            event.bookId?.let { row.put("bookId", it) }
            event.taskId?.let { row.put("taskId", it) }
            event.httpStatus?.let { row.put("httpStatus", it) }
            event.retryable?.let { row.put("retryable", it) }
            if (index >= 0) retained[index] = row else retained += row
            var truncated = root.getBoolean("truncated")
            val cutoff = now - MAX_AGE_MS
            retained.removeAll { (it.getLong("updatedAt") < cutoff).also { removed -> if (removed) truncated = true } }
            retained.sortBy { it.getLong("updatedAt") }
            while (retained.size > MAX_RECORDS) { retained.removeAt(0); truncated = true }
            fun encode() = empty().put("attempts", JSONArray(retained)).put("truncated", truncated).toString()
            var encoded = encode()
            while (encoded.toByteArray(Charsets.UTF_8).size > MAX_BYTES && retained.size > 1) {
                retained.removeAt(0); truncated = true; encoded = encode()
            }
            require(encoded.toByteArray(Charsets.UTF_8).size <= MAX_BYTES)
            val saved = prefs.edit().putString(KEY, encoded).commit()
            if (!saved) markIncomplete()
            saved
        } catch (_: Exception) { markIncomplete(); false }
    }

    private fun markIncomplete() { runCatching { prefs.edit(commit = true) { putBoolean(INCOMPLETE_KEY, true) } } }

    companion object {
        internal const val KEY = "transport_attempts_v1"
        internal const val INCOMPLETE_KEY = "transport_attempts_incomplete"
        internal const val MAX_RECORDS = 2048
        internal const val MAX_BYTES = 1024 * 1024
        internal const val MAX_AGE_MS = 366L * 86400000
        private val fields = setOf("traceId", "ordinal", "requestId", "workload", "role", "providerId", "model",
            "status", "partialOutput", "startedAt", "updatedAt")
        private val promptPreferenceKeys = ReaderPreferenceVocabulary.choices.filter { (key, choices) ->
            choices.any { choice -> ReaderPreferenceVocabulary.value(key, choice)?.let { value ->
                ReaderPreferenceVocabulary.instruction(key, value) != null
            } == true }
        }.keys
        private fun validateAdoptedKeys(keys: List<String>) {
            require(keys.size <= promptPreferenceKeys.size && keys.all { it in promptPreferenceKeys })
            require(keys == keys.distinct().sorted())
        }
        private fun adoptedKeys(row: JSONObject): List<String> {
            if (!row.has("adoptedPreferenceKeys")) return emptyList() // Version 1 before adoption audit.
            val keys = row.getJSONArray("adoptedPreferenceKeys")
            require(keys.length() <= promptPreferenceKeys.size)
            return (0 until keys.length()).map { index ->
                val key = keys.get(index)
                require(key is String)
                key
            }.also(::validateAdoptedKeys)
        }
        private fun text(value: String) = value.isNotBlank() && value.length <= 512 && value.none(Char::isISOControl)
        private fun empty() = JSONObject().put("version", 1).put("attempts", JSONArray()).put("truncated", false)
        private fun parse(raw: String): JSONObject {
            require(raw.toByteArray(Charsets.UTF_8).size <= MAX_BYTES)
            val root = NativeAiUsageJournal.objectValue(raw)
            require(root.keys().asSequence().toSet() == setOf("version", "attempts", "truncated"))
            require(root.opt("version") == 1 && root.opt("truncated") is Boolean)
            val rows = root.getJSONArray("attempts")
            require(rows.length() <= MAX_RECORDS)
            val ids = mutableSetOf<Pair<String, Int>>()
            repeat(rows.length()) { i ->
                val row = rows.getJSONObject(i)
                require(row.keys().asSequence().toSet() - setOf("bookId", "taskId", "httpStatus", "retryable", "adoptedPreferenceKeys") == fields)
                adoptedKeys(row)
                require(!row.has("bookId") || NativeAiUsageJournal.count(row.opt("bookId"))?.let { it > 0 } == true)
                require(!row.has("taskId") || (row.opt("taskId") is String && text(row.getString("taskId"))))
                require(fields.filter { it !in setOf("ordinal", "partialOutput", "startedAt", "updatedAt") }
                    .all { row.opt(it) is String && text(row.getString(it)) })
                require(UUID.fromString(row.getString("traceId")).toString() == row.getString("traceId"))
                val ordinal = NativeAiUsageJournal.count(row.opt("ordinal"))
                require(ordinal != null && ordinal in 1L..4L && ids.add(row.getString("traceId") to ordinal.toInt()))
                require(AiWorkloads.registered[row.getString("workload")]?.role?.name == row.getString("role"))
                require(AiTransportAttemptStatus.entries.any { it.name == row.getString("status") })
                require(!row.has("httpStatus") || NativeAiUsageJournal.count(row.opt("httpStatus")) in 100L..599L)
                require(!row.has("retryable") || row.opt("retryable") is Boolean)
                require((!row.has("httpStatus") && !row.has("retryable")) ||
                    row.getString("status") == AiTransportAttemptStatus.TRANSPORT_FAILURE.name)
                require(row.opt("partialOutput") is Boolean)
                val start = NativeAiUsageJournal.count(row.opt("startedAt"))
                val update = NativeAiUsageJournal.count(row.opt("updatedAt"))
                require(start != null && update != null && update >= start)
            }
            return root
        }

        internal fun read(prefs: SharedPreferences, now: Long = System.currentTimeMillis()): NativeAiAttemptHealth {
            val writeFailed = runCatching { prefs.getBoolean(INCOMPLETE_KEY, false) }.getOrDefault(true)
            return try {
                val root = prefs.getString(KEY, null)?.let(::parse) ?: empty()
                val array = root.getJSONArray("attempts")
                val all = (0 until array.length()).map { array.getJSONObject(it) }
                val rows = all.filter { it.getLong("updatedAt") >= now - MAX_AGE_MS }
                fun count(status: AiTransportAttemptStatus) = rows.count { it.getString("status") == status.name }
                val failureStatuses = setOf(AiTransportAttemptStatus.TRANSPORT_FAILURE.name,
                    AiTransportAttemptStatus.CALLBACK_FAILURE.name, AiTransportAttemptStatus.FAILURE.name)
                NativeAiAttemptHealth(rows.size, count(AiTransportAttemptStatus.SUCCEEDED),
                    rows.count { it.getString("status") in failureStatuses }, count(AiTransportAttemptStatus.CANCELLED),
                    count(AiTransportAttemptStatus.STARTED), rows.count { it.getInt("ordinal") > 1 },
                    rows.count { it.getString("status") in failureStatuses && it.getBoolean("partialOutput") },
                    root.getBoolean("truncated") || all.size != rows.size, writeFailed = writeFailed)
            } catch (_: Exception) { NativeAiAttemptHealth(unreadable = true, writeFailed = writeFailed) }
        }
    }
}
