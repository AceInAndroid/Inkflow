package com.aceinandroid.inkflow

import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aceinandroid.inkflow.ai.NativeReaderPreferenceState
import com.aceinandroid.inkflow.ai.NativeReadingActions
import com.aceinandroid.inkflow.ai.ReadingSql
import com.aceinandroid.inkflow.core.ai.ReaderPreferenceRegister
import com.aceinandroid.inkflow.core.ai.ReaderPreferenceVocabulary
import com.aceinandroid.inkflow.core.ai.ReaderProfileCodec
import com.aceinandroid.inkflow.core.ai.ReaderProfileRecord
import com.aceinandroid.inkflow.core.ai.ReaderProfileRules
import com.aceinandroid.inkflow.core.ai.ReaderProfileStatus
import com.aceinandroid.inkflow.core.sync.DeltaRow
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Real v22 SQLite integration; every fixture owns its database, preferences and files. */
@RunWith(AndroidJUnit4::class)
class NativeReaderPreferenceSyncStoreTest {
    private val key = "explanationDepth"
    private val otherKey = "teachingStyle"
    private val profiles = "tb_reader_profile_items"
    private val resets = "tb_reading_sync_tombstones"

    @Test fun captureRebuildsCompletePortableRowsWithoutPrivateWitnessesOrSourceWrites() = fixtures { left, right ->
        val witness = "PRIVATE_REAL_SESSION_${UUID.randomUUID()}"
        val observation = candidate(key, 30, witness)
        val fence = NativePortableProfileResets.register(NativePortableProfileResets.Marker(key, "old-device", 7)).revision!!
        val rejection = decision(counter = 8, status = ReaderProfileStatus.REJECTED, until = 30, acknowledged = fence)
        left.put(state(rejection, ceiling = 500, candidate = observation))
        left.put(state(ReaderPreferenceRegister.reset(otherKey, "left"), candidate = candidate(otherKey, 40, witness)))
        val candidateOnlyKey = "explanationOrder"
        left.put(NativeReaderPreferenceState.create(candidateOnlyKey, null, 0,
            candidate(candidateOnlyKey, 50, witness)))
        // An actual action journal has a private before-image, not a synthetic privacy canary.
        val journalKey = "outputStructure"
        left.put(NativeReaderPreferenceState.create(journalKey, null, 0, candidate(journalKey, 60, witness)))
        val actionId = left.actions.readerPreferences.confirm(left.actions.readerPreferences.expectation(journalKey),
            "prose", "left", true)
        left.marker(key, "old-device", 7)
        left.insert(resets, marker(key, "vocabulary-device", 8) + ("entity_type" to "vocabulary"))
        assertTrue(left.rows(profiles).toString().contains(witness))
        assertTrue(left.rows("tb_agent_actions").single().getString("before_snapshot").contains(witness))
        val before = left.snapshot()
        val outgoing = left.sync.capture()
        assertEquals(before, left.snapshot())
        assertEquals("inkflow.reader-preferences.v1", outgoing.type)
        assertEquals("inkflow/data/reader-preferences/v1", NativeReaderPreferenceDelta.DIRECTORY)
        assertEquals("left", outgoing.deviceId)
        assertNull(outgoing.bookKey)
        assertEquals(setOf(profiles, resets), outgoing.rows.keys)
        assertEquals(setOf(key, otherKey, journalKey), outgoing.rows.getValue(profiles).map { it["profile_key"] }.toSet())
        assertEquals(listOf(marker(key, "old-device", 7)), outgoing.rows.getValue(resets))
        val expected = listOf(key, otherKey, journalKey).associateWith { preference ->
            row(requireNotNull(NativeReaderPreferenceState.portable(left.state(preference))))
        }
        outgoing.rows.getValue(profiles).forEach { portable ->
            assertEquals(setOf("profile_key", "value_json", "status", "confidence", "evidence_count",
                "evidence_sessions_json", "created_at", "updated_at", "rejected_until"), portable.keys)
            assertEquals(expected.getValue(portable["profile_key"] as String), portable)
            assertEquals(0, (portable["evidence_count"] as Number).toInt())
            assertEquals("[]", portable["evidence_sessions_json"])
            assertNull(JSONObject(portable["value_json"] as String).opt("candidate").takeUnless { it === JSONObject.NULL })
        }
        val rejectionRow = outgoing.rows.getValue(profiles).single { it["profile_key"] == key }
        assertEquals("rejected", rejectionRow["status"])
        assertEquals(0.0, (rejectionRow["confidence"] as Number).toDouble(), 0.0)
        assertEquals(10L, (rejectionRow["created_at"] as Number).toLong())
        assertEquals(20L, (rejectionRow["updated_at"] as Number).toLong())
        assertEquals(30L, (rejectionRow["rejected_until"] as Number).toLong())
        val resetRow = outgoing.rows.getValue(profiles).single { it["profile_key"] == otherKey }
        assertEquals("candidate", resetRow["status"])
        assertEquals(0.0, (resetRow["confidence"] as Number).toDouble(), 0.0)
        assertEquals(0L, (resetRow["created_at"] as Number).toLong())
        assertEquals(0L, (resetRow["updated_at"] as Number).toLong())
        assertNull(resetRow["rejected_until"])
        val encoded = outgoing.encode()
        listOf(witness, actionId, "before_snapshot", "after_snapshot", "native.reading:profile.",
            "evidenceSessionIds", "detailed").forEach {
            assertFalse("Private material exported: $it", encoded.contains(it))
        }
        // Exercise the real transport boundary as well as the in-process capture.
        right.sync.merge(NativeIncrementalSyncPackage.decode(encoded))
        assertEquals(expected.getValue(key), row(right.state(key)))
        assertEquals(30L, right.state(key).register!!.effective!!.rejectedUntil)
        assertTrue(right.rows("tb_agent_actions").isEmpty())
        assertEquals(before, left.snapshot())
    }

