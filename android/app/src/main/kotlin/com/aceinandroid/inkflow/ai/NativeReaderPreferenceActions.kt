package com.aceinandroid.inkflow.ai

import android.content.ContentValues
import android.database.MatrixCursor
import android.database.sqlite.SQLiteDatabase
import com.aceinandroid.inkflow.BookStore
import com.aceinandroid.inkflow.NativeLibraryMutationGate
import com.aceinandroid.inkflow.NativeReadingSessions
import com.aceinandroid.inkflow.core.ai.AcceptedAiRequest
import com.aceinandroid.inkflow.core.ai.ReaderPreferenceObservation
import com.aceinandroid.inkflow.core.ai.ReaderPreferenceObservations
import com.aceinandroid.inkflow.core.ai.ReadingOutputStructure
import com.aceinandroid.inkflow.NativePortableProfileResets
import com.aceinandroid.inkflow.core.ai.ReaderPreferenceContext
import com.aceinandroid.inkflow.core.ai.ReaderPreferenceRegister
import com.aceinandroid.inkflow.core.ai.ReaderPreferenceVocabulary
import com.aceinandroid.inkflow.core.ai.ReaderProfileCodec
import com.aceinandroid.inkflow.core.ai.ReaderProfileRules
import com.aceinandroid.inkflow.core.ai.ReaderProfileStatus
import org.json.JSONArray
import org.json.JSONObject

/** Captured under the restore gate; null rows and retained reset markers are part of the hash. */
internal data class NativeReaderPreferenceExpectation(val key: String, val hash: String)

/** A validated local display snapshot. Its expectation includes the retained reset fences. */
internal data class NativeReaderPreferencePresentation(
    val expectation: NativeReaderPreferenceExpectation,
    val choice: String?,
    val status: ReaderProfileStatus?,
)

