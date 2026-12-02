package com.aceinandroid.inkflow.ai

import android.content.ContentValues
import android.database.Cursor
import android.util.JsonReader
import android.util.JsonToken
import java.io.StringReader
import com.aceinandroid.inkflow.core.ai.ReaderPreferenceRegister
import com.aceinandroid.inkflow.core.ai.ReaderProfileCodec
import com.aceinandroid.inkflow.core.ai.ReaderProfileRecord
import com.aceinandroid.inkflow.core.ai.ReaderProfileRules
import com.aceinandroid.inkflow.core.ai.ReaderProfileStatus
import org.json.JSONArray

/** The complete register and its SQLite projection are one v22 row. No write/AI authority. */
internal object NativeReaderPreferenceState {
    const val KIND = "inkflow-reader-preference-state"
    private const val VERSION = 1L
    private val fields = setOf("kind", "schemaVersion", "key", "register", "observedCounter", "candidate")

    class State internal constructor(
        private val payload: Map<String, Any?>,
        val key: String,
        val isSupported: Boolean,
        val register: ReaderPreferenceRegister.Record? = null,
        val candidate: ReaderProfileRecord? = null,
        val observedCounter: Long? = null,
    ) {
        internal fun copyFields() = ReaderProfileCodec.snapshot(payload)
    }

    fun create(key: String, register: ReaderPreferenceRegister.Record?, observedCounter: Long,
        candidate: ReaderProfileRecord? = null): State = requireNotNull(decode(key, mapOf(
        "kind" to KIND, "schemaVersion" to VERSION, "key" to key,
        "register" to register?.let(ReaderPreferenceRegister::encode),
        "observedCounter" to observedCounter, "candidate" to candidate?.let(ReaderProfileCodec::encode),
    ))).also { require(it.isSupported) { "Cannot create opaque preference state" } }

    /** Null denotes a legacy plain value, not permission to overwrite or execute that value. */
    fun parse(key: String, text: String): State? {
        if (!claimsStateKind(text)) return null
        return decode(key, NativeReaderPreferenceRegisterCodec.parseObject(text))
    }

    // Historical value_json can be arbitrary opaque text or permissive JSON. Inspect only
    // top-level kind for routing; every claimed state still passes the strict bounded parser.
    // This scan never returns payload data, authority or a fallback executable projection.
    private fun claimsStateKind(text: String): Boolean = try {
        JsonReader(StringReader(text)).use { reader ->
            reader.isLenient = true
            if (reader.peek() != JsonToken.BEGIN_OBJECT) return false
            reader.beginObject()
            while (reader.hasNext()) {
                val name = reader.nextName()
                if (name == "kind" && reader.peek() == JsonToken.STRING) {
                    if (reader.nextString() == KIND) return true
                } else reader.skipValue()
            }
            false
        }
    } catch (_: Exception) { false }

    fun encode(state: State): String = NativeReaderPreferenceRegisterCodec.encodeObject(state.copyFields())

    @Suppress("UNCHECKED_CAST")
    private fun decode(expectedKey: String, raw: Map<String, Any?>): State? {
        val copy = ReaderProfileCodec.snapshot(raw)
        if (copy["kind"] != KIND) return null
        require(copy["key"] == expectedKey && expectedKey.isNotBlank() && expectedKey.length <= 128 &&
            expectedKey.none { it.code < 32 || it.code == 127 }) { "Preference row key mismatch" }
        val version = copy["schemaVersion"] as? Long
        require(version != null && version > 0) { "Invalid preference state version" }
        if (version != VERSION || expectedKey !in ReaderProfileRules.supportedKeys || copy.keys != fields)
            return State(copy, expectedKey, false)
        val ceiling = copy["observedCounter"] as? Long
        require(ceiling != null && ceiling >= 0) { "Invalid preference observed counter" }
        val registered = copy["register"]?.let {
            require(it is Map<*, *>) { "Invalid preference register" }
            ReaderPreferenceRegister.decode(it as Map<String, Any?>).also { value ->
                require(value.key == expectedKey) { "Preference register key mismatch" }
            }
        }
        val candidate = copy["candidate"]?.let {
            require(it is Map<*, *>) { "Invalid local preference candidate" }
            ReaderProfileCodec.decode(it as Map<String, Any?>).also { value ->
                require(value.key == expectedKey) { "Preference candidate key mismatch" }
            }
        }
        require(registered != null || candidate != null) { "Empty preference state" }
        if (registered?.isSupported == false || candidate?.isSupported == false)
            return State(copy, expectedKey, false)
        require(ceiling >= (registered?.revision?.counter ?: 0)) { "Preference revision ceiling regressed" }
        candidate?.let {
            require(it.status == ReaderProfileStatus.CANDIDATE) { "Local observations must be candidates" }
            registered?.effective?.let { effective ->
                require(effective.status == ReaderProfileStatus.REJECTED &&
                    it.createdAt!! >= effective.rejectedUntil!!) { "Candidate overrides a committed preference" }
            }
        }
        return State(copy, expectedKey, true, registered, candidate, ceiling)
    }