    @Test fun reverseMergesConvergeAndRepeatedDeliveryDoesNotWriteOrJournal() = fixtures { left, right ->
        left.put(state(decision(device = "left", choice = "brief")))
        right.put(state(decision(device = "right", choice = "detailed")))
        val fromLeft = left.sync.capture()
        val fromRight = right.sync.capture()
        assertEquals(1, left.sync.merge(fromRight))
        assertEquals(1, right.sync.merge(fromLeft))
        assertEquals(row(left.state()), row(right.state()))
        assertEquals("detailed", left.state().register!!.effective!!.value["depth"])
        val beforeLeft = left.snapshot()
        val beforeRight = right.snapshot()
        listOf(left, right).forEach { fixture ->
            fixture.db.execSQL("CREATE TEMP TRIGGER fail_replay_update BEFORE UPDATE ON $profiles " +
                "BEGIN SELECT RAISE(ABORT, 'idempotent replay attempted a write'); END")
        }
        assertEquals(0, left.sync.merge(right.sync.capture()))
        assertEquals(0, right.sync.merge(left.sync.capture()))
        left.sync.merge(fromRight)
        right.sync.merge(fromLeft)
        assertEquals(beforeLeft, left.snapshot())
        assertEquals(beforeRight, right.snapshot())
        assertTrue(left.rows("tb_agent_actions").isEmpty())
        assertTrue(right.rows("tb_agent_actions").isEmpty())
    }

    @Test fun malformedLaterRowCannotCommitAnEarlierValidRow() = fixtures { left, _ ->
        val before = left.snapshot()
        val good = row(state(decision()))
        val bad = row(state(decision(preference = otherKey))) + ("evidence_count" to 1L)
        rejected { left.sync.merge(pack(listOf(good, bad))) }
        assertEquals(before, left.snapshot())
    }

    @Test fun losingHighRevisionAndCeilingRemainObservedByTheNextAuthorizedAction() = fixtures { left, right ->
        val reset = ReaderPreferenceRegister.reset(key, "left", observedCounter = 9)
        left.put(state(reset, ceiling = 12))
        val stale = decision(device = "right", counter = 800)
        right.put(state(stale, ceiling = 900))
        val fromLeft = left.sync.capture()
        val fromRight = right.sync.capture()
        left.sync.merge(fromRight)
        right.sync.merge(fromLeft)
        assertEquals(row(left.state()), row(right.state()))
        assertEquals(ReaderPreferenceRegister.Operation.RESET, left.state().register!!.operation)
        assertEquals(900L, left.state().observedCounter)
        left.actions.readerPreferences.confirm(left.actions.readerPreferences.expectation(key), "brief", "left", true)
        assertEquals(901L, left.state().register!!.revision!!.counter)
        assertEquals(reset.revision, left.state().register!!.acknowledgedReset)
        right.sync.merge(left.sync.capture())
        assertEquals(row(left.state()), row(right.state()))
        assertEquals(1, left.rows("tb_agent_actions").size)
        assertTrue(right.rows("tb_agent_actions").isEmpty())
    }