/** Only constructed by NativeReadingActions: same SQLite transaction, snapshot and action journal. */
internal class NativeReaderPreferenceActions(
    private val store: BookStore,
    private val clock: () -> Long,
    private val capture: (String) -> JSONObject,
    private val record: (String, JSONObject, JSONObject, String, Long) -> String,
) {
    private val db get() = store.writableDatabase
    private val table = "tb_reader_profile_items"
    private val prefix = "native.reading:profile."
    private val ttl = 30L * 24 * 60 * 60 * 1000
    private data class Captured(val snapshot: JSONObject, val state: NativeReaderPreferenceState.State?,
        val markers: List<NativePortableProfileResets.Marker>, val hash: String)

    fun expectation(key: String): NativeReaderPreferenceExpectation = locked {
        NativeReaderPreferenceExpectation(key, current(key).hash)
    }

    fun presentation(key: String): NativeReaderPreferencePresentation = locked {
        val captured = current(key)
        val effective = winner(captured)?.effective
        val candidate = captured.state?.candidate?.takeIf { it.canSuggest }
        @Suppress("UNCHECKED_CAST")
        val candidateValue = candidate?.let { ReaderProfileCodec.encode(it)["value"] as Map<String, Any?> }
        NativeReaderPreferencePresentation(NativeReaderPreferenceExpectation(key, captured.hash),
            candidateValue?.let { ReaderPreferenceVocabulary.choice(key, it) }
                ?: effective?.let { ReaderPreferenceVocabulary.choice(key, it.value) },
            candidate?.status ?: effective?.status)
    }

    /** No opaque/legacy/candidate data becomes prompt text. Read-only, under the restore gate. */
    fun contextProjection(): ReaderPreferenceContext.Projection = locked {
        ReaderPreferenceContext.project(ReaderPreferenceVocabulary.choices.keys.mapNotNull { key ->
            // A corrupt/unknown preference remains inert; it must not disable ordinary explicit chat.
            runCatching { winner(current(key)) }.getOrNull()
        })
    }

    private fun winner(captured: Captured): ReaderPreferenceRegister.Record? =
        (listOfNotNull(captured.state?.register) + captured.markers.map(NativePortableProfileResets::register))
            .reduceOrNull(ReaderPreferenceRegister::merge)

    fun confirm(expected: NativeReaderPreferenceExpectation, choice: String, deviceId: String,
        userAuthorized: Boolean): String = decide(expected, choice, deviceId, userAuthorized, "confirm")

    fun reject(expected: NativeReaderPreferenceExpectation, choice: String, deviceId: String,
        userAuthorized: Boolean): String = decide(expected, choice, deviceId, userAuthorized, "reject")

    fun reset(expected: NativeReaderPreferenceExpectation, deviceId: String, userAuthorized: Boolean): String =
        mutate(expected, deviceId, userAuthorized, "reset", null)

    private fun decide(expected: NativeReaderPreferenceExpectation, choice: String, deviceId: String,
        authorized: Boolean, kind: String): String {
        requireNotNull(ReaderPreferenceVocabulary.value(expected.key, choice)) { "Unsupported preference choice" }
        return mutate(expected, deviceId, authorized, kind, choice)
    }

    private fun mutate(expected: NativeReaderPreferenceExpectation, deviceId: String, authorized: Boolean,
        kind: String, choice: String?): String {
        require(authorized) { "Explicit preference authorization required" }
        device(deviceId)
        return locked {
            val previous = current(expected.key)
            require(previous.hash == expected.hash) { "Preference state changed" }
            val now = clock()
            require(now >= 0 && now <= Long.MAX_VALUE - maxOf(ttl, ReaderProfileRules.REJECTION_MILLIS))
            val observed = listOfNotNull(previous.state?.register) + previous.markers.map(NativePortableProfileResets::register)
            val ceiling = previous.state?.observedCounter ?: 0L
            val next = if (kind == "reset") ReaderPreferenceRegister.reset(expected.key, deviceId, observed, ceiling)
            else {
                val old = previous.state
                val created = old?.candidate?.createdAt ?: old?.register?.effective?.createdAt ?: now
                val decision = ReaderPreferenceRegister.Decision(
                    if (kind == "confirm") ReaderProfileStatus.CONFIRMED else ReaderProfileStatus.REJECTED,
                    requireNotNull(ReaderPreferenceVocabulary.value(expected.key, requireNotNull(choice))),
                    created, now, if (kind == "reject") now + ReaderProfileRules.REJECTION_MILLIS else null)
                ReaderPreferenceRegister.decide(expected.key, decision, deviceId, observed, fence(observed), ceiling)
            }
            val nextState = NativeReaderPreferenceState.create(expected.key, next, next.revision!!.counter)
            write(nextState, previous.state != null)
            journal(previous, expected.key, kind, deviceId, now)
        }
    }

    /** Only the gateway acceptance observer calls this; a request/chat ID cannot authenticate a reader. */
    fun observeAccepted(accepted: AcceptedAiRequest, collectionEnabled: () -> Boolean, deviceId: () -> String): String? {
        if (!collectionEnabled()) return null
        val request = accepted.request
        val bookId = request.bookId ?: return null
        val sessionId = request.readingSessionId ?: return null
        return NativeLibraryMutationGate.withLock {
            NativeReadingSessions.withActive(bookId, sessionId) { active ->
                val observation = ReaderPreferenceObservations.fromAccepted(request, collectionEnabled(), active.id)
                    ?: return@withActive null
                locked {
                    val previous = current(observation.key)
                    val now = clock()
                    require(now >= 0 && now <= Long.MAX_VALUE - ttl)
                    val next = observedState(previous.state, previous.markers.map(NativePortableProfileResets::register),
                        observation, now) ?: return@locked null
                    if (next.copyFields() == previous.state?.copyFields()) return@locked null
                    val device = deviceId().also(::device)
                    write(next, previous.state != null)
                    journal(previous, observation.key, "observe", device, now, observation)
                }
            }
        }
    }

    private fun observedState(previous: NativeReaderPreferenceState.State?, resets: List<ReaderPreferenceRegister.Record>,
        observation: ReaderPreferenceObservation, now: Long): NativeReaderPreferenceState.State? {
        val registers = listOfNotNull(previous?.register) + resets
        val winner = registers.reduceOrNull(ReaderPreferenceRegister::merge)
        val candidate = ReaderPreferenceObservations.record(previous?.candidate, winner?.effective, observation, now)
            ?: return null
        return NativeReaderPreferenceState.create(observation.key, winner,
            maxOf(previous?.observedCounter ?: 0L, registers.maxOfOrNull { it.revision!!.counter } ?: 0L), candidate)
    }

    private fun journal(previous: Captured, key: String, kind: String, deviceId: String, now: Long,
        observation: ReaderPreferenceObservation? = null): String {
        val meta = JSONObject().put("version", 1).put("key", key).put("kind", kind).put("deviceId", deviceId)
            .put("beforeHash", ReadingSql.hash(previous.snapshot)).put("resetMarkers", markers(previous.markers))
        observation?.let { meta.put("observation", JSONObject().put("requestId", it.requestId).put("bookId", it.bookId)
            .put("readingSessionId", it.readingSessionId).put("outputStructure", it.outputStructure.choice)) }
        val after = strictObject(capture(key).toString()).put("profileAction", meta)
        validateSnapshots(previous.snapshot.toString(), after.toString(), key)
        return record(key, previous.snapshot, after, kind, now)
    }

    /** Global-only history. Unsupported/malformed records never become actionable entries. */
    fun history(): List<ReadingActionRecord> = locked {
        ReadingSql.rows(db, "tb_agent_actions", "action_type = 'profile' AND book_id IS NULL", emptyArray())
            .mapNotNull { action -> runCatching {
                val checked = validateAction(action)
                if (clock() >= action.getLong("expires_at")) null else ReadingActionRecord(
                    action.getString("id"), action.getString("target_id"), action.getString("status"),
                    action.getLong("created_at"), kind = "profile.${checked.metadata.getString("kind")}")
            }.getOrNull() }.sortedByDescending { it.createdAt }
    }

    fun undo(actionId: String, expected: NativeReaderPreferenceExpectation, deviceId: String,
        userAuthorized: Boolean): NativeReadingUndoResult {
        require(userAuthorized) { "Explicit preference undo authorization required" }
        device(deviceId)
        return locked {
            val action = ReadingSql.rows(db, "tb_agent_actions", "id = ?", arrayOf(actionId)).singleOrNull()
                ?: return@locked NativeReadingUndoResult.MISSING
            val checked = runCatching { validateAction(action) }.getOrNull()
                ?: return@locked NativeReadingUndoResult.UNSUPPORTED
            if (action.getString("target_id") != expected.key) return@locked NativeReadingUndoResult.UNSUPPORTED
            if (action.getString("status") == "undone") return@locked NativeReadingUndoResult.ALREADY_UNDONE
            val now = clock()
            if (now < action.getLong("created_at") || now >= action.getLong("expires_at"))
                return@locked NativeReadingUndoResult.EXPIRED
            val current = runCatching { current(expected.key) }.getOrNull()
                ?: return@locked NativeReadingUndoResult.UNSUPPORTED
            if (current.hash != expected.hash || ReadingSql.hash(current.snapshot) != ReadingSql.hash(checked.afterStateSnapshot) ||
                ReadingSql.hash(markers(current.markers)) != ReadingSql.hash(checked.metadata.getJSONArray("resetMarkers")))
                return@locked NativeReadingUndoResult.CONFLICT
            if (checked.metadata.getString("kind") == "observe") {
                // Observations are local-only. Keep the normalized register/fences and restore only local witnesses.
                val state = requireNotNull(current.state)
                val candidate = checked.previous?.candidate
                if (state.register == null && candidate == null)
                    check(db.delete(table, "profile_key COLLATE BINARY = ?", arrayOf(expected.key)) == 1)
                else write(NativeReaderPreferenceState.create(expected.key, state.register,
                    state.observedCounter!!, candidate), true)
            } else {
                val next = runCatching {
                    ReaderPreferenceRegister.undo(requireNotNull(current.state?.register), checked.previous?.register,
                        deviceId, current.markers.map(NativePortableProfileResets::register), current.state.observedCounter!!)
                }.getOrNull() ?: return@locked NativeReadingUndoResult.UNSUPPORTED
                write(NativeReaderPreferenceState.create(expected.key, next, next.revision!!.counter,
                    checked.previous?.candidate), true)
            }
            check(db.update("tb_agent_actions", ContentValues().apply {
                put("status", "undone"); put("undone_at", now)
            }, "id = ?", arrayOf(actionId)) == 1)
            NativeReadingUndoResult.UNDONE
        }
    }

    private data class Checked(val previous: NativeReaderPreferenceState.State?,
        val next: NativeReaderPreferenceState.State, val metadata: JSONObject, val afterStateSnapshot: JSONObject)

    private fun validateAction(action: JSONObject): Checked {
        require(action.get("action_type") == "profile" && action.isNull("book_id"))
        require(action.get("status") in setOf("applied", "undone"))
        val key = action.getString("target_id")
        val checked = validateSnapshots(action.getString("before_snapshot"), action.getString("after_snapshot"), key)
        val meta = checked.metadata
        require(action.get("session_id") == prefix + meta.getString("kind"))
        require(action.get("after_hash") == ReadingSql.hash(strictObject(action.getString("after_snapshot"))))
        val created = action.get("created_at") as? Long ?: error("Invalid preference action clock")
        val expires = action.get("expires_at") as? Long ?: error("Invalid preference action expiry")
        require(created >= 0 && created <= Long.MAX_VALUE - ttl && expires == created + ttl)
        if (action.getString("status") == "applied") require(action.isNull("undone_at"))
        else require(action.get("undone_at") is Long && action.getLong("undone_at") in created until expires)
        // Replay only the closed decision/reset reducer; journal data never selects arbitrary tables/scopes.
        val observed = listOfNotNull(checked.previous?.register) + decodeMarkers(meta.getJSONArray("resetMarkers"), key)
        val ceiling = checked.previous?.observedCounter ?: 0L
        if (meta.getString("kind") == "observe") {
            val evidence = observation(meta.getJSONObject("observation"))
            val replay = requireNotNull(observedState(checked.previous,
                decodeMarkers(meta.getJSONArray("resetMarkers"), key), evidence, created))
            require(replay.copyFields() == checked.next.copyFields())
            require(checked.previous?.copyFields() != replay.copyFields())
            return checked
        }
        val expected = if (meta.getString("kind") == "reset")
            ReaderPreferenceRegister.reset(key, meta.getString("deviceId"), observed, ceiling)
        else {
            val effective = requireNotNull(checked.next.register?.effective)
            require(effective.decidedAt == created && effective.createdAt ==
                (checked.previous?.candidate?.createdAt ?: checked.previous?.register?.effective?.createdAt ?: created))
            require(effective.status == if (meta.getString("kind") == "confirm") ReaderProfileStatus.CONFIRMED else ReaderProfileStatus.REJECTED)
            require(effective.rejectedUntil == if (effective.status == ReaderProfileStatus.REJECTED) {
                require(created <= Long.MAX_VALUE - ReaderProfileRules.REJECTION_MILLIS)
                created + ReaderProfileRules.REJECTION_MILLIS
            } else null)
            ReaderPreferenceRegister.decide(key, effective, meta.getString("deviceId"), observed, fence(observed), ceiling)
        }
        require(checked.next.candidate == null && checked.next.observedCounter == expected.revision!!.counter &&
            NativeReaderPreferenceRegisterCodec.encode(checked.next.register!!) == NativeReaderPreferenceRegisterCodec.encode(expected))
        return checked
    }

    private fun validateSnapshots(beforeRaw: String, afterRaw: String, key: String): Checked {
        val before = strictObject(beforeRaw)
        val after = strictObject(afterRaw)
        require(before.keys().asSequence().toSet() == setOf("nativeReadingVersion", "scopes"))
        require(after.keys().asSequence().toSet() == setOf("nativeReadingVersion", "scopes", "profileAction"))
        val meta = after.getJSONObject("profileAction")
        val observing = meta.optString("kind") == "observe"
        val fields = setOf("version", "key", "kind", "deviceId", "beforeHash", "resetMarkers") +
            if (observing) setOf("observation") else emptySet()
        require(meta.keys().asSequence().toSet() == fields)
        require(integer(meta.get("version")) == 1L && meta.get("key") == key && meta.get("kind") in setOf("confirm", "reject", "reset", "observe"))
        if (observing) require(observation(meta.getJSONObject("observation")).key == key)
        device(meta.getString("deviceId"))
        require(meta.get("beforeHash") == ReadingSql.hash(before))
        decodeMarkers(meta.getJSONArray("resetMarkers"), key)
        val previous = stateFromSnapshot(before, key)
        val next = requireNotNull(stateFromSnapshot(after, key))
        require(observing || next.register != null)
        val afterState = JSONObject(after.toString()).apply { remove("profileAction") }
        return Checked(previous, next, meta, afterState)
    }

    private fun observation(raw: JSONObject): ReaderPreferenceObservation {
        require(raw.keys().asSequence().toSet() == setOf("requestId", "bookId", "readingSessionId", "outputStructure"))
        val structure = ReadingOutputStructure.entries.single { it.choice == raw.get("outputStructure") }
        return ReaderPreferenceObservation(raw.getString("requestId"), integer(raw.get("bookId")),
            raw.getString("readingSessionId"), structure)
    }

    private fun strictObject(raw: String): JSONObject = JSONObject(
        NativeReaderPreferenceRegisterCodec.encodeObject(NativeReaderPreferenceRegisterCodec.parseObject(raw)))

    private fun stateFromSnapshot(snapshot: JSONObject, key: String): NativeReaderPreferenceState.State? {
        require(key in ReaderPreferenceVocabulary.choices)
        require(integer(snapshot.get("nativeReadingVersion")) == 1L)
        val scopes = snapshot.getJSONArray("scopes")
        require(scopes.length() == 1)
        val scope = scopes.getJSONObject(0)
        require(scope.keys().asSequence().toSet() == setOf("table", "key", "value", "rows"))
        require(scope.get("table") == table && scope.get("key") == "profile_key" && scope.get("value") == key)
        val rows = scope.getJSONArray("rows")
        require(rows.length() <= 1)
        if (rows.length() == 0) return null
        val row = rows.getJSONObject(0)
        require(row.get("profile_key") == key)
        val state = requireNotNull(NativeReaderPreferenceState.parse(key, row.getString("value_json"))) { "Legacy opaque preference" }
        require(state.isSupported)
        state.register?.effective?.let { requireNotNull(ReaderPreferenceVocabulary.choice(key, it.value)) }
        state.candidate?.let {
            @Suppress("UNCHECKED_CAST")
            val value = ReaderProfileCodec.encode(it).getValue("value") as Map<String, Any?>
            requireNotNull(ReaderPreferenceVocabulary.choice(key, value))
        }
        val columns = NativeReaderPreferenceState.values(state).keySet().sorted()
        require(row.keys().asSequence().toSet() == columns.toSet())
        MatrixCursor(columns.toTypedArray()).use { cursor ->
            cursor.addRow(columns.map { if (row.isNull(it)) null else row.get(it) })
            check(cursor.moveToFirst())
            NativeReaderPreferenceState.validateProjection(cursor, state)
        }
        return state
    }

    private fun current(key: String): Captured {
        val snapshot = capture(key)
        // Shared snapshots are known in-process; reparse to enforce the same integer and size contract as journals.
        val checked = strictObject(snapshot.toString())
        val state = stateFromSnapshot(checked, key)
        val resets = NativePortableProfileResets.read(db).filter { it.key == key }.sortedBy { it.device }
        val hash = ReadingSql.hash(JSONObject().put("state", checked).put("resetMarkers", markers(resets)))
        return Captured(checked, state, resets, hash)
    }

    private fun markers(markers: List<NativePortableProfileResets.Marker>) = JSONArray().apply {
        markers.forEach { put(JSONObject().put("key", it.key).put("device", it.device).put("at", it.at)) }
    }

    private fun decodeMarkers(rows: JSONArray, key: String): List<ReaderPreferenceRegister.Record> {
        require(rows.length() <= 10_000)
        val devices = mutableSetOf<String>()
        return (0 until rows.length()).map { index ->
            val row = rows.getJSONObject(index)
            require(row.keys().asSequence().toSet() == setOf("key", "device", "at") && row.get("key") == key)
            val device = row.getString("device")
            require(device.length in 1..128 && device.none { it.isWhitespace() || it.code < 32 || it.code == 127 } && devices.add(device))
            val time = integer(row.get("at"))
            require(time > 0)
            NativePortableProfileResets.register(NativePortableProfileResets.Marker(key, device, time))
        }
    }

    private fun fence(records: List<ReaderPreferenceRegister.Record>) = records.mapNotNull {
        if (it.operation == ReaderPreferenceRegister.Operation.RESET) it.revision else it.acknowledgedReset
    }.maxOrNull()

    private fun write(state: NativeReaderPreferenceState.State, exists: Boolean) {
        val values = NativeReaderPreferenceState.values(state)
        if (exists) check(db.updateWithOnConflict(table, values, "profile_key COLLATE BINARY = ?",
            arrayOf(state.key), SQLiteDatabase.CONFLICT_ABORT) == 1)
        else check(db.insertWithOnConflict(table, null, values, SQLiteDatabase.CONFLICT_ABORT) != -1L)
    }

    private fun integer(value: Any): Long {
        require(value is Long || value is Int) { "Invalid preference integer" }
        return (value as Number).toLong()
    }

    private fun device(id: String) {
        ReaderPreferenceRegister.Revision(1, id)
        require(!id.startsWith("legacy.")) { "Reserved reset bridge identity" }
    }

    private fun <T> locked(block: () -> T): T = NativeLibraryMutationGate.withLock {
        ReadingSql.transaction(db, block)
    }
}