    /** Reconstruct known privacy layout; a candidate-only state has no portable row. */
    fun portable(state: State): State? {
        require(state.isSupported) { "Cannot safely export opaque preference state" }
        val register = state.register ?: return null
        return create(state.key, register, state.observedCounter!!)
    }

    /** Exact derived projection. Callers must atomically write this complete row under the library gate. */
    fun values(state: State): ContentValues {
        require(state.isSupported) { "Opaque preference state has no executable projection" }
        val candidate = state.candidate
        val decision = state.register?.effective
        return ContentValues().apply {
            put("profile_key", state.key)
            put("value_json", encode(state))
            put("status", candidate?.status?.id ?: decision?.status?.id ?: "candidate")
            put("confidence", candidate?.confidence ?: if (decision?.status == ReaderProfileStatus.CONFIRMED) 1.0 else 0.0)
            val sessions = candidate?.evidenceSessionIds.orEmpty()
            put("evidence_count", sessions.size)
            put("evidence_sessions_json", JSONArray(sessions).toString())
            put("created_at", candidate?.createdAt ?: decision?.createdAt ?: 0L)
            put("updated_at", candidate?.updatedAt ?: decision?.decidedAt ?: 0L)
            val until = if (candidate != null) null else decision?.rejectedUntil
            if (until == null) putNull("rejected_until") else put("rejected_until", until)
        }
    }

    /** Validates scalar types and every derived field, not just a matching register blob. */
    fun validateProjection(row: Cursor, state: State) {
        val expected = values(state)
        for (entry in expected.valueSet()) {
            val index = row.getColumnIndexOrThrow(entry.key)
            val actualType = row.getType(index)
            when (val value = entry.value) {
                null -> require(actualType == Cursor.FIELD_TYPE_NULL) { "Preference projection mismatch" }
                is String -> {
                    require(actualType == Cursor.FIELD_TYPE_STRING) { "Preference projection text mismatch" }
                    if (entry.key == "value_json") {
                        val actual = parse(state.key, row.getString(index))
                        require(actual?.copyFields() == state.copyFields()) { "Preference payload mismatch" }
                    } else if (entry.key == "evidence_sessions_json") {
                        val text = row.getString(index)
                        require(text.length <= 4096) { "Preference witness projection too large" }
                        val parsed = NativeReaderPreferenceRegisterCodec.parseObject("{\"sessions\":$text}")
                        require(parsed.keys == setOf("sessions")) { "Trailing preference witness data" }
                        require(parsed["sessions"] == state.candidate?.evidenceSessionIds.orEmpty()) {
                            "Preference witness projection mismatch"
                        }
                    } else require(row.getString(index) == value) { "Preference projection mismatch" }
                }
                is Double -> require(actualType in listOf(Cursor.FIELD_TYPE_INTEGER, Cursor.FIELD_TYPE_FLOAT) &&
                    row.getDouble(index) == value) { "Preference confidence mismatch" }
                is Number -> require(actualType == Cursor.FIELD_TYPE_INTEGER && row.getLong(index) == value.toLong()) {
                    "Preference projection integer mismatch"
                }
                else -> error("Unexpected preference projection type")
            }
        }
    }
}