    @Test fun resetFenceTravelsWithAcknowledgementAndStopsLaterUnacknowledgedDecisions() = fixtures { left, right ->
        val old = decision(counter = 5)
        val reset = ReaderPreferenceRegister.reset(key, "left", listOf(old))
        left.put(state(old))
        left.sync.merge(pack(listOf(row(state(reset)))))
        assertNull(left.state().register!!.effective)
        left.sync.merge(pack(listOf(row(state(decision(counter = 100))))))
        assertEquals(reset.revision, left.state().register!!.revision)
        assertEquals(100L, left.state().observedCounter)
        val acknowledged = decision(device = "left", counter = 101, acknowledged = reset.revision)
        left.sync.merge(pack(listOf(row(state(acknowledged)))))
        // Fresh peer sees only a decision carrying the fence, never the original reset row.
        right.sync.merge(left.sync.capture())
        right.sync.merge(pack(listOf(row(state(decision(counter = 900))))))
        right.sync.merge(pack(listOf(row(state(old)), row(state(decision(preference = otherKey))))))
        assertEquals(acknowledged.revision, right.state().register!!.revision)
        assertEquals(reset.revision, right.state().register!!.acknowledgedReset)
        assertEquals(900L, right.state().observedCounter)
        left.sync.merge(right.sync.capture())
        assertEquals(row(left.state()), row(right.state()))
        assertTrue(left.rows("tb_agent_actions").isEmpty())
        assertTrue(right.rows("tb_agent_actions").isEmpty())
    }

    @Test fun equalCounterResetWinsBeforeDeviceTieBreakInBothOrders() = fixtures { left, right ->
        val reset = ReaderPreferenceRegister.reset(key, "a-reset", observedCounter = 9)
        left.put(state(reset))
        right.put(state(decision(device = "z-decision", counter = 10)))
        val a = left.sync.capture()
        val b = right.sync.capture()
        left.sync.merge(b)
        right.sync.merge(a)
        assertEquals(row(left.state()), row(right.state()))
        assertEquals(reset.revision, left.state().register!!.revision)
        assertNull(left.state().register!!.effective)
    }

    @Test fun legacyMarkersUnionByDeviceKeepMaximumAndRequireDeterministicAcknowledgement() = fixtures { left, right ->
        left.marker(key, "old-a", 100)
        right.marker(key, "old-b", 200)
        right.marker(key, "old-a", 50)
        val a = left.sync.capture()
        val b = right.sync.capture()
        assertTrue(a.rows.getValue(profiles).isEmpty())
        left.sync.merge(b)
        right.sync.merge(a)
        val expectedMarkers = setOf(marker(key, "old-a", 100), marker(key, "old-b", 200))
        assertEquals(expectedMarkers, left.sync.capture().rows.getValue(resets).toSet())
        assertEquals(expectedMarkers, right.sync.capture().rows.getValue(resets).toSet())
        assertEquals(row(left.state()), row(right.state()))
        val expectedFence = NativePortableProfileResets.register(NativePortableProfileResets.Marker(key, "old-b", 200)).revision
        assertEquals(expectedFence, left.state().register!!.revision)
        left.sync.merge(pack(listOf(row(state(decision(counter = 1_000))))))
        assertNull(left.state().register!!.effective)
        assertEquals(1_000L, left.state().observedCounter)
        left.actions.readerPreferences.confirm(left.actions.readerPreferences.expectation(key), "brief", "left", true)
        assertEquals(expectedFence, left.state().register!!.acknowledgedReset)
        assertEquals(1_001L, left.state().register!!.revision!!.counter)
        right.sync.merge(left.sync.capture())
        right.sync.merge(pack(markers = listOf(marker(key, "old-a", 1))))
        assertEquals(row(left.state()), row(right.state()))
        assertEquals(expectedMarkers, right.sync.capture().rows.getValue(resets).toSet())
        assertEquals("brief", right.state().register!!.effective!!.value["depth"])
    }

    @Test fun rejectionExpiryIsNeverRenewedByReplayHigherRevisionOrRoundTrip() = fixtures { left, right ->
        val rejected = decision(counter = 3, status = ReaderProfileStatus.REJECTED, until = 30)
        left.put(state(rejected, ceiling = 600))
        right.sync.merge(left.sync.capture())
        // Same effective decision at a newer logical revision still owns its original TTL.
        val revised = decision(counter = 700, status = ReaderProfileStatus.REJECTED, until = 30)
        right.sync.merge(pack(listOf(row(state(revised)))))
        repeat(3) {
            left.sync.merge(right.sync.capture())
            right.sync.merge(left.sync.capture())
            listOf(left, right).forEach { fixture ->
                val effective = fixture.state().register!!.effective!!
                assertEquals(10L, effective.createdAt)
                assertEquals(20L, effective.decidedAt)
                assertEquals(30L, effective.rejectedUntil)
                assertEquals(30L, fixture.rows(profiles).single().getLong("rejected_until"))
            }
        }
        assertEquals(row(left.state()), row(right.state()))
    }

    @Test fun unchangedRegisterPreservesCandidateEvenWhenIncomingCeilingAdvances() = fixtures { left, _ ->
        val register = decision(status = ReaderProfileStatus.REJECTED, until = 30)
        val observation = candidate(at = 30)
        left.put(state(register, candidate = observation))
        val original = ReaderProfileCodec.encode(left.state().candidate!!)
        left.sync.merge(pack(listOf(row(state(register, ceiling = 800)))))
        assertEquals(800L, left.state().observedCounter)
        assertEquals(original, ReaderProfileCodec.encode(left.state().candidate!!))
        val before = left.snapshot()
        left.sync.merge(left.sync.capture())
        assertEquals(before, left.snapshot())
    }

    @Test fun newConfirmedDecisionClearsLocalCandidateIncludingCandidateOnlyState() = fixtures { left, _ ->
        left.put(NativeReaderPreferenceState.create(key, null, 0, candidate()))
        left.sync.merge(pack(listOf(row(state(decision(counter = 2))))))
        assertNull(left.state().candidate)
        assertEquals("confirmed", left.rows(profiles).single().getString("status"))
        assertEquals("[]", left.rows(profiles).single().getString("evidence_sessions_json"))
        left.put(state(decision(counter = 3, status = ReaderProfileStatus.REJECTED, until = 30), candidate = candidate()))
        left.sync.merge(pack(listOf(row(state(decision(counter = 4))))))
        assertNull(left.state().candidate)
        assertTrue(left.rows("tb_agent_actions").isEmpty())
    }

    @Test fun changedRejectionKeepsCandidateOnlyAtOrAfterItsOriginalExpiry() = fixtures { left, _ ->
        listOf(29L, 30L, 31L).forEach { at ->
            left.put(NativeReaderPreferenceState.create(key, null, 0, candidate(at = at)))
            left.sync.merge(pack(listOf(row(state(decision(counter = 2,
                status = ReaderProfileStatus.REJECTED, until = 30))))))
            assertEquals("Candidate boundary at $at", at >= 30, left.state().candidate != null)
            assertEquals(30L, left.state().register!!.effective!!.rejectedUntil)
        }
        left.put(state(decision(status = ReaderProfileStatus.REJECTED, until = 30), candidate = candidate(at = 30)))
        left.sync.merge(pack(listOf(row(state(decision(counter = 2, status = ReaderProfileStatus.REJECTED, until = 40))))))
        assertNull(left.state().candidate)
        assertEquals(40L, left.state().register!!.effective!!.rejectedUntil)
    }

    @Test fun remoteResetAndLegacyFencePreserveLocalCandidateButNeverExportItsWitness() = fixtures { left, right ->
        val witness = "PRIVATE_RESET_OBSERVATION_${UUID.randomUUID()}"
        val observation = candidate(witness = witness)
        val expected = ReaderProfileCodec.encode(observation)
        val reset = ReaderPreferenceRegister.reset(key, "left", observedCounter = 9)
        left.put(state(reset, candidate = observation))
        left.sync.merge(pack(listOf(row(state(reset, ceiling = 500)))))
        assertEquals(expected, ReaderProfileCodec.encode(left.state().candidate!!))
        // A losing operation raises the observed ceiling without invalidating the local overlay.
        left.sync.merge(pack(listOf(row(state(decision(counter = 400))))))
        assertEquals(expected, ReaderProfileCodec.encode(left.state().candidate!!))
        assertEquals(reset.revision, left.state().register!!.revision)
        val newer = ReaderPreferenceRegister.reset(key, "remote", listOf(reset), observedCounter = 500)
        left.sync.merge(pack(listOf(row(state(newer)))))
        assertEquals(expected, ReaderProfileCodec.encode(left.state().candidate!!))
        left.sync.merge(pack(markers = listOf(marker(at = 600))))
        assertEquals(expected, ReaderProfileCodec.encode(left.state().candidate!!))
        assertEquals(600L, left.state().register!!.revision!!.counter)
        val before = left.snapshot()
        val outgoing = left.sync.capture()
        assertEquals(before, left.snapshot())
        assertFalse(outgoing.encode().contains(witness))
        val portable = outgoing.rows.getValue(profiles).single()
        assertEquals(row(state(left.state().register!!, ceiling = 600)), portable)
        assertEquals("[]", portable["evidence_sessions_json"])
        right.sync.merge(NativeIncrementalSyncPackage.decode(outgoing.encode()))
        assertNull(right.state().candidate)
        assertEquals(ReaderPreferenceRegister.Operation.RESET, right.state().register!!.operation)
        assertEquals(expected, ReaderProfileCodec.encode(left.state().candidate!!))
        assertTrue(left.rows("tb_agent_actions").isEmpty())
        assertTrue(right.rows("tb_agent_actions").isEmpty())
    }

    @Test fun malformedProjectionAndNumericFieldsRejectWholePackageWithoutWrites() = fixtures { left, _ ->
        val good = row(state(decision(preference = otherKey)))
        val portable = row(state(decision(status = ReaderProfileStatus.REJECTED, until = 30)))
        val invalid = mutableListOf<DeltaRow>()
        portable.keys.forEach { column -> invalid += portable - column }
        invalid += portable + ("future_column" to "private")
        invalid += portable + ("profile_key" to otherKey)
        invalid += portable + ("status" to "confirmed")
        invalid += portable + ("evidence_sessions_json" to "[\"PRIVATE_WITNESS\"]")
        invalid += portable + ("evidence_sessions_json" to "[] trailing")
        listOf("confidence", "evidence_count", "created_at", "updated_at", "rejected_until").forEach { field ->
            listOf<Any?>(null, "30", -1L, 0.5, true, Long.MAX_VALUE).forEach { value ->
                invalid += portable + (field to value)
            }
        }
        invalid += portable + ("confidence" to Double.NaN)
        invalid += portable + ("confidence" to Double.POSITIVE_INFINITY)
        invalid.forEachIndexed { index, bad ->
            val before = left.snapshot()
            rejected { left.sync.merge(pack(listOf(good, bad))) }
            assertEquals("Malformed projection case $index", before, left.snapshot())
        }
    }

    @Test fun unknownDuplicateCandidateAndWrongScopeInputsRejectEntirePackage() = fixtures { left, _ ->
        val valid = row(state(decision()))
        val other = row(state(decision(preference = otherKey)))
        val candidateState = state(decision(status = ReaderProfileStatus.REJECTED, until = 30), candidate = candidate())
        val candidateOnly = NativeReaderPreferenceState.create(key, null, 0, candidate())
        val raw = valid.getValue("value_json") as String
        val badJson = listOf(
            JSONObject(raw).put("schemaVersion", 99).toString(),
            JSONObject(raw).put("unknown", "PRIVATE_FUTURE_PAYLOAD").toString(),
            JSONObject(raw).put("observedCounter", 1.5).toString(),
            JSONObject(raw).put("observedCounter", "1").toString(),
            JSONObject(raw).put("observedCounter", -1).toString(),
            JSONObject(raw).put("observedCounter", JSONObject.NULL).toString(),
            raw.replaceFirst("{", "{\"schemaVersion\":1,"),
            raw.dropLast(1),
            "{\"depth\":\"brief\"}",
        ) + listOf("schemaVersion", "counter", "createdAt", "decidedAt").flatMap { field ->
            listOf("1.5", "\"1\"", "-1", "9223372036854775808").map { value ->
                raw.replace(Regex("\"$field\":(?:[0-9]+)"), "\"$field\":$value")
            }
        }
        val rejectedRow = row(state(decision(status = ReaderProfileStatus.REJECTED, until = 30)))
        val rejectionJson = rejectedRow.getValue("value_json") as String
        val invalidExpiry = listOf("30.5", "\"30\"", "20", "-1", "9223372036854775808").map { expiry ->
            pack(listOf(other, rejectedRow + ("value_json" to rejectionJson.replace("\"rejectedUntil\":30", "\"rejectedUntil\":$expiry"))))
        }
        val packages = badJson.map { pack(listOf(other, valid + ("value_json" to it))) } + invalidExpiry + listOf(
            pack(listOf(other, row(candidateState))),
            pack(listOf(other, row(candidateOnly))),
            pack(listOf(valid, valid)),
            pack(listOf(other), listOf(marker(), marker())),
            pack(listOf(other), listOf(marker() + ("entity_type" to "vocabulary"))),
            pack(listOf(other), listOf(marker() + ("entity_id" to "future.preference"))),
            pack(listOf(other), listOf(marker() + ("book_id" to 42L))),
            pack(listOf(other), listOf(marker() + ("deleted_at" to 0L))),
            pack(listOf(other), listOf(marker() + ("deleted_at" to 0.5))),
            pack(listOf(other), listOf(marker() + ("deleted_at" to "100"))),
            pack(listOf(other), listOf(marker() + ("device_id" to "bad device"))),
            pack(listOf(other), listOf(marker() + ("extra" to 1L))),
            pack(listOf(other), listOf(marker() - "book_id")),
            pack(listOf(valid)).copy(bookKey = "not-global"),
            pack(listOf(valid)).copy(type = "unknown.type"),
            pack(listOf(valid)).copy(rows = mapOf("tb_agent_actions" to listOf(valid))),
        )
        packages.forEachIndexed { index, data ->
            val before = left.snapshot()
            rejected { left.sync.merge(data) }
            assertEquals("Malformed envelope/state case $index", before, left.snapshot())
        }
    }

    @Test fun identicalRevisionWithDifferentDecisionFailsClosedIncludingEarlierRowsAndMarkers() = fixtures { left, _ ->
        left.put(state(decision(choice = "brief")))
        val before = left.snapshot()
        val colliding = row(state(decision(choice = "detailed")))
        rejected { left.sync.merge(pack(listOf(row(state(decision(preference = otherKey))), colliding),
            listOf(marker(otherKey, at = 40)))) }
        assertEquals(before, left.snapshot())
    }

    @Test fun triggerFailureOnLaterInsertRollsBackEarlierProfileAndResetWrites() = fixtures { left, _ ->
        // TEMP triggers reach the write path; persistent privacy-table triggers are rejected at validation.
        left.db.execSQL("CREATE TEMP TRIGGER fail_sync_reset BEFORE INSERT ON $resets " +
            "WHEN NEW.device_id = 'fail-device' BEGIN SELECT RAISE(ABORT, 'sync rollback sentinel'); END")
        val before = left.snapshot()
        rejected("sync rollback sentinel") { left.sync.merge(pack(listOf(row(state(decision())), row(state(decision(preference = otherKey)))),
            listOf(marker(key, "ok-device", 40), marker(otherKey, "fail-device", 50)))) }
        assertEquals(before, left.snapshot())
        assertTrue(left.rows(profiles).isEmpty())
        assertTrue(left.rows(resets).isEmpty())
        assertTrue(left.rows("tb_agent_actions").isEmpty())
        left.db.execSQL("DROP TRIGGER fail_sync_reset")
        left.sync.merge(pack(listOf(row(state(decision())))))
        assertNotNull(left.state().register!!.effective)
    }

    @Test fun updateTriggerFailureRestoresOriginalCandidateAndWholeBatch() = fixtures { left, _ ->
        left.put(NativeReaderPreferenceState.create(key, null, 0, candidate()))
        left.db.execSQL("CREATE TEMP TRIGGER fail_sync_update BEFORE UPDATE ON $profiles " +
            "WHEN NEW.profile_key = '$key' BEGIN SELECT RAISE(ABORT, 'update rollback sentinel'); END")
        val before = left.snapshot()
        rejected("update rollback sentinel") { left.sync.merge(pack(listOf(row(state(decision(preference = otherKey))), row(state(decision()))))) }
        assertEquals(before, left.snapshot())
        assertNotNull(left.state().candidate)
        assertNull(left.state().register)
    }

    @Test fun importedReplaceOnStatusConstraintCannotDeleteAnotherProfileDuringUpdate() = fixtures { left, _ ->
        val sql = left.db.rawQuery("SELECT sql FROM sqlite_master WHERE type = 'table' AND name = ?",
            arrayOf(profiles)).use { cursor -> check(cursor.moveToFirst()); cursor.getString(0) }
        left.db.execSQL("DROP TABLE $profiles")
        left.db.execSQL(sql.substringBeforeLast(")") + ", UNIQUE(status) ON CONFLICT REPLACE)")
        left.put(state(decision(choice = "brief"))) // A: confirmed
        left.put(state(decision(preference = otherKey, status = ReaderProfileStatus.REJECTED, until = 30))) // B: rejected
        assertEquals(2, left.rows(profiles).size)
        val before = left.snapshot()
        val earlierKey = "outputStructure"
        val earlier = state(ReaderPreferenceRegister.reset(earlierKey, "remote"))
        val newConfirmedB = state(decision(preference = otherKey, counter = 2))
        rejected { left.sync.merge(pack(listOf(row(earlier), row(newConfirmedB)), listOf(marker(earlierKey, at = 50)))) }
        assertEquals(before, left.snapshot())
        assertEquals("brief", left.state().register!!.effective!!.value["depth"])
        assertEquals(ReaderProfileStatus.REJECTED, left.state(otherKey).register!!.effective!!.status)
        assertEquals(setOf(key, otherKey), left.rows(profiles).map { it.getString("profile_key") }.toSet())
        assertTrue(left.rows(resets).isEmpty())
        assertTrue(left.rows("tb_agent_actions").isEmpty())
    }

    @Test fun invalidUnicodeMarkerDevicesFailClosedWithoutPersistingReplacementCharacters() = fixtures { left, _ ->
        val valid = row(state(decision(preference = otherKey)))
        listOf("bad-\uD800", "bad-\uDC00", "bad-\uD800-tail").forEach { invalid ->
            val before = left.snapshot()
            rejected { left.sync.merge(pack(listOf(valid), listOf(marker(device = invalid)))) }
            assertEquals(before, left.snapshot())
        }
        val unicodeDevice = "legacy-中文-\uD83D\uDCD6"
        val unicodeMarker = marker(device = unicodeDevice)
        left.sync.merge(pack(listOf(valid), listOf(unicodeMarker)))
        assertEquals(listOf(unicodeMarker), left.sync.capture().rows.getValue(resets))
        val mapped = NativePortableProfileResets.register(NativePortableProfileResets.Marker(key, unicodeDevice, 100))
        assertEquals(mapped.revision, left.state().register!!.revision)
    }

    @Test fun unknownLocalPrivacyLayoutRejectsCaptureAndCannotBeOverwrittenByMerge() = fixtures { left, _ ->
        left.put(state(decision()))
        val supported = left.rows(profiles).single().getString("value_json")
        listOf(
            JSONObject(supported).put("schemaVersion", 9).put("futurePrivate", "PRIVATE_WITNESS").toString(),
            JSONObject(supported).put("futurePrivate", "PRIVATE_WITNESS").toString(),
            JSONObject(supported).apply { getJSONObject("register").put("schemaVersion", 9) }.toString(),
        ).forEach { opaque ->
            left.db.execSQL("UPDATE $profiles SET value_json = ? WHERE profile_key = ?", arrayOf(opaque, key))
            val before = left.snapshot()
            rejected { left.sync.capture() }
            rejected { left.sync.merge(pack(listOf(row(state(decision(counter = 999)))))) }
            rejected { left.sync.merge(pack(markers = listOf(marker(at = 1_000)))) }
            assertEquals(before, left.snapshot())
        }
    }

    @Test fun legacyPlainDecisionIsSkippedOnCaptureButCannotBeReplacedByDecisionOrReset() = fixtures { left, _ ->
        left.insert(profiles, row(state(decision())) + ("value_json" to "{\"depth\":\"brief\"}"))
        val before = left.snapshot()
        assertTrue(left.sync.capture().rows.getValue(profiles).isEmpty())
        assertEquals(before, left.snapshot())
        listOf(
            pack(listOf(row(state(decision(preference = otherKey))), row(state(decision(counter = 999))))),
            pack(listOf(row(state(decision(preference = otherKey)))), listOf(marker(at = 1_000))),
        ).forEach { incoming ->
            rejected { left.sync.merge(incoming) }
            assertEquals(before, left.snapshot())
        }
    }

    @Test fun malformedLocalProjectionMakesCaptureFailWithoutRepairingSource() = fixtures { left, _ ->
        left.put(state(decision()))
        left.db.execSQL("UPDATE $profiles SET confidence = 0.5, evidence_sessions_json = ?", arrayOf("[\"PRIVATE_WITNESS\"]"))
        val before = left.snapshot()
        rejected { left.sync.capture() }
        rejected { left.sync.merge(pack(listOf(row(state(decision(counter = 999)))))) }
        assertEquals(before, left.snapshot())
    }

    @Test fun captureAndMergeWaitForLibraryGateBeforeAcquiringAnyDatabaseHandle() {
        listOf(false, true).forEach { merge -> fixtures { left, _ ->
            val started = CountDownLatch(1)
            val task = FutureTask<Unit> {
                started.countDown()
                if (merge) left.sync.merge(pack(listOf(row(state(decision()))))) else left.sync.capture()
                Unit
            }
            val thread = Thread(task, "preference-sync-gate").apply { isDaemon = true }
            try {
                NativeLibraryMutationGate.withLock {
                    thread.start()
                    assertTrue(started.await(10, TimeUnit.SECONDS))
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                    while (thread.state != Thread.State.BLOCKED && thread.isAlive && System.nanoTime() < deadline) Thread.yield()
                    assertEquals("Sync escaped the library gate (merge=$merge)", Thread.State.BLOCKED, thread.state)
                    assertFalse(task.isDone)
                    assertFalse("Database opened before the gate", left.context.getDatabasePath("app_database.db").exists())
                }
            } finally {
                task.get(10, TimeUnit.SECONDS)
            }
            assertTrue(left.context.getDatabasePath("app_database.db").exists())
            assertEquals(if (merge) 1 else 0, left.rows(profiles).size)
            assertTrue(left.rows("tb_agent_actions").isEmpty())
        } }
    }

    private fun decision(preference: String = key, device: String = "remote", choice: String =
        ReaderPreferenceVocabulary.choices.getValue(preference).first(), counter: Long = 1,
        status: ReaderProfileStatus = ReaderProfileStatus.CONFIRMED, until: Long? = null,
        acknowledged: ReaderPreferenceRegister.Revision? = null): ReaderPreferenceRegister.Record =
        ReaderPreferenceRegister.decide(preference, ReaderPreferenceRegister.Decision(status,
            requireNotNull(ReaderPreferenceVocabulary.value(preference, choice)), 10, 20, until), device,
            acknowledgedReset = acknowledged, observedCounter = counter - 1)

    private fun candidate(preference: String = key, at: Long = 30, witness: String = "local-private-witness"): ReaderProfileRecord =
        ReaderProfileRules.recordEvidence(null, preference,
            requireNotNull(ReaderPreferenceVocabulary.value(preference,
                ReaderPreferenceVocabulary.choices.getValue(preference).last())), witness, at, explicit = true)

    private fun state(register: ReaderPreferenceRegister.Record, ceiling: Long = register.revision!!.counter,
        candidate: ReaderProfileRecord? = null) = NativeReaderPreferenceState.create(register.key, register, ceiling, candidate)

    private fun row(state: NativeReaderPreferenceState.State): DeltaRow =
        NativeReaderPreferenceState.values(state).valueSet().associate { it.key to it.value }

    private fun marker(preference: String = key, device: String = "legacy-device", at: Long = 100): DeltaRow = mapOf(
        "entity_type" to NativePortableProfileResets.ENTITY, "entity_id" to preference, "book_id" to 0L,
        "device_id" to device, "deleted_at" to at)

    private fun pack(rows: List<DeltaRow> = emptyList(), markers: List<DeltaRow> = emptyList()) =
        NativeIncrementalSyncPackage(NativeReaderPreferenceDelta.TYPE, "remote", 1_000,
            linkedMapOf(profiles to rows, resets to markers))

    private fun rejected(causeContains: String? = null, block: () -> Unit) {
        try {
            block()
            fail("Expected fail-closed IOException")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().isNotBlank())
            if (causeContains != null) {
                assertTrue("Failure did not reach the SQLite trigger: $expected",
                    generateSequence<Throwable>(expected) { it.cause }.any { it.message.orEmpty().contains(causeContains) })
            }
        }
    }

    private inner class Fixture(private val target: Context, val device: String) : AutoCloseable {
        private val id = "preference-sync-${UUID.randomUUID()}"
        private val preferenceNames = linkedSetOf<String>()
        private val root = File(target.cacheDir, id).apply { check(mkdirs()) }
        val context = object : ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = File(root, "files").apply { mkdirs() }
            override fun getCacheDir(): File = File(root, "cache").apply { mkdirs() }
            override fun getDatabasePath(name: String): File = File(root, "databases/$name").apply { parentFile!!.mkdirs() }
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val isolated = "$id-$name"
                preferenceNames += isolated
                return target.getSharedPreferences(isolated, mode)
            }
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?): SQLiteDatabase =
                SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?,
                handler: DatabaseErrorHandler?): SQLiteDatabase = SQLiteDatabase.openDatabase(getDatabasePath(name).path,
                factory, SQLiteDatabase.CREATE_IF_NECESSARY, handler)
        }
        val store = BookStore(context)
        val db get() = store.writableDatabase
        val sync = NativeReaderPreferenceSyncStore(store, device)
        val actions = NativeReadingActions(store) { 1_000_000L }
        fun put(state: NativeReaderPreferenceState.State) {
            check(db.insertWithOnConflict(profiles, null, NativeReaderPreferenceState.values(state),
                SQLiteDatabase.CONFLICT_REPLACE) != -1L)
        }
        fun insert(table: String, values: DeltaRow) {
            val content = ContentValues().apply {
                values.forEach { (key, value) -> when (value) {
                    null -> putNull(key)
                    is String -> put(key, value)
                    is Long -> put(key, value)
                    is Int -> put(key, value)
                    is Double -> put(key, value)
                    else -> error("Unsupported fixture column: $key")
                } }
            }
            db.insertOrThrow(table, null, content)
        }
        fun marker(preference: String, device: String, at: Long) = insert(resets, this@NativeReaderPreferenceSyncStoreTest.marker(preference, device, at))
        fun rows(table: String) = ReadingSql.rows(db, table, "1", emptyArray())
        fun state(preference: String = key): NativeReaderPreferenceState.State =
            db.rawQuery("SELECT * FROM $profiles WHERE profile_key = ?", arrayOf(preference)).use { cursor ->
                check(cursor.moveToFirst()) { "Missing preference $preference" }
                requireNotNull(NativeReaderPreferenceState.parse(preference,
                    cursor.getString(cursor.getColumnIndexOrThrow("value_json")))).also {
                    NativeReaderPreferenceState.validateProjection(cursor, it)
                }
            }
        // All application tables, including journal and unrelated library rows, are covered.
        fun snapshot(): String {
            val tables = db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name", null).use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
            }
            return ReadingSql.hash(JSONObject().apply {
                tables.forEach { table -> put(table, ReadingSql.array(rows(table).sortedBy { ReadingSql.hash(it) })) }
            })
        }
        override fun close() {
            try { store.close() } finally {
                try { preferenceNames.forEach { target.deleteSharedPreferences(it) } }
                finally { check(root.deleteRecursively()) { "Cannot remove fixture $id" } }
            }
        }
    }

    private fun fixtures(block: (Fixture, Fixture) -> Unit) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(target, "left").use { left -> Fixture(target, "right").use { right -> block(left, right) } }
    }
}
